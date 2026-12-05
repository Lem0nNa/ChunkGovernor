package chunkgroups.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 配额守护的纯决策。采样、计数和执行降级由服务端协调。
 *
 * <p>普通守护（{@code Quotas.mitigate}）与紧急跳闸（{@code Quotas.emergencyMitigate}）
 * <b>共用</b>这里的候选判据：两者只在"输入集合"与"降级文案"上不同。
 * 判据一旦分叉，紧急路径就会继续对某些组视而不见（F03 修复前的真实缺陷）。
 */
public final class QuotaPolicy {
    private static final int[] SPEED_STEPS = {500, 200, 100, 50, 0};
    private QuotaPolicy() {
    }

    /** 返回低于当前速度的下一档。返回 -1 时由调用方处理最低档后的策略。 */
    public static int nextSpeed(int current) {
        for (int step : SPEED_STEPS) {
            if (step < current) {
                return step;
            }
        }
        return -1;
    }

    /** Qualification before checking whether group chunks are actually loaded. */
    public static boolean guardCandidate(GroupMode state, boolean active, boolean holding,
                                         int speedPercent) {
        return !holding && (state == GroupMode.NORMAL ? speedPercent > 0
                : state != GroupMode.UNLOADED && active);
    }

    /** 在 {@link #guardCandidate} 之上叠加既有的"0% 不空转"规则。 */
    public static boolean eligible(GroupMode state, boolean active, boolean holding,
                                   int speedPercent, boolean softMode) {
        if (!guardCandidate(state, active, holding, speedPercent)) {
            return false;
        }
        if (speedPercent <= 0) {
            if (state == GroupMode.PAUSED) {
                return false;
            }
            return !softMode;
        }
        return true;
    }

    /**
     * 唯一候选入口。
     *
     * @param groups       候选集合（普通守护 = 本队；紧急 = 全部非 server 队）
     * @param hasExecution 是否真的在消耗资源（由调用方注入 {@code loadedChunks>0}，逻辑层不碰世界）
     * @param softMode     软模式（最多降到 0%，不暂停）
     */
    public static List<ChunkGroup> selectCandidates(Iterable<ChunkGroup> groups,
                                                    Predicate<ChunkGroup> hasExecution,
                                                    boolean softMode) {
        List<ChunkGroup> candidates = new ArrayList<>();
        for (ChunkGroup group : groups) {
            if (!eligible(group.state, group.runtime.active, group.runtime.holding,
                    group.speedPercent, softMode)) {
                continue;
            }
            if (!hasExecution.test(group)) {
                continue;
            }
            candidates.add(group);
        }
        return candidates;
    }

    /**
     * 目标是否增加了<b>物理执行工作量</b>：{@code W = p · chunks}。
     *
     * <p>不乘 share——封顶治理要判断的是"服务器会不会更累"，不是"账面上是不是更贵"。
     * 同速加区块、NORMAL→ALWAYS、holding 解冻、执行集合扩大都会让 W 变大。
     */
    public static boolean expandsExecutionWorkload(double currentPasses, int currentChunks,
                                                   double targetPasses, int targetChunks) {
        return targetPasses * targetChunks > currentPasses * currentChunks + 1e-9;
    }
}
