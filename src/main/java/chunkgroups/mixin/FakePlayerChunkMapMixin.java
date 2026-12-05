package chunkgroups.mixin;

import chunkgroups.execution.minecraft.FakePlayers;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 假人不参与"玩家区块加载"：不注册玩家票据、不发送区块、不做实体跟踪。
 *
 * <p>目的：假人<b>自身不加载任何区块</b>，它脚下那个区块由"所在组的组票"负责。
 * 这样就不会出现"假人站在 A 组边缘、ring 覆盖到 B 组、把 B 组免费加载/部分 tick"的问题。
 *
 * <p>安全要点：{@code updatePlayerStatus} 与 {@code move} 都会调到
 * {@code DistanceManager.addPlayer/removePlayer}，两边都要跳过并让 remove 可取消，
 * 否则 {@code playersPerChunk} 记账缺失会在移动时 NPE。
 */
@Mixin(ChunkMap.class)
public class FakePlayerChunkMapMixin {

    @Inject(method = "updatePlayerStatus", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$skipUpdateStatus(ServerPlayer player, boolean added, CallbackInfo ci) {
        if (FakePlayers.isFake(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$skipMove(ServerPlayer player, CallbackInfo ci) {
        if (FakePlayers.isFake(player)) {
            ci.cancel();
        }
    }
}