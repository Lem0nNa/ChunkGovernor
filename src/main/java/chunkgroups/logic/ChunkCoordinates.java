package chunkgroups.logic;

/** 区块键与 Minecraft 使用的布局一致。低 32 位为 X，高 32 位为 Z。 */
public final class ChunkCoordinates {
    private ChunkCoordinates() {
    }

    public static long pack(int x, int z) {
        return Integer.toUnsignedLong(x) | ((long) z << 32);
    }

    public static int x(long key) {
        return (int) key;
    }

    public static int z(long key) {
        return (int) (key >>> 32);
    }
}
