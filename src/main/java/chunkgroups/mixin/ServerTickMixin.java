package chunkgroups.mixin;

import chunkgroups.GroupRuntime;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BooleanSupplier;

@Mixin(MinecraftServer.class)
public class ServerTickMixin {
    @Inject(method = "stopServer()V", at = @At("HEAD"))
    private void chunkgroups$beforeStop(CallbackInfo ci) {
        GroupRuntime.beforeStop((MinecraftServer) (Object) this);
    }

    @Inject(method = "stopServer()V", at = @At("TAIL"))
    private void chunkgroups$onStop(CallbackInfo ci) {
        GroupRuntime.onStop((MinecraftServer) (Object) this);
    }

    // 空服暂停会提前从 tickServer 返回，只有进入 tickChildren 才推进模组时间轴。
    @Inject(method = "tickServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;tickChildren(Ljava/util/function/BooleanSupplier;)V"))
    private void chunkgroups$onTick(BooleanSupplier shouldKeepTicking, CallbackInfo ci) {
        GroupRuntime.onTick((MinecraftServer) (Object) this);
    }

    /**
     * tick 末尾的收敛：此时引擎已经跑完本 tick 的等级计算，
     * 运行组里没停在 31 的区块在这里一次性钉回 31（不会再被同一 tick 改回去）。
     */
    @Inject(method = "tickServer", at = @At("TAIL"))
    private void chunkgroups$afterTick(BooleanSupplier shouldKeepTicking, CallbackInfo ci) {
        GroupRuntime.afterTick((MinecraftServer) (Object) this);
    }
}
