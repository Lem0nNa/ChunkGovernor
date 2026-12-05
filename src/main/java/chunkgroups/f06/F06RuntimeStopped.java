package chunkgroups.f06;

import java.util.Objects;
import java.util.UUID;

/** F06 Runtime 停止；先于 activeServer 清空发布。 */
public record F06RuntimeStopped(UUID runtimeInstanceId, int serverTick, String reason) {
    public F06RuntimeStopped {
        Objects.requireNonNull(runtimeInstanceId, "runtimeInstanceId");
        Objects.requireNonNull(reason, "reason");
    }
}
