package chunkgroups.mixin;

import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 维度实例卸载：只发布一次 F06DimensionLevelUnloaded，不消耗 sequence。 */
@Mixin(ServerLevel.class)
public class ServerLevelUnloadMixin {

    @Inject(method = "close", at = @At("HEAD"))
    private void chunkgroups$beforeClose(CallbackInfo ci) {
        Groups.onDimensionLevelUnloaded((ServerLevel) (Object) this);
    }
}
