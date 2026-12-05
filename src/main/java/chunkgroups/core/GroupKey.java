package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Objects;

/**
 * 逻辑组的稳定键：维度 + 精确名称。
 *
 * <p>{@code canonicalName} 必须与 {@code GroupStore} 的 map 键完全一致。
 * 当前 {@code GroupStore} 没有 trim、lowercase 或 Unicode normalize，
 * 因此这里也不做任何名称规范化；新增规范化会改变现有组的寻址语义。
 *
 * <p>{@code ResourceKey<Level>} 只是维度身份，不持有 {@code ServerLevel} 对象。
 * 同一个维度可以对应多个不同 {@code ServerLevel} 实例，实例身份另由
 * {@code LevelInstanceId} 表示。
 *
 * @param dimension 维度键
 * @param canonicalName GroupStore 的精确组名
 */
public record GroupKey(ResourceKey<Level> dimension, String canonicalName) {
    public GroupKey {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(canonicalName, "canonicalName");
    }

    /**
     * 从现有组对象构造精确 GroupKey。
     *
     * <p>维度字符串无法解析时抛出 IllegalArgumentException，不静默改写成别的维度。
     */
    public static GroupKey of(ChunkGroup group) {
        Objects.requireNonNull(group, "group");
        return of(group, group.name);
    }

    /**
     * 用调用方给出的精确 store 键构造 GroupKey。
     *
     * <p>用于 reload：配置解析时 map 键才是权威 canonicalName，不能因为
     * {@code ChunkGroup.name} 暂时不一致就改写键。
     */
    public static GroupKey of(ChunkGroup group, String canonicalName) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(canonicalName, "canonicalName");
        Identifier id = Identifier.tryParse(group.dimension);
        if (id == null) {
            throw new IllegalArgumentException("invalid group dimension: " + group.dimension);
        }
        return new GroupKey(ResourceKey.create(Registries.DIMENSION, id), canonicalName);
    }
}
