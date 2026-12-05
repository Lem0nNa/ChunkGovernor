package chunkgroups.mixin;

import chunkgroups.GroupRuntime;
import chunkgroups.ext.Metrics;
import chunkgroups.ext.TickThread;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 只负责"本 tick 注册了多少个 ticker"这一个分母（{@code /cg diag} 的 {@code beList}）。
 *
 * <p>1.0.4 起方块实体的耗时由 {@code BlockEntityCostMixin} 逐个 ticker 精确计时，
 * 这里不再对整段 {@code tickBlockEntities} 掐表——那套整段计时是"按数量分摊"的近似，
 * 已经连同估算系统一起删掉了。
 */
@Mixin(Level.class)
public class CostLevelMixin {

    @Shadow
    @Final
    protected List<TickingBlockEntity> blockEntityTickers;

    @Inject(method = "tickBlockEntities", at = @At("HEAD"))
    private void chunkgroups$blockEntityStart(CallbackInfo ci) {
        if (!TickThread.BLOCK_ENTITY.allows(GroupRuntime.activeServer())) {
            return;
        }
        int n = blockEntityTickers.size();
        Metrics.beListSize = n;
        if (n > Metrics.beListSizeMax) {
            Metrics.beListSizeMax = n;
        }
    }
}
