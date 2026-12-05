package chunkgroups.logic;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F03 的计费语境：一个状态只对应一组 {@code (share, p, mp)}。
 *
 * <p>这张表是"执行层 / 计费层 / 准入层"共用的唯一事实来源；任何一处改动都必须先改这里。
 */
class GroupPolicyBillingTest {

    private static void assertBilling(String label, GroupMode mode, boolean active, boolean holding,
                                      int speed, double share, double passes, double measured) {
        GroupPolicy.Billing billing = GroupPolicy.billing(mode, active, holding, speed);
        assertEquals(share, billing.share(), 1e-9, label + " share");
        assertEquals(passes, billing.executionPasses(), 1e-9, label + " p");
        assertEquals(measured, billing.measuredPasses(), 1e-9, label + " mp");
    }

    @Test
    @DisplayName("行为表：12 个核心组合")
    void behaviorTable() {
        assertBilling("NORMAL inactive 100", GroupMode.NORMAL, false, false, 100, 1, 1, 1);
        assertBilling("NORMAL inactive 50", GroupMode.NORMAL, false, false, 50, 1, 0.5, 1);
        assertBilling("NORMAL inactive 200", GroupMode.NORMAL, false, false, 200, 1, 2, 2);
        assertBilling("NORMAL inactive 500", GroupMode.NORMAL, false, false, 500, 1, 5, 5);
        assertBilling("NORMAL active 100", GroupMode.NORMAL, true, false, 100, 1, 1, 1);
        assertBilling("NORMAL active 500", GroupMode.NORMAL, true, false, 500, 1, 5, 5);
        // ALWAYS/PAUSED 在 inactive 时不跑 Turbo（TurboService 的 !active && state != NORMAL）
        assertBilling("ALWAYS inactive 500", GroupMode.ALWAYS, false, false, 500, 0, 1, 1);
        assertBilling("ALWAYS active 500", GroupMode.ALWAYS, true, false, 500, 1, 5, 5);
        assertBilling("PAUSED inactive 500", GroupMode.PAUSED, false, false, 500, 0, 1, 1);
        assertBilling("PAUSED active grace 500", GroupMode.PAUSED, true, false, 500, 1, 5, 5);
        assertBilling("PAUSED holding 500", GroupMode.PAUSED, true, true, 500, 0, 0, 0);
        // UNLOADED 的门控优先：原版照跑 1 轮，但不归因
        assertBilling("UNLOADED 500", GroupMode.UNLOADED, false, false, 500, 0, 1, 1);
    }

    @Test
    @DisplayName("0%：没有任何执行，持票也不构成归因理由")
    void zeroSpeedHasNoShare() {
        assertBilling("NORMAL active 0", GroupMode.NORMAL, true, false, 0, 0, 0, 0);
        assertBilling("ALWAYS active 0", GroupMode.ALWAYS, true, false, 0, 0, 0, 0);
        assertBilling("NORMAL inactive 0", GroupMode.NORMAL, false, false, 0, 0, 0, 0);
    }

    @Test
    @DisplayName("低速：占空比只影响 p，不影响 mp")
    void dutyOnlyAffectsExecutionPasses() {
        GroupPolicy.Billing half = GroupPolicy.billing(GroupMode.ALWAYS, true, false, 50);
        assertEquals(0.5, half.executionPasses(), 1e-9);
        assertEquals(1.0, half.measuredPasses(), 1e-9, "一次采样事件仍是一整轮");
        GroupPolicy.Billing odd = GroupPolicy.billing(GroupMode.ALWAYS, true, false, 33);
        assertEquals(0.35, odd.executionPasses(), 1e-9, "与 DutyMath 同一取整（7/20）");
    }

    @Test
    @DisplayName("速度折算：factorOfSpeed 与 speedFactor 逐位一致")
    void speedFactorIsSingleSourced() {
        for (int speed = 0; speed <= 500; speed++) {
            assertEquals(GroupPolicy.speedFactor(speed),
                    chunkgroups.core.CostService.factorOfSpeed(speed), 1e-12,
                    "speed=" + speed);
        }
    }

