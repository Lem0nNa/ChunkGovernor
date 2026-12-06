package chunkgroups.mixin;

import chunkgroups.Groups;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applies after Lithium has added the optional sleeping method to the vanilla hopper. */
@Mixin(value = HopperBlockEntity.class, priority = 900)
public abstract class LithiumHopperSleepMixin {
    @Inject(method = "lithium$startSleeping()Z", at = @At("HEAD"),
            remap = false, require = 0, cancellable = true)
    private void chunkgroups$keepAcceleratedHopperAwake(CallbackInfoReturnable<Boolean> cir) {
        HopperBlockEntity hopper = (HopperBlockEntity) (Object) this;
        if (!(hopper.getLevel() instanceof ServerLevel level) || !level.getServer().isSameThread()) {
            return;
        }
        BlockPos pos = hopper.getBlockPos();
        String owner = ExtRuntime.ownerOf(Groups.dim(level), pos.getX() >> 4, pos.getZ() >> 4);
        ChunkGroup group = owner == null ? null : Groups.get(owner);
        if (group != null && GroupPolicy.turboExtraPasses(group.state, group.runtime.active,
                group.runtime.holding, group.speedPercent) > 0) {
            cir.setReturnValue(false);
        }
    }
}
