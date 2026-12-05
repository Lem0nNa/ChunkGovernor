package chunkgroups.ext;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * {@code LevelChunkTicks} 容器 ↔ ChunkPos 的身份表。
 *
 * <p>容器本身不带坐标，但 {@code LevelTicks.addContainer/removeContainer} 会带，
 * 所以在那两个点登记；{@code drainFromCurrentContainer} 时查表即可按区块计时。
 *
 * <p>按 {@code LevelTicks} 实例分组：block ticks 与 fluid ticks 是两个 LevelTicks，
 * 同一区块的两个容器互不覆盖；卸载某一类容器时也只删该类映射。
 *
 * <p>用 IdentityHashMap：容器对象按引用唯一，且不参与 equals/hashCode 语义。
 */
public final class ScheduledCostIndex {
    private static final Map<Object, Map<Object, Long>> BY_OWNER = new IdentityHashMap<>();
    private static final Map<Object, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Object>> BY_CHUNK =
            new IdentityHashMap<>();

    private ScheduledCostIndex() {
    }

    public static void put(Object owner, Object container, long chunkKey) {
        if (owner == null || container == null) {
            return;
        }
        Map<Object, Long> map = BY_OWNER.computeIfAbsent(owner, k -> new IdentityHashMap<>());
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Object> rev =
                BY_CHUNK.computeIfAbsent(owner, k -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        Object old = rev.put(chunkKey, container);
        if (old != null && old != container) {
            map.remove(old);
        }
        map.put(container, chunkKey);
    }

    public static void removeChunk(Object owner, long chunkKey) {
        Map<Object, Long> map = BY_OWNER.get(owner);
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Object> rev = BY_CHUNK.get(owner);
        if (map == null) {
            return;
        }
        Object container = rev == null ? null : rev.remove(chunkKey);
        if (container != null) {
            map.remove(container);
        }
        if (map.isEmpty()) {
            BY_OWNER.remove(owner);
            BY_CHUNK.remove(owner);
        }
    }

    public static void removeOwner(Object owner) {
        if (owner != null) {
            BY_OWNER.remove(owner);
            BY_CHUNK.remove(owner);
        }
    }

    public static long chunkOf(Object owner, Object container) {
        Map<Object, Long> map = owner == null ? null : BY_OWNER.get(owner);
        Long v = map == null || container == null ? null : map.get(container);
        return v == null ? Long.MIN_VALUE : v;
    }

    public static int size() {
        int n = 0;
        for (Map<Object, Long> map : BY_OWNER.values()) {
            n += map.size();
        }
        return n;
    }

    public static void clear() {
        BY_OWNER.clear();
        BY_CHUNK.clear();
    }
}