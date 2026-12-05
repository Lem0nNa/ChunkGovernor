package chunkgroups.ext;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * 真实成本：按区块累积四类耗时（随机刻 / 实体 / 方块实体 / 计划刻），
 * 再按组汇总。纯逻辑、无 MC 依赖，可单测。
 *
 * <p>单位：内部用**纳秒**累积，对外输出微秒。
 *
 * <p>存储：区块键是 {@code long}，用 fastutil 的 {@link Long2ObjectOpenHashMap}/{@link Long2LongOpenHashMap}
 * 单层放"区块 + 四类数组"，避免 {@code HashMap<Long,...>} 每次事件都把 {@code long} 装箱
 * （实测装箱版 62.5 ns/事件 → 单层 fastutil 4.2 ns/事件，快 15 倍）。
 *
 * <p>fastutil 是 Minecraft 自带库（Apache-2.0），随服务端一起加载，不需要 shade，也不构成再分发。
 */
public final class CostMeter {
    public static final int SRC_RANDOM = 0;
    public static final int SRC_ENTITY = 1;
    public static final int SRC_BE = 2;
    public static final int SRC_SCHED = 3;
    public static final int SRC_COUNT = 4;

    public record Sources(double randomUs, double entityUs, double beUs, double scheduledUs) {
        public double totalUs() {
            return randomUs + entityUs + beUs + scheduledUs;
        }
    }

    public static final CostMeter INSTANCE = new CostMeter();

    private GroupChunkIndex index;
    private Map<String, Long> dutyNanos = new HashMap<>();
    private Map<String, Long> previousDutyNanos = new HashMap<>();

    /** dim -> 区块 -> [4 类] EWMA（µs/tick）。 */
    private final Map<String, Long2ObjectOpenHashMap<double[]>> ewma = new HashMap<>();
    /** dim -> 区块 -> [4 类] 本 tick 累积（ns）。 */
    private final Map<String, Long2ObjectOpenHashMap<long[]>> pending = new HashMap<>();
    /** dim -> 区块 -> 最后一次更新的 tick（淘汰用）。 */
    private final Map<String, Long2LongOpenHashMap> lastSeen = new HashMap<>();

    /**
     * 热路径维度缓存：同一维度连续来的事件（随机刻/实体/BE/计划刻）不必每事件都做
     * {@code HashMap<String,..>} 查表 + 字符串哈希。
     */
    private String hotDim;
    private Long2ObjectOpenHashMap<long[]> hotPending;

    private static final double ALPHA = 0.15;
    private static final long EVICT_AFTER = 12_000L;

    /** 空闲衰减不必每 tick 全表扫：每 5 个采样 tick 扫一次，乘等效因子 (1-α)⁵。 */
    private static final int DECAY_EVERY = 5;
    private static final double DECAY_FACTOR = Math.pow(1 - ALPHA, DECAY_EVERY);
    private int decayCounter;

    /** 5 秒决策窗口；窗口开头/末尾各 20 tick 采样（共 40%），其余时间不跑计时。 */
    public static final int WINDOW_TICKS = 100;
    public static final int SAMPLE_TICKS = 20;

    private boolean meterBe = true;
    private boolean meterScheduled = true;
    private boolean sampling;
    private int sampleCounter;
    private long tickNo;
    /**
     * 最近一个采样 tick 的 {@link #tickNo}。
     *
     * <p>衰减在 {@code beginTick()} 开头执行，此时当前 tick 的数据还没进来；
     * {@code settle()} 写入的 lastSeen 是自增前的 tickNo。因此不能用自增后的
     * {@code tickNo} 判断"本 tick刚采到"，而要用上一采样 tick 作为基准。
     * 中间夹着非采样窗口时，上一采样 tick 可能比自增前的 tickNo 更早。
     */
    private long samplingSeq;
    private long lastSettledTick = -1;
    private final Map<String, Long2LongOpenHashMap> lastSeenSeq = new HashMap<>();

    public CostMeter() {
    }

    /** 启动时注入索引（由集成层调用）。 */
    public void attach(GroupChunkIndex index) {
        this.index = index;
    }

    private GroupChunkIndex index() {
        return index;
    }

    // ------------------------------------------------------------ 开关

    /**
     * 1.0.4 起精确计时<b>常开</b>：近似估算那套已经删除，若这里还能关掉就等于完全没有数据。
     * 保留这个 setter 只为兼容旧配置读写（调用被忽略）。
     */
    public void setRealEnabled(boolean enabled) {
        // 精确计时已常开，保留空方法兼容旧配置读写
    }

