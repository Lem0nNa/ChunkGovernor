package chunkgroups.execution.minecraft;

import chunkgroups.TestBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeferredBlockEventsPersistenceTest {
    static {
        TestBootstrap.ensure();
    }

    @Test
    void queueDoesNotDropEventsWhenItExceedsTheOld4096EntryLimit() {
        DimStore dims = new DimStore();
        String dimension = "minecraft:overworld";
        DeferredBlockEvents source = new DeferredBlockEvents(new LevelRegistry(), dims);
        for (int i = 0; i < 4097; i++) {
            BlockPos pos = new BlockPos(i * 16, 64, 0);
            dims.gated(dimension).add(new ChunkPos(pos).toLong());
            assertTrue(source.defer(dimension, pos, Blocks.STONE, i, 0));
        }
        assertEquals(4097, source.depth());
        assertEquals(4097, source.save().size());
    }

    @Test
    void queuedEventsRoundTripInInsertionOrderWithRegistryIds() {
        DimStore dims = new DimStore();
        String dimension = "minecraft:overworld";
        BlockPos first = new BlockPos(1, 64, 2);
        BlockPos second = new BlockPos(17, 70, 2);
        dims.gated(dimension).add(new ChunkPos(first).toLong());
        dims.gated(dimension).add(new ChunkPos(second).toLong());

        DeferredBlockEvents source = new DeferredBlockEvents(new LevelRegistry(), dims);
        assertTrue(source.defer(dimension, first, Blocks.STONE, 3, 4));
        assertTrue(source.defer(dimension, second, Blocks.PISTON, 5, 6));

        var saved = source.save();
        DeferredBlockEvents restored = new DeferredBlockEvents(new LevelRegistry(), new DimStore());
        restored.load(saved);

        assertEquals(2, restored.depth());
        assertEquals(saved, restored.save());
    }
}
