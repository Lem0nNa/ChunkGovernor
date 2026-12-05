package chunkgroups.ext.mixin;

import chunkgroups.Groups;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.ext.TickThread;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;

import java.util.function.BooleanSupplier;

/** Provides dimension context to block-entity and scheduled-tick hooks on the server thread. */
@Mixin(ServerLevel.class)
public class ServerLevelTickScopeMixin {
    @WrapMethod(method = "tick")
    private void chunkgroups$withDimension(BooleanSupplier budget, Operation<Void> original) {
        ServerLevel level = (ServerLevel) (Object) this;
        if (!TickThread.SCOPE.allows(level.getServer())) {
            original.call(budget);
            return;
        }
        String previous = ExtRuntime.currentDim;
        ExtRuntime.currentDim = Groups.dim(level);
        try {
            original.call(budget);
        } finally {
            ExtRuntime.currentDim = previous;
        }
    }
}
