package chunkgroups.execution.minecraft;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Restores existing sleepers before the ticker roster is first captured at accelerated speed. */
final class LithiumHopperWakeup {
    private static final MethodHandle WAKE = findWakeMethod();

    private Set<LevelChunk> previous = new HashSet<>();
    private Set<LevelChunk> current = new HashSet<>();

    private static MethodHandle findWakeMethod() {
        if (!FabricLoader.getInstance().isModLoaded("lithium")) {
            return null;
        }
        try {
            return MethodHandles.publicLookup().findVirtual(HopperBlockEntity.class, "wakeUpNow",
                    MethodType.methodType(void.class));
        } catch (NoSuchMethodException | IllegalAccessException absent) {
            return null;
        }
    }

    void prepare(List<LevelChunk> chunks) {
        if (WAKE == null) {
            return;
        }
        for (LevelChunk chunk : chunks) {
            if (current.add(chunk) && !previous.contains(chunk)) {
                wakeHoppers(chunk);
            }
        }
    }

    private static void wakeHoppers(LevelChunk chunk) {
        for (BlockEntity entity : chunk.getBlockEntities().values()) {
            if (entity instanceof HopperBlockEntity hopper && !hopper.isRemoved()) {
                try {
                    WAKE.invokeExact(hopper);
                } catch (RuntimeException | Error failure) {
                    throw failure;
                } catch (Throwable failure) {
                    throw new IllegalStateException("could not restore a Lithium hopper ticker", failure);
                }
            }
        }
    }

    void finish() {
        Set<LevelChunk> reusable = previous;
        previous = current;
        current = reusable;
        current.clear();
    }
}
