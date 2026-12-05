package chunkgroups.execution.minecraft;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.core.Diag;
import chunkgroups.logic.ChunkGroup;

import chunkgroups.mixin.LevelChunkTicksAccessor;
import chunkgroups.mixin.LevelChunkTickQueueAccessor;
import chunkgroups.mixin.LevelTicksAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.HashMap;
import java.util.Map;
import java.util.Queue;

/**
 * 计划刻时间轴嫁接：按区块、按容器提交绝对偏移。
 *
 * <p>批次失败时不清空 pending；已完成的容器不会再被偏移，未完成的容器
 * 在后续 tick 重试。Block/Fluid 分别记录。
 */
public final class ScheduledShiftService {

    private static final class Entry {
        final long key;
        long blockApplied;
        long fluidApplied;
        final long blockOffer;
        final long fluidOffer;

        Entry(long key, long blockOffer, long fluidOffer) {
            this.key = key;
            this.blockOffer = blockOffer;
            this.fluidOffer = fluidOffer;
        }
    }

    private static final class Batch {
        final Map<Long, Entry> entries = new HashMap<>();
    }

    private final Map<ChunkGroup, Batch> batches = new java.util.IdentityHashMap<>();
    private final OfferRegistry offers = new OfferRegistry();

    /** 旧入口兼容：推进一次批次，返回本次 pending 作为处理量。 */
    public long shift(ServerLevel level, ChunkGroup group, long shift) {
        if (shift <= 0 || level == null || group == null) {
            return 0;
        }
        settle(level, group, shift);
        return shift;
    }

    /**
     * @return true 表示该组所有已加载目标容器都完成；调用方才可清零 pendingShift
     */
    public boolean settle(ServerLevel level, ChunkGroup group, long pending) {
        if (level == null || group == null || pending <= 0) {
            if (group != null) {
                batches.remove(group);
            }
            return true;
        }
        Batch batch = batches.computeIfAbsent(group, k -> new Batch());
        String dim = group.dimension;
        boolean allDone = true;
        Map<Long, ShiftRegistry.Debt> unloaded = new HashMap<>();
        for (ChunkCoordinate c : group.chunks()) {
            long key = ChunkPos.asLong(c.x(), c.z());
            Entry entry = batch.entries.computeIfAbsent(key, ignored -> {
                Entry created = new Entry(key, offers.create(), offers.create());
                ShiftRegistry.Progress progress = ShiftRegistry.progress(dim, key, group.name);
                if (progress != null) {
                    created.blockApplied = progress.blockApplied();
                    created.fluidApplied = progress.fluidApplied();
                }
                return created;
            });
            if (entry.blockApplied > pending || entry.fluidApplied > pending) {
                chunkgroups.GroupMod.LOG.error("scheduled shift progress exceeds pending {} {}", group.name, key);
                allDone = false;
                continue;
            }
            if (ShiftRegistry.waiting(dim, key)) {
                allDone = false;
                continue;
            }
            LevelChunk chunk = level.getChunkSource().getChunkNow(c.x(), c.z());
            if (chunk == null) {
                unloaded.put(key, new ShiftRegistry.Debt(
                        pending - entry.blockApplied,
                        pending - entry.fluidApplied, level.getGameTime()));
                continue;
            }
            if (entry.blockApplied < pending) {
                ApplyResult result = applyAdditional(level, chunk, true, dim, key, pending - entry.blockApplied);
                if (result != ApplyResult.FAILED) {
                    entry.blockApplied = pending;
                }
                record(entry.blockOffer, result);
            }
            if (entry.fluidApplied < pending) {
                ApplyResult result = applyAdditional(level, chunk, false, dim, key, pending - entry.fluidApplied);
                if (result != ApplyResult.FAILED) {
                    entry.fluidApplied = pending;
                }
                record(entry.fluidOffer, result);
            }
            long blockRemaining = pending - entry.blockApplied;
            long fluidRemaining = pending - entry.fluidApplied;
            ShiftRegistry.set(dim, key, blockRemaining, fluidRemaining,
                    entry.blockApplied, entry.fluidApplied);
            ShiftRegistry.setProgress(dim, key, group.name, entry.blockApplied, entry.fluidApplied);
        }
        for (Entry entry : batch.entries.values()) {
            if (!unloaded.containsKey(entry.key) && (entry.blockApplied < pending || entry.fluidApplied < pending)) {
                allDone = false;
                break;
            }
        }
        if (allDone) {
            unloaded.forEach((key, debt) -> ShiftRegistry.defer(
                    dim, key, debt.block(), debt.fluid(), debt.lastAccountedGameTime()));
            for (Entry entry : batch.entries.values()) {
                ShiftRegistry.clear(dim, entry.key);
                ShiftRegistry.clearProgress(dim, entry.key);
            }
            batches.remove(group);
            Diag.shiftRuns++;
            Diag.shiftTicks += pending;
            return true;
        }
        return false;
    }

