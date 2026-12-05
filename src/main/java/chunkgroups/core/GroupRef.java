package chunkgroups.core;

import java.util.Objects;
import java.util.UUID;

/**
 * F06 事件里对逻辑组的轻量引用。
 *
 * <p>UUID 是身份，name 只用于显示/诊断。事件不能长期持有 {@code ChunkGroup}
 * 或 {@code ServerLevel}；需要组名时复制为不可变字符串。
 *
 * @param groupRuntimeId 逻辑组运行期 UUID
 * @param groupName 事件发生时的显示名
 */
public record GroupRef(UUID groupRuntimeId, String groupName) {
    public GroupRef {
        Objects.requireNonNull(groupRuntimeId, "groupRuntimeId");
        Objects.requireNonNull(groupName, "groupName");
    }

    public static GroupRef of(GroupRuntimeId id, String groupName) {
        Objects.requireNonNull(id, "id");
        return new GroupRef(id.value(), groupName);
    }

    public static GroupRef of(GroupRuntimeId id, GroupKey key) {
        Objects.requireNonNull(key, "key");
        return of(id, key.canonicalName());
    }
}
