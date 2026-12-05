package chunkgroups.mixin;

import chunkgroups.execution.minecraft.EntityTickListListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiConsumer;

@Mixin(EntityTickList.class)
public abstract class EntityTickListMixin implements EntityTickListListener {
    @Unique private BiConsumer<Entity, Boolean> chunkgroups$tickListListener;

    @Override
    public void chunkgroups$setTickListListener(BiConsumer<Entity, Boolean> listener) {
        chunkgroups$tickListListener = listener;
    }

    @Inject(method = "add", at = @At("RETURN"))
    private void chunkgroups$afterAdd(Entity entity, CallbackInfo ci) {
        if (chunkgroups$tickListListener != null) {
            chunkgroups$tickListListener.accept(entity, true);
        }
    }

    @Inject(method = "remove", at = @At("RETURN"))
    private void chunkgroups$afterRemove(Entity entity, CallbackInfo ci) {
        if (chunkgroups$tickListListener != null) {
            chunkgroups$tickListListener.accept(entity, false);
        }
    }
}
