package chunkgroups.execution.minecraft;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelTicks;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * SPEED_GATE：按占空比决定"这一 tick 组内区块跑不跑"。
 *
 * <p>v2.3.1 起拆成纯评估 {@link #evaluate}、每 tick 一次 {@link #commitDuty}、
 * 幂等应用 {@link #apply}。状态变化（setState/setSpeed/delete）只能 evaluate + apply，
 * 不得借重建顺手推进 duty slot。
 *
 * <p>同时维护 "本 tick 哪一格归哪个组" 的 O(1) 索引（{@link #ownerAt}），
 * 给 {@code LevelTicks#schedule} 的局部化用：冻结期间新排的计划刻要按"冻结开始"算延时。
 */
public final class GateService {

    /** dim -> packedChunk -> 该格所属组（只含本 tick 被门控的格）。 */
    private static final Map<String, Map<Long, ChunkGroup>> GATED_OWNERS = new HashMap<>();

    /** 组 -> 它当前登记过的 packed chunk；ACK/删除时只清自己的范围。 */
    private static final Map<ChunkGroup, Set<Long>> OWNED_CHUNKS = new IdentityHashMap<>();

    /**
     * 计划刻容器 -> 维度。
     *
     * <p>每个维度各有一套 {@code LevelTicks}（方块 / 流体各一），
     * 计划刻的 mixin 只拿得到容器本身、拿不到 level，按实例绑定维度后
     * 各维度独立判断，不会因为命令上下文没有全局维度而失效，也不会串维度。
     */
    private static final Map<LevelTicks<?>, ServerLevel> TICK_LEVELS = new IdentityHashMap<>();

    private final DimStore dims;

    public GateService(DimStore dims) {
        this.dims = dims;
    }

    /** 每 tick 开头清空（与 {@link DimStore#clearGated()} 同步）。 */
    public static void clearOwners() {
        GATED_OWNERS.clear();
        OWNED_CHUNKS.clear();
    }

    /** 全量重建起点：只清一次全局索引，后续每个组只做 apply。 */
    public static void beginFullRebuild() {
        clearOwners();
    }

    /** 每 tick 刷新绑定，移除已经卸载的维度。 */
    public static void bindTicks(Iterable<ServerLevel> levels) {
        TICK_LEVELS.clear();
        for (ServerLevel level : levels) {
            TICK_LEVELS.put(level.getBlockTicks(), level);
            TICK_LEVELS.put(level.getFluidTicks(), level);
        }
    }

    public static ServerLevel levelOf(LevelTicks<?> ticks) {
        return TICK_LEVELS.get(ticks);
    }

    /** 本 tick 这个格子被门控时，它属于哪个组；否则 null。 */
    public static ChunkGroup ownerAt(String dim, long packed) {
        if (dim == null) {
            return null;
        }
        Map<Long, ChunkGroup> map = GATED_OWNERS.get(dim);
        return map == null ? null : map.get(packed);
    }

    public static void forgetOwner(String dim, long packed, ChunkGroup group) {
        Map<Long, ChunkGroup> owners = GATED_OWNERS.get(dim);
        if (owners != null) {
            owners.remove(packed, group);
        }
        Set<Long> owned = OWNED_CHUNKS.get(group);
        if (owned != null) {
            owned.remove(packed);
        }
    }

    public static int ownedChunkCount(ChunkGroup group) {
        Set<Long> owned = OWNED_CHUNKS.get(group);
        return owned == null ? 0 : owned.size();
    }

    /** 只读快照；ACK 用它证明没有活动 owner，不得借此修改索引。 */
    public static Set<Long> ownedChunks(ChunkGroup group) {
        Set<Long> owned = OWNED_CHUNKS.get(group);
        return owned == null ? Set.of() : Set.copyOf(owned);
    }

    /** 纯评估：绝不写 dutyCounter、DimStore.gated 或 GATED_OWNERS。 */
    public GroupPolicy.GateDecision evaluate(ChunkGroup group, int slotBefore) {
        return GroupPolicy.gate(group.state, group.runtime.holding,
                group.speedPercent, slotBefore, group.runtime.dutyPhase);
    }

    /** 每 server tick 只允许调用一次；重复调用会回退到同一 nextSlot，不额外前进。 */
    public void commitDuty(ChunkGroup group, GroupPolicy.GateDecision decision) {
        group.runtime.dutyCounter = decision.nextSlot();
    }

    /** 应用门控索引；幂等，不推进会话 slot。 */
    public void apply(ChunkGroup group, GroupPolicy.GateDecision decision) {
        if (decision.closed()) {
            clearGroupOwnership(group);
            mark(group);
        } else {
            clearGroupOwnership(group);
        }
    }

    /**
     * 清掉该组自己的 owner/owned/gated 条目，不触碰其他组。
     *
     * <p>用于 ACK、删除、UNLOADED/UNGATED 状态变化；只依赖组自己登记过的集合，
     * 不做全局 O(G×C) 扫描。
     */
    public void clearGroupOwnership(ChunkGroup group) {
        Set<Long> owned = OWNED_CHUNKS.remove(group);
        if (owned == null) {
            return;
        }
        Map<Long, ChunkGroup> owners = GATED_OWNERS.get(group.dimension);
        DimStore.Dim state = dims.state(group.dimension);
        for (long packed : owned) {
            if (owners != null) {
                owners.remove(packed, group);
                if (!owners.containsKey(packed)) {
                    state.gated.remove(packed);
                }
            } else {
                state.gated.remove(packed);
            }
        }
    }

    private void mark(ChunkGroup group) {
        DimStore.Dim state = dims.state(group.dimension);
        Set<Long> owned = OWNED_CHUNKS.computeIfAbsent(group, ignored -> new java.util.HashSet<>());
        for (ChunkCoordinate chunk : group.chunks()) {
            long packed = ChunkPos.asLong(chunk.x(), chunk.z());
            state.gated.add(packed);
            GATED_OWNERS.computeIfAbsent(group.dimension, ignored -> new HashMap<>())
                    .put(packed, group);
            owned.add(packed);
        }
    }
}
