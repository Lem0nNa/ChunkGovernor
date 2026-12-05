package chunkgroups.ext;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * 计划刻成本的唯一记账入口：只统计 consumer 的实际执行时间。
 *
 * <p>维度、区块键、组归属都在 consumer 执行<b>之前</b>捕获。consumer 执行期间
 * 即使归属表发生变化，本次执行仍按进入时的归属记账，不会漏记或改记到别的区块。
 *
 * <p>计时用局部变量，consumer 抛异常时直接向上抛出：不写成本、不保留任何
 * 跨事件的计时状态。
 */
public final class ScheduledCostRecorder {

    private ScheduledCostRecorder() {
    }

    public static <T> void record(BiConsumer<BlockPos, T> consumer, BlockPos pos, T type) {
        record(consumer, pos, type, System::nanoTime);
    }

    static <T> void record(BiConsumer<BlockPos, T> consumer, BlockPos pos, T type, LongSupplier nanoTime) {
        String dim = ExtRuntime.dim();
        long key = pos == null ? Long.MIN_VALUE : ChunkPos.asLong(pos);
        boolean owned = dim != null && pos != null && ExtRuntime.ownerOf(dim, key) != null;
        long start = nanoTime.getAsLong();
        consumer.accept(pos, type);
        long nanos = nanoTime.getAsLong() - start;
        Metrics.schedCalls++;
        if (!owned || nanos <= 0) {
            return;
        }
        Metrics.schedMetered++;
        CostMeter.INSTANCE.addScheduled(dim, key, nanos);
    }
}
