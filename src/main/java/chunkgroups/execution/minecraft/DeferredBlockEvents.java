package chunkgroups.execution.minecraft;

import chunkgroups.core.Diag;
import chunkgroups.GroupMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 门控/冻结期间的方块事件暂存：门打开后在首个可执行 tick 重放全部可执行事件。
 *
 * <p>队列与 chunkgroups.json 一起保存，支持正常停机后恢复。未知方块注册表 ID 会保留在队列中，
 * 不会因当前缺少对应模组而静默丢弃。
 */
public final class DeferredBlockEvents {
    /** 仅用于提示异常积压；超过阈值仍保留事件，不丢弃。 */
    private static final int WARN_AT = 4096;

    private final LevelRegistry levels;
    private final DimStore dims;
    private final List<PendingEvent> events = new ArrayList<>();
    private long nextId;
    private boolean warned;

    public DeferredBlockEvents(LevelRegistry levels, DimStore dims) {
        this.levels = levels;
        this.dims = dims;
    }

    public boolean defer(String dim, BlockPos pos, Block block, int p1, int p2) {
        long key = new ChunkPos(pos).toLong();
        if (!isGated(dim, key)) {
            return false;
        }
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(block);
        if (events.size() >= WARN_AT && !warned) {
            warned = true;
            GroupMod.LOG.warn("deferred block events exceed {}; retaining all pending events", WARN_AT);
        }
        events.add(new PendingEvent(nextId++, dim, pos.immutable(), blockId.toString(), p1, p2));
        return true;
    }

    /**
     * 在门控关闭的每个 tick 调用。解除门控后的首个调用会重放所有已就绪事件，
     * 不再用固定预算把事件拆散到多个 tick。
     */
    public void flush() {
        if (events.isEmpty()) {
            warned = false;
            return;
        }
        List<PendingEvent> snapshot = List.copyOf(events);
        Set<Long> completed = new HashSet<>();
        for (PendingEvent event : snapshot) {
            long key = new ChunkPos(event.pos()).toLong();
            if (isGated(event.dim(), key)) {
                continue;
            }
            ServerLevel level = levels.get(event.dim());
            if (level == null || !level.shouldTickBlocksAt(key)
                    || level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)) == null) {
                continue;
            }
            Identifier blockId = Identifier.tryParse(event.blockId());
            Block block = blockId == null ? null
                    : BuiltInRegistries.BLOCK.get(blockId).map(holder -> holder.value()).orElse(null);
            if (block == null) {
                Diag.warnOnce("deferred block event waiting for missing block registry id " + event.blockId());
                continue;
            }
            try {
                level.blockEvent(event.pos(), block, event.p1(), event.p2());
                completed.add(event.id());
            } catch (Throwable t) {
                // 保留失败事件供后续 tick 重试；异常发生在回调中途时仍可能存在重复副作用风险。
                Diag.warnOnce("replay block event failed: " + t);
            }
        }
        if (!completed.isEmpty()) {
            events.removeIf(event -> completed.contains(event.id()));
        }
        if (events.isEmpty()) {
            warned = false;
        }
    }

    /** 按原始入队顺序序列化，Block 使用稳定的注册表 ID。 */
    public JsonArray save() {
        JsonArray result = new JsonArray();
        for (PendingEvent event : events) {
            JsonObject item = new JsonObject();
            item.addProperty("dimension", event.dim());
            item.addProperty("x", event.pos().getX());
            item.addProperty("y", event.pos().getY());
            item.addProperty("z", event.pos().getZ());
            item.addProperty("block", event.blockId());
            item.addProperty("p1", event.p1());
            item.addProperty("p2", event.p2());
            result.add(item);
        }
        return result;
    }

    /** 恢复持久队列；逐条校验，坏记录只报警，不影响组配置加载。 */
    public void load(JsonArray input) {
        events.clear();
        nextId = 0;
        warned = false;
        if (input == null) {
            return;
        }
        for (var element : input) {
            try {
                JsonObject item = element.getAsJsonObject();
                String dim = item.get("dimension").getAsString();
                BlockPos pos = new BlockPos(item.get("x").getAsInt(),
                        item.get("y").getAsInt(), item.get("z").getAsInt());
                String blockId = item.get("block").getAsString();
                if (Identifier.tryParse(blockId) == null || dim.isBlank()) {
                    throw new IllegalArgumentException("invalid dimension or block id");
                }
                events.add(new PendingEvent(nextId++, dim, pos, blockId,
                        item.get("p1").getAsInt(), item.get("p2").getAsInt()));
            } catch (RuntimeException malformed) {
                GroupMod.LOG.warn("skipping malformed deferred block event: {}", malformed.toString());
            }
        }
        if (events.size() >= WARN_AT) {
            warned = true;
            GroupMod.LOG.warn("restored {} deferred block events", events.size());
        }
    }

    private boolean isGated(String dim, long key) {
        return dims.state(dim).gated.contains(key) || ShiftRegistry.waiting(dim, key);
    }

    /** 当前积压条数（诊断用）。 */
    public int depth() {
        return events.size();
    }

    /** 保留兼容诊断 API；新实现不会因队列容量而丢弃事件。 */
    public long dropped() {
        return 0;
    }

    public void clear() {
        events.clear();
        nextId = 0;
        warned = false;
    }

    private record PendingEvent(long id, String dim, BlockPos pos, String blockId, int p1, int p2) {
    }
}
