package chunkgroups.command;

/** 命令/面板共用的文本格式工具。 */
public final class Fmt {
    private Fmt() {
    }

    /** 10 格进度条（不依赖颜色，调用方自己加 §）。 */
    public static String bar(double value, double max) {
        int width = 10;
        double ratio = (max <= 0 || !Double.isFinite(value))
                ? 0.0 : Math.max(0.0, Math.min(1.0, value / max));
        int filled = (int) Math.round(ratio * width);
        return "[" + "\u2588".repeat(filled) + "\u2591".repeat(width - filled) + "]";
    }
}
