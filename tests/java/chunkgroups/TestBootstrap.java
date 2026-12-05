package chunkgroups;

/**
 * 1.21.11 起 {@code ChunkPos} 带 {@code Codec}/{@code STREAM_CODEC} 等静态字段，
 * 首次触类会走注册表，必须先 bootstrap；否则抛
 * {@code IllegalArgumentException: Not bootstrapped}。
 * 26.3（未混淆版）没有这个副作用，所以移植时才需要补。
 */
public final class TestBootstrap {
    private TestBootstrap() {
    }

    static {
        try {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
        } catch (Throwable t) {
            throw new IllegalStateException("bootstrap failed", t);
        }
    }

    /** 空调用即触发上面的静态块。 */
    public static void ensure() {
    }
}