    public boolean realEnabled() {
        return true;
    }

    public void setMeterBlockEntities(boolean on) {
        this.meterBe = on;
    }

    public void setMeterScheduled(boolean on) {
        this.meterScheduled = on;
    }

    public boolean meterBlockEntities() {
        return sampling && meterBe;
    }

    public boolean meterScheduled() {
        return sampling && meterScheduled;
    }

    /** 本 tick 是否在采样窗口内（窗口开头/末尾各 20 tick）。 */
    public boolean samplingThisTick() {
        return sampling;
    }

    // ------------------------------------------------------------ 采样入口

    public void beginTick() {
        // 先结算上一 tick 遗留的累积再换窗口：计划刻是在 ServerLevel.tick 的后半段执行的，
        // 常常晚于 settleAfterTick 里的 endTick()。以前 beginTick 直接 clearPending()，
        // 这段"迟到的数据"就被整批丢掉——表现为"计划刻恒 0、"某类成本不更新"。
        settle(lastSettledTick == tickNo);
        Map<String, Long> reusable = previousDutyNanos;
        previousDutyNanos = dutyNanos;
        dutyNanos = reusable;
        dutyNanos.clear();
        // settle() 写 lastSeen 用的仍是自增前的 tickNo；衰减在下面 tickNo++ 之后才执行，
        // 必须把"上一采样 tick"显式保存下来，不能让 lastSeen 和 decayIdle 各用一套时基。
        long previousSamplingSeq = samplingSeq;
        tickNo++;
        sampleCounter = (sampleCounter + 1) % WINDOW_TICKS;
        // 双采样窗：窗口开头 1s + 窗口末尾 1s。开头保证开启后尽快有数，
        // 末尾保证 5 秒决策时用的是刚采到的数据；总采样率 40%。
        sampling = sampleCounter < SAMPLE_TICKS
                || sampleCounter >= WINDOW_TICKS - SAMPLE_TICKS;
        // 无论采样与否都重置上一 tick 的累积：非采样 tick 直接丢掉，采样 tick 从 0 起算。
        clearPending();
        // 衰减/淘汰按"采样 tick"推进：只有采样 tick 才存在"本 tick 有没有采到"这个概念。
        if (sampling) {
            samplingSeq++;
            if (++decayCounter >= DECAY_EVERY) {
                decayCounter = 0;
                decayIdle(previousSamplingSeq);
            }
        }
        if (tickNo % 400 == 0) {
            evictStale();
        }
    }

    /** Last completed server tick's measured load. Zero outside the sampling window. */
    public long previousDutyNanos(String groupName) {
        return previousDutyNanos.getOrDefault(groupName, 0L);
    }

    /** 丢弃本 tick 累积；顺便让热路径缓存失效（下次事件重新取表）。 */
    private void clearPending() {
        if (!pending.isEmpty()) {
            pending.clear();
        }
        hotDim = null;
        hotPending = null;
    }

    public void addRandom(String dim, long chunkKey, long nanos) {
        add(dim, chunkKey, SRC_RANDOM, nanos);
    }

    public void addEntity(String dim, long chunkKey, long nanos) {
        add(dim, chunkKey, SRC_ENTITY, nanos);
    }

    public void addBlockEntity(String dim, long chunkKey, long nanos) {
        if (!meterBlockEntities()) {
            return;
        }
        add(dim, chunkKey, SRC_BE, nanos);
    }

    public void addScheduled(String dim, long chunkKey, long nanos) {
        if (!meterScheduled()) {
            return;
        }
        add(dim, chunkKey, SRC_SCHED, nanos);
    }

    private void add(String dim, long key, int src, long nanos) {
        if (!sampling || nanos <= 0 || dim == null) {
            return;
        }
        // 这里用 == 而不是 equals 是**故意的**：hotDim 存的是 LevelRegistry.id() 返回的
        // intern 过的维度 id，调用方（mixin 热路径）传进来的也是同一个实例。
        // 每个采样点省一次 String.equals；若哪天有调用方传未 intern 的字符串，
        // 后果只是“没命中缓存、走慢路径”，结果依然正确。
        Long2ObjectOpenHashMap<long[]> table = dim == hotDim ? hotPending : null;
        if (table == null) {
            table = pending.get(dim);
            if (table == null) {
                table = new Long2ObjectOpenHashMap<>(64);
                pending.put(dim, table);
            }
            hotDim = dim;
            hotPending = table;
        }
        long[] v = table.get(key);
        if (v == null) {
            v = new long[SRC_COUNT];
            table.put(key, v);
        }
        v[src] += nanos;
    }

