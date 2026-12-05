package chunkgroups.mixin;

import chunkgroups.execution.minecraft.OffsetScheduledTickQueue;
import chunkgroups.execution.minecraft.PackedScheduledTicks;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Iterator;
import java.util.List;
import java.util.Queue;
import java.util.Set;

@Mixin(LevelChunkTicks.class)
public abstract class ParkedLevelChunkTicksMixin<T> {
    @Shadow @Final @Mutable private Queue<ScheduledTick<T>> tickQueue;
    @Shadow @Final private Set<ScheduledTick<?>> ticksPerPosition;

    @Inject(method = "<init>(Ljava/util/List;)V", at = @At("RETURN"))
    private void chunkgroups$restoreParked(List<SavedTick<T>> saved, CallbackInfo ci) {
        List<ScheduledTick<T>> parked = PackedScheduledTicks.parkedOf(saved);
        if (!parked.isEmpty()) {
            var queue = new OffsetScheduledTickQueue<>(tickQueue);
            for (var tick : parked) {
                if (ticksPerPosition.add(tick)) {
                    queue.park(tick);
                }
            }
            tickQueue = queue;
        }
    }

    @Redirect(method = "pack", at = @At(value = "INVOKE",
            target = "Ljava/util/Queue;iterator()Ljava/util/Iterator;"))
    private Iterator<ScheduledTick<T>> chunkgroups$packActiveOnly(Queue<ScheduledTick<T>> queue) {
        return queue instanceof OffsetScheduledTickQueue<T> shifted ? shifted.activeIterator() : queue.iterator();
    }

    @Redirect(method = "getAll", at = @At(value = "INVOKE",
            target = "Ljava/util/Queue;stream()Ljava/util/stream/Stream;"))
    private java.util.stream.Stream<ScheduledTick<T>> chunkgroups$streamActiveOnly(Queue<ScheduledTick<T>> queue) {
        return queue instanceof OffsetScheduledTickQueue<T> shifted
                ? java.util.stream.StreamSupport.stream(
                        java.util.Spliterators.spliteratorUnknownSize(shifted.activeIterator(), 0), false)
                : queue.stream();
    }

    @Inject(method = "pack", at = @At("RETURN"), cancellable = true)
    private void chunkgroups$captureParked(long gameTime, CallbackInfoReturnable<List<SavedTick<T>>> cir) {
        var parked = chunkgroups$snapshot(tickQueue);
        if (!parked.isEmpty()) {
            cir.setReturnValue(new PackedScheduledTicks<>(cir.getReturnValue(), parked));
        }
    }

    @Unique
    private static <T> List<ScheduledTick<T>> chunkgroups$snapshot(Queue<ScheduledTick<T>> queue) {
        return queue instanceof OffsetScheduledTickQueue<T> shifted ? shifted.parkedSnapshot() : List.of();
    }
}
