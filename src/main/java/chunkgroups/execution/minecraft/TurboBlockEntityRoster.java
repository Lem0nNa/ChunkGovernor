package chunkgroups.execution.minecraft;

import chunkgroups.core.Diag;
import chunkgroups.ext.CostMeter;
import chunkgroups.mixin.LevelAccessor;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.TickingBlockEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Retains the native ticker order within each accelerated group. */
final class TurboBlockEntityRoster implements AutoCloseable {
    private static final class Entries {
        final List<TickingBlockEntity> active = new ArrayList<>();
        final Set<TickingBlockEntity> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private final ServerLevel level;
    private final LevelAccessor access;
    private final BlockEntityTickerListener listener;
    private final Map<Long, String> owners;
    private final Set<Long> targets;
    private final Map<String, Entries> groups = new HashMap<>();

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST", justification = "Required Fabric mixin interfaces")
    TurboBlockEntityRoster(ServerLevel level, Map<Long, String> owners, Set<Long> targets) {
        this.level = level;
        this.owners = owners;
        this.targets = targets;
        access = (LevelAccessor) level;
        listener = (BlockEntityTickerListener) level;
        access.chunkgroups$blockEntityTickers().forEach(ticker -> register(ticker, false));
        access.chunkgroups$pendingBlockEntityTickers().forEach(ticker -> register(ticker, true));
        listener.chunkgroups$setTickerListener(this::register);
    }

    private void register(TickingBlockEntity ticker, boolean pending) {
        var pos = ticker.getPos();
        if (pos == null || ticker.isRemoved()) {
            return;
        }
        long chunk = ChunkPos.asLong(pos);
        String group = owners.get(chunk);
        if (group != null && targets.contains(chunk)) {
            Entries entries = groups.computeIfAbsent(group, ignored -> new Entries());
            if (pending) {
                entries.pending.add(ticker);
            } else {
                entries.active.add(ticker);
            }
        }
    }

    private void promotePending(Entries entries) {
        if (entries.pending.isEmpty()) {
            return;
        }
        Iterator<TickingBlockEntity> pending = access.chunkgroups$pendingBlockEntityTickers().iterator();
        while (pending.hasNext() && !entries.pending.isEmpty()) {
            TickingBlockEntity ticker = pending.next();
            if (entries.pending.remove(ticker)) {
                pending.remove();
                if (!ticker.isRemoved()) {
                    access.chunkgroups$blockEntityTickers().add(ticker);
                    entries.active.add(ticker);
                }
            }
        }
        entries.pending.clear();
    }

    void tick(String group, String dim) {
        Entries entries = groups.get(group);
        if (entries == null || access.chunkgroups$isTickingBlockEntities()) {
            return;
        }
        promotePending(entries);
        CostMeter meter = CostMeter.INSTANCE;
        boolean sample = meter.meterBlockEntities();
        access.chunkgroups$setTickingBlockEntities(true);
        try {
            for (TickingBlockEntity ticker : entries.active) {
                var pos = ticker.getPos();
                if (pos == null || ticker.isRemoved()) {
                    continue;
                }
                long chunk = ChunkPos.asLong(pos);
                if (TurboTickContext.excludes(level, chunk) || !level.shouldTickBlocksAt(chunk)) {
                    continue;
                }
                long start = sample ? System.nanoTime() : 0;
                ticker.tick();
                if (sample) {
                    meter.addBlockEntity(dim, chunk, System.nanoTime() - start);
                }
                Diag.turboTicks++;
            }
        } catch (Throwable failure) {
            Diag.warnOnce("turboBlockEntities failed: " + failure);
        } finally {
            access.chunkgroups$setTickingBlockEntities(false);
        }
    }

    @Override
    public void close() {
        listener.chunkgroups$setTickerListener(null);
    }
}
