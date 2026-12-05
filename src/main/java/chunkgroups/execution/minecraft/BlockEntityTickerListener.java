package chunkgroups.execution.minecraft;

import net.minecraft.world.level.block.entity.TickingBlockEntity;
import java.util.function.BiConsumer;

/** Observes native registrations during accelerated block entity phases. */
public interface BlockEntityTickerListener {
    void chunkgroups$setTickerListener(BiConsumer<TickingBlockEntity, Boolean> listener);
}
