package chunkgroups.mixin;

import chunkgroups.GroupRuntime;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.Metrics;
import chunkgroups.ext.TickThread;
import chunkgroups.ext.ScheduledCostRecorder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.function.BiConsumer;

/**
 * 计划刻耗时：逐个计划刻计时，按它所在的区块归属。
 *
 * <p>这是计划刻成本<b>唯一</b>的权威计量边界：{@code LevelTicks.tick} 的 consumer
 * 每执行一条计划刻，{@link ScheduledCostRecorder} 记录一条且只记录一条成本。
 *
 * <p>为什么不给整个 {@code LevelTicks.tick} 掐表：整段掐表拿到的是
 * "这一 tick 所有计划刻的收集 + 执行总时间"，只能按排队数量摊到各区块——那是估算。
 * 数一数个体直接把时间记到具体区块，才和 R/E/BE 三类的口径一致。
 *
 * <p>开销：每条被执行的计划刻多两对 {@code nanoTime}（约 94ns）。现实里每 tick
 * 真正执行掉的计划刻通常个位数到几十条，代价可以忽略；凑不满采样窗的 tick 直接不掐表。
 */
@Mixin(LevelTicks.class)
public class CostLevelTicksMixin {

    @ModifyVariable(method = "tick(JILjava/util/function/BiConsumer;)V", at = @At("HEAD"), argsOnly = true)
    @SuppressWarnings({"unchecked", "rawtypes"})
    private BiConsumer<BlockPos, Object> chunkgroups$timeEachTick(BiConsumer<BlockPos, Object> consumer) {
        var server = GroupRuntime.activeServer();
        if (consumer == null || !TickThread.SCHEDULED.allows(server) || !CostMeter.INSTANCE.meterScheduled()) {
            return consumer;
        }
        Metrics.schedWrapped++;
        return (pos, type) -> {
            if (TickThread.SCHEDULED_CALLBACK.allows(server)) {
                ScheduledCostRecorder.record(consumer, pos, type);
            } else {
                consumer.accept(pos, type);
            }
        };
    }
}
