package chunkgroups.ext;

import chunkgroups.logic.ChunkCoordinate;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.Map;

/**
 * 运行时桥：把"集成层"（旧代码）注入给新子系统。
 *
 * <p>新子系统**不直接 import** {@code Groups}/{@code Group}，只通过这里拿
 * {@link GroupChunkIndex} 与 {@link CostMeter}。
 * 由模组启动时调用：
 *
 * <pre>
 * ExtRuntime.index = new GroupsAdapter();
 * CostMeter.INSTANCE.attach(ExtRuntime.index);
 * ExtRuntime.currentDim = "...";       // 由 ServerLevelTickScopeMixin 维护
 * </pre>
 */
public final class ExtRuntime {
    public static GroupChunkIndex index;
    /** 当前正在 tick 的维度（mixin 维护；给没有 level 引用的计时点用）。 */
    public static String currentDim;

    /**
     * 每 tick 的归属快照缓存：dim -> chunkKey -> groupName。
     *
     * <p>GroupStore.ownerOf 是 O(总区块数) 的线性扫描，不能放在 tickChunk/实体/BE 热路径；
     * 每个维度每 tick 用 ownerSnapshot 建一次，之后全部 O(1) 查。
     */
    private static final Map<String, Map<Long, String>> OWNER_CACHE = new HashMap<>();

    private ExtRuntime() {
    }

    public static GroupChunkIndex index() {
        return index;
    }

    public static String dim() {
        return currentDim;
    }

    /** 每 tick 开头调用：失效上一 tick 的归属缓存。 */
    public static void beginTick() {
        OWNER_CACHE.clear();
    }

    /** 重置接线/缓存（reload、启动时）。 */
    public static void reset() {
        currentDim = null;
        OWNER_CACHE.clear();
    }

    /** 热路径 O(1) 归属查询；首次访问某维度时建一次快照。 */
    public static String ownerOf(String dim, int chunkX, int chunkZ) {
        if (dim == null) {
            return null;
        }
        return ownerOf(dim, ChunkPos.asLong(chunkX, chunkZ));
    }

    public static String ownerOf(String dim, long chunkKey) {
        if (dim == null) {
            return null;
        }
        return snapshot(dim).get(chunkKey);
    }

    /**
     * 本 tick 的归属快照（维度 → 区块键 → 组名），首次访问时构建并缓存。
     *
     * <p>给 {@code GroupTicker} 的“附近有玩家”判定用：它需要整张表，而不是单点查询。
     */
    public static Map<Long, String> snapshot(String dim) {
        GroupChunkIndex idx = index;
        if (idx == null || dim == null) {
            return Map.of();
        }
        Map<Long, String> snapshot = OWNER_CACHE.get(dim);
        if (snapshot == null) {
            Map<Long, String> fromIndex = idx.ownerSnapshot(dim);
            snapshot = fromIndex == null ? Map.of() : fromIndex;
            OWNER_CACHE.put(dim, snapshot);
        }
        return snapshot;
    }

    /**
     * 区块归属变更（加入/移出/整组删除）的唯一出口：让旧样本失效。
     *
     * <p>保持"新子系统不 import {@code Groups}"的缝：{@code Groups} 只调这个入口，
     * 由这里转给 {@link CostMeter#invalidate}。
     */
    /** 成员变更或组改名后立即失效本 tick 的归属快照，防止同 tick 后续钩子读到旧归属。 */
    public static void invalidateOwnerCache(String dim) {
        if (dim != null) {
            OWNER_CACHE.remove(dim);
        }
    }

    public static void onChunkOwnerChanged(String dim, long chunkKey) {
        invalidateOwnerCache(dim);
        CostMeter.INSTANCE.invalidate(dim, chunkKey);
    }

    /** 速度变化后，旧样本的执行轮数上下文已失效，整组样本必须重新采集。 */
    public static void invalidateGroupSamples(String dim, Iterable<ChunkCoordinate> chunks) {
        invalidateOwnerCache(dim);
        if (dim == null || chunks == null) {
            return;
        }
        for (ChunkCoordinate chunk : chunks) {
            CostMeter.INSTANCE.invalidate(dim, ChunkPos.asLong(chunk.x(), chunk.z()));
        }
    }

    /**
     * 随机刻耗时出口：只进真实计时（1.0.4 已删除近似采样）。
     *
     * <p>随机刻计时统一放在 RandomTickGateMixin，避免外层 tickChunk 与补跑内层被重复计时。
     */
    public static void addRandomCost(String dim, long chunkKey, long nanos) {
        if (nanos <= 0 || dim == null) {
            return;
        }
        CostMeter.INSTANCE.addRandom(dim, chunkKey, nanos);
    }
}
