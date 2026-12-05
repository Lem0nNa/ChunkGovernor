package chunkgroups.ext.mixin;

import chunkgroups.GroupRuntime;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.ext.Metrics;
import chunkgroups.ext.TickThread;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

/**
 * 方块实体计时：挂在 {@code Level.tickBlockEntities()} 里<b>调用 ticker.tick() 的那一条 invoke</b> 上，
 * 而不是挂在某个具体实现类上。
 *
 * <p>为什么不能挂实现类：原实现 {@code @Mixin(targets=LevelChunk$RebindableTickingBlockEntityWrapper)}
 * 在装了 Lithium 的服务器上会彻底失效 —— Lithium 的"睡眠方块实体"优化把列表里的
 * wrapper 换成了它自己的 {@code SleepUntilTimeBlockEntityTickInvoker}
 * （见 {@code lithium.mixin.world.block_entity_ticking.sleeping.LevelChunkMixin}），
 * 于是 729 个 hopper 每个 tick 的 tick() 全部落在别的类上，钩子一次都不触发
 * （实测 beCalls≈3/tick、beList=734）。
 *
 * <p>计数口径（{@code /cg diag}）：
 * <ul>
 *   <li>{@code beCalls}：tick() 被调到次数；</li>
 *   <li>{@code beOff}：因计量开关被跳过；</li>
 *   <li>{@code beNoOwner}：该区块不属于任何组；</li>
 *   <li>{@code beTicks}：真正计入成本。三者应满足 beCalls ≈ beOff + beNoOwner + beTicks。</li>
 * </ul>
 */
@Mixin(Level.class)
public class BlockEntityCostMixin {

    @WrapOperation(
            method = "tickBlockEntities",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
    private void chunkgroups$tickBlockEntity(TickingBlockEntity ticker, Operation<Void> original) {
        if (!TickThread.BLOCK_ENTITY.allows(GroupRuntime.activeServer())) {
            original.call(ticker);
            return;
        }
        Metrics.beCalls++;
        if (!CostMeter.INSTANCE.meterBlockEntities()) {
            Metrics.beMeterOff++;
            original.call(ticker);
            return;
        }
        BlockPos pos = ticker.getPos();
        String dim = ExtRuntime.dim();
        long start = System.nanoTime();
        original.call(ticker);
        long nanos = System.nanoTime() - start;
        try {
            if (pos == null || dim == null) {
                return;
            }
            int x = pos.getX() >> 4;
            int z = pos.getZ() >> 4;
            if (ExtRuntime.ownerOf(dim, x, z) == null) {
                Metrics.beNoOwner++;
                return;
            }
            Metrics.blockEntityTicks++;
            CostMeter.INSTANCE.addBlockEntity(dim, ChunkPos.asLong(x, z), nanos);
        } catch (RuntimeException t) {
            Metrics.error(0);
        }
    }
}
