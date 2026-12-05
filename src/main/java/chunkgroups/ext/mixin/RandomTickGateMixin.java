package chunkgroups.ext.mixin;

import chunkgroups.Groups;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.CostTiming;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.ext.GroupChunkIndex;
import chunkgroups.ext.Metrics;
import chunkgroups.ext.TickThread;
import chunkgroups.ext.RandomTickControl;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 随机刻门控（1.21.11：{@code ServerLevel.tickChunk(LevelChunk,int)} 一次 = 一轮随机刻 + 降水/冰霜）。
 *
 * <ul>
 *   <li>n = 0 → cancel（整轮跳过；降水/冰霜也停）</li>
 *   <li>n &gt; 1 → 补跑 n-1 次（有重入保护，避免 mixin 递归放大）</li>
 * </ul>
 *
 * <p>与旧 TurboService 的分工：随机刻控制开启时，TurboService 不再补跑 tickChunk；
 * 控制关闭（mode=off）时本 mixin 只计时、不门控，旧行为完全保留。
 */
@Mixin(ServerLevel.class)
public class RandomTickGateMixin {
    /** 补跑时的重入保护（服务端单线程即可）。 */
    private static boolean chunkgroups$inExtra;

    @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
    private void chunkgroups$randomTickGate(LevelChunk chunk, int tickSpeed, CallbackInfo ci) {
        ServerLevel level = (ServerLevel) (Object) this;
        if (!TickThread.RANDOM.allows(level.getServer())) {
            return;
        }
        try {
            if (chunkgroups$inExtra) {
                return;
            }
            CostTiming.randomStart = 0;
            String dim = Groups.dim(level);
            GroupChunkIndex index = ExtRuntime.index();
            if (index == null) {
                return;
            }
            long key = chunk.getPos().toLong();
            if (index.isGated(dim, key)) {
                return;
            }
            String owner = ExtRuntime.ownerOf(dim, key);
            if (owner == null) {
                return;
            }
            Metrics.randomTickCalls++;
            boolean shouldTime = CostMeter.INSTANCE.realEnabled()
                    ? CostMeter.INSTANCE.samplingThisTick()
                    : RandomTickControl.INSTANCE.controlsRandomTicks();
            if (shouldTime) {
                CostTiming.randomStart = System.nanoTime();
            }
            if (!RandomTickControl.INSTANCE.controlsRandomTicks()) {
                return;
            }
            int n = index.randomTicksOf(owner);
            if (n <= 0) {
                Metrics.randomTickSkips++;
                CostTiming.randomStart = 0;
                ci.cancel();
                return;
            }
            if (n > 1 && tickSpeed > 0) {
                chunkgroups$inExtra = true;
                try {
                    for (int i = 1; i < n; i++) {
                        Metrics.randomTickExtra++;
                        level.tickChunk(chunk, tickSpeed);
                    }
                } finally {
                    chunkgroups$inExtra = false;
                }
            }
        } catch (RuntimeException t) {
            CostTiming.randomStart = 0;
            Metrics.error(0);
        }
    }

    @Inject(method = "tickChunk", at = @At("RETURN"))
    private void chunkgroups$randomTickTime(LevelChunk chunk, int tickSpeed, CallbackInfo ci) {
        ServerLevel level = (ServerLevel) (Object) this;
        if (!TickThread.RANDOM.allows(level.getServer())) {
            return;
        }
        try {
            if (chunkgroups$inExtra) {
                return;
            }
            if (!CostMeter.INSTANCE.realEnabled()
                    && !RandomTickControl.INSTANCE.controlsRandomTicks()) {
                return;
            }
            long start = CostTiming.randomStart;
            if (start <= 0) {
                return;
            }
            CostTiming.randomStart = 0;
            String dim = Groups.dim(level);
            ExtRuntime.addRandomCost(dim, chunk.getPos().toLong(), System.nanoTime() - start);
        } catch (RuntimeException t) {
            Metrics.error(0);
        }
    }
}
