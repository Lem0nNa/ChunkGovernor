package chunkgroups.f06;

import java.util.Objects;
import java.util.UUID;

/** F06 Runtime 启动；只保存运行期 UUID，不保存 MinecraftServer。 */
public record F06RuntimeStarted(UUID runtimeInstanceId, int serverTick) {
    public F06RuntimeStarted {
        Objects.requireNonNull(runtimeInstanceId, "runtimeInstanceId");
    }
}
