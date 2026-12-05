package chunkgroups.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ServerLevel.class)
public interface TurboServerLevelInvoker {
    @Accessor("entityTickList")
    EntityTickList chunkgroups$entityTickList();

    @Invoker("tickBlock")
    void chunkgroups$tickBlock(BlockPos pos, Block block);

    @Invoker("tickFluid")
    void chunkgroups$tickFluid(BlockPos pos, Fluid fluid);

    @Invoker("runBlockEvents")
    void chunkgroups$runBlockEvents();
}
