package chunkgroups.mixin;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 拿区块自己的计划刻容器，用于恢复时把队列整体后移（嫁接时间轴）。 */
@Mixin(LevelChunk.class)
public interface LevelChunkTicksAccessor {

    @Accessor("blockTicks")
    LevelChunkTicks<Block> chunkgroups$blockTicks();

    @Accessor("fluidTicks")
    LevelChunkTicks<Fluid> chunkgroups$fluidTicks();
}