package chunkgroups.core;

import java.util.Objects;
import java.util.UUID;

/**
 * 单个 {@code ServerLevel} 实例的运行期身份。
 *
 * <p>维度键 {@code ResourceKey<Level>} 只表示“哪个维度”；同一维度被卸载再加载
 * 会得到新的 {@code ServerLevel} 对象。F06 事件必须携带这个实例 UUID，
 * 不能长期持有 {@code ServerLevel}。
 *
 * @param value 实例 UUID
 */
public record LevelInstanceId(UUID value) {
    public LevelInstanceId {
        Objects.requireNonNull(value, "value");
    }
}
