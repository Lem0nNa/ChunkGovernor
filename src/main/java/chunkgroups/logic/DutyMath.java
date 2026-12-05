package chunkgroups.logic;

/**
 * 降速用的占空比算术：纯整数、不碰世界对象，便于单测。
 *
 * <p>周期 {@link #DUTY} 个 tick 里"放行" {@code on} 个；其余 {@code DUTY-on} 个门关。
 * 运行刻均匀分布在周期内。例如 75% 是运行 3 刻、跳过 1 刻，累计仍放行 15 刻。
 */
public final class DutyMath {
    /** 周期长度（tick）。20 = 1 秒，粒度 5%。 */
    public static final int DUTY = 20;

    private DutyMath() {
    }

    /** 本档位在一个周期里放行几个 tick；0..DUTY。 */
    public static int onTicks(int speedPercent) {
        if (speedPercent <= 0) {
            return 0;
        }
        if (speedPercent >= 100) {
            return DUTY;
        }
        int on = Math.round(speedPercent * (float) DUTY / 100.0f);
        return Math.min(DUTY, Math.max(0, on));
    }

    /** 周期内第 {@code slot} 个 tick 是否门控（true = 关）。 */
    public static boolean gates(int slot, int on) {
        int s = Math.floorMod(slot, DUTY);
        int before = (s * on + DUTY - 1) / DUTY;
        int after = ((s + 1) * on + DUTY - 1) / DUTY;
        return before == after;
    }

    /** 周期内实际放行的 tick 数（用于单测对账，等价于 on）。 */
    public static int openTicks(int on) {
        int open = 0;
        for (int i = 0; i < DUTY; i++) {
            if (!gates(i, on)) {
                open++;
            }
        }
        return open;
    }
}
