package chunkgroups;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.command.Fmt;
import chunkgroups.core.CostService;
import chunkgroups.logic.DutyMath;
import chunkgroups.core.GroupStore;
import chunkgroups.logic.NearGroups;
import chunkgroups.core.QuotaAdmission;
import chunkgroups.core.Undo;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.ext.GroupChunkIndex;
import chunkgroups.ext.RandomTickControl;
import chunkgroups.ext.ScheduledCostIndex;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 纯逻辑单测：不启动服务端、不加载世界，只钉住最容易回归的常量/公式/栈行为。
 *
 * <p>从 1.1.0 的 {@code UnitCheck.main()} 迁移而来，断言值一个没改（改值就等于改需求）。
 * 迁移带来的两个实际好处：
 * <ol>
 *   <li>每个 {@code @Test} 是一条独立结果，JUnit XML / HTML 报告能定位到具体失败项，
 *       而不是“61 项里挂了 1 项，自己翻日志”；</li>
 *   <li>失败时停在第一条断言，不会像原来那样继续往下跑、把后续断言污染成连锁失败。</li>
 * </ol>
 */
class CoreLogicTest {

    static {
        TestBootstrap.ensure();
    }

    @Test
    void projectedCostFromZeroSpeedIncludesEveryChunk() {
        ChunkGroup group = new ChunkGroup("quota-projection");
        group.dimension = "chunkgroups:test_projection";
        group.runtime.active = true;
        group.speedPercent = 0;
        group.addChunk(0, 0);
        group.addChunk(1, 0);

        assertEquals(0.0, QuotaAdmission.projectedMs(group, 0));
        assertEquals(1.0, QuotaAdmission.projectedMs(group, 200));
    }

    @Test
    @DisplayName("倍率：speed% → 成本系数")
    void speedFactor() {
        assertEquals(0.0, CostService.factorOfSpeed(0));
        assertEquals(0.25, CostService.factorOfSpeed(25));
        assertEquals(0.5, CostService.factorOfSpeed(50));
        assertEquals(1.0, CostService.factorOfSpeed(100));
        assertEquals(2.0, CostService.factorOfSpeed(101));
        assertEquals(2.0, CostService.factorOfSpeed(200));
        assertEquals(2.0, CostService.factorOfSpeed(299));
        assertEquals(5.0, CostService.factorOfSpeed(500));
    }

    @Test
    @DisplayName("占空比：每档都不能少一格")
    void dutyCycle() {
        assertEquals(0, DutyMath.onTicks(0));
        assertEquals(1, DutyMath.onTicks(5));
        assertEquals(2, DutyMath.onTicks(10));
        assertEquals(5, DutyMath.onTicks(25));
        assertEquals(10, DutyMath.onTicks(50));
        assertEquals(15, DutyMath.onTicks(75));
        assertEquals(18, DutyMath.onTicks(90));
        assertEquals(DutyMath.DUTY, DutyMath.onTicks(100));
        assertEquals(DutyMath.DUTY, DutyMath.onTicks(500));

        assertTrue(DutyMath.gates(0, 0));
        for (int slot = 0; slot < DutyMath.DUTY; slot++) {
            assertEquals(slot % 4 != 0, DutyMath.gates(slot, 5), "25%：每四刻运行一次");
            assertEquals(slot % 2 != 0, DutyMath.gates(slot, 10), "50%：运行、暂停交替");
            assertEquals(slot % 4 == 3, DutyMath.gates(slot, 15), "75%：运行三刻后暂停一刻");
        }
        // 负 tick 必须按周期折算，不能当成“永不关门”
        assertEquals(DutyMath.gates(19, 5), DutyMath.gates(-1, 5));

        for (int on = 0; on <= DutyMath.DUTY; on++) {
            assertEquals(on, DutyMath.openTicks(on), "openTicks 与 onTicks 必须互为反函数");
        }
    }

    @Test
    @DisplayName("进度条渲染")
    void bar() {
        assertEquals("[░░░░░░░░░░]", Fmt.bar(0, 1));
        assertEquals("[██████████]", Fmt.bar(1, 1));
        assertEquals("[█████░░░░░]", Fmt.bar(1, 2));
    }

    @Test
    @DisplayName("落盘数据版本足够新")
    void dataVersion() {
        assertTrue(GroupStore.DATA_VERSION >= 2);
    }

