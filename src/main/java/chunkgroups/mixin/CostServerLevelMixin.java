package chunkgroups.mixin;

import chunkgroups.Groups;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.ExtRuntime;
import chunkgroups.ext.TickThread;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;

/** Times each successful entity tick using invocation-local state. */
@Mixin(ServerLevel.class)
public class CostServerLevelMixin {
    @WrapMethod(method = "tickNonPassenger")
    private void chunkgroups$timeEntity(Entity entity, Operation<Void> original) {
        ServerLevel level = (ServerLevel) (Object) this;
        if (!TickThread.ENTITY.allows(level.getServer()) || !CostMeter.INSTANCE.samplingThisTick()) {
            original.call(entity);
            return;
        }
        String dim = Groups.dim(level);
        long key = ChunkPos.asLong(entity.blockPosition());
        if (Groups.isGated(dim, key) && !chunkgroups$hasPlayerInTree(entity)) {
            original.call(entity);
            return;
        }
        boolean owned = ExtRuntime.ownerOf(dim, key) != null;
        long start = System.nanoTime();
        original.call(entity);
        long nanos = System.nanoTime() - start;
        if (owned) {
            CostMeter.INSTANCE.addEntity(dim, key, nanos);
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private static boolean chunkgroups$hasPlayerInTree(Entity entity) {
        if (entity instanceof net.minecraft.world.entity.player.Player) {
            return true;
        }
        for (Entity passenger : entity.getIndirectPassengers()) {
            if (passenger instanceof net.minecraft.world.entity.player.Player) {
                return true;
            }
        }
        return false;
    }
}
