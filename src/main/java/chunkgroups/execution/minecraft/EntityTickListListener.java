package chunkgroups.execution.minecraft;

import net.minecraft.world.entity.Entity;

import java.util.function.BiConsumer;

/** Observes changes in the vanilla list while CG is processing extra rounds. */
public interface EntityTickListListener {
    void chunkgroups$setTickListListener(BiConsumer<Entity, Boolean> listener);
}