    @Test
    @DisplayName("随机刻：跟随倍率 / 手动 / 原版 / 关闭")
    void randomTickModes() {
        RandomTickControl rt = RandomTickControl.INSTANCE;
        rt.setMode(RandomTickControl.Mode.FOLLOW_SPEED);
        rt.setMax(5);

        assertEquals(1, RandomTickControl.autoFromSpeed(100, 5));
        assertEquals(2, RandomTickControl.autoFromSpeed(200, 5));
        // 250% 不四舍五入到 3，避免“轻微的 250%”变成 3 倍随机刻
        assertEquals(2, RandomTickControl.autoFromSpeed(250, 5));
        assertEquals(5, RandomTickControl.autoFromSpeed(500, 5));
        assertEquals(4, RandomTickControl.autoFromSpeed(500, 4), "必须被 max 截断");

        assertEquals(0, rt.resolveValue(0, 500));
        assertEquals(4, rt.resolveValue(4, 500));

        rt.setMode(RandomTickControl.Mode.VANILLA_PARITY);
        assertEquals(1, rt.resolveValue(4, 500), "原版对齐模式下任何设置都按 1 倍");

        rt.setMode(RandomTickControl.Mode.OFF);
        assertEquals(1, rt.resolveValue(4, 500));

        rt.setMode(RandomTickControl.Mode.FOLLOW_SPEED);
        assertEquals(Integer.valueOf(-1), rt.parse("auto"));
        assertEquals(Integer.valueOf(4), rt.parse("4"));
        assertNull(rt.parse("9"), "超过 max 必须拒绝而不是悄悄截断");
    }

    @Test
    @DisplayName("真实成本：计时结果直接汇总，不再二次乘 speed/random")
    void costMeter() {
        RandomTickControl.INSTANCE.setCharge(true);
        CostMeter meter = CostMeter.INSTANCE;
        meter.reset();
        meter.attach(new FixtureIndex());
        meter.setRealEnabled(true);

        meter.beginTick();
        meter.addRandom("d", 0L, 1_000);
        meter.addEntity("d", 0L, 2_000);
        meter.addBlockEntity("d", 0L, 3_000);
        meter.addScheduled("d", 0L, 4_000);
        meter.endTick();

        CostMeter.Sources sources = meter.sourcesOf("g");
        assertEquals(1.0, sources.randomUs(), 1e-9);
        assertEquals(2.0, sources.entityUs(), 1e-9);
        assertEquals(3.0, sources.beUs(), 1e-9);
        assertEquals(4.0, sources.scheduledUs(), 1e-9);

        assertEquals(0.010, meter.groupMs("g"), 1e-9);
        ChunkGroup group = new ChunkGroup("g");
        group.dimension = "d";
        group.runtime.active = true;
        group.speedPercent = 500;
        group.randomTicks = 1;
        group.addChunk(0, 0);
        // F03：投影按"目标会执行哪些区块"算，且成本只算**已加载**的成员。
        // 这里没有真实 ServerLevel（维度 d 未加载）⇒ loaded=0 ⇒ 只能走 fallback，
        // 不再拿样本按速度硬缩放。样本缩放的正确性由 ProjectionTest 用显式数字锁。
        assertEquals(0.0, CostService.details(group).executionPasses(), 1e-9, "未加载 ⇒ 无有效执行轮数");
        assertEquals(1.25, QuotaAdmission.projectedMs(group, 500), 1e-9,
                "1 区块 × 250µs/pass × 5 轮");
        assertEquals(0.25, QuotaAdmission.projectedMs(group, 100), 1e-9);
        assertEquals(10.0, meter.maxChunkUs("g"), 1e-9);

        RandomTickControl.INSTANCE.setCharge(false);
        assertEquals(0.009, meter.groupMs("g"), 1e-9, "关掉 charge 后随机刻应被剔除");
        RandomTickControl.INSTANCE.setCharge(true);

        // 空闲 100 tick 必须衰减到几乎为 0（旧实现会永远保留上次峰值）
        for (int i = 0; i < 100; i++) {
            meter.beginTick();
            meter.endTick();
        }
        assertTrue(meter.groupMs("g") < 0.001, "空闲衰减失效");

        meter.setRealEnabled(false);
        meter.reset();
    }

