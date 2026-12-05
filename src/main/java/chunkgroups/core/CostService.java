package chunkgroups.core;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;
import chunkgroups.logic.Projection;
import chunkgroups.logic.ProjectionContext;

import chunkgroups.Groups;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.RandomTickControl;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 组级成本口径（1.0.4 起只有一个数据源：{@link CostMeter} 的真实计时）。
 *
 * <p><b>F03 的数据流</b>（每一步只有一个出口，不允许绕过）：
 *
 * <pre>
 * GroupPolicy.billing(...)           // Raw：只看状态，不知道有没有加载
 *        ↓
 * details(group)                     // 唯一一次遍历：M/S/U + Effective 轮数 + b + 当前 Billed
 *        ├── estimate()             // 未归因的 M / I
 *        ├── chargedFor(billing)    // 归因一次 → ChargedEstimate（私有，出不了本类）
 *        └── bill(...)              // 封顶一次 → Billed（capped 的唯一权威）
 * Projection.project(...)            // 目标态，三分量已归因 → bill(Projection)
 * </pre>
 *
 * <p><b>量纲</b>：{@code measuredUs} 是 µs/<b>采样事件</b>，{@code inferredUs} 是 µs/<b>tick</b>。
 * 两者不同量纲，{@code M + I} 是项目沿用的<b>历史兼容计费口径</b>，不是严格物理 MSPT；
 * {@code duty<1} 时它比物理时间平均高 {@code S·b·(1-duty)}（方案 A，待 P-3 签核）。
 */
public final class CostService {
    /** 没有有效同组样本时的单轮兜底估值（µs/pass）。不是成本上界，也不保证不低估。 */
    public static final double DEFAULT_CHUNK_US = 250.0;

    /** 调试：直接覆盖某个组的成本（ms/tick），仅 {@code /cg debug cost} 使用。 */
    private static final Map<String, Double> DEBUG_COST = new HashMap<>();

    private CostService() {
    }

    // ------------------------------------------------------------ 类型

    /**
     * 未归因的组成本快照。
     *
     * @param measuredUs   组内已采样区块的实测之和（µs/采样事件）
     * @param inferredUs   组内未采样已加载区块的推断（µs/tick）
     * @param loadedChunks 当前已加载的成员区块数
     * @param totalChunks  成员总数
     * @param capped       <b>已废弃</b>：F03 起 Raw 估算恒为 false，封顶只由 {@link Billed#capped()} 表达。
     *                     保留该分量只为不破坏既有 record 结构（F02/F04 与多个调用点共用）。
     */
    public record Estimate(double measuredUs, double inferredUs, int loadedChunks,
                           int totalChunks, @Deprecated boolean capped) {
        public double totalUs() {
            return measuredUs + inferredUs;
        }

        public double ms() {
            return totalUs() / 1000.0;
        }
    }

    /** 已归因、未封顶的中间结果。构造器私有：只有本类的 {@link #chargedFor} 能创建。 */
    private static final class ChargedEstimate {
        private final double measuredUs;
        private final double inferredUs;

        private ChargedEstimate(double measuredUs, double inferredUs) {
            this.measuredUs = measuredUs;
            this.inferredUs = inferredUs;
        }

        private double totalUs() {
            return measuredUs + inferredUs;
        }
    }

    /** 最终账单：{@link #capped()} 是封顶状态的<b>唯一权威</b>。构造器私有。 */
    public static final class Billed {
        private final double ms;
        private final boolean capped;

        private Billed(double ms, boolean capped) {
            this.ms = ms;
            this.capped = capped;
        }

        public double ms() {
            return ms;
        }

        public boolean capped() {
            return capped;
        }
    }

    /**
     * 一次遍历出齐的只读快照：Raw 估算 + Raw 计费 + Effective 轮数 + 单轮成本 + 当前账单。
     *
     * <p>准入、面板、JSON 都必须从这里取数，避免"取实测一次、取配额又一次"造成重复扫描，
     * 也避免两处读到不同时刻的口径。
     */
    public static final class CostEstimateDetails {
        private final Estimate estimate;
        private final GroupPolicy.Billing billing;
        private final double executionPasses;
        private final double measuredPasses;
        private final int sampledChunks;
        private final double basePassUs;
        private final boolean samplesUsable;
        private final Billed billed;