    @Test
    @DisplayName("不变量：p==0 ⇔ share==0；mp==0 ⇔ p==0；share∈[0,1]")
    void invariants() {
        for (GroupMode mode : GroupMode.values()) {
            for (int speed = 0; speed <= 500; speed += 5) {
                for (boolean active : new boolean[]{false, true}) {
                    for (boolean holding : new boolean[]{false, true}) {
                        GroupPolicy.Billing b = GroupPolicy.billing(mode, active, holding, speed);
                        String at = mode + " active=" + active + " holding=" + holding
                                + " speed=" + speed;
                        assertTrue(b.share() >= 0 && b.share() <= 1, at + " share");
                        assertTrue(b.executionPasses() >= 0, at + " p");
                        assertTrue(b.measuredPasses() >= 0, at + " mp");
                        // 单向不变量：没有执行就没有归因；有归因必须有执行。
                        // 反向不成立（NORMAL 5% 有执行但无归因份额），这正是 p 与 share 的区别。
                        if (b.executionPasses() <= 0) {
                            assertTrue(b.share() <= 0, at + " p=0 ⇒ share=0");
                        }
                        if (b.share() > 0) {
                            assertTrue(b.executionPasses() > 0, at + " share>0 ⇒ p>0");
                        }
                        assertEquals(b.executionPasses() <= 0, b.measuredPasses() <= 0, at + " p/mp");
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("addChunk 的预期语境：ALWAYS 未激活也会 prepare 成 5 轮")
    void prospectiveContextForChunkAddition() {
        assertEquals(5.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.ALWAYS, false, false, false, 500), 1e-9);
        assertEquals(5.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.ALWAYS, false, true, false, 500), 1e-9);
        assertEquals(1.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.ALWAYS, false, false, false, 100), 1e-9);
        // NORMAL 未开 activate 是 vanilla：不会 prepare，即使 active=false 也只跑 1 轮
        assertEquals(5.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.NORMAL, false, false, false, 500), 1e-9);
        // NORMAL 开了 activate：非 vanilla，addChunk 会 prepare
        assertEquals(5.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.NORMAL, true, false, false, 500), 1e-9);
        // 冻结中的 PAUSED：不 prepare，仍然 0 轮
        assertEquals(0.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.PAUSED, false, true, true, 500), 1e-9);
        // UNLOADED：vanilla，不执行 Turbo
        assertEquals(1.0, GroupPolicy.measuredPassesForChunkAddition(
                GroupMode.UNLOADED, false, false, false, 500), 1e-9);
    }

    @Test
    @DisplayName("加区块：NORMAL 只计已加载的新增，ALWAYS 计全部新增")
    void addChunksCountsTargetSet() {
        ChunkGroup normal = new ChunkGroup("add-normal");
        normal.state = GroupMode.NORMAL;
        normal.activate = false;
        assertEquals(7, ProjectionContext.addChunks(normal, 5, 2).countedChunks(5, 10),
                "已加载 5 + 新增里已加载 2");

        ChunkGroup always = new ChunkGroup("add-always");
        always.state = GroupMode.ALWAYS;
        always.runtime.active = true;
        assertEquals(15, ProjectionContext.addChunks(always, 5, 2).countedChunks(5, 10),
                "ALL_MEMBERS：10 成员 + 5 新增");

        assertEquals(0, ProjectionContext.stateChange(normal, GroupMode.UNLOADED)
                .countedChunks(5, 10));
    }

    @Test
    @DisplayName("目标态：NORMAL+activate 视同持票；UNLOADED 不执行")
    void projectionContextTargetState() {
        ChunkGroup group = new ChunkGroup("ctx");
        group.state = GroupMode.NORMAL;
        group.activate = true;
        assertEquals(ProjectionContext.ChunkSet.ALL_MEMBERS,
                ProjectionContext.stateChange(group, GroupMode.ALWAYS).chunkSet());
        assertEquals(ProjectionContext.ChunkSet.ALL_MEMBERS,
                ProjectionContext.stateChange(group, GroupMode.NORMAL).chunkSet(),
                "NORMAL+activate 会 beginPrepare，整组加载");
        assertEquals(1.0, ProjectionContext.stateChange(group, GroupMode.NORMAL)
                .target().share(), 1e-9);
        group.activate = false;
        assertEquals(ProjectionContext.ChunkSet.LOADED_ONLY,
                ProjectionContext.stateChange(group, GroupMode.NORMAL).chunkSet());
        assertEquals(ProjectionContext.ChunkSet.NONE,
                ProjectionContext.stateChange(group, GroupMode.UNLOADED).chunkSet());
        assertEquals(0.0, ProjectionContext.stateChange(group, GroupMode.UNLOADED)
                .countedChunks(5, 100));
    }
}
