package chunkgroups.logic;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 守护的候选判据：普通路径与紧急路径必须给出同一个集合。 */
class QuotaGuardPolicyTest {

    private static ChunkGroup group(String name, GroupMode state, boolean active, boolean holding,
                                    int speed, int chunks) {
        ChunkGroup g = new ChunkGroup(name);
        g.state = state;
        g.speedPercent = speed;
        g.runtime.active = active;
        g.runtime.holding = holding;
        for (int i = 0; i < chunks; i++) {
            g.addChunk(i, 0);
        }
        return g;
    }

    @Test
    @DisplayName("候选判据：已加载 NORMAL 在 100% 及以下也可降速")
    void guardCandidate() {
        assertTrue(QuotaPolicy.guardCandidate(GroupMode.NORMAL, false, false, 500));
        assertTrue(QuotaPolicy.guardCandidate(GroupMode.NORMAL, true, false, 200));
        assertTrue(QuotaPolicy.guardCandidate(GroupMode.NORMAL, false, false, 100));
        assertTrue(QuotaPolicy.guardCandidate(GroupMode.NORMAL, true, false, 50));
        assertTrue(QuotaPolicy.guardCandidate(GroupMode.ALWAYS, true, false, 100));
        assertFalse(QuotaPolicy.guardCandidate(GroupMode.ALWAYS, false, false, 500));
        assertFalse(QuotaPolicy.guardCandidate(GroupMode.PAUSED, true, true, 500), "冻结不降");
    }

    @Test
    @DisplayName("两条路径共用同一判据：同一批组必须选出同一集合")
    void bothPathsShareOneRule() {
        List<ChunkGroup> groups = new ArrayList<>();
        groups.add(group("normal500", GroupMode.NORMAL, false, false, 500, 4));
        groups.add(group("normal100", GroupMode.NORMAL, false, false, 100, 4));
        groups.add(group("always", GroupMode.ALWAYS, true, false, 200, 4));
        groups.add(group("held", GroupMode.PAUSED, true, true, 500, 4));
        groups.add(group("idle", GroupMode.ALWAYS, false, false, 500, 4));

        List<ChunkGroup> normalPath = QuotaPolicy.selectCandidates(groups, g -> true, false);
        List<ChunkGroup> emergencyPath = QuotaPolicy.selectCandidates(groups, g -> true, false);
        assertEquals(3, normalPath.size(), "NORMAL 500 + NORMAL 100 + ALWAYS active");
        assertEquals(normalPath, emergencyPath);
    }

    @Test
    @DisplayName("只有 NORMAL 超额时也能被选中（紧急路径不再视而不见）")
    void normalOnlyStillSelectable() {
        List<ChunkGroup> groups = List.of(group("only", GroupMode.NORMAL, false, false, 500, 8));
        List<ChunkGroup> picked = QuotaPolicy.selectCandidates(groups, g -> true, false);
        assertEquals(1, picked.size());
        assertSame(groups.get(0), picked.get(0));
    }

    @Test
    @DisplayName("没有实际执行（loaded=0）的组不进候选")
    void requiresExecution() {
        List<ChunkGroup> groups = List.of(group("cold", GroupMode.NORMAL, false, false, 500, 8));
        assertTrue(QuotaPolicy.selectCandidates(groups, g -> false, false).isEmpty());
    }

    @Test
    @DisplayName("0% 的空转规则保持原样")
    void zeroSpeedRules() {
        assertFalse(QuotaPolicy.eligible(GroupMode.PAUSED, true, false, 0, false));
        assertFalse(QuotaPolicy.eligible(GroupMode.ALWAYS, true, false, 0, true), "SOFT 不降到 0 后再选");
        assertTrue(QuotaPolicy.eligible(GroupMode.ALWAYS, true, false, 0, false));
    }

    @Test
    @DisplayName("SOFT 模式候选集排除 0% 组，避免紧急治理继续把它暂停")
    void softModeNeverSelectsZeroSpeedForAnotherDowngrade() {
        List<ChunkGroup> groups = List.of(
                group("soft50", GroupMode.ALWAYS, true, false, 50, 4),
                group("soft0", GroupMode.ALWAYS, true, false, 0, 4));
        List<ChunkGroup> picked = QuotaPolicy.selectCandidates(groups, g -> true, true);
        assertEquals(1, picked.size());
        assertSame(groups.get(0), picked.get(0));
    }

    @Test
    @DisplayName("NORMAL 可按通用速度阶梯降到 0%，不再作为降载候选")
    void normalSpeedFloor() {
        assertEquals(50, QuotaPolicy.nextSpeed(100));
        assertEquals(0, QuotaPolicy.nextSpeed(50));
        assertFalse(QuotaPolicy.eligible(GroupMode.NORMAL, false, false, 0, false));
    }

    @Test
    @DisplayName("workload 判据覆盖四类隐藏扩张")
    void workloadExpansion() {
        assertTrue(QuotaPolicy.expandsExecutionWorkload(2, 100, 5, 100), "升速");
        assertTrue(QuotaPolicy.expandsExecutionWorkload(1, 10, 1, 15), "同速加区块");
        assertTrue(QuotaPolicy.expandsExecutionWorkload(0, 100, 5, 100), "holding 解冻");
        assertTrue(QuotaPolicy.expandsExecutionWorkload(1, 10, 1, 1000), "集合扩大");
        assertFalse(QuotaPolicy.expandsExecutionWorkload(5, 100, 2, 100), "降速");
        assertFalse(QuotaPolicy.expandsExecutionWorkload(1, 100, 1, 90), "删块");
        assertFalse(QuotaPolicy.expandsExecutionWorkload(5, 100, 5, 100), "不变");
    }
}
