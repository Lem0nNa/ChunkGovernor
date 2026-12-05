package chunkgroups.ext;

import chunkgroups.logic.ChunkCoordinate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 生产适配器：把现有 {@code chunkgroups.Groups} 接到 {@link GroupChunkIndex}。
 *
 * <p>新子系统只依赖接口；这里负责把组的维度、区块、速度、随机刻、归属和旧成本
 * 翻译成接口方法。热路径的归属查询由 {@link ExtRuntime#ownerOf(String, long)}
 * 的每 tick 快照承担，不直接调用本类的 {@link #ownerOf(String, int, int)}。
 */
public final class GroupsAdapter implements GroupChunkIndex {

    @Override
    public Map<Long, String> ownerSnapshot(String dim) {
        // 现有实现：Groups.ownerSnapshot(dim) 已经是 chunkKey -> 组名
        return chunkgroups.Groups.ownerSnapshot(dim);
    }

    @Override
    public String ownerOf(String dim, int chunkX, int chunkZ) {
        return chunkgroups.Groups.ownerOf(dim, chunkX, chunkZ);
    }

    @Override
    public boolean isGated(String dim, long chunkKey) {
        return chunkgroups.Groups.isGated(dim, chunkKey);
    }

    @Override
    public Collection<Long> chunksOf(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        if (g == null) {
            return List.of();
        }
        List<Long> keys = new ArrayList<>(g.chunkCount());
        for (ChunkCoordinate c : g.chunks()) {
            keys.add(net.minecraft.world.level.ChunkPos.asLong(c.x(), c.z()));
        }
        return keys;
    }

    @Override
    public String dimensionOf(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        return g == null ? null : g.dimension;
    }

    @Override
    public int randomTicksOf(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        if (g == null || g.state == chunkgroups.logic.GroupMode.UNLOADED
                || chunkgroups.Groups.hasAccountingFault(g)) {
            return 1;
        }
        if (g.randomTicks < 0 && g.state != chunkgroups.logic.GroupMode.NORMAL && !g.runtime.active) {
            return 1;
        }
        return RandomTickControl.INSTANCE.resolveValue(g.randomTicks, g.speedPercent);
    }

    @Override
    public int speedOf(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        return g == null ? 100 : g.speedPercent;
    }

    @Override
    public String teamOf(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        return g == null ? "server" : g.owner;
    }

    @Override
    public double legacyEstimateMs(String groupId) {
        chunkgroups.logic.ChunkGroup g = chunkgroups.Groups.get(groupId);
        return g == null ? 0 : chunkgroups.core.CostService.estimateMs(g);
    }
}