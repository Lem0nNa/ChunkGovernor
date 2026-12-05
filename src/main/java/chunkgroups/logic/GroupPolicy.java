package chunkgroups.logic;

/**
 * 组的运行策略。只决定意图，执行层负责配额检查、区块票和门控。
 *
 * <p><b>F03 起本类是"跑了几轮 / 该归因多少"的唯一来源</b>：门控比例、Turbo 额外轮数、
 * 两种轮数与归因比例都在这里算，执行层（{@code TurboService}/{@code GateService}）与
 * 计费层（{@code CostService}）都只能调这里，不允许各写一套速度换算。
 */
public final class GroupPolicy {
    public static final int MAX_SPEED_PERCENT = 500;

    public enum Intent {
        RELEASE_IF_ACTIVE, RELEASE_IF_HELD, KEEP_LOADED, FREEZE
    }

    /** 门控结论：本 tick 是否关门，以及下一个 slot。 */
    public record GateDecision(boolean closed, int nextSlot) {
    }

    /**
     * 一次执行语境下的三个量。
     *
     * <ul>
     *   <li>{@link #share()}：A2 归因比例（0..1）；</li>
     *   <li>{@link #executionPasses()}：每服务器 tick 的平均执行轮数（含占空比）；</li>
     *   <li>{@link #measuredPasses()}：一次<b>实际采样事件</b>里跑了几轮（不含占空比）。</li>
     * </ul>
     *
     * <p>构造器私有：唯一入口是 {@link #billing}。调用方只能读，不能自己拼一个。
     */
    public static final class Billing {
        private final double share;
        private final double executionPasses;
        private final double measuredPasses;

        private Billing(double share, double executionPasses, double measuredPasses) {
            this.share = share;
            this.executionPasses = executionPasses;
            this.measuredPasses = measuredPasses;
        }

        public double share() {
            return share;
        }

        public double executionPasses() {
            return executionPasses;
        }

