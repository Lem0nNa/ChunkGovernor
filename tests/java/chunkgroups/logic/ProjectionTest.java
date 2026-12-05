package chunkgroups.logic;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 投影数学：三分量必须各自缩放、份额只乘一次、不可用样本不做除法。
 *
 * <p>这里的数字都是"区块数 × 轮数 × 单轮成本"手算得来，改动公式先改这里。
 */
class ProjectionTest {

    private static Projection project(double m, double i, double b, int loaded, int counted,
                                      double pC, double mpC, boolean usable,
                                      GroupMode targetMode, boolean targetActive, int targetSpeed) {
        return Projection.project(m, i, b, loaded, counted, pC, mpC, usable,
                GroupPolicy.billing(targetMode, targetActive, false, targetSpeed));
    }

    @Test
    @DisplayName("t=c：投影逐位等于当前账面")
    void identityAtCurrentState() {
        // NORMAL inactive 500%，4 块 × 5 轮 × 100µs = 2000
        Projection p1 = project(2000, 0, 100, 4, 4, 5, 5, true,
                GroupMode.NORMAL, false, 500);
        assertEquals(2000, p1.totalUs(), 1e-9);

        // NORMAL inactive 200%，M=800 + I=200，share=1
        Projection p2 = project(800, 200, 100, 4, 4, 2, 2, true,
                GroupMode.NORMAL, false, 200);
        assertEquals(1000, p2.totalUs(), 1e-9);

        // ALWAYS active 500%：全额
        Projection p3 = project(2000, 0, 100, 4, 4, 5, 5, true,
                GroupMode.ALWAYS, true, 500);
        assertEquals(2000, p3.totalUs(), 1e-9);
    }

    @Test
    @DisplayName("分量各按自己的分母缩放：NORMAL 200% → 500%")
    void componentsScaleSeparately() {
        // M 按 mp_t/mp_c，I 按 p_t/p_c；两者分母相同（5/2），因此这里可以用一条断言同时锁住
        Projection p = project(800, 200, 100, 4, 4, 2, 2, true,
                GroupMode.NORMAL, false, 500);
        assertEquals(2000, p.measuredUs(), 1e-9, "800 × (5/2)");
        assertEquals(500, p.inferredUs(), 1e-9, "200 × (5/2)");
        assertEquals(2500, p.totalUs(), 1e-9);
        // 未归因的聚合值：确认份额只乘了一次（重复乘会得到 1250/1600）
        assertEquals(0, p.fallbackUs(), 1e-9, "counted == loaded，无 fallback");
    }

    @Test
    @DisplayName("降速：500% → 200% 只缩不放")
    void downshift() {
        Projection p = project(2000, 0, 100, 4, 4, 5, 5, true,
                GroupMode.NORMAL, false, 200);
        assertEquals(800, p.measuredUs(), 1e-9, "2000 × (2/5)");
    }

    @Test
    @DisplayName("持票升速：ALWAYS 200% → 500%")
    void upshiftActive() {
        Projection p = project(800, 0, 100, 4, 4, 2, 2, true,
                GroupMode.ALWAYS, true, 500);
        assertEquals(2000, p.measuredUs(), 1e-9, "800 × (5/2) × 1");
    }

    @Test
    @DisplayName("fallback：目标会加载但当前没有可复用样本的全部区块")
    void fallbackForUnloadedMembers() {
        // 1000 成员、0 已加载、无样本 → 1000 × 250 × 1 × 1
        Projection p = project(0, 0, 250, 0, 1000, 0, 0, false,
                GroupMode.ALWAYS, true, 100);
        assertEquals(250_000, p.totalUs(), 1e-9);
        assertEquals(1000, p.fallbackChunks());
        assertEquals(0, p.coveredChunks());
    }

    @Test
    @DisplayName("covered 取小：counted < loaded 时不能出现负的 fallback")
    void coveredNeverExceedsCounted() {
        Projection p = project(300, 0, 100, 5, 3, 1, 1, true,
                GroupMode.NORMAL, false, 100);
        assertEquals(3, p.coveredChunks());
        assertEquals(0, p.fallbackChunks());
        assertTrue(p.fallbackUs() >= 0);
        assertEquals(300, p.totalUs(), 1e-9, "已加载的 NORMAL 区块计全额");
    }

    @Test
    @DisplayName("零轮数：p_c=0 不做除法，目标按 fallback 估")
    void zeroCurrentPassesDoesNotDivide() {
        Projection p = project(0, 0, 250, 3, 3, 0, 0, false,
                GroupMode.NORMAL, false, 200);
        assertEquals(0, p.measuredUs(), 1e-9);
        assertEquals(0, p.inferredUs(), 1e-9);
        assertEquals(1500, p.totalUs(), 1e-9, "3 × 250 × 2");
        assertTrue(Double.isFinite(p.totalUs()));
    }

    @Test
    @DisplayName("UNLOADED 目标：不执行，投影为 0")
    void unloadedTargetIsZero() {
        Projection p = project(500, 0, 100, 5, 0, 1, 1, true,
                GroupMode.UNLOADED, false, 500);
        assertEquals(0, p.totalUs(), 1e-9);
        assertEquals(0, p.countedChunks());
    }

    @Test
    @DisplayName("恒等遍历：8 状态 × 5 速度，t=c 投影 == (M+I)×share")
    void identitySweep() {
        int checked = 0;
        for (GroupMode mode : GroupMode.values()) {
            for (boolean active : new boolean[]{false, true}) {
                for (boolean holding : new boolean[]{false, true}) {
                    for (int speed : new int[]{0, 50, 100, 200, 500}) {
                        GroupPolicy.Billing current = GroupPolicy.billing(mode, active, holding, speed);
                        if (current.executionPasses() <= 0) {
                            continue;   // 零轮数走零分支，不参与恒等
                        }
                        Projection p = Projection.project(800, 200, 100, 4, 4,
                                current.executionPasses(), current.measuredPasses(), true,
                                GroupPolicy.billing(mode, active, false, speed));
                        double expected = (800 + 200) * current.share();
                        assertEquals(expected, p.totalUs(), 1e-9,
                                mode + " active=" + active + " speed=" + speed);
                        checked++;
                    }
                }
            }
        }
        // 44 = 非 UNLOADED 的 32 个 + UNLOADED 不受 holding/0% 影响的 12 个
        // （UNLOADED 的门控优先级高于 holding，这是 GateService 的真实行为）
        assertEquals(44, checked, "应覆盖 44 个非零轮数组合");
    }

    @Test
    @DisplayName("所有组合都有限且非负")
    void finiteAndNonNegative() {
        for (int speed = 0; speed <= 500; speed += 25) {
            for (GroupMode mode : new GroupMode[]{GroupMode.NORMAL, GroupMode.ALWAYS,
                    GroupMode.PAUSED, GroupMode.UNLOADED}) {
                for (boolean usable : new boolean[]{false, true}) {
                    for (boolean active : new boolean[]{false, true}) {
                        GroupPolicy.Billing current = GroupPolicy.billing(mode, active, false, speed);
                        Projection p = Projection.project(800, 200, 100, 4, 10,
                                current.executionPasses(), current.measuredPasses(), usable,
                                GroupPolicy.billing(mode, active, false, 500));
                        String at = mode + " speed=" + speed + " usable=" + usable;
                        assertTrue(Double.isFinite(p.totalUs()), at);
                        assertTrue(p.measuredUs() >= 0 && p.inferredUs() >= 0
                                && p.fallbackUs() >= 0, at);
                    }
                }
            }
        }
    }
}
