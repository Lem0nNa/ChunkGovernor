package chunkgroups.f06;

import chunkgroups.core.LevelInstanceId;
import chunkgroups.logic.ChunkGroup;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次维度 tick 的 Gated 快照。
 *
 * <p>快照只按 ChunkGroup 对象身份索引；删除/替换组后旧条目不能复活。
 * 快照本身不持有 ServerLevel，只保存 levelInstanceId，用于确认时比较实例身份。
 */
public final class DimensionTickSnapshot {
    private final LevelInstanceId levelInstanceId;
    private final ResourceKey<Level> dimension;
    private final int serverTick;
    private final int generation;
    private final Map<ChunkGroup, GateTickState> entries = new IdentityHashMap<>();
    private boolean confirmed;

    public DimensionTickSnapshot(LevelInstanceId levelInstanceId, ResourceKey<Level> dimension,
                                 int serverTick, int generation) {
        this.levelInstanceId = Objects.requireNonNull(levelInstanceId, "levelInstanceId");
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.serverTick = serverTick;
        this.generation = generation;
    }

    public static DimensionTickSnapshot forLevel(ServerLevel level, LevelInstanceId id,
                                                 int serverTick, int generation) {
        return new DimensionTickSnapshot(id, level.dimension(), serverTick, generation);
    }

    public LevelInstanceId levelInstanceId() {
        return levelInstanceId;
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public int serverTick() {
        return serverTick;
    }

    public int generation() {
        return generation;
    }

    /** 没有则新建；同组重复 add 返回已有条目，避免覆盖 slotBefore。 */
    public GateTickState add(ChunkGroup group, int slotBefore) {
        Objects.requireNonNull(group, "group");
        GateTickState existing = entries.get(group);
        if (existing != null) {
            return existing;
        }
        GateTickState created = new GateTickState(group, slotBefore);
        entries.put(group, created);
        return created;
    }

    /** 复用已评估的 GateTickState，确保 snapshot 与 gateTicks 是同一对象。 */
    public GateTickState put(GateTickState state) {
        Objects.requireNonNull(state, "state");
        return entries.put(state.group(), state);
    }

    public GateTickState entry(ChunkGroup group) {
        return entries.get(group);
    }

    public GateTickState remove(ChunkGroup group) {
        return entries.remove(group);
    }

    public boolean contains(ChunkGroup group) {
        return entries.containsKey(group);
    }

    public List<GateTickState> entries() {
        return List.copyOf(new ArrayList<>(entries.values()));
    }

    public int size() {
        return entries.size();
    }

    public boolean confirmed() {
        return confirmed;
    }

    /**
     * 标记已确认；不阻止同一 server tick 的第二次实际 tickTime。
     *
     * <p>是否再次确认由调用方按 serverTick/快照代决定，而不是由这个布尔值单独裁决。
     */
    public void markConfirmed() {
        confirmed = true;
    }
}
