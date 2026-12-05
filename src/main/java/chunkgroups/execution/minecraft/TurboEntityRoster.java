package chunkgroups.execution.minecraft;

import chunkgroups.mixin.TurboServerLevelInvoker;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Mirrors the vanilla tick list for the chunks selected for this batch of extra rounds. */
final class TurboEntityRoster implements AutoCloseable {
    private record Change(Entity entity, boolean added) {}

    private static final class GroupEntries {
        final Map<Integer, Entity> entities = new LinkedHashMap<>();
        List<Entity> snapshot = List.of();
        boolean dirty;

        List<Entity> snapshot() {
            if (dirty) {
                snapshot = List.copyOf(entities.values());
                dirty = false;
            }
            return snapshot;
        }
    }

    private final EntityTickList tickList;
    private final EntityTickListListener listener;
    private final Map<Long, String> owners;
    private final Set<Long> targets;
    private final Map<String, GroupEntries> groups = new HashMap<>();
    // Keep an entity in its initial cohort for this batch, even if it crosses into another group.
    private final Map<Entity, String> cohort = new IdentityHashMap<>();
    private final List<Change> pending = new ArrayList<>();
    private final BiConsumer<Entity, Boolean> onChange = (entity, added) -> pending.add(new Change(entity, added));

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST", justification = "Required Fabric mixin interface")
    TurboEntityRoster(ServerLevel level, Map<Long, String> owners, Set<Long> targets) {
        this.owners = owners;
        this.targets = targets;
        tickList = ((TurboServerLevelInvoker) level).chunkgroups$entityTickList();
        listener = (EntityTickListListener) tickList;
        tickList.forEach(this::add);
        listener.chunkgroups$setTickListListener(onChange);
    }

    List<Entity> beginPhase(String group) {
        for (Change change : pending) {
            if (change.added()) {
                add(change.entity());
            } else {
                remove(change.entity());
            }
        }
        pending.clear();
        GroupEntries entries = groups.get(group);
        return entries == null ? List.of() : entries.snapshot();
    }

    boolean contains(Entity entity) {
        return tickList.contains(entity);
    }

    private void add(Entity entity) {
        if (entity instanceof ServerPlayer || entity.isRemoved()) {
            return;
        }
        long chunk = entity.chunkPosition().toLong();
        String group = cohort.get(entity);
        if (group == null && targets.contains(chunk)) {
            group = owners.get(chunk);
            if (group != null) {
                cohort.put(entity, group);
            }
        }
        if (group == null) {
            return;
        }
        GroupEntries entries = groups.computeIfAbsent(group, ignored -> new GroupEntries());
        if (entries.entities.put(entity.getId(), entity) != entity) {
            entries.dirty = true;
        }
    }

    private void remove(Entity entity) {
        GroupEntries entries = groups.get(cohort.get(entity));
        if (entries != null && entries.entities.get(entity.getId()) == entity) {
            entries.entities.remove(entity.getId());
            entries.dirty = true;
        }
    }

    @Override
    public void close() {
        listener.chunkgroups$setTickListListener(null);
    }
}
