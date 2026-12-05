package chunkgroups.logic;

import java.util.Map;
import java.util.Set;

/**
 * “哪些组离玩家足够近”——纯算术，不碰世界对象，便于单测。
 *
 * <p>旧实现是每个组、每个玩家、每个区块三层嵌套：
 * {@code 组数 × 玩家数 × 组内区块数}。一个 4056 格的大组 + 10 个玩家，
 * 每 tick 就是 4 万次比较，而且组越多越糟。
 *
 * <p>这里反过来做：拿本 tick 的“区块→组”快照，把每个玩家周围
 * {@code (2limit+1)²} 个格子查一遍（默认 limit=12 → 625 次 O(1) 查表），
 * 命中谁就把谁记进结果集。复杂度从 {@code 组×区块} 变成
 * {@code 玩家×limit²}，与组数、组体积都无关。
 *
 * <p>当快照本身很小时（小服、刚启动）逐格枚举反而更贵，所以两条路径都保留，
 * 由 {@link #collect} 按规模自动选择，结果完全等价。
 */
public final class NearGroups {
    private NearGroups() {
    }

    /**
     * @param owners      区块键（{@link ChunkCoordinates#pack}）→ 组名；本 tick 的一致性快照
     * @param playerChunks 玩家所在区块键（已 pack）
     * @param limit       切比雪夫距离上限（区块数，含等于）
     * @param out         结果集（会被原地扩充）
     * @return out，方便链式使用
     */
    public static Set<String> collect(Map<Long, String> owners, long[] playerChunks, int limit,
                                     Set<String> out) {
        if (owners == null || owners.isEmpty() || playerChunks == null || playerChunks.length == 0
                || limit < 0) {
            return out;
        }
        long side = 2L * limit + 1;
        int scansPerPlayer = owners.size() / playerChunks.length;
        if (side <= scansPerPlayer && side * side <= scansPerPlayer) {
            // 玩家周围的格子比整张归属表还少：逐格查表
            for (long playerKey : playerChunks) {
                int px = ChunkCoordinates.x(playerKey);
                int pz = ChunkCoordinates.z(playerKey);
                long minX = Math.max(Integer.MIN_VALUE, (long) px - limit);
                long maxX = Math.min(Integer.MAX_VALUE, (long) px + limit);
                long minZ = Math.max(Integer.MIN_VALUE, (long) pz - limit);
                long maxZ = Math.min(Integer.MAX_VALUE, (long) pz + limit);
                for (long x = minX; x <= maxX; x++) {
                    for (long z = minZ; z <= maxZ; z++) {
                        String group = owners.get(ChunkCoordinates.pack((int) x, (int) z));
                        if (group != null) {
                            out.add(group);
                        }
                    }
                }
            }
            return out;
        }
        // 否则扫归属表：每个区块只算一次距离，比 limit² × 玩家更便宜
        for (Map.Entry<Long, String> e : owners.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            for (long playerKey : playerChunks) {
                if (near(playerKey, e.getKey(), limit)) {
                    out.add(e.getValue());
                    break;
                }
            }
        }
        return out;
    }

    /** 单点版本：这个区块是否在 {@code limit} 内（自测/诊断用）。 */
    public static boolean near(long a, long b, int limit) {
        long dx = Math.abs((long) ChunkCoordinates.x(a) - ChunkCoordinates.x(b));
        long dz = Math.abs((long) ChunkCoordinates.z(a) - ChunkCoordinates.z(b));
        return Math.max(dx, dz) <= limit;
    }
}
