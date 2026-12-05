package chunkgroups.execution.minecraft;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

import java.util.AbstractList;
import java.util.List;

/** Carries a separate parked snapshot beside the vanilla save list, including across async writes. */
public final class PackedScheduledTicks<T> extends AbstractList<SavedTick<T>> {
    private final List<SavedTick<T>> active;
    private final List<ScheduledTick<T>> parked;

    public PackedScheduledTicks(List<SavedTick<T>> active, List<ScheduledTick<T>> parked) {
        this.active = List.copyOf(active);
        this.parked = List.copyOf(parked);
    }

    @Override
    public SavedTick<T> get(int index) {
        return active.get(index);
    }

    @Override
    public int size() {
        return active.size();
    }

    @SuppressWarnings("unchecked") // The carrier has the same type parameter as its vanilla list.
    public static <T> List<ScheduledTick<T>> parkedOf(List<SavedTick<T>> ticks) {
        return ticks instanceof PackedScheduledTicks<?> packed
                ? (List<ScheduledTick<T>>) (List<?>) packed.parked : List.of();
    }

    public static <T> Codec<List<ScheduledTick<T>>> codec(Codec<T> typeCodec) {
        Codec<ScheduledTick<T>> entry = RecordCodecBuilder.create(builder -> builder.group(
                typeCodec.fieldOf("type").forGetter(ScheduledTick::type),
                BlockPos.CODEC.fieldOf("pos").forGetter(ScheduledTick::pos),
                Codec.LONG.fieldOf("local_deadline").forGetter(ScheduledTick::triggerTick),
                TickPriority.CODEC.fieldOf("priority").forGetter(ScheduledTick::priority),
                Codec.LONG.fieldOf("order").forGetter(ScheduledTick::subTickOrder)
        ).apply(builder, ScheduledTick::new));
        return entry.listOf();
    }
}
