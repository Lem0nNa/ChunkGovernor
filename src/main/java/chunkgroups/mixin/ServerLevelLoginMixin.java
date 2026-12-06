package chunkgroups.mixin;

import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 登录救援：{@code PrepareSpawnTask} 会调 {@code ServerLevel.waitForEntities} 等目标区块
 * 进入实体加载状态。历史上（33 方案）被组持有的区块会让这个等待永远等不到，
 * 60 秒后服务器看门狗就会判定卡死并终止服务器。
 *
 * <p>现在冻结是“31 + 100% 门控”，区块始终 ENTITY_TICKING，等待本来就能完成；
 * 这个救援留作双保险（例如将来若重新启用等级式冻结）。
 *
 * <p>这里在等待开始前先把“目标区块所属的组”强制激活（下一 tick 就 APPLY 31），
 * 等待自然完成；不需要取消等待，也不破坏状态机。
 */
@Mixin(ServerLevel.class)
public class ServerLevelLoginMixin {

    @Inject(method = "waitForEntities(Lnet/minecraft/world/level/ChunkPos;I)V", at = @At("HEAD"))
    private void chunkgroups$activateForLogin(ChunkPos pos, int max, CallbackInfo ci) {
        try {
            Groups.forceActivateAt((ServerLevel) (Object) this, pos);
        } catch (RuntimeException ignored) {
        }
    }
}
