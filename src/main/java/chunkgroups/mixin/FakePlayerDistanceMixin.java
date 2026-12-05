package chunkgroups.mixin;

import chunkgroups.execution.minecraft.FakePlayers;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 假人不应进入玩家的区块记账（{@code playersPerChunk}）：
 * 加了票据会漏加载到隔壁组，加了记账又会让 remove 路径依赖它。
 * 这里 add / remove 两个入口都跳过（remove 必须 cancellable，否则移动时会 NPE）。
 */
@Mixin(DistanceManager.class)
public class FakePlayerDistanceMixin {

    @Inject(method = "addPlayer", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$skipAdd(SectionPos section, ServerPlayer player, CallbackInfo ci) {
        if (FakePlayers.isFake(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "removePlayer", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$skipRemove(SectionPos section, ServerPlayer player, CallbackInfo ci) {
        if (FakePlayers.isFake(player)) {
            ci.cancel();
        }
    }
}