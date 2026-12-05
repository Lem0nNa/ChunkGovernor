package chunkgroups.mixin;

import chunkgroups.Groups;
import chunkgroups.execution.minecraft.TurboTickContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * SPEED_GATE 的 tick 门控：只在本 tick 跳过 tick，绝不改加载等级。
 * 所有判断都带维度，不会串到别的维度同坐标区块。
 *
 * <ul>
 *   <li>{@code shouldTickBlocksAt(long)}：计划刻 + 方块实体；</li>
 *   <li>{@code tickChunk}：随机刻 / 降水；</li>
 *   <li>{@code tickNonPassenger} / {@code tickPassenger}：实体（玩家永远照常 tick）；</li>
 *   <li>{@code blockEvent}：活塞等方块事件先扣下，门打开补发。</li>
 * </ul>
 */
@Mixin(ServerLevel.class)
public class ServerLevelGateMixin {

    @org.spongepowered.asm.mixin.Unique
    private boolean chunkgroups$onServerThread() {
        net.minecraft.server.MinecraftServer server = ((ServerLevel) (Object) this).getServer();
        return server != null && server.isSameThread();
    }

    private String chunkgroups$dim() {
        return Groups.dim((ServerLevel) (Object) this);
    }

    @Inject(method = "shouldTickBlocksAt(J)Z", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$gateScheduledAndBlockEntities(long chunkPos, CallbackInfoReturnable<Boolean> cir) {
        if (chunkgroups$onServerThread() && Groups.isGated(chunkgroups$dim(), chunkPos)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "isPositionTickingWithEntitiesLoaded(J)Z", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$limitTurboScheduledTicks(long chunk, CallbackInfoReturnable<Boolean> result) {
        if (TurboTickContext.excludes((ServerLevel) (Object) this, chunk)) {
            result.setReturnValue(false);
        }
    }

    @Redirect(method = "runBlockEvents",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;shouldTickBlocksAt(Lnet/minecraft/core/BlockPos;)Z"))
    private boolean chunkgroups$limitTurboBlockEvents(ServerLevel level, BlockPos pos) {
        return !TurboTickContext.excludes(level, ChunkPos.asLong(pos))
                && level.shouldTickBlocksAt(pos);
    }

    @Inject(method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$gateRandomTicks(LevelChunk chunk, int tickSpeed, CallbackInfo ci) {
        if (chunkgroups$onServerThread() && Groups.isGated(chunkgroups$dim(), chunk.getPos().toLong())) {
            ci.cancel();
        }
    }

    @Inject(method = "tickNonPassenger(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$gateEntity(Entity entity, CallbackInfo ci) {
        if (chunkgroups$onServerThread() && (chunkgroups$shouldGateEntity(entity)
                || !TurboTickContext.canTickEntity((ServerLevel) (Object) this, entity))) {
            ci.cancel();
        }
    }

    @Inject(method = "tickPassenger(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true)
    private void chunkgroups$gatePassenger(Entity vehicle, Entity passenger, CallbackInfo ci) {
        if (chunkgroups$onServerThread() && (chunkgroups$shouldGateEntity(passenger)
                || !TurboTickContext.canTickEntity((ServerLevel) (Object) this, passenger))) {
            ci.cancel();
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private boolean chunkgroups$shouldGateEntity(Entity entity) {
        if (entity instanceof Player || !Groups.isGated(chunkgroups$dim(), entity.chunkPosition().toLong())) {
            return false;
        }
        for (Entity passenger : entity.getIndirectPassengers()) {
            if (passenger instanceof Player) {
                return false;
            }
        }
        return true;
    }

    @Inject(method = "blockEvent(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;II)V",
            at = @At("HEAD"), cancellable = true)
    private void chunkgroups$deferBlockEvent(BlockPos pos, Block block, int p1, int p2, CallbackInfo ci) {
        if (chunkgroups$onServerThread() && Groups.deferBlockEvent(chunkgroups$dim(), pos, block, p1, p2)) {
            ci.cancel();
        }
    }
}
