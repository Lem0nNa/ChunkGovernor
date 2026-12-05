package chunkgroups.ext;

import chunkgroups.TestBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F04 / CG-04：计划刻成本只按 consumer 实际执行计时。
 *
 * <p>计时断言一律使用宽容差，并优先断言“调用次数 / 记录条数”；绝对耗时只用来
 * 排除“同一段执行被记两次”这类量级错误。
 */
class ScheduledCostAccountingTest {

    private CostMeter meter;
    private FixtureIndex index;

    @BeforeAll
    static void bootstrap() {
        TestBootstrap.ensure();
    }

    @BeforeEach
    void setUp() {
        index = new FixtureIndex();
        index.own("d", ChunkPos.asLong(0, 0), "g");
        index.own("d", ChunkPos.asLong(1, 0), "g");
        index.own("nether", ChunkPos.asLong(0, 0), "g");

        meter = CostMeter.INSTANCE;
        meter.reset();
        meter.attach(index);
        ExtRuntime.index = index;
        ExtRuntime.currentDim = "d";
        ExtRuntime.beginTick();
        Metrics.reset();
        meter.beginTick(); // sampleCounter = 1 -> 在采样窗内
    }

    @AfterEach
    void tearDown() {
        meter.reset();
        ExtRuntime.reset();
        ExtRuntime.index = null;
        Metrics.reset();
    }

    @Test
    @DisplayName("A：单个 consumer 只记一次，接近一次实际执行")
    void singleConsumerRecordedOnce() {
        BlockPos pos = new BlockPos(0, 64, 0);
        long start = System.nanoTime();
        record(2_000_000L, pos);
        long elapsed = System.nanoTime() - start;
        meter.endTick();

        double us = meter.chunkSources("d", ChunkPos.asLong(pos)).scheduledUs();
        assertEquals(1, Metrics.schedCalls);
        assertEquals(1, Metrics.schedMetered);
        assertTrue(us > 1_000, "记录值过小：" + us);
        assertTrue(us < elapsed / 1000.0 * 1.5,
                "疑似重复入账：recorded=" + us + "us, elapsed=" + elapsed / 1000.0 + "us");
    }

    @Test
    @DisplayName("B：同一容器多个 consumer 的成本为各次之和，不再叠加 drain")
    void multipleConsumersSumWithoutDrain() {
        long start = System.nanoTime();
        runLevelTicks(2, 2_000_000L);
        long elapsed = System.nanoTime() - start;
        meter.endTick();

        double us = meter.chunkSources("d", ChunkPos.asLong(0, 0)).scheduledUs();
        assertEquals(2, Metrics.schedCalls);
        assertEquals(2, Metrics.schedMetered);
        assertTrue(us > 2_500, "两条执行的总成本过小：" + us);
        assertTrue(us < elapsed / 1000.0 * 1.5,
                "疑似叠加了额外路径：recorded=" + us + "us, elapsed=" + elapsed / 1000.0 + "us");
    }

    @Test
    @DisplayName("C：空容器不产生任何计划刻成本")
    void emptyContainerChargesNothing() {
        LevelTicks<Block> ticks = new LevelTicks<>(key -> true);
        ticks.addContainer(new ChunkPos(0, 0), new LevelChunkTicks<>());
        ticks.tick(0L, 64, (pos, type) ->
                ScheduledCostRecorder.record((p, t) -> busy(1_000_000L), pos, type));
        meter.endTick();

        assertEquals(0, Metrics.schedCalls);
        assertEquals(0, Metrics.schedMetered);
        assertEquals(0.0, meter.chunkSources("d", ChunkPos.asLong(0, 0)).scheduledUs(), 1e-9);
    }

    @Test
    @DisplayName("D：consumer 抛异常不记账，也不污染下一次执行")
    void consumerFailureDoesNotPolluteNextEvent() {
        BlockPos pos = new BlockPos(0, 64, 0);
        assertThrows(IllegalStateException.class, () ->
                ScheduledCostRecorder.record((p, t) -> {
                    throw new IllegalStateException("boom");
                }, pos, "type"));
        meter.endTick();
        assertEquals(0.0, meter.chunkSources("d", ChunkPos.asLong(pos)).scheduledUs(), 1e-9);
        assertEquals(0, Metrics.schedCalls);

        meter.beginTick(); // 下一次采样 tick
        long start = System.nanoTime();
        record(2_000_000L, pos);
        long elapsed = System.nanoTime() - start;
        meter.endTick();

        double us = meter.chunkSources("d", ChunkPos.asLong(pos)).scheduledUs();
        assertEquals(1, Metrics.schedCalls);
        assertEquals(1, Metrics.schedMetered);
        assertTrue(us > 1_000, "异常后的下一次执行没有被记录：" + us);
        assertTrue(us < elapsed / 1000.0 * 1.5,
                "异常后的记录混入了无关时间：recorded=" + us + "us, elapsed=" + elapsed / 1000.0 + "us");
    }

    @Test
    @DisplayName("E：不同区块分别归属，不串账")
    void differentChunksAreSeparated() {
        recordWithControlledTime(2_000_000L, new BlockPos(0, 64, 0));
        recordWithControlledTime(4_000_000L, new BlockPos(16, 64, 0));
        meter.endTick();

        double first = meter.chunkSources("d", ChunkPos.asLong(0, 0)).scheduledUs();
        double second = meter.chunkSources("d", ChunkPos.asLong(1, 0)).scheduledUs();
        assertEquals(2_000.0, first);
        assertEquals(4_000.0, second);
    }