        private CostEstimateDetails(Estimate estimate, GroupPolicy.Billing billing,
                                    double executionPasses, double measuredPasses,
                                    int sampledChunks, double basePassUs,
                                    boolean samplesUsable, Billed billed) {
            this.estimate = estimate;
            this.billing = billing;
            this.executionPasses = executionPasses;
            this.measuredPasses = measuredPasses;
            this.sampledChunks = sampledChunks;
            this.basePassUs = basePassUs;
            this.samplesUsable = samplesUsable;
            this.billed = billed;
        }

        /** 未归因的 M / I。 */
        public Estimate estimate() {
            return estimate;
        }

        /** Raw 计费（条件量：以"至少一个区块在执行"为前提）。 */
        public GroupPolicy.Billing billing() {
            return billing;
        }

        /** Effective 每 tick 执行轮数（`loaded==0` 或不会执行时为 0）。 */
        public double executionPasses() {
            return executionPasses;
        }

        /** Effective 每采样事件执行轮数（同上）。 */
        public double measuredPasses() {
            return measuredPasses;
        }

        public int sampledChunks() {
            return sampledChunks;
        }

        public double basePassUs() {
            return basePassUs;
        }

        public boolean samplesUsable() {
            return samplesUsable;
        }

        public Billed billed() {
            return billed;
        }
    }

    // ------------------------------------------------------------ 折算（保留旧口径）

    /** 旧管理口径：只有持票且未冻结才折算。F03 的归因走 {@link GroupPolicy#billing}。 */
    public static double factor(ChunkGroup group) {
        if (!group.runtime.active || group.runtime.holding) {
            return 0.0;
        }
        return factorOfSpeed(group.speedPercent);
    }

    /** 纯速度折算。委托 {@link GroupPolicy#speedFactor}，保证门控/计费/投影只有一套算术。 */
    public static double factorOfSpeed(int speed) {
        return GroupPolicy.speedFactor(speed);
    }

    // ------------------------------------------------------------ 查询（一律转发给真实计时）

    /** 单区块的实测成本（µs/tick）；没样本时给维度均值，维度也没样本再给默认估值。 */
    public static double chunkUs(String dim, long key) {
        CostMeter meter = CostMeter.INSTANCE;
        if (meter.hasSample(dim, key)) {
            return meter.chunkSources(dim, key).totalUs();
        }
        double avg = meter.dimAverageUs(dim);
        return avg > 0 ? avg : DEFAULT_CHUNK_US;
    }

    public static int sampledChunks(String dim) {
        return CostMeter.INSTANCE.sampledChunks(dim);
    }

    public static int rankOf(String dim, long key) {
        return CostMeter.INSTANCE.rankOf(dim, key);
    }

    public static boolean hasSample(String dim, long key) {
        return CostMeter.INSTANCE.hasSample(dim, key);
    }

    /** 维度均值：没有任何样本时回落到 {@link #DEFAULT_CHUNK_US}（给准入/配额用）。 */
    public static double dimAvgUs(String dim) {
        double avg = CostMeter.INSTANCE.dimAverageUs(dim);
        return avg > 0 ? avg : DEFAULT_CHUNK_US;
    }

    // ------------------------------------------------------------ Effective 层（唯一引入 loaded 的地方）

    public static double effectiveExecutionPasses(int loadedChunks, GroupPolicy.Billing billing) {
        return loadedChunks > 0 ? billing.executionPasses() : 0;
    }

    public static double effectiveMeasuredPasses(int loadedChunks, GroupPolicy.Billing billing) {
        return loadedChunks > 0 ? billing.measuredPasses() : 0;
    }