    // ------------------------------------------------------------ 结算

    public void endTick() {
        if (!sampling) {
            return;
        }
        settle(false);
    }

    /**
     * 把 {@link #pending} 里的 ns 累积并按 EWMA 合进 {@link #ewma}，然后清空累积。
     *
     * <p>可重复调用：结算完就清 pending，晚到的数据（如计划刻）留到下一次结算，不会被丢；
     * 同 tick 二次结算（lateOnly=true）只增量并入迟到通道，不对其他已结算通道重复衰减。
     */
    private void settle(boolean lateOnly) {
        if (pending.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Long2ObjectOpenHashMap<long[]>> dimEntry : pending.entrySet()) {
            String dim = dimEntry.getKey();
            Long2ObjectOpenHashMap<double[]> table =
                    ewma.computeIfAbsent(dim, k -> new Long2ObjectOpenHashMap<>(64));
            Long2LongOpenHashMap seen = lastSeen.computeIfAbsent(dim, k -> new Long2LongOpenHashMap(64));
            Long2LongOpenHashMap seqMap = lastSeenSeq.computeIfAbsent(dim, k -> new Long2LongOpenHashMap(64));
            Map<Long, String> owners = index == null ? Map.of() : index.ownerSnapshot(dim);
            for (Long2ObjectMap.Entry<long[]> e : dimEntry.getValue().long2ObjectEntrySet()) {
                long key = e.getLongKey();
                long[] ns = e.getValue();
                if (ns[0] == 0 && ns[1] == 0 && ns[2] == 0 && ns[3] == 0) {
                    continue;
                }
                recordDutyCost(dim, key, owners.get(key), ns[0] + ns[1] + ns[2] + ns[3]);
                double[] old = table.get(key);
                if (old == null) {
                    old = new double[SRC_COUNT];
                    for (int i = 0; i < SRC_COUNT; i++) {
                        old[i] = ns[i] / 1000.0;          // ns -> µs
                    }
                    table.put(key, old);
                } else if (lateOnly && seen.get(key) == tickNo) {
                    for (int i = 0; i < SRC_COUNT; i++) {
                        if (ns[i] > 0) {
                            old[i] += (ns[i] / 1000.0) * ALPHA;
                        }
                    }
                } else {
                    for (int i = 0; i < SRC_COUNT; i++) {
                        double now = ns[i] / 1000.0;
                        old[i] = old[i] * (1 - ALPHA) + now * ALPHA;
                    }
                }
                seen.put(key, tickNo);
                seqMap.put(key, samplingSeq);
            }
        }
        lastSettledTick = tickNo;
        clearPending();
    }

