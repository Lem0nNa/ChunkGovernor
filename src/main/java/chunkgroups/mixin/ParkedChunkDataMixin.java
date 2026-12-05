package chunkgroups.mixin;

import chunkgroups.GroupMod;
import chunkgroups.execution.minecraft.PackedScheduledTicks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess.PackedTicks;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(SerializableChunkData.class)
public abstract class ParkedChunkDataMixin {
    @Unique private static final String chunkgroups$BLOCKS = "chunkgovernor:parked_block_ticks";
    @Unique private static final String chunkgroups$FLUIDS = "chunkgovernor:parked_fluid_ticks";
    @Unique private static final Codec<List<ScheduledTick<Block>>> chunkgroups$BLOCK_CODEC =
            PackedScheduledTicks.codec(BuiltInRegistries.BLOCK.byNameCodec());
    @Unique private static final Codec<List<ScheduledTick<Fluid>>> chunkgroups$FLUID_CODEC =
            PackedScheduledTicks.codec(BuiltInRegistries.FLUID.byNameCodec());

    @Inject(method = "saveTicks", at = @At("TAIL"))
    private static void chunkgroups$writeParked(CompoundTag tag, PackedTicks packed, CallbackInfo ci) {
        chunkgroups$write(tag, chunkgroups$BLOCKS, chunkgroups$BLOCK_CODEC, packed.blocks());
        chunkgroups$write(tag, chunkgroups$FLUIDS, chunkgroups$FLUID_CODEC, packed.fluids());
    }

    @WrapOperation(method = "parse", at = @At(value = "NEW",
            target = "(Ljava/util/List;Ljava/util/List;)Lnet/minecraft/world/level/chunk/ChunkAccess$PackedTicks;"))
    private static PackedTicks chunkgroups$readParked(List<SavedTick<Block>> blocks, List<SavedTick<Fluid>> fluids,
                                                     Operation<PackedTicks> original, LevelHeightAccessor height,
                                                     PalettedContainerFactory factory, CompoundTag tag) {
        ChunkPos chunk = new ChunkPos(tag.getIntOr("xPos", 0), tag.getIntOr("zPos", 0));
        return original.call(chunkgroups$read(tag, chunkgroups$BLOCKS, chunkgroups$BLOCK_CODEC, blocks, chunk),
                chunkgroups$read(tag, chunkgroups$FLUIDS, chunkgroups$FLUID_CODEC, fluids, chunk));
    }

    @Unique
    private static <T> void chunkgroups$write(CompoundTag tag, String key, Codec<List<ScheduledTick<T>>> codec,
                                            List<SavedTick<T>> active) {
        var parked = PackedScheduledTicks.parkedOf(active);
        if (!parked.isEmpty()) {
            tag.store(key, codec, parked);
        }
    }

    @Unique
    private static <T> List<SavedTick<T>> chunkgroups$read(CompoundTag tag, String key,
                                                          Codec<List<ScheduledTick<T>>> codec,
                                                          List<SavedTick<T>> active, ChunkPos chunk) {
        if (!tag.contains(key)) {
            return active;
        }
        var decoded = tag.read(key, codec);
        if (decoded.isEmpty()) {
            GroupMod.LOG.warn("Cannot decode {} for chunk {}", key, chunk);
            return active;
        }
        var parked = decoded.get().stream()
                .filter(tick -> ChunkPos.asLong(tick.pos()) == chunk.toLong()).toList();
        return new PackedScheduledTicks<>(active, parked);
    }
}
