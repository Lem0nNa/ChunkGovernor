package chunkgroups.mixin;

import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Confirms local scheduling time before vanilla processes scheduled ticks. */
@Mixin(ServerLevel.class)
public class ServerLevelTimeMixin {
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private boolean tickTime;

    @Inject(method = "tickTime",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/storage/ServerLevelData;setGameTime(J)V",
                    shift = At.Shift.AFTER))
    private void chunkgroups$afterSetGameTime(CallbackInfo ci) {
        Groups.onDimensionTimeConfirmed((ServerLevel) (Object) this);
    }

    // Derived dimensions read the time advanced by the Overworld.
    // Vanilla calls tickTime only when the world is running, including single steps.
    @Inject(method = "tickTime", at = @At("RETURN"))
    private void chunkgroups$confirmSharedTime(CallbackInfo ci) {
        if (!tickTime) {
            Groups.onDimensionTimeConfirmed((ServerLevel) (Object) this);
        }
    }
}
