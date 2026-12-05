package chunkgroups.logic;

/** 区块坐标，不含维度。所属维度由组或调用上下文提供。 */
public record ChunkCoordinate(int x, int z) {
    public long packed() {
        return ChunkCoordinates.pack(x, z);
    }
}