    @Test
    @DisplayName("归属快照：同一 tick 多次查询只建一次")
    void ownerSnapshotCache() {
        FixtureIndex fx = new FixtureIndex();
        ExtRuntime.index = fx;
        ExtRuntime.beginTick();
        try {
            assertEquals("g", ExtRuntime.ownerOf("d", 0, 0));
            assertEquals("g", ExtRuntime.ownerOf("d", 0L));
            assertEquals(1, fx.snapshots, "两个维护路径必须共用同一份 tick 内快照");
        } finally {
            ExtRuntime.reset();
            ExtRuntime.index = null;
        }
    }

    @Test
    @DisplayName("附近判定：扫格子与扫归属表必须完全等价")
    void nearGroups() {
        Map<Long, String> owners = new HashMap<>();
        owners.put(ChunkPos.asLong(0, 0), "g1");
        owners.put(ChunkPos.asLong(5, 5), "g1");
        owners.put(ChunkPos.asLong(100, 100), "g2");
        long[] nearPlayers = {ChunkPos.asLong(0, 0), ChunkPos.asLong(100, 105)};

        Set<String> near12 = NearGroups.collect(owners, nearPlayers, 12, new HashSet<>());
        assertTrue(near12.contains("g1") && near12.contains("g2"));

        Set<String> near1 = NearGroups.collect(owners, nearPlayers, 1, new HashSet<>());
        assertTrue(near1.contains("g1"));
        assertFalse(near1.contains("g2"), "半径 1 不应够到 5 格外的组");

        assertTrue(NearGroups.collect(owners, new long[0], 12, new HashSet<>()).isEmpty());
        assertTrue(NearGroups.collect(Map.of(), nearPlayers, 12, new HashSet<>()).isEmpty());

        Set<String> far = NearGroups.collect(owners,
                new long[]{ChunkPos.asLong(500, 500)}, 12, new HashSet<>());
        assertTrue(far.isEmpty());

        // 归属表变大，强制走“扫表”分支，结果必须与小表一致
        Map<Long, String> big = new HashMap<>(owners);
        for (int i = 0; i < 5000; i++) {
            big.put(ChunkPos.asLong(1000 + i, 1000), "g3");
        }
        assertEquals(near12, NearGroups.collect(big, nearPlayers, 12, new HashSet<>()));

        assertTrue(NearGroups.near(ChunkPos.asLong(3, 4), ChunkPos.asLong(3, 5), 1));
    }

    @Test
    @DisplayName("计划刻成本表：按 LevelTicks 实例隔离")
    void scheduledIndexIsolation() {
        Object owner1 = new Object();
        Object owner2 = new Object();
        Object container1 = new Object();
        Object container2 = new Object();
        ScheduledCostIndex.put(owner1, container1, 0L);
        ScheduledCostIndex.put(owner2, container2, 0L);
        ScheduledCostIndex.removeChunk(owner1, 0L);
        try {
            assertEquals(0L, ScheduledCostIndex.chunkOf(owner2, container2));
            assertEquals(Long.MIN_VALUE, ScheduledCostIndex.chunkOf(owner1, container1),
                    "block/fluid 两个 LevelTicks 不能互相覆盖");
        } finally {
            ScheduledCostIndex.clear();
        }
    }

    @Test
    @DisplayName("撤销栈：按玩家隔离 + OP 可跨玩家")
    void undoStack() {
        Undo.clear();
        Undo.push("alice", "unit", () -> {
        });
        assertNotNull(Undo.pop("alice", false));
        assertNull(Undo.pop("alice", false));

        Undo.push("bob", "unit", () -> {
        });
        assertNull(Undo.pop("alice", false), "不能撤别人的动作");
        assertNotNull(Undo.pop("alice", true), "OP 应可跨玩家撤销");
        Undo.clear();
    }

    /** 假的归属索引：实现 {@link GroupChunkIndex} 的最小可用版本。 */
    private static final class FixtureIndex implements GroupChunkIndex {
        int snapshots;

        @Override
        public Map<Long, String> ownerSnapshot(String dim) {
            snapshots++;
            return Map.of(0L, "g");
        }

        @Override
        public String ownerOf(String dim, int chunkX, int chunkZ) {
            return chunkX == 0 && chunkZ == 0 ? "g" : null;
        }

        @Override
        public Collection<Long> chunksOf(String groupId) {
            return List.of(0L);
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
            return 500;
        }

        @Override
        public String teamOf(String groupId) {
            return "t";
        }

        @Override
        public double legacyEstimateMs(String groupId) {
            return 1.0;
        }
    }
}