    /** 维度动态卸载前，把活跃批次里各区块尚未提交的偏移差额转入 DEFERRED，避免重载重复偏移或丢失。 */
    public void deferBatchOnUnload(String dim, ChunkGroup group, long pending, long gameTime) {
        if (group == null || pending <= 0) {
            return;
        }
        Batch batch = batches.get(group);
        for (chunkgroups.logic.ChunkCoordinate chunk : group.chunks()) {
            long key = ChunkPos.asLong(chunk.x(), chunk.z());
            Entry entry = batch == null ? null : batch.entries.get(key);
            ShiftRegistry.Progress progress = ShiftRegistry.progress(dim, key, group.name);
            long blockApplied = entry != null ? entry.blockApplied : progress == null ? 0 : progress.blockApplied();
            long fluidApplied = entry != null ? entry.fluidApplied : progress == null ? 0 : progress.fluidApplied();
            if (!ShiftRegistry.waiting(dim, key)) {
                ShiftRegistry.defer(dim, key, Math.max(0L, pending - blockApplied),
                        Math.max(0L, pending - fluidApplied), gameTime);
            }
            ShiftRegistry.clearProgress(dim, key);
        }
    }

    public void onGroupRemoved(ChunkGroup group) {
        if (group == null) {
            return;
        }
        Batch batch = batches.remove(group);
        if (batch != null) {
            for (Entry entry : batch.entries.values()) {
                offers.cancelled(entry.blockOffer);
                offers.cancelled(entry.fluidOffer);
                ShiftRegistry.clear(group.dimension, entry.key);
            }
        }
    }

    public void reset() {
        batches.clear();
        offers.clear();
        ShiftRegistry.clearAll();
    }