    /** 样本是否可用于缩放：必须有执行、且执行轮数非零。holding/speed=0/未加载都会落到 false。 */
    public static boolean samplesUsable(int loadedChunks, GroupPolicy.Billing billing) {
        return effectiveExecutionPasses(loadedChunks, billing) > 0
                && effectiveMeasuredPasses(loadedChunks, billing) > 0;
    }

    // ------------------------------------------------------------ 组级估算

    /**
     * 组成本的<b>唯一</b>遍历入口。
     *
     * <p>一次循环同时得到 M（已采样实测之和）、S（已采样区块数）、loaded、total；
     * 其余全是算术。`b`/`I`/`usable` 共用同一个 Effective 判据，不会出现"计费侧用一套、
     * 投影侧用另一套"。
     */
    public static CostEstimateDetails details(ChunkGroup group) {
        GroupPolicy.Billing billing = GroupPolicy.billing(group.state, group.runtime.active,
                group.runtime.holding, group.speedPercent);

        Double injected = DEBUG_COST.get(group.name);
        if (injected != null) {
            return injectedDetails(group, billing, injected);
        }

        ServerLevel level = Groups.levelOf(group.dimension);
        String dim = group.dimension;
        boolean chargeRandom = RandomTickControl.INSTANCE.charge();
        double measured = 0;
        int sampled = 0;
        int loaded = 0;
        int total = 0;
        for (ChunkCoordinate chunk : group.chunks()) {
            total++;
            if (level == null || !level.getChunkSource().hasChunk(chunk.x(), chunk.z())) {
                continue;   // 没加载 → 不 tick → 不计成本
            }
            loaded++;
            long key = ChunkPos.asLong(chunk.x(), chunk.z());
            CostMeter.Sources src = CostMeter.INSTANCE.chunkSources(dim, key);
            if (!CostMeter.INSTANCE.hasSample(dim, key)) {
                continue;
            }
            double us = src.totalUs();
            if (!chargeRandom) {
                us -= src.randomUs();
            }
            measured += us;
            sampled++;
        }
        boolean usable = samplesUsable(loaded, billing);
        double basePass = usable && sampled > 0
                ? measured / sampled / billing.measuredPasses()
                : DEFAULT_CHUNK_US;
        double inferred = usable ? (loaded - sampled) * basePass * billing.executionPasses() : 0;
        Estimate estimate = new Estimate(measured, inferred, loaded, total, false);
        return build(estimate, billing, sampled, basePass, usable);
    }

    /** 调试注入：把注入值当作"已经发生的实测"，不再乘 factor（否则注入本身会被再折算一次）。 */
    private static CostEstimateDetails injectedDetails(ChunkGroup group, GroupPolicy.Billing billing,
                                                       double injectedMs) {
        int chunks = group.chunkCount();
        double measured = Math.max(0, injectedMs) * 1000.0;
        Estimate estimate = new Estimate(measured, 0, chunks, chunks, false);
        boolean usable = samplesUsable(chunks, billing);
        double basePass = usable && chunks > 0
                ? measured / chunks / billing.measuredPasses()
                : DEFAULT_CHUNK_US;
        return build(estimate, billing, chunks, basePass, usable);
    }

    private static CostEstimateDetails build(Estimate estimate, GroupPolicy.Billing billing,
                                             int sampled, double basePass, boolean usable) {
        int loaded = estimate.loadedChunks();
        double passes = usable ? effectiveExecutionPasses(loaded, billing) : 0;
        double measuredPasses = usable ? effectiveMeasuredPasses(loaded, billing) : 0;
        Billed billed = bill(chargedFor(billing, estimate));
        return new CostEstimateDetails(estimate, billing, passes, measuredPasses,
                sampled, basePass, usable, billed);
    }

    /** 归因一次。份额只在这里乘，之后任何环节都不许再乘。 */
    private static ChargedEstimate chargedFor(GroupPolicy.Billing billing, Estimate raw) {
        boolean usable = samplesUsable(raw.loadedChunks(), billing);
        double share = billing.share();
        double measured = usable ? raw.measuredUs() * share : 0;
        double inferred = usable ? raw.inferredUs() * share : 0;
        return new ChargedEstimate(measured, inferred);
    }

