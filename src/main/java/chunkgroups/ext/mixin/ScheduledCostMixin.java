package chunkgroups.ext.mixin;

import chunkgroups.GroupRuntime;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.ScheduledCostIndex;
import chunkgroups.ext.TickThread;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 计划刻容器索引：维护 {@code LevelChunkTicks} ↔ {@code ChunkPos} 身份表。
 *
 * <p>1.21.11 起计划刻成本由 {@code CostLevelTicksMixin} 按 consumer 执行计时，
 * 本 Mixin <b>不再</b>对 {@code drainFromCurrentContainer} 计时，也不写
 * {@code CostMeter}。容器索引保留给 {@code /cg diag} 与启动/重载后的重建使用。
 *
 * <p>注意：{@code LevelTicks} 有 block ticks / fluid ticks 两个实例，都会进这里。
 */
@Mixin(LevelTicks.class)
public class ScheduledCostMixin {

    @Inject(method = "addContainer", at = @At("HEAD"))
    private void chunkgroups$addContainer(ChunkPos pos, LevelChunkTicks<?> container, CallbackInfo ci) {
        if (!TickThread.INDEX.allows(GroupRuntime.activeServer()) || !CostMeter.INSTANCE.realEnabled()) {
            return;
        }
        ScheduledCostIndex.put(this, container, pos.toLong());
    }

    @Inject(method = "removeContainer", at = @At("HEAD"))
    private void chunkgroups$removeContainer(ChunkPos pos, CallbackInfo ci) {
        if (TickThread.INDEX.allows(GroupRuntime.activeServer())) {
            ScheduledCostIndex.removeChunk(this, pos.toLong());
        }
    }
}
