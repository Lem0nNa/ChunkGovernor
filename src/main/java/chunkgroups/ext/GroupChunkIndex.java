package chunkgroups.ext;

import java.util.Collection;
import java.util.Map;

/**
 * 新子系统（随机刻 / 真实成本）对现有模组的**唯一依赖**。
 *
 * <p>旧代码只需写一个适配器（例如把 {@code chunkgroups.Groups} 包一层），
 * 新代码不要直接引用 {@code Groups}/{@code Group}。
 */
public interface GroupChunkIndex {
    /** chunkKey -> 组名（该维度所有"有组"的区块）。每 tick 调用一次，允许 O(组数×区块数)。 */
    Map<Long, String> ownerSnapshot(String dim);

    /** 单区块归属；热路径请用快照，不要每 tick 调这个。 */
    String ownerOf(String dim, int chunkX, int chunkZ);

    /**
     * 该区块本 tick 是否已被冻结/占空比门控（gated）。
     * 门控 tick 上 tickChunk 会被取消，随机刻/成本都不应再处理。
     */
    default boolean isGated(String dim, long chunkKey) {
        return false;
    }

    /** 某组的所有区块 key（用于把区块成本汇总到组）。 */
    Collection<Long> chunksOf(String groupId);

    /** 组的维度 id（例如 minecraft:overworld）。 */
    String dimensionOf(String groupId);

    /** 组的随机刻倍率（已按 auto/全局 mode 解析；0..max）。 */
    int randomTicksOf(String groupId);

    /** 组的速度百分比（100 = 原版）。 */
    int speedOf(String groupId);

    /** 组的归属队伍（成本/配额按队聚合）。 */
    String teamOf(String groupId);

    /** 旧成本（真实成本关闭时的兜底，单位 ms/tick）。 */
    double legacyEstimateMs(String groupId);
}