package chunkgroups.mixin;

import chunkgroups.execution.minecraft.BlockEntityTickerListener;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.function.BiConsumer;

@Mixin(Level.class)
public abstract class BlockEntityTickerRegistrationMixin implements BlockEntityTickerListener {
    @Shadow private boolean tickingBlockEntities;
    @Unique private BiConsumer<TickingBlockEntity, Boolean> chunkgroups$tickerListener;

    @Override
    public void chunkgroups$setTickerListener(BiConsumer<TickingBlockEntity, Boolean> listener) {
        chunkgroups$tickerListener = listener;
    }

    @Inject(method = "addBlockEntityTicker", at = @At("RETURN"))
    private void chunkgroups$afterRegistration(TickingBlockEntity ticker, CallbackInfo ci) {
        if (chunkgroups$tickerListener != null) {
            chunkgroups$tickerListener.accept(ticker, tickingBlockEntities);
        }
    }
}