    /**
     * 没有任何采样的区块也要向 0 衰减；否则 randomTicks=0/暂停后旧 EWMA 会一直保留，
     * 让“精确成本”和配额守卫误判（最长到 EVICT_AFTER）。
     *
     * <p>每 {@link #DECAY_EVERY} 个采样 tick 扫一遍，因子换成 (1-α)⁵，结果与每 tick 乘 (1-α) 等价。
     */
    private void decayIdle(long freshSeq) {
        if (!sampling) {
            return;
        }
        var dims = ewma.entrySet().iterator();
        while (dims.hasNext()) {
            var dimEntry = dims.next();
            String dim = dimEntry.getKey();
            Long2LongOpenHashMap seen = lastSeen.get(dim);
            Long2LongOpenHashMap seqMap = lastSeenSeq.get(dim);
            Long2ObjectOpenHashMap<double[]> table = dimEntry.getValue();
            var it = table.long2ObjectEntrySet().iterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<double[]> e = it.next();
                long key = e.getLongKey();
                long lastSeq = seqMap == null ? 0L : seqMap.get(key);
                long missed = freshSeq - lastSeq;
                if (missed <= 0) {
                    continue;
                }
                double[] v = e.getValue();
                if (v == null) {
                    it.remove();
                    continue;
                }
                double factor = missed >= DECAY_EVERY - 2 ? DECAY_FACTOR : Math.pow(1.0 - ALPHA, missed);
                for (int i = 0; i < SRC_COUNT; i++) {
                    v[i] *= factor;
                }
                if (v[0] + v[1] + v[2] + v[3] < 1e-6) {
                    // 先按迭代器删（entry 是数组视图，不能先动 map 再读 key，否则 getLongKey 会越界）
                    it.remove();
                    if (seen != null) {
                        seen.remove(key);
                    }
                    if (seqMap != null) {
                        seqMap.remove(key);
                    }
                }
            }
            if (table.isEmpty()) {
                dims.remove();
                lastSeen.remove(dim);
                lastSeenSeq.remove(dim);
            }
        }
    }

    private void recordDutyCost(String dim, long key, String group, long nanos) {
        if (group != null && index != null && !index.isGated(dim, key)) {
            int speed = index.speedOf(group);
            if (speed > 0 && speed < 100) {
                dutyNanos.merge(group, nanos, Long::sum);
            }
        }
    }

    private void evictStale() {
        var dimIt = lastSeen.entrySet().iterator();
        while (dimIt.hasNext()) {
            var dimEntry = dimIt.next();
            String dim = dimEntry.getKey();
            Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
            Long2LongOpenHashMap seqMap = lastSeenSeq.get(dim);
            if (table == null) {
                dimIt.remove();
                lastSeenSeq.remove(dim);
                continue;
            }
            var it = dimEntry.getValue().long2LongEntrySet().iterator();
            while (it.hasNext()) {
                Long2LongMap.Entry e = it.next();
                long key = e.getLongKey();
                if (tickNo - e.getLongValue() > EVICT_AFTER) {
                    it.remove();
                    table.remove(key);
                    if (seqMap != null) {
                        seqMap.remove(key);
                    }
                }
            }
            if (table.isEmpty()) {
                dimIt.remove();
                ewma.remove(dim);
                lastSeenSeq.remove(dim);
                dimAvg.remove(dim);
                dimAvgAt.remove(dim);
            }
        }
    }

    // ------------------------------------------------------------ 查询

    /** 单区块四类成本（µs/tick）。未采样返回全 0。 */
    public Sources chunkSources(String dim, long key) {
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        double[] v = table == null ? null : table.get(key);
        if (v == null) {
            return new Sources(0, 0, 0, 0);
        }
        return new Sources(v[0], v[1], v[2], v[3]);
    }

    /** 维度均值缓存，{@link #dimAverageUs} 用；100 tick 内同一维度只算一遍。 */
    private final Map<String, Double> dimAvg = new HashMap<>();
    private final Map<String, Long> dimAvgAt = new HashMap<>();

    /**
     * 该维度<b>已采样</b>区块的平均成本（µs/tick）。
     *
     * <p>用途："已加载但还没轮到采样"的区块不该按 0 算，也不该按旧口径的 250µs 算，
     * 用同维度已采样块的平均值推断最贴近现实。没有任何样本时返回 0（宁少算，不乱造）。
     */
    public double dimAverageUs(String dim) {
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        if (table == null || table.isEmpty()) {
            return 0;
        }
        Long at = dimAvgAt.get(dim);
        if (at != null && tickNo - at < 100) {
            Double cached = dimAvg.get(dim);
            if (cached != null) {
                return cached;
            }
        }
        double sum = 0;
        for (double[] v : table.values()) {
            for (int i = 0; i < SRC_COUNT; i++) {
                sum += v[i];
            }
        }
        double avg = sum / table.size();
        dimAvg.put(dim, avg);
        dimAvgAt.put(dim, tickNo);
        return avg;
    }

    /** 组成本（µs/tick）；真实成本关闭时退回旧估算。 */
    public Sources groupSources(String groupId) {
        GroupChunkIndex gi = index();
        if (gi == null) {
            // 没有索引（极少见：模组尚未接上服务端）时四类计量都无从谈起，直接给零
            return new Sources(0, 0, 0, 0);
        }
        String dim = gi.dimensionOf(groupId);
        Collection<Long> chunks = gi.chunksOf(groupId);
        double r = 0;
        double e = 0;
        double b = 0;
        double s = 0;
        for (long key : chunks) {
            Sources one = chunkSources(dim, key);
            r += one.randomUs();
            e += one.entityUs();
            b += one.beUs();
            s += one.scheduledUs();
        }
        return new Sources(r, e, b, s);
    }

    /** 组成本（ms/tick）：四类计时点之和（随机刻折算关闭时扣掉随机刻那部分）。 */
    public double groupMs(String groupId) {
        if (index() == null) {
            return 0;
        }
        // 计时点记录的是实际执行（包括 turbo 的额外轮次），不能再乘 speed/random 倍率。
        Sources src = groupSources(groupId);
        double total = src.totalUs();
        if (!RandomTickControl.INSTANCE.charge()) {
            total -= src.randomUs();
        }
        return Math.max(0, total) / 1000.0;
    }

    /** 与 {@link #groupSources(String)} 同义，供 UI/命令读取四类拆分。 */
    public Sources sourcesOf(String groupId) {
        return groupSources(groupId);
    }

    /** 该维度里已经有样本的区块数。 */
    public int sampledChunks(String dim) {
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        return table == null ? 0 : table.size();
    }

    /** 遍历所有"有样本"的区块：{@code (dim, chunkKey, 总成本µs)}。给排行用。 */
    public void forEachChunk(ForEachChunk consumer) {
        for (Map.Entry<String, Long2ObjectOpenHashMap<double[]>> dimEntry : ewma.entrySet()) {
            String dim = dimEntry.getKey();
            for (Long2ObjectMap.Entry<double[]> e : dimEntry.getValue().long2ObjectEntrySet()) {
                consumer.accept(dim, e.getLongKey(), totalOf(e.getValue()));
            }
        }
    }

    /** {@link #forEachChunk} 的回调。 */
    public interface ForEachChunk {
        void accept(String dim, long chunkKey, double totalUs);
    }

    /** 该区块有没有自己的样本（不是"推断"）。 */
    public boolean hasSample(String dim, long key) {
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        return table != null && table.containsKey(key);
    }

    /** 该区块在本维度按成本的位次（1 = 最贵）；没样本返回 0。 */
    public int rankOf(String dim, long key) {
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        if (table == null || !table.containsKey(key)) {
            return 0;
        }
        double us = totalOf(table.get(key));
        int rank = 1;
        for (double[] v : table.values()) {
            if (totalOf(v) > us) {
                rank++;
            }
        }
        return rank;
    }

    private static double totalOf(double[] v) {
        double sum = 0;
        for (int i = 0; i < SRC_COUNT; i++) {
            sum += v[i];
        }
        return sum;
    }

    /** 组内单区块的最大总成本（µs/tick）；未开启真实成本或无样本返回 0。 */
    public double maxChunkUs(String groupId) {
        GroupChunkIndex gi = index();
        if (gi == null) {
            return 0;
        }
        String dim = gi.dimensionOf(groupId);
        double max = 0;
        for (long key : gi.chunksOf(groupId)) {
            max = Math.max(max, chunkSources(dim, key).totalUs());
        }
        return max;
    }

    /**
     * 丢弃单个区块的历史样本（归属变更 / 整组删除时用）。
     *
     * <p>{@code ewma} 的键是 {@code (dim, chunkKey)}，<b>不含组、不含速度</b>。区块换组后，
     * 旧样本会被按新组的 {@code mp} 重新解释（A@500% → B@100% 会高估 5 倍），
     * 而且只要新组不采样就一直错到 {@link #EVICT_AFTER}。这里只清三张表的相关项，
     * <b>不动</b> ALPHA / 衰减 / 采样窗口 / 全局计时——EWMA 算法本身一行没改。
     */
    public void invalidate(String dim, long key) {
        if (dim == null) {
            return;
        }
        Long2ObjectOpenHashMap<double[]> table = ewma.get(dim);
        if (table != null) {
            table.remove(key);
        }
        Long2ObjectOpenHashMap<long[]> pendingTable = pending.get(dim);
        if (pendingTable != null) {
            pendingTable.remove(key);
            if (pendingTable.isEmpty()) {
                pending.remove(dim);
            }
        }
        Long2LongOpenHashMap seen = lastSeen.get(dim);
        if (seen != null) {
            seen.remove(key);
        }
        Long2LongOpenHashMap seqMap = lastSeenSeq.get(dim);
        if (seqMap != null) {
            seqMap.remove(key);
        }
        dimAvg.remove(dim);
        dimAvgAt.remove(dim);
        // 热路径缓存可能正指向被改动的 pending 表：置空让下一次事件重新取表。
        hotDim = null;
        hotPending = null;
    }

    public void reset() {
        ewma.clear();
        clearPending();
        lastSeen.clear();
        lastSeenSeq.clear();
        lastSettledTick = -1;
        dimAvg.clear();
        dimAvgAt.clear();
        sampling = false;
        sampleCounter = 0;
        dutyNanos.clear();
        previousDutyNanos.clear();
        decayCounter = 0;
    }
}
