package chunkgroups.mixin;

import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.Queue;

@Mixin(LevelChunkTicks.class)
public interface LevelChunkTickQueueAccessor<T> {
    @Accessor("tickQueue")
    Queue<ScheduledTick<T>> chunkgroups$tickQueue();

    @Accessor("pendingTicks")
    List<SavedTick<T>> chunkgroups$pendingTicks();

    @Mutable
    @Accessor("tickQueue")
    void chunkgroups$setTickQueue(Queue<ScheduledTick<T>> queue);
}