        public double measuredPasses() {
            return measuredPasses;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "Billing(share=%.3f, p=%.3f, mp=%.3f)",
                    share, executionPasses, measuredPasses);
        }
    }

    private GroupPolicy() {
    }

    public static boolean needsProximity(GroupMode mode, boolean autoActivate) {
        return mode == GroupMode.PAUSED || (mode == GroupMode.NORMAL && autoActivate);
    }

    public static Intent intent(GroupMode mode, boolean autoActivate, boolean nearby) {
        return switch (mode) {
            case UNLOADED -> Intent.RELEASE_IF_ACTIVE;
            case ALWAYS -> Intent.KEEP_LOADED;
            case NORMAL -> !autoActivate ? Intent.RELEASE_IF_ACTIVE
                    : nearby ? Intent.KEEP_LOADED : Intent.RELEASE_IF_HELD;
            case PAUSED -> nearby ? Intent.KEEP_LOADED : Intent.FREEZE;
        };
    }

    /** 先读当前 slot，再前进一格。持续冻结时保留降速周期的位置。 */
    public static GateDecision gate(GroupMode mode, boolean holding, int speedPercent, int slot) {
        return gate(mode, holding, speedPercent, slot, 0);
    }

    public static GateDecision gate(GroupMode mode, boolean holding, int speedPercent, int slot, int phase) {
        if (mode == GroupMode.UNLOADED) {
            return new GateDecision(false, 0);
        }
        if (holding) {
            return new GateDecision(true, slot);
        }
        if (speedPercent >= 100) {
            return new GateDecision(false, 0);
        }
        int current = Math.floorMod(slot, DutyMath.DUTY);
        return new GateDecision(DutyMath.gates(current + phase, DutyMath.onTicks(speedPercent)),
                (current + 1) % DutyMath.DUTY);
    }

    /** 服务端每次额外执行的轮数。配额计算和执行器共用同一规则。 */
    public static int extraPasses(int speedPercent) {
        return speedPercent <= 100 ? 0 : Math.min(MAX_SPEED_PERCENT / 100 - 1,
                Math.max(1, speedPercent / 100 - 1));
    }

    // ------------------------------------------------------------ 轮数与归因（F03）

    /** 占空比：一个 20 tick 周期里放行几成。与 {@link DutyMath} 同一套取整。 */
    public static double dutyFraction(int speedPercent) {
        return DutyMath.onTicks(speedPercent) / (double) DutyMath.DUTY;
    }

    /** 纯速度折算：&gt;100 为 {@code 1+e}，&lt;100 为占空比。{@code factorOfSpeed} 委托到这里。 */
    public static double speedFactor(int speedPercent) {
        if (speedPercent >= 100) {
            return 1 + extraPasses(speedPercent);
        }
        return dutyFraction(speedPercent);
    }

    /**
     * 门控放行比例 {@code g}。
     *
     * <p>顺序与 {@link #gate} 一致：UNLOADED 直接全开（原版照跑），holding 全关，
     * 其余按占空比。holding 的优先级低于 UNLOADED——这是 {@code GateService} 的真实行为，
     * 不要在这里"顺手"调换。
     */
    public static double gateFraction(GroupMode mode, boolean holding, int speedPercent) {
        if (mode == GroupMode.UNLOADED) {
            return 1.0;
        }
        if (holding) {
            return 0.0;
        }
        return dutyFraction(speedPercent);
    }

    /**
     * Turbo 额外轮数 {@code e}。
     *
     * <p>与 {@code TurboService} 的跳过条件逐字同构：
     * {@code speed<=100 || holding || 没区块 || (!active && state != NORMAL)}。
     * 因此 {@code ALWAYS/PAUSED} 在 {@code active=false} 时<b>不跑</b>额外轮次，
     * 而 {@code NORMAL} 无票（被玩家/forceload 加载）时照跑。
     */
    public static int turboExtraPasses(GroupMode mode, boolean active, boolean holding,
                                       int speedPercent) {
        if (holding) {
            return 0;
        }
        if (!active && mode != GroupMode.NORMAL) {
            return 0;
        }
        return extraPasses(speedPercent);
    }

    /** 每服务器 tick 的平均执行轮数 {@code p = g(1+e)}。 */
    public static double executionPasses(GroupMode mode, boolean active, boolean holding,
                                         int speedPercent) {
        double gate = gateFraction(mode, holding, speedPercent);
        if (gate <= 0) {
            return 0;
        }
        return gate * (1 + turboExtraPasses(mode, active, holding, speedPercent));
    }

    /**
     * 一次实际采样事件里的执行轮数 {@code mp}。
     *
     * <p>门控关闭的 tick 根本不产生 pending 样本（{@code CostMeter.add} 只在采样 tick 且有耗时时记录），
     * 所以"有样本"就意味着"这个 tick 真的执行了"，其轮数与占空比无关——这里不能乘 {@code g}。
     */
    public static double measuredPasses(GroupMode mode, boolean active, boolean holding,
                                        int speedPercent) {
        double gate = gateFraction(mode, holding, speedPercent);
        if (gate <= 0) {
            return 0;
        }
        return 1 + turboExtraPasses(mode, active, holding, speedPercent);
    }

    /**
     * 已执行负载的计费归因比例。
     *
     * <p>不变量：{@code p == 0 ⇒ share == 0}（没有任何执行时，"持票"不构成归因理由），
     * 这样 {@code speed=0} 不会拿历史实测值记一笔账，与基线 {@code factor(0)=0} 一致。
     */
    public static double attributableShare(GroupMode mode, boolean active, boolean holding,
                                           int speedPercent) {
        if (holding || mode == GroupMode.UNLOADED) {
            return 0;
        }
        if (executionPasses(mode, active, holding, speedPercent) <= 0) {
            return 0;
        }
        return active || mode == GroupMode.NORMAL ? 1 : 0;
    }

    /**
     * 唯一入口：把一个执行语境折成 {@link Billing}。
     *
     * <p>只吃状态，<b>不知道</b>当前有没有区块加载——那是 {@code CostService} 的 Effective 层。
     */
    public static Billing billing(GroupMode mode, boolean active, boolean holding,
                                  int speedPercent) {
        double passes = executionPasses(mode, active, holding, speedPercent);
        double measured = measuredPasses(mode, active, holding, speedPercent);
        double share = passes > 0 ? attributableShare(mode, active, holding, speedPercent) : 0;
        return new Billing(share, passes, measured);
    }

    /**
     * {@code Groups.addChunk} 的"预期执行语境"。
     *
     * <p>{@code addChunk} 对非 vanilla 且未运行的组会先 {@code beginPrepare}（active=true、
     * holding=false、整组挂票），所以判失效不能用调用前的 {@code runtime.active}，
     * 否则"刚建好还没激活的 ALWAYS 500%"会被当成 1 轮语境，留下本该作废的样本。
     *
     * <p>注意只看<b>状态</b>推导，不看 {@code loadedChunks}：当前没加载不代表将来不执行。
     */
    public static double measuredPassesForChunkAddition(GroupMode mode, boolean activate,
                                                        boolean active, boolean holding,
                                                        int speedPercent) {
        boolean vanilla = mode == GroupMode.UNLOADED || (mode == GroupMode.NORMAL && !activate);
        boolean willPrepare = !vanilla && !active;
        boolean targetActive = active || willPrepare;
        boolean targetHolding = willPrepare ? false : holding;
        return billing(mode, targetActive, targetHolding, speedPercent).measuredPasses();
    }
}
