package chunkgroups.f06;

import chunkgroups.core.LevelInstanceId;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Objects;

/** 维度实例卸载通知；不消耗 sequence，不增加 P。 */
public record F06DimensionLevelUnloaded(
        ResourceKey<Level> dimension,
        LevelInstanceId levelInstanceId,
        long lastValidSequence,
        long lastConfirmedGameTime,
        int serverTick,
        UnloadReason reason) {

    public enum UnloadReason {
        LEVEL_UNLOADED
    }

    public F06DimensionLevelUnloaded {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(levelInstanceId, "levelInstanceId");
        Objects.requireNonNull(reason, "reason");
    }
}
