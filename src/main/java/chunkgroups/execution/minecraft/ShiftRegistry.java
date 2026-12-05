package chunkgroups.execution.minecraft;

import java.util.HashMap;
import java.util.Map;

/**
 * 计划刻逐区块剩余偏移的快速查询表。
 *
 * <p>BY_DIM 是 ScheduledTimeShiftMixin 的热路径剩余量；DEFERRED 保存尚未能应用到区块
 * 容器的局部时间欠账；PROGRESS 保存一次组级结算中各区块 Block/Fluid 容器已经成功应用的量。
 * 后两者连同组级 pendingShift 一起持久化，以便正常停机后继续结算而不重复偏移。
 */
public final class ShiftRegistry {

    private static final Map<String, Map<Long, long[]>> BY_DIM = new HashMap<>();
    private static final Map<String, Map<Long, long[]>> APPLIED_BY_DIM = new HashMap<>();

    /** lastAccountedGameTime < 0 表示旧版本记录尚无等待时间基准。 */
    record Debt(long block, long fluid, long lastAccountedGameTime) {
        boolean empty() {
            return block == 0 && fluid == 0;
        }
    }

    public record Progress(String groupName, long blockApplied, long fluidApplied) {
    }

    private static final Map<String, Map<Long, Debt>> DEFERRED = new HashMap<>();
    private static final Map<String, Map<Long, Progress>> PROGRESS = new HashMap<>();

    static Map<String, Map<Long, Debt>> deferred() {
        return DEFERRED;
    }

    static void defer(String dim, long key, long block, long fluid, long gameTime) {
        if (block <= 0 && fluid <= 0) {
            return;
        }
        Map<Long, Debt> debts = DEFERRED.computeIfAbsent(dim, ignored -> new HashMap<>());
        Debt previous = debts.putIfAbsent(key, new Debt(block, fluid, gameTime));
        if (previous != null) {
            throw new IllegalStateException("duplicate deferred shift for " + dim + "/" + key);
        }
    }

    public static boolean waiting(String dim, long key) {
        var debts = DEFERRED.get(dim);
        return debts != null && debts.containsKey(key);
    }

    public static long deferredRemaining(String dim, long key, boolean fluid) {
        var debts = DEFERRED.get(dim);
        var debt = debts == null ? null : debts.get(key);
        return debt == null ? 0 : fluid ? debt.fluid() : debt.block();
    }

    public static Progress progress(String dim, long key, String groupName) {
        var entries = PROGRESS.get(dim);
        Progress progress = entries == null ? null : entries.get(key);
        return progress != null && progress.groupName().equals(groupName) ? progress : null;
    }

    public static void setProgress(String dim, long key, String groupName, long blockApplied, long fluidApplied) {
        if (blockApplied < 0 || fluidApplied < 0) {
            throw new IllegalArgumentException("negative scheduled shift progress");
        }
        PROGRESS.computeIfAbsent(dim, ignored -> new HashMap<>())
                .put(key, new Progress(groupName, blockApplied, fluidApplied));
    }

    static void clearProgress(String dim, long key) {
        Map<Long, Progress> entries = PROGRESS.get(dim);
        if (entries != null) {
            entries.remove(key);
            if (entries.isEmpty()) {
                PROGRESS.remove(dim);
            }
        }
    }

    /**
     * 在维度 gameTime 确认推进后累计“仅因本区块 deferred 欠账而冻结”的时间。
     * 若当前 tick 整组也被 GateService 门控，该 tick 已计入 group.pendingShift，不能重复计入。
     */
    static void accrueDeferredForConfirmedTime(String dim, long gameTime) {
        Map<Long, Debt> debts = DEFERRED.get(dim);
        if (debts == null || debts.isEmpty()) {
            return;
        }
        debts.replaceAll((key, debt) -> {
            long elapsed = debt.lastAccountedGameTime() < 0 || gameTime <= debt.lastAccountedGameTime()
                    ? 0 : gameTime - debt.lastAccountedGameTime();
            if (GateService.ownerAt(dim, key) != null) {
                // 组级 pendingShift 已负责这段时间；只推进基准，不重复加债。
                return new Debt(debt.block(), debt.fluid(), gameTime);
            }
            try {
                return new Debt(Math.addExact(debt.block(), elapsed),
                        Math.addExact(debt.fluid(), elapsed), gameTime);
            } catch (ArithmeticException overflow) {
                chunkgroups.GroupMod.LOG.error("deferred scheduled shift overflow {} {}", dim, key, overflow);
                return debt;
            }
        });
    }

    public static com.google.gson.JsonArray saveDeferred() {
        var result = new com.google.gson.JsonArray();
        DEFERRED.forEach((dim, debts) -> debts.forEach((key, debt) -> {
            var item = new com.google.gson.JsonObject();
            item.addProperty("dimension", dim);
            item.addProperty("chunk", key);
            item.addProperty("block", debt.block());
            item.addProperty("fluid", debt.fluid());
            if (debt.lastAccountedGameTime() >= 0) {
                item.addProperty("lastGameTime", debt.lastAccountedGameTime());
            }
            result.add(item);
        }));
        return result;
    }

