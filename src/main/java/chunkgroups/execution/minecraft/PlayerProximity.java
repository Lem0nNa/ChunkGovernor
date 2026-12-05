package chunkgroups.execution.minecraft;

import chunkgroups.Groups;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.NearGroups;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/** 每个世界 tick 采集一次附近玩家，组策略无需接触 Minecraft 玩家对象。 */
final class PlayerProximity {
    private ChunkPos testPos;
    /** 本 tick 的 sim+2 缓存；-1 表示尚未计算。 */
    private int nearLimitCache = -1;
    /**
     * 本 tick 的“附近组”缓存：维度和 limit → 命中集合。
     *
     * <p>同一个 limit 一 tick 只算一次，组数再多也不重复扫描；见 {@link NearGroups}。
     */
    private record NearKey(ServerLevel level, int limit) {
    }

    private final java.util.Map<NearKey, java.util.Set<String>> nearCache = new java.util.HashMap<>();
    /** 本 tick 的玩家区块位置缓存（每维度一份，按 level 身份）。 */
    private final java.util.Map<ServerLevel, long[]> playerChunkCache = new java.util.IdentityHashMap<>();

    void setTestPos(ChunkPos pos) {
        testPos = pos;
    }

    void beginTick() {
        nearLimitCache = -1;
        nearCache.clear();
        playerChunkCache.clear();
    }

    boolean hasNearbyPlayer(MinecraftServer server, ServerLevel level, ChunkGroup group) {
        if (testPos == null && group.runtime.forceNearUntil > 0 && level.getGameTime() < group.runtime.forceNearUntil) {
            return true;
        }
        int limit = nearLimit(server, group);
        NearKey key = new NearKey(level, limit);
        java.util.Set<String> near = nearCache.get(key);
        if (near == null) {
            long[] players = testPos != null
                    ? new long[]{testPos.toLong()}
                    : playerChunks(level);
            near = new java.util.HashSet<>();
            NearGroups.collect(ownersOf(group), players, limit, near);
            nearCache.put(key, near);
        }
        return near.contains(group.name);
    }

    /** 本 tick 该维度的玩家所在区块（登出/旁观假人不算）。 */
    private long[] playerChunks(ServerLevel level) {
        long[] cached = playerChunkCache.get(level);
        if (cached != null) {
            return cached;
        }
        java.util.List<ServerPlayer> real = new java.util.ArrayList<>();
        for (ServerPlayer player : level.players()) {
            if (!FakePlayers.isFake(player) && !player.isSpectator()
                    && !player.hasDisconnected() && !player.isRemoved()) {
                real.add(player);
            }
        }
        long[] keys = new long[real.size()];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = real.get(i).chunkPosition().toLong();
        }
        playerChunkCache.put(level, keys);
        return keys;
    }

    /**
     * 归属快照：优先用 {@link chunkgroups.ext.ExtRuntime} 每 tick 建好的那份
     * （与成本采样共用，不额外付钱），拿不到时退回一次统计。
     */
    private java.util.Map<Long, String> ownersOf(ChunkGroup group) {
        java.util.Map<Long, String> snapshot = chunkgroups.ext.ExtRuntime.snapshot(group.dimension);
        if (snapshot.isEmpty()) {
            snapshot = Groups.ownerSnapshot(group.dimension);
        }
        return snapshot;
    }

    /** PAUSED 用组的激活半径；其他状态用 sim+2。每 tick 缓存一次。 */
    private int nearLimit(MinecraftServer server, ChunkGroup group) {
        if (group.state == GroupMode.PAUSED && group.nearRadius > 0) {
            return group.nearRadius;
        }
        if (nearLimitCache < 0) {
            int sim = 10;
            try {
                sim = server.getPlayerList().getSimulationDistance();
            } catch (Throwable ignored) {
                // 个别版本没有该方法时退回默认 10，与旧实现一致
            }
            nearLimitCache = sim + 2;
        }
        return nearLimitCache;
    }
}
