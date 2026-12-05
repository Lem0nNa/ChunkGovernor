package chunkgroups.mixin;

import chunkgroups.GroupRuntime;
import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(LevelChunk.class)
public abstract class LoadedScheduledTicksMixin {
    @ModifyVariable(method = "unpackTicks", at = @At("HEAD"), argsOnly = true)
    private long chunkgroups$preserveFrozenDelay(long gameTime) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (chunk.getLevel() instanceof ServerLevel level
                && level.getServer() == GroupRuntime.activeServer() && level.getServer().isSameThread()) {
            return Groups.savedTickUnpackTime(level, chunk.getPos().toLong(), gameTime);
        }
        return gameTime;
    }
}
