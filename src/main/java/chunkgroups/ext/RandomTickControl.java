package chunkgroups.ext;

import java.util.Locale;

/**
 * 随机刻倍率：每个组可以单独设 0/1/2/…，或 {@code auto} 跟随 speed。
 *
 * <p>纯逻辑、无 MC 依赖，可直接单测。
 *
 * <pre>
 * resolve:
 *   mode OFF          -> 1（门控不介入，保留旧 TurboService 的行为）
 *   mode VANILLA      -> 1
 *   configured >= 0   -> clamp(configured, 0, max)
 *   otherwise (auto)  -> clamp(legacySpeedFactor(speed), 1, max)
 * </pre>
 *
 * <p>max 默认 5：500% 的旧 TurboService 会补跑 4 次 tickChunk（合计 5 轮），
 * 这里保持同一上限，避免“升级后随机刻悄悄变慢”。
 */
public final class RandomTickControl {
    public enum Mode {
        /** auto 跟随 speed（默认，与升级前行为一致）。 */
        FOLLOW_SPEED,
        /** 一律 1×（给要“原版速率”的服）。 */
        VANILLA_PARITY,
        /** 关掉本功能：不门控、不补跑，保留旧 TurboService 的随机刻行为。 */
        OFF
    }

    public static final RandomTickControl INSTANCE = new RandomTickControl();

    private Mode mode = Mode.FOLLOW_SPEED;
    private int max = 5;
    private boolean charge = true;

    private RandomTickControl() {
    }

    // ------------------------------------------------------------ 配置

    public void setMode(Mode mode) {
        this.mode = mode == null ? Mode.FOLLOW_SPEED : mode;
    }

    public Mode mode() {
        return mode;
    }

    /** 给命令/面板显示的模式名。 */
    public String modeLabel() {
        return switch (mode) {
            case FOLLOW_SPEED -> "follow-speed";
            case VANILLA_PARITY -> "vanilla-parity";
            case OFF -> "off";
        };
    }

    /** 随机刻门控是否应该接管 tickChunk；OFF 时交给旧 TurboService。 */
    public boolean controlsRandomTicks() {
        return mode != Mode.OFF;
    }

    public void setMax(int max) {
        this.max = Math.max(1, Math.min(8, max));
    }

    public int max() {
        return max;
    }

    public void setCharge(boolean charge) {
        this.charge = charge;
    }

    public boolean charge() {
        return charge;
    }

    // ------------------------------------------------------------ 解析

    /**
     * 旧 TurboService 的随机刻倍率：100% 及以下 1×，200% 2×，500% 5×。
     *
     * <p>与 CostService 的“估算因子”分开：后者为了配额留余量可能略高，
     * 这里必须和实际补跑次数一致。
     */
    public static int legacySpeedFactor(int speedPercent) {
        if (speedPercent <= 100) {
            return 1;
        }
        int extra = Math.min(4, speedPercent / 100 - 1);
        return 1 + Math.max(1, extra);
    }

    /** 由 speed 推导的 auto 倍率（与旧的随机刻补跑次数一致）。 */
    public static int autoFromSpeed(int speedPercent, int max) {
        return Math.max(1, Math.min(max, legacySpeedFactor(speedPercent)));
    }

    /** 组上持久化的配置值（-1=auto）解析成最终倍率。 */
    public int resolveValue(int configured, int speedPercent) {
        if (mode == Mode.OFF || mode == Mode.VANILLA_PARITY) {
            return 1;
        }
        if (configured >= 0) {
            return Math.max(0, Math.min(max, configured));
        }
        return autoFromSpeed(speedPercent, max);
    }

    /** 面板文案："1×（auto→speed 100%）" / "0×（手动）" / "1×（原版模式）"。 */
    public String show(int configured, int speedPercent) {
        int resolved = resolveValue(configured, speedPercent);
        String source;
        if (mode == Mode.OFF) {
            source = "功能关闭";
        } else if (mode == Mode.VANILLA_PARITY) {
            source = "原版模式";
        } else if (configured >= 0) {
            source = "手动";
        } else {
            source = "auto→speed " + speedPercent + "%";
        }
        return resolved + "×（" + source + "）";
    }

    /** 命令/面板输入解析：auto / 0 / 1 / 2 / 4 / 5。失败返回 null。 */
    public Integer parse(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("auto")) {
            return -1;
        }
        try {
            int v = Integer.parseInt(s);
            if (v < 0 || v > max) {
                return null;
            }
            return v;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}