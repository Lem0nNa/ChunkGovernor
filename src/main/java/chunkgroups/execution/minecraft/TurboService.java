package chunkgroups.execution.minecraft;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.core.Diag;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;

import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Runs the extra server simulation rounds requested by accelerated groups. */
public final class TurboService {
    /** 实体加速上限：超过这个数量只加速 1 轮（保护 MSPT）。 */
    private static final int MAX_TURBO_ENTITIES = 2048;
    private final LithiumHopperWakeup hopperWakeup = new LithiumHopperWakeup();

    private record DimensionSnapshot(Map<Long, String> owners,
                                     TurboBlockEntityRoster blockEntities,
                                     TurboEntityRoster entities) {
    }

    private record Work(ChunkGroup group, ServerLevel level, List<LevelChunk> chunks) {
    }

    public void tick(Iterable<ChunkGroup> groups, LevelRegistry levels) {
        List<Work> work = new ArrayList<>();
        Map<ServerLevel, Set<Long>> targets = new IdentityHashMap<>();
        for (ChunkGroup group : groups) {
            if (GroupPolicy.turboExtraPasses(group.state, group.runtime.active,
                    group.runtime.holding, group.speedPercent) <= 0 || group.chunkCount() == 0) {
                continue;
            }
            ServerLevel level = levels.get(group.dimension);
            if (level == null) {
                continue;
            }
            try {
                List<LevelChunk> loaded = new ArrayList<>();
                for (ChunkCoordinate chunk : group.chunks()) {
                    LevelChunk levelChunk = level.getChunkSource().getChunkNow(chunk.x(), chunk.z());
                    if (levelChunk == null) {
                        continue;
                    }
                    long chunkKey = levelChunk.getPos().toLong();
                    if (level.shouldTickBlocksAt(chunkKey) && !Groups.isGated(group.dimension, chunkKey)) {
                        loaded.add(levelChunk);
                    }
                }
                if (loaded.isEmpty()) {
                    continue;
                }
                Set<Long> keys = targets.computeIfAbsent(level, ignored -> new HashSet<>());
                for (LevelChunk chunk : loaded) {
                    keys.add(chunk.getPos().toLong());
                }
                work.add(new Work(group, level, loaded));
            } catch (RuntimeException failure) {
                chunkgroups.GroupMod.LOG.error("cannot collect turbo chunks for " + group.name, failure);
            }
        }

        hopperWakeup.finish();
        Map<ServerLevel, DimensionSnapshot> snapshots = new IdentityHashMap<>();
        Map<UUID, TurboTickContext> entityPasses = new HashMap<>();
        try {
            for (Work item : work) {
                try {
                    DimensionSnapshot snapshot = snapshots.computeIfAbsent(item.level(),
                            level -> snapshot(level, targets.get(level)));
                    pass(item.level(), item.group(), item.chunks(), snapshot, entityPasses);
                } catch (Throwable failure) {
                    chunkgroups.GroupMod.LOG.error("turbo " + item.group().name, failure);
                }
            }
        } finally {
            for (DimensionSnapshot snapshot : snapshots.values()) {
                snapshot.blockEntities().close();
                snapshot.entities().close();
            }
        }
    }

    private DimensionSnapshot snapshot(ServerLevel level, Set<Long> targets) {
        Diag.turboSnapshots++;
        Map<Long, String> owners = Groups.ownerSnapshot(Groups.dim(level));
        TurboEntityRoster entities = new TurboEntityRoster(level, owners, targets);
        try {
            return new DimensionSnapshot(owners, new TurboBlockEntityRoster(level, owners, targets), entities);
        } catch (RuntimeException | Error failure) {
            entities.close();
            throw failure;
        }
    }

    /**
     * 加速一组区块。
     *
     * <p>NORMAL 组没有组票，但 speed 是显式持久设置：只要区块被玩家/forceload 等
     * 其他方式加载，speed&gt;100 仍应生效；不会因此额外加载区块。
     */
    private void pass(ServerLevel level, ChunkGroup group, List<LevelChunk> loaded,
                      DimensionSnapshot snapshot, Map<UUID, TurboTickContext> entityPasses) {
        int extra = GroupPolicy.extraPasses(group.speedPercent);
        int randomTickSpeed = 0;
        try {
            randomTickSpeed = level.getGameRules().get(GameRules.RANDOM_TICK_SPEED);
        } catch (Throwable ignored) {
            // 读不到 gamerule 就只做计划刻/方块实体加速，与旧实现一致
        }
        boolean extraRandom = randomTickSpeed > 0
                && !chunkgroups.ext.RandomTickControl.INSTANCE.controlsRandomTicks();
        int tickSpeed = randomTickSpeed;
        TurboTickContext.run(level, loaded, extra, entityPasses, round -> {
            for (LevelChunk chunk : loaded) {
                if (extraRandom) {
                    level.tickChunk(chunk, tickSpeed);
                    Diag.turboTicks++;
                }
            }
            TurboTickContext.runBlockEvents(level);
            turboEntities(level, group, snapshot, round);
            snapshot.blockEntities().tick(group.name, group.dimension);
        });
        Diag.turboPasses++;
    }

    /**
     * 只从载具树根触发额外实体 tick。含玩家或跨组的树交给原版 tick。
     */
    private void turboEntities(ServerLevel level, ChunkGroup group, DimensionSnapshot snapshot, int round) {
        List<Entity> candidates = snapshot.entities().beginPhase(group.name);
        if (round > 1 && candidates.size() > MAX_TURBO_ENTITIES
                && candidates.stream().filter(entity -> !entity.isPassenger()).limit(MAX_TURBO_ENTITIES + 1L)
                .count() > MAX_TURBO_ENTITIES) {
            return;
        }
        try {
            for (Entity entity : candidates) {
                if (!entity.isRemoved() && entity.level() == level && snapshot.entities().contains(entity)
                        && canTickTree(level, group.dimension, entity, group.name, snapshot.owners())) {
                    level.tickNonPassenger(entity);
                    Diag.turboTicks++;
                }
            }
        } catch (Throwable t) {
            Diag.warnOnce("turboEntities failed: " + t);
        }
    }

    private static boolean canTickTree(ServerLevel level, String dim, Entity root,
                                       String group, Map<Long, String> owners) {
        long rootChunk = root.chunkPosition().toLong();
        if (root.isPassenger() || !group.equals(owners.get(rootChunk))
                || TurboTickContext.excludes(level, rootChunk) || Groups.isGated(dim, rootChunk)
                || !level.isPositionEntityTicking(root.blockPosition())) {
            return false;
        }
        for (Entity passenger : root.getIndirectPassengers()) {
            long passengerChunk = passenger.chunkPosition().toLong();
            if (passenger instanceof ServerPlayer
                    || !group.equals(owners.get(passengerChunk))
                    || TurboTickContext.excludes(level, passengerChunk) || Groups.isGated(dim, passengerChunk)) {
                return false;
            }
        }
        return true;
    }
}
