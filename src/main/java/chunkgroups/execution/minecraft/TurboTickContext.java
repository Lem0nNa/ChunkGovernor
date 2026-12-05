package chunkgroups.execution.minecraft;

import chunkgroups.mixin.LevelTicksAccessor;
import chunkgroups.mixin.TurboServerLevelInvoker;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelTicks;

import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntConsumer;

/** Advances a group's scheduling clock one round at a time on the server thread. */
public final class TurboTickContext {
    private static final int MAX_SCHEDULED_TICKS = 65_536;
    private static final ThreadLocal<TurboTickContext> CURRENT = new ThreadLocal<>();

    private final ServerLevel level;
    private final Set<Long> chunks = new HashSet<>();
    private final Map<UUID, TurboTickContext> entityPasses;
    private final Set<UUID> entitiesTicked = new HashSet<>();
    private int round;

    private TurboTickContext(ServerLevel level, List<LevelChunk> loaded, Map<UUID, TurboTickContext> entityPasses) {
        this.level = level;
        this.entityPasses = entityPasses;
        for (LevelChunk chunk : loaded) {
            chunks.add(chunk.getPos().toLong());
        }
    }

    public static boolean excludes(ServerLevel level, long chunk) {
        TurboTickContext context = CURRENT.get();
        return context != null && context.level == level && !context.chunks.contains(chunk);
    }

    public static int schedulingOffset(ServerLevel level, long chunk) {
        TurboTickContext context = CURRENT.get();
        return context != null && context.level == level && context.chunks.contains(chunk)
                ? context.round : 0;
    }

    public static boolean canTickEntity(ServerLevel level, Entity entity) {
        TurboTickContext context = CURRENT.get();
        if (context == null) {
            return true;
        }
        if (context.level != level || !context.chunks.contains(entity.chunkPosition().toLong())) {
            return false;
        }
        UUID id = entity.getUUID();
        TurboTickContext priorPass = context.entityPasses.putIfAbsent(id, context);
        return (priorPass == null || priorPass == context) && context.entitiesTicked.add(id);
    }

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST", justification = "Required Fabric mixin interface")
    static void run(ServerLevel level, List<LevelChunk> loaded, int rounds,
                    Map<UUID, TurboTickContext> entityPasses, IntConsumer simulate) {
        TurboTickContext context = new TurboTickContext(level, loaded, entityPasses);
        TurboServerLevelInvoker vanilla = (TurboServerLevelInvoker) level;
        long worldTime = level.getGameTime();
        CURRENT.set(context);
        try {
            for (int round = 1; round <= rounds; round++) {
                context.round = round;
                context.entitiesTicked.clear();
                long time = Math.addExact(worldTime, round);
                level.getBlockTicks().tick(time, MAX_SCHEDULED_TICKS, vanilla::chunkgroups$tickBlock);
                level.getFluidTicks().tick(time, MAX_SCHEDULED_TICKS, vanilla::chunkgroups$tickFluid);
                simulate.accept(round);
            }
        } finally {
            CURRENT.remove();
            // Vanilla supplies the final round at worldTime + 1. Keep remaining delays
            // in world coordinates so membership changes and saves need no second clock.
            for (LevelChunk chunk : loaded) {
                long key = chunk.getPos().toLong();
                boolean block = rebase(level.getBlockTicks(), key, context.round);
                boolean fluid = rebase(level.getFluidTicks(), key, context.round);
                if (block || fluid) {
                    chunk.markUnsaved();
                }
            }
        }
    }

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST", justification = "Required Fabric mixin interface")
    static void runBlockEvents(ServerLevel level) {
        ((TurboServerLevelInvoker) level).chunkgroups$runBlockEvents();
    }

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST", justification = "Required Fabric mixin interface")
    private static boolean rebase(LevelTicks<?> ticks, long key, int elapsed) {
        LevelTicksAccessor index = (LevelTicksAccessor) (Object) ticks;
        var container = index.chunkgroups$allContainers().get(key);
        if (container == null || container.peek() == null) {
            return false;
        }
        var queue = ScheduledShiftService.wrap(container);
        queue.rebase(Math.subtractExact(queue.offset(), elapsed));
        index.chunkgroups$nextTickForContainer().put(key, queue.element().triggerTick());
        return true;
    }
}