    /** 封顶一次。{@code capToTick} 是唯一实现，{@link Billed#capped()} 是唯一权威。 */
    private static Billed bill(ChargedEstimate charged) {
        return capToTick(charged.totalUs() / 1000.0);
    }

    /** 目标投影的封顶：{@code Projection} 的三个分量已经归因，这里只负责汇总 + 封顶。 */
    static Billed bill(Projection projection) {
        return capToTick(projection.totalUs() / 1000.0);
    }

    private static Billed capToTick(double ms) {
        double mspt = ServerLoad.lastMs();
        if (mspt > 0.5 && ms > mspt * 0.98) {
            // 一个组不可能独占超过一整个 tick：超过只能是"数据还没采到/口径不一致"，
            // 归一给它，同时由 capped 让调用方显示"已归一"，别让人以为服务器真花了 1000ms。
            return new Billed(mspt * 0.98, true);
        }
        return new Billed(ms, false);
    }

    /** 组成本（未归因、未封顶）。需要账单/封顶状态时用 {@link #details}。 */
    public static Estimate estimate(ChunkGroup group) {
        return details(group).estimate();
    }

    public static double estimateMs(ChunkGroup group) {
        return details(group).billed().ms();
    }

    /** 这个组的成本是否被 MSPT 归一过（显示时加一句说明）。 */
    public static boolean estimateCapped(ChunkGroup group) {
        return details(group).billed().capped();
    }

    /** 目标状态投影：当前态来自唯一一次 {@code details}，目标态来自 {@link ProjectionContext}。 */
    public static Projection project(CostEstimateDetails details, ProjectionContext context) {
        Estimate est = details.estimate();
        int counted = context.countedChunks(est.loadedChunks(), est.totalChunks());
        return Projection.project(est.measuredUs(), est.inferredUs(), details.basePassUs(),
                est.loadedChunks(), counted, details.executionPasses(), details.measuredPasses(),
                details.samplesUsable(), context.target());
    }

    /** 组内单区块的最大实测成本（找热点用）。 */
    public static double maxChunkUs(ChunkGroup group) {
        return CostMeter.INSTANCE.maxChunkUs(group.name);
    }

    /** 按成本降序的组列表（排行/表格共用）。 */
    public static List<ChunkGroup> rankedGroups() {
        List<ChunkGroup> list = new ArrayList<>(Groups.all().values());
        list.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());
        return list;
    }

    /** 单区块采样条目（给排行用）。 */
    public record ChunkStat(String dim, int x, int z, double us) {
    }

    /** 全维度最热的 n 个区块（按实测成本降序）。 */
    public static List<ChunkStat> topChunks(int n) {
        List<ChunkStat> list = new ArrayList<>();
        CostMeter.INSTANCE.forEachChunk((dim, key, totalUs) ->
                list.add(new ChunkStat(dim, ChunkPos.getX(key), ChunkPos.getZ(key), totalUs)));
        list.sort(Comparator.comparingDouble(ChunkStat::us).reversed());
        return list.size() > n ? list.subList(0, n) : list;
    }

    public static void reset() {
        DEBUG_COST.clear();
        CostMeter.INSTANCE.reset();
    }

    /** 调试：给组注入固定成本（ms/tick）；传 null 取消。 */
    public static void injectCost(String group, Double ms) {
        if (ms == null) {
            DEBUG_COST.remove(group);
        } else {
            DEBUG_COST.put(group, ms);
        }
    }

    public static boolean hasInjected(String group) {
        return DEBUG_COST.containsKey(group);
    }

    public static void onGroupRenamed(String from, String to) {
        if (from == null || to == null || from.equals(to)) {
            return;
        }
        Double value = DEBUG_COST.remove(from);
        if (value != null) {
            DEBUG_COST.put(to, value);
        }
    }

    public static void onGroupDeleted(String name) {
        if (name != null) {
            DEBUG_COST.remove(name);
        }
    }
}
