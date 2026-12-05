package chunkgroups.mixin;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.DistanceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;

/** 调度器成员访问：拿 ChunkHolder / 触发等级重算（1.21.11 起两个 tracker 是包私有，不再暴露）。 */
@Mixin(DistanceManager.class)
public interface DistanceManagerAccessor {

    @Invoker("getChunk")
    ChunkHolder chunkgroups$getChunk(long node);

    @Invoker("updateChunkScheduling")
    ChunkHolder chunkgroups$updateScheduling(long node, int level, ChunkHolder chunk, int oldLevel);

    @Accessor("chunksToUpdateFutures")
    Set<ChunkHolder> chunkgroups$chunksToUpdateFutures();
}