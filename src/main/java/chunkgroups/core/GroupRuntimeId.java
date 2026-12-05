package chunkgroups.core;

import java.util.Objects;
import java.util.UUID;

/**
 * 逻辑组的运行期身份。
 *
 * <p>同一个逻辑组在 reload 前后可以对应不同的 {@code ChunkGroup} Java 对象，
 * 但必须保持同一个 {@code GroupRuntimeId}。它不是持久化字段，不写入
 * {@code chunkgroups.json}；服务器重启后重新生成。
 *
 * @param value 该运行期组的唯一 UUID
 */
public record GroupRuntimeId(UUID value) {
    public GroupRuntimeId {
        Objects.requireNonNull(value, "value");
    }
}