    @Test
    @DisplayName("F：不同维度分别归属，不串账")
    void differentDimensionsAreSeparated() {
        ExtRuntime.currentDim = "d";
        recordWithControlledTime(2_000_000L, new BlockPos(0, 64, 0));
        ExtRuntime.currentDim = "nether";
        recordWithControlledTime(4_000_000L, new BlockPos(0, 64, 0));
        meter.endTick();

        double overworld = meter.chunkSources("d", ChunkPos.asLong(0, 0)).scheduledUs();
        double nether = meter.chunkSources("nether", ChunkPos.asLong(0, 0)).scheduledUs();
        assertEquals(2_000.0, overworld);
        assertEquals(4_000.0, nether);
    }

    @Test
    @DisplayName("G：连续多个采样 tick，每次执行只记一次")
    void continuousTicksRecordOnceEach() {
        BlockPos pos = new BlockPos(0, 64, 0);
        for (int i = 0; i < 10; i++) {
            if (i > 0) {
                meter.beginTick();
            }
            recordWithControlledTime(2_000_000L, pos);
            meter.endTick();
            assertEquals(i + 1, Metrics.schedCalls);
        }

        double us = meter.chunkSources("d", ChunkPos.asLong(pos)).scheduledUs();
        assertEquals(10, Metrics.schedCalls);
        assertEquals(10, Metrics.schedMetered);
        // 只断言“没有丢样本、没有翻倍”。CostMeter 的空闲衰减（F02 范围）会让
        // 每 5 个采样 tick 的 EWMA 低于单次 2ms，本批不能改它，也不据此设窄阈值。
        assertTrue(us > 100, "连续执行后成本接近 0，样本可能被丢弃：" + us);
        assertTrue(us < 3_500, "连续执行后 EWMA 异常偏高：" + us);
    }

    @Test
    @DisplayName("归属在 consumer 执行前捕获：执行期间移除组也不漏记")
    void ownershipIsCapturedBeforeConsumerRuns() {
        long key = ChunkPos.asLong(0, 0);
        ScheduledCostRecorder.record((p, t) -> {
            index.remove("d", key);
            ExtRuntime.beginTick(); // 让归属快照缓存失效
            busy(2_000_000L);
        }, new BlockPos(0, 64, 0), "type");
        meter.endTick();

        assertEquals(1, Metrics.schedCalls);
        assertEquals(1, Metrics.schedMetered);
        assertTrue(meter.chunkSources("d", key).scheduledUs() > 0,
                "执行前已属于组，执行期间移除不应导致漏记");
    }

    private void record(long nanos, BlockPos pos) {
        ScheduledCostRecorder.record((p, t) -> busy(nanos), pos, "type");
    }

    private void recordWithControlledTime(long nanos, BlockPos pos) {
        AtomicLong time = new AtomicLong();
        ScheduledCostRecorder.record((p, t) -> time.addAndGet(nanos), pos, "type", time::get);
    }

    private static void runLevelTicks(int count, long nanos) {
        LevelTicks<Block> ticks = new LevelTicks<>(key -> true);
        ChunkPos pos = new ChunkPos(0, 0);
        LevelChunkTicks<Block> container = new LevelChunkTicks<>();
        ticks.addContainer(pos, container);
        for (int i = 0; i < count; i++) {
            ticks.schedule(new ScheduledTick<>(Blocks.STONE,
                    new BlockPos(i, 64, 0), 0L, TickPriority.NORMAL, i));
        }
        ticks.tick(0L, 64, (p, type) ->
                ScheduledCostRecorder.record((pos1, type1) -> busy(nanos), p, type));
    }

    private static void busy(long nanos) {
        long deadline = System.nanoTime() + nanos;
        while (System.nanoTime() < deadline) {
            // 空转，制造可测量的执行耗时
        }
    }

    /** 假的归属索引：只实现本测试需要的最小能力。 */
    private static final class FixtureIndex implements GroupChunkIndex {
        private final Map<String, Map<Long, String>> owners = new HashMap<>();

        void own(String dim, long key, String group) {
            owners.computeIfAbsent(dim, k -> new HashMap<>()).put(key, group);
        }

        void remove(String dim, long key) {
            Map<Long, String> map = owners.get(dim);
            if (map != null) {
                map.remove(key);
            }
        }

        @Override
        public Map<Long, String> ownerSnapshot(String dim) {
            Map<Long, String> map = owners.get(dim);
            return map == null ? Map.of() : Map.copyOf(map);
        }

        @Override
        public String ownerOf(String dim, int chunkX, int chunkZ) {
            return ownerSnapshot(dim).get(ChunkPos.asLong(chunkX, chunkZ));
        }

        @Override
        public Collection<Long> chunksOf(String groupId) {
            List<Long> keys = new java.util.ArrayList<>();
            for (Map<Long, String> map : owners.values()) {
                for (Map.Entry<Long, String> entry : map.entrySet()) {
                    if (groupId.equals(entry.getValue())) {
                        keys.add(entry.getKey());
                    }
                }
            }
            return keys;
        }

        @Override
        public String dimensionOf(String groupId) {
            return "d";
        }

        @Override
        public int randomTicksOf(String groupId) {
            return 1;
        }

        @Override
        public int speedOf(String groupId) {
            return 100;
        }

        @Override
        public String teamOf(String groupId) {
            return "server";
        }

        @Override
        public double legacyEstimateMs(String groupId) {
            return 0;
        }
    }
}