    public static void loadDeferred(com.google.gson.JsonArray input) {
        Map<String, Map<Long, Debt>> loaded = new HashMap<>();
        if (input != null) {
            for (var element : input) {
                var item = element.getAsJsonObject();
                String dim = item.get("dimension").getAsString();
                long key = item.get("chunk").getAsLong();
                long block = item.get("block").getAsLong();
                long fluid = item.get("fluid").getAsLong();
                long lastGameTime = item.has("lastGameTime") ? item.get("lastGameTime").getAsLong() : -1L;
                var debt = new Debt(block, fluid, lastGameTime);
                if (block < 0 || fluid < 0 || lastGameTime < -1 || debt.empty()
                        || loaded.computeIfAbsent(dim, ignored -> new HashMap<>()).putIfAbsent(key, debt) != null) {
                    throw new IllegalArgumentException("Invalid deferred scheduled shift for " + dim + "/" + key);
                }
            }
        }
        DEFERRED.clear();
        DEFERRED.putAll(loaded);
    }

    public static com.google.gson.JsonArray saveProgress() {
        var result = new com.google.gson.JsonArray();
        PROGRESS.forEach((dim, entries) -> entries.forEach((key, progress) -> {
            var item = new com.google.gson.JsonObject();
            item.addProperty("dimension", dim);
            item.addProperty("chunk", key);
            item.addProperty("group", progress.groupName());
            item.addProperty("blockApplied", progress.blockApplied());
            item.addProperty("fluidApplied", progress.fluidApplied());
            result.add(item);
        }));
        return result;
    }

    public static void loadProgress(com.google.gson.JsonArray input) {
        Map<String, Map<Long, Progress>> loaded = new HashMap<>();
        if (input != null) {
            for (var element : input) {
                var item = element.getAsJsonObject();
                String dim = item.get("dimension").getAsString();
                long key = item.get("chunk").getAsLong();
                String group = item.get("group").getAsString();
                long block = item.get("blockApplied").getAsLong();
                long fluid = item.get("fluidApplied").getAsLong();
                var progress = new Progress(group, block, fluid);
                if (group.isBlank() || block < 0 || fluid < 0
                        || loaded.computeIfAbsent(dim, ignored -> new HashMap<>()).putIfAbsent(key, progress) != null) {
                    throw new IllegalArgumentException("Invalid scheduled shift progress for " + dim + "/" + key);
                }
            }
        }
        PROGRESS.clear();
        PROGRESS.putAll(loaded);
    }

    private ShiftRegistry() {
    }

    public static void set(String dim, long chunkKey, long blockRemaining, long fluidRemaining) {
        set(dim, chunkKey, blockRemaining, fluidRemaining, 0L, 0L);
    }

    public static void set(String dim, long chunkKey, long blockRemaining, long fluidRemaining,
                           long blockApplied, long fluidApplied) {
        if (dim == null) {
            return;
        }
        BY_DIM.computeIfAbsent(dim, k -> new HashMap<>())
                .put(chunkKey, new long[]{Math.max(0, blockRemaining), Math.max(0, fluidRemaining)});
        APPLIED_BY_DIM.computeIfAbsent(dim, k -> new HashMap<>())
                .put(chunkKey, new long[]{Math.max(0, blockApplied), Math.max(0, fluidApplied)});
    }

    public static long applied(String dim, long chunkKey, boolean fluid) {
        Map<Long, long[]> map = dim == null ? null : APPLIED_BY_DIM.get(dim);
        long[] value = map == null ? null : map.get(chunkKey);
        if (value == null) {
            return 0;
        }
        return fluid ? value[1] : value[0];
    }

    public static boolean has(String dim, long chunkKey) {
        Map<Long, long[]> map = dim == null ? null : BY_DIM.get(dim);
        return map != null && map.containsKey(chunkKey);
    }

    public static long remaining(String dim, long chunkKey, boolean fluid) {
        Map<Long, long[]> map = dim == null ? null : BY_DIM.get(dim);
        long[] value = map == null ? null : map.get(chunkKey);
        if (value == null) {
            return 0;
        }
        return fluid ? value[1] : value[0];
    }

    public static void clear(String dim, long chunkKey) {
        Map<Long, long[]> map = dim == null ? null : BY_DIM.get(dim);
        if (map != null) {
            map.remove(chunkKey);
            if (map.isEmpty()) {
                BY_DIM.remove(dim);
            }
        }
        Map<Long, long[]> appliedMap = dim == null ? null : APPLIED_BY_DIM.get(dim);
        if (appliedMap != null) {
            appliedMap.remove(chunkKey);
            if (appliedMap.isEmpty()) {
                APPLIED_BY_DIM.remove(dim);
            }
        }
    }

    public static void clearAll() {
        BY_DIM.clear();
        APPLIED_BY_DIM.clear();
        DEFERRED.clear();
        PROGRESS.clear();
    }
}
