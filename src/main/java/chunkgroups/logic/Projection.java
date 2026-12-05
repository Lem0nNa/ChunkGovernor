package chunkgroups.logic;

/**
 * 目标状态下的成本投影：三个分量 + 覆盖统计。
 *
 * <p>三分量与当前账面的关系（{@code t = c} 时逐位相等，代数上同一公式）：
 *
 * <pre>
 * M_t = usable ? M · (mp_t / mp_c) · s_t : 0      // 实测：按"每次采样几轮"缩放
 * I_t = usable ? I · (p_t  / p_c ) · s_t : 0      // 推断：按"每 tick 几轮"缩放
 * N_t = counted − min(counted, usable ? loaded : 0)
 * F_t = N_t · b · p_t · s_t                        // 目标会加载但拿不到样本的区块
 * total = M_t + I_t + F_t
 * </pre>
 *
 * <p><b>分量在内部已经乘过 {@code s_t}</b>：调用方只能把它交给 {@code CostService.bill}，
 * 不得再走一次归因（重复乘 share 是 F03 设计阶段抓到的真实缺陷）。
 *
 * <p>构造器私有，唯一入口 {@link #project}。
 */
public final class Projection {
    private final double measuredUs;
    private final double inferredUs;
    private final double fallbackUs;
    private final int coveredChunks;
    private final int countedChunks;
    private final int fallbackChunks;

    private Projection(double measuredUs, double inferredUs, double fallbackUs,
                       int coveredChunks, int countedChunks, int fallbackChunks) {
        this.measuredUs = measuredUs;
        this.inferredUs = inferredUs;
        this.fallbackUs = fallbackUs;
        this.coveredChunks = coveredChunks;
        this.countedChunks = countedChunks;
        this.fallbackChunks = fallbackChunks;
    }

    /**
     * 唯一构造入口。
     *
     * @param measuredUs             M：组内已采样区块的实测之和（µs/采样事件）
     * @param inferredUs             I：组内未采样已加载区块的推断（µs/tick）
     * @param basePassUs             b：组内归一化单轮成本（µs/pass）
     * @param loadedChunks           当前已加载的成员区块数
     * @param countedChunks          目标会执行的区块数（由 {@code ProjectionContext} 决定）
     * @param currentExecutionPasses 当前 Effective {@code p_c}
     * @param currentMeasuredPasses  当前 Effective {@code mp_c}
     * @param samplesUsable          当前样本是否可用于缩放
     * @param target                 目标 Raw {@link GroupPolicy.Billing}
     */
    public static Projection project(double measuredUs, double inferredUs, double basePassUs,
                                     int loadedChunks, int countedChunks,
                                     double currentExecutionPasses, double currentMeasuredPasses,
                                     boolean samplesUsable,
                                     GroupPolicy.Billing target) {
        if (measuredUs < 0 || inferredUs < 0 || basePassUs < 0 || loadedChunks < 0
                || countedChunks < 0 || currentExecutionPasses < 0 || currentMeasuredPasses < 0) {
            throw new IllegalArgumentException("projection inputs must be non-negative");
        }
        double share = target.share();
        double targetPasses = target.executionPasses();
        double targetMeasured = target.measuredPasses();

        // 不可用样本不做任何除法；目标不执行（share=0 / p_t=0）时三项自然为 0。
        double measured = 0;
        double inferred = 0;
        if (samplesUsable && share > 0) {
            if (currentMeasuredPasses > 0) {
                measured = measuredUs * (targetMeasured / currentMeasuredPasses) * share;
            }
            if (currentExecutionPasses > 0) {
                inferred = inferredUs * (targetPasses / currentExecutionPasses) * share;
            }
        }

        int covered = Math.min(countedChunks, samplesUsable ? loadedChunks : 0);
        int fallbackChunks = countedChunks - covered;
        double fallback = fallbackChunks * basePassUs * targetPasses * share;
        return new Projection(measured, inferred, fallback, covered, countedChunks, fallbackChunks);
    }

    public double measuredUs() {
        return measuredUs;
    }

    public double inferredUs() {
        return inferredUs;
    }

    public double fallbackUs() {
        return fallbackUs;
    }

    public int coveredChunks() {
        return coveredChunks;
    }

    public int countedChunks() {
        return countedChunks;
    }

    public int fallbackChunks() {
        return fallbackChunks;
    }

    /** 已归因的目标成本（µs/tick）；封顶由 {@code CostService.bill} 负责。 */
    public double totalUs() {
        return measuredUs + inferredUs + fallbackUs;
    }
}