    public void retryDeferred(LevelRegistry levels) {
        var dimensions = ShiftRegistry.deferred().entrySet().iterator();
        while (dimensions.hasNext()) {
            var dimension = dimensions.next();
            String dim = dimension.getKey();
            ServerLevel level = levels.get(dim);
            if (level == null) {
                continue;
            }
            var entries = dimension.getValue().entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                long key = entry.getKey();
                ShiftRegistry.Debt debt = entry.getValue();
                LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
                if (chunk == null) {
                    continue;
                }
                long block = repay(level, chunk, true, key, debt.block());
                long fluid = repay(level, chunk, false, key, debt.fluid());
                if (block == 0 && fluid == 0) {
                    entries.remove();
                } else {
                    entry.setValue(new ShiftRegistry.Debt(block, fluid, debt.lastAccountedGameTime()));
                }
            }
            if (dimension.getValue().isEmpty()) {
                dimensions.remove();
            }
        }
    }

    private long repay(ServerLevel level, LevelChunk chunk, boolean block, long key, long remaining) {
        if (remaining == 0) {
            return 0;
        }
        return applyAdditional(level, chunk, block, chunkgroups.Groups.dim(level), key, remaining)
                == ApplyResult.FAILED ? remaining : 0;
    }

    private ApplyResult applyAdditional(ServerLevel level, LevelChunk chunk, boolean block,
                                        String dim, long key, long remaining) {
        if (resetIfActiveQueueEmpty(level, chunk, block, key)) {
            return ApplyResult.DONE;
        }
        try {
            long target = Math.addExact(offsetOf(level, chunk, block, key), remaining);
            return apply(level, chunk, block, target, dim, key);
        } catch (ArithmeticException overflow) {
            return parkOnOverflow(level, chunk, block, dim, key);
        }
    }

    private boolean resetIfActiveQueueEmpty(ServerLevel level, LevelChunk chunk, boolean block, long key) {
        LevelChunkTicksAccessor chunkTicks = (LevelChunkTicksAccessor) (Object) chunk;
        LevelChunkTicks<?> container = block
                ? chunkTicks.chunkgroups$blockTicks()
                : chunkTicks.chunkgroups$fluidTicks();
        if (container == null) {
            return false;
        }
        LevelTicks<?> ticks = block ? level.getBlockTicks() : level.getFluidTicks();
        LevelTicksAccessor index = (LevelTicksAccessor) (Object) ticks;
        if (index.chunkgroups$allContainers().get(key) != container) {
            return false;
        }
        Queue<?> queue = ((LevelChunkTickQueueAccessor<?>) (Object) container).chunkgroups$tickQueue();
        if (queue instanceof OffsetScheduledTickQueue<?> shifted) {
            if (shifted.activeEmpty()) {
                shifted.resetOffsetIfActiveEmpty();
                index.chunkgroups$nextTickForContainer().remove(key);
                return true;
            }
            return false;
        }
        return queue != null && queue.isEmpty();
    }

    private ApplyResult parkOnOverflow(ServerLevel level, LevelChunk chunk, boolean block,
                                       String dim, long key) {
        try {
            LevelChunkTicksAccessor chunkTicks = (LevelChunkTicksAccessor) (Object) chunk;
            LevelChunkTicks<?> container = block
                    ? chunkTicks.chunkgroups$blockTicks()
                    : chunkTicks.chunkgroups$fluidTicks();
            if (container == null) {
                return ApplyResult.FAILED;
            }
            LevelTicks<?> ticks = block ? level.getBlockTicks() : level.getFluidTicks();
            LevelTicksAccessor index = (LevelTicksAccessor) (Object) ticks;
            if (index.chunkgroups$allContainers().get(key) != container) {
                return ApplyResult.FAILED;
            }
            OffsetScheduledTickQueue<?> shifted = wrap(container);
            int parked = shifted.parkAllActive();
            index.chunkgroups$nextTickForContainer().remove(key);
            chunk.markUnsaved();
            chunkgroups.GroupMod.LOG.error("scheduled shift overflow parked {} {} {} entries={}",
                    dim, key, block ? "BLOCK" : "FLUID", parked);
            return ApplyResult.PARKED;
        } catch (RuntimeException failure) {
            chunkgroups.GroupMod.LOG.error("scheduled shift park failed {} {} {}",
                    dim, key, block ? "BLOCK" : "FLUID", failure);
            return ApplyResult.FAILED;
        }
    }

    static OffsetScheduledTickQueue<?> wrap(LevelChunkTicks<?> container) {
        LevelChunkTickQueueAccessor<?> accessor =
                (LevelChunkTickQueueAccessor<?>) (Object) container;
        Queue<?> queue = accessor.chunkgroups$tickQueue();
        if (queue instanceof OffsetScheduledTickQueue<?> installed) {
            return installed;
        }
        OffsetScheduledTickQueue<?> shifted = new OffsetScheduledTickQueue<>(castQueue(queue));
        setQueue(accessor, shifted);
        return shifted;
    }

    /** 旧 removeChunk 路径：对单区块立即应用当前 pending。 */
    public long shiftChunk(ServerLevel level, int x, int z, long shift) {
        if (level == null || shift <= 0) {
            return 0;
        }
        long key = ChunkPos.asLong(x, z);
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            return 0;
        }
        String dim = chunkgroups.Groups.dim(level);
        boolean block = applyAdditional(level, chunk, true, dim, key, shift) != ApplyResult.FAILED;
        boolean fluid = applyAdditional(level, chunk, false, dim, key, shift) != ApplyResult.FAILED;
        if (block || fluid) {
            chunk.markUnsaved();
        }
        return block || fluid ? 1 : 0;
    }

    public int parkedCount(ServerLevel level, int x, int z, boolean fluid) {
        return withParkedQueue(level, x, z, fluid, OffsetScheduledTickQueue::parkedSize);
    }

    public int restoreParked(ServerLevel level, int x, int z, boolean fluid, int delay, int limit) {
        long key = ChunkPos.asLong(x, z);
        String dim = chunkgroups.Groups.dim(level);
        if (chunkgroups.Groups.isGated(dim, key)) {
            throw new IllegalStateException("区块仍在门控或补时中");
        }
        String owner = chunkgroups.Groups.ownerOf(dim, x, z);
        ChunkGroup group = owner == null ? null : chunkgroups.Groups.get(owner);
        if (group != null && chunkgroups.Groups.hasAccountingFault(group)) {
            throw new IllegalStateException("所属组仍有待确认故障");
        }
        long deadline = Math.addExact(level.getGameTime(), delay);
        return withParkedQueue(level, x, z, fluid, queue -> {
            int moved = queue.restoreParked(deadline, limit);
            if (moved > 0) {
                LevelTicks<?> ticks = fluid ? level.getFluidTicks() : level.getBlockTicks();
                ((LevelTicksAccessor) (Object) ticks).chunkgroups$nextTickForContainer()
                        .put(key, queue.element().triggerTick());
                var chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk != null) {
                    chunk.markUnsaved();
                }
            }
            return moved;
        });
    }

    private int withParkedQueue(ServerLevel level, int x, int z, boolean fluid,
                                 java.util.function.ToIntFunction<OffsetScheduledTickQueue<?>> action) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            throw new IllegalStateException("区块未加载");
        }
        var accessor = (LevelChunkTicksAccessor) (Object) chunk;
        var container = fluid ? accessor.chunkgroups$fluidTicks() : accessor.chunkgroups$blockTicks();
        long key = ChunkPos.asLong(x, z);
        var ticks = fluid ? level.getFluidTicks() : level.getBlockTicks();
        if (((LevelTicksAccessor) (Object) ticks).chunkgroups$allContainers().get(key) != container) {
            throw new IllegalStateException("区块的计划刻容器尚未登记");
        }
        var queue = ((LevelChunkTickQueueAccessor<?>) (Object) container).chunkgroups$tickQueue();
        return queue instanceof OffsetScheduledTickQueue<?> shifted ? action.applyAsInt(shifted) : 0;
    }

    private enum ApplyResult {
        DONE,
        PARKED,
        FAILED
    }

    private ApplyResult apply(ServerLevel level, LevelChunk chunk, boolean block,
                              long target, String dim, long key) {
        try {
            LevelChunkTicksAccessor chunkTicks = (LevelChunkTicksAccessor) (Object) chunk;
            LevelChunkTicks<?> container = block
                    ? chunkTicks.chunkgroups$blockTicks()
                    : chunkTicks.chunkgroups$fluidTicks();
            if (container == null) {
                return ApplyResult.FAILED;
            }
            LevelTicks<?> levelTicks = block ? level.getBlockTicks() : level.getFluidTicks();
            LevelTicksAccessor index = (LevelTicksAccessor) (Object) levelTicks;
            if (index.chunkgroups$allContainers().get(key) != container) {
                return ApplyResult.FAILED;
            }
            OffsetScheduledTickQueue<?> shifted = wrap(container);
            if (shifted.activeEmpty()) {
                shifted.resetOffsetIfActiveEmpty();
                index.chunkgroups$nextTickForContainer().remove(key);
                return ApplyResult.DONE;
            }
            if (target < shifted.offset()) {
                chunkgroups.GroupMod.LOG.warn("scheduled shift target went backwards {} {} {}: {} < {}",
                        dim, key, block ? "BLOCK" : "FLUID", target, shifted.offset());
                return ApplyResult.FAILED;
            }
            if (target == shifted.offset()) {
                return ApplyResult.DONE;
            }
            try {
                shifted.shiftTo(target);
            } catch (ArithmeticException overflow) {
                int parked = shifted.parkAllActive();
                index.chunkgroups$nextTickForContainer().remove(key);
                chunk.markUnsaved();
                chunkgroups.GroupMod.LOG.error("scheduled shift overflow parked {} {} {} entries={}",
                        dim, key, block ? "BLOCK" : "FLUID", parked);
                return ApplyResult.PARKED;
            }
            var next = shifted.peek();
            if (next == null) {
                index.chunkgroups$nextTickForContainer().remove(key);
            } else {
                index.chunkgroups$nextTickForContainer().put(key, next.triggerTick());
            }
            chunk.markUnsaved();
            Diag.shiftEntries += shifted.size();
            return ApplyResult.DONE;
        } catch (RuntimeException failure) {
            chunkgroups.GroupMod.LOG.error("scheduled shift failed {} {} {}",
                    dim, key, block ? "BLOCK" : "FLUID", failure);
            return ApplyResult.FAILED;
        }
    }

    private void record(long offer, ApplyResult result) {
        switch (result) {
            case DONE -> {
                offers.inserted(offer);
                offers.executed(offer);
            }
            case PARKED -> offers.parked(offer);
            case FAILED -> offers.failed(offer);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setQueue(LevelChunkTickQueueAccessor accessor,
                                 OffsetScheduledTickQueue<?> queue) {
        accessor.chunkgroups$setTickQueue((Queue) queue);
    }

    @SuppressWarnings("unchecked")
    private static <T> Queue<ScheduledTick<T>> castQueue(Queue<?> queue) {
        return (Queue<ScheduledTick<T>>) queue;
    }

    private static long offsetOf(ServerLevel level, LevelChunk chunk, boolean block, long key) {
        LevelChunkTicksAccessor chunkTicks = (LevelChunkTicksAccessor) (Object) chunk;
        LevelChunkTicks<?> container = block
                ? chunkTicks.chunkgroups$blockTicks()
                : chunkTicks.chunkgroups$fluidTicks();
        if (container == null) {
            return 0;
        }
        LevelTicks<?> levelTicks = block ? level.getBlockTicks() : level.getFluidTicks();
        LevelTicksAccessor index = (LevelTicksAccessor) (Object) levelTicks;
        if (index.chunkgroups$allContainers().get(key) != container) {
            return 0;
        }
        LevelChunkTickQueueAccessor<?> accessor =
                (LevelChunkTickQueueAccessor<?>) (Object) container;
        Queue<?> queue = accessor.chunkgroups$tickQueue();
        return queue instanceof OffsetScheduledTickQueue<?> shifted ? shifted.offset() : 0;
    }
}
