package chunkgroups.execution.minecraft;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.core.Diag;
import chunkgroups.core.GroupStore;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import chunkgroups.mixin.DistanceManagerAccessor;
import chunkgroups.mixin.ServerChunkCacheAccessor;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;

/**
 * RUN 票与区块等级收敛。
 *
 * <p>现行约定：RUN 票把区块放到 31，冻结靠 {@code Group.holding} 的 100% 门控
 * （区块始终保持 31，因此结构上不会出现 32）。旧的 HOLD/33 路径已经删除。
 */
public final class TicketService {
    /** RUN 票：加载 + 模拟，等级 31。 */
    private static final TicketType RUN_TYPE =
            new TicketType(TicketType.NO_TIMEOUT,
                    TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION
                            | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);

    private final GroupStore store;
    private final LevelRegistry levels;
    private final DimStore dims;

    public TicketService(GroupStore store, LevelRegistry levels, DimStore dims) {
        this.store = store;
        this.levels = levels;
        this.dims = dims;
    }

    /** Check vanilla readiness without consulting the group's own tick gate. */
    boolean allMembersReady(ServerLevel level, ChunkGroup group) {
        for (ChunkCoordinate chunk : group.chunks()) {
            ChunkPos pos = new ChunkPos(chunk.x(), chunk.z());
            long key = pos.toLong();
            if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null
                    || !level.areEntitiesLoaded(key)
                    || !level.isPositionEntityTicking(pos.getWorldPosition())
                    || ShiftRegistry.waiting(group.dimension, key)) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- 票

    public TicketStorage storage(ServerLevel level) {
        return ((ServerChunkCacheAccessor) (Object) level.getChunkSource())
                .chunkgroups$ticketStorage();
    }

    private boolean addTicket(ServerLevel level, TicketType type, int ticketLevel, long key) {
        try {
            storage(level).addTicket(key, new Ticket(type, ticketLevel));
            return true;
        } catch (Throwable t) {
            Diag.warnOnce("addTicket failed " + type + ": " + t);
            return false;
        }
    }

    private boolean removeTicket(ServerLevel level, TicketType type, int ticketLevel, long key) {
        try {
            storage(level).removeTicket(key, new Ticket(type, ticketLevel));
            return true;
        } catch (Throwable t) {
            Diag.warnOnce("removeTicket failed " + type + ": " + t);
            return false;
        }
    }

    // ------------------------------------------------------- 单区块状态迁移

    /** 放开到 31：挂 RUN 票并解除门控状态（HOLD/33 路径已删除，不再需要 reanchor）。 */
    public void runChunk(ServerLevel level, long key, long now) {
        DimStore.Dim state = dims.state(Groups.dim(level));
        state.tickets.run(key, chunk -> addTicket(level, RUN_TYPE, Groups.LEVEL_RUN, chunk));
    }

    /** 完全放手：撤所有票与钳制（回原版）。 */
    public void releaseChunk(ServerLevel level, long key) {
        DimStore.Dim state = dims.state(Groups.dim(level));
        state.gated.remove(key);
        state.tickets.release(key, chunk -> removeTicket(level, RUN_TYPE, Groups.LEVEL_RUN, chunk));
    }

    public void retryReleases(Iterable<ServerLevel> loadedLevels) {
        for (ServerLevel level : loadedLevels) {
            DimStore.Dim state = dims.state(Groups.dim(level));
            state.tickets.retryReleases(chunk -> removeTicket(level, RUN_TYPE, Groups.LEVEL_RUN, chunk));
        }
    }

    public void releaseChunks(ServerLevel level, ChunkGroup group) {
        for (ChunkCoordinate chunk : group.chunks()) {
            releaseChunk(level, ChunkPos.asLong(chunk.x(), chunk.z()));
        }
    }

    /** 保证整组都有 RUN(31) 票。 */
    public void ensureRun(ServerLevel level, ChunkGroup group) {
        long now = level.getGameTime();
        DimStore.Dim state = dims.state(Groups.dim(level));
        for (ChunkCoordinate chunk : group.chunks()) {
            long key = ChunkPos.asLong(chunk.x(), chunk.z());
            if (state.tickets.needsRun(key)) {
                runChunk(level, key, now);
            }
        }
    }

    /** 每 20 tick 的补偿：票丢了就补，等级被别人改了就重挂。 */
    public void repair(ServerLevel level, ChunkGroup group) {
        if (group.state == GroupMode.UNLOADED || Groups.hasAccountingFault(group)) {
            return;
        }
        DimStore.Dim state = dims.state(Groups.dim(level));
        if (group.runtime.active) {
            for (ChunkCoordinate chunk : group.chunks()) {
                long key = ChunkPos.asLong(chunk.x(), chunk.z());
                if (state.tickets.needsRun(key) || !level.getChunkSource().hasChunk(chunk.x(), chunk.z())) {
                    runChunk(level, key, level.getGameTime());
                }
            }
        }
    }

    // ---------------------------------------------------------- 命令级入口

    public void apply(ServerLevel level, ChunkGroup group, ChunkPos pos) {
        long key = pos.toLong();
        if (group.isVanilla()) {
            releaseChunk(level, key);
            return;
        }
        if (group.runtime.active) {
            // 门控模式：运行中的组，单区块只挂 RUN(31)；
            // 是否冻结由 Group.holding（100% 门控）决定，绝不降级到 33。
            runChunk(level, key, level.getGameTime());
        }
        // 组尚未激活时什么都不挂：调用方（Groups.apply）会先 beginPrepare 接管整组，
        // 否则这里挂上的 RUN 票没有 owner，会永久泄漏。
    }

    /** 强制按当前状态重挂整组的票（/cg sync）。 */
    public void syncAll(ServerLevel level) {
        String dim = Groups.dim(level);
        for (ChunkGroup group : store.all().values()) {
            if (!group.dimension.equals(dim)) {
                continue;
            }
            if (Groups.hasAccountingFault(group) || group.isVanilla()) {
                releaseChunks(level, group);
                setRunFlags(group, false);
            } else if (group.runtime.active) {
                for (ChunkCoordinate chunk : group.chunks()) {
                    runChunk(level, ChunkPos.asLong(chunk.x(), chunk.z()), level.getGameTime());
                }
            } else if (group.state == GroupMode.ALWAYS) {
                group.runtime.holding = false;
                group.runtime.active = true;
                ensureRun(level, group);
                chunkgroups.GroupMod.LOG.info("prepare {} ({} chunk(s)) -> 31 (gate mode)",
                        group.name, group.chunkCount());
            } else if (group.state == GroupMode.PAUSED) {
                group.runtime.holding = true;
                group.runtime.active = true;
                ensureRun(level, group);
                chunkgroups.GroupMod.LOG.info("sync paused {} ({} chunk(s)) -> 31 (holding)",
                        group.name, group.chunkCount());
            } else {
                releaseChunks(level, group);
                setRunFlags(group, false);
            }
        }
    }

    private static void setRunFlags(ChunkGroup group, boolean active) {
        group.runtime.active = active;
        group.runtime.holding = false;
    }

    /**
     * tick 末尾收敛：运行中的组若还有 holder 没停在 31（引擎升降舞步的副产物），
     * 直接钉回 31。放在 tick 末尾是为了“最后说话”，同一 tick 内不会再被改回去。
     */
    public void settleAfterTick() {
        for (ChunkGroup group : store.all().values()) {
            if (group.chunkCount() == 0 || !group.runtime.active || Groups.hasAccountingFault(group)) {
                continue;
            }
            ServerLevel level = levels.get(group.dimension);
            if (level == null) {
                continue;
            }
            DimStore.Dim state = dims.state(Groups.dim(level));
            try {
                DistanceManagerAccessor dm = (DistanceManagerAccessor) (Object)
                        level.getChunkSource().chunkMap.getDistanceManager();
                for (ChunkCoordinate chunk : group.chunks()) {
                    long key = ChunkPos.asLong(chunk.x(), chunk.z());
                    if (state.tickets.needsRun(key)) {
                        continue;
                    }
                    ChunkHolder holder = dm.chunkgroups$getChunk(key);
                    if (holder == null || holder.getTicketLevel() <= Groups.LEVEL_RUN) {
                        continue;
                    }
                    int oldLevel = holder.getTicketLevel();
                    dm.chunkgroups$updateScheduling(key, Groups.LEVEL_RUN, holder, oldLevel);
                    dm.chunkgroups$chunksToUpdateFutures().add(holder);
                    Diag.settleFixes++;
                }
            } catch (Throwable t) {
                Diag.warnOnce("settleAfterTick failed: " + t);
            }
        }
    }
}
