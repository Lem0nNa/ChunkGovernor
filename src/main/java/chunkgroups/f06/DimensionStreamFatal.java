package chunkgroups.f06;

import chunkgroups.core.LevelInstanceId;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Objects;

/**
 * 维度流正式终止通知。不消耗普通 sequence，也不伪造普通事件。
 */
public record DimensionStreamFatal(
        ResourceKey<Level> dimension,
        LevelInstanceId levelInstanceId,
        long lastValidSequence,
        long lastConfirmedGameTime,
        int serverTick,
        FatalReason reason) {

    public DimensionStreamFatal {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(levelInstanceId, "levelInstanceId");
        Objects.requireNonNull(reason, "reason");
    }
}
