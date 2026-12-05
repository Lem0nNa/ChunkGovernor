package chunkgroups.core;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkCoordinates;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.GroupMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 组注册表 + {@code world/chunkgroups.json} 持久化。
 *
 * <p>JSON 字段顺序、pretty-print 输出与旧版本一致；写入使用“临时文件 + 原子替换”，
 * 避免写一半崩服留下损坏文件。读取时按 {@link #DATA_VERSION} 做版本检查与迁移入口。
 */
public final class GroupStore {
    /** 当前数据版本：写入时带上，读取时拒绝更高版本。 */
    public static final int DATA_VERSION = 3;

    private final Map<String, ChunkGroup> groups = new LinkedHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Path savePath;
    private boolean writesEnabled;
    private boolean disabledWarned;
    private boolean atomicFallbackWarned;
    private long saveEpoch;
    private JsonObject lastSaved;

    public Map<String, ChunkGroup> all() {
        return groups;
    }

    public ChunkGroup get(String name) {
        return groups.get(name);
    }

    public int size() {
        return groups.size();
    }

    public ChunkGroup create(String name, String dim) {
        if (groups.containsKey(name)) {
            throw new IllegalArgumentException("group already exists: " + name);
        }
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = dim;
        groups.put(name, group);
        return group;
    }

    /** 仅从注册表移除；票与运行态由调用方释放。 */
    public ChunkGroup remove(String name) {
        return groups.remove(name);
    }

    /** Commits both membership changes in one write and restores the original in-memory view on failure. */
    public SaveResult saveMembershipTransfer(ChunkGroup source, ChunkGroup target,
                                             List<ChunkCoordinate> targetMembers, boolean restoringSource) {
        Map<String, ChunkGroup> originalGroups = new LinkedHashMap<>(groups);
        List<ChunkCoordinate> originalMembers = List.copyOf(target.chunks());
        target.replaceChunks(targetMembers);
        if (restoringSource) {
            groups.put(source.name, source);
        } else {
            groups.remove(source.name);
        }
        SaveResult result = saveWithResult();
        if (result != SaveResult.OK) {
            target.replaceChunks(originalMembers);
            groups.clear();
            groups.putAll(originalGroups);
        }
        return result;
    }

    /**
     * 换键改名，保持插入顺序（组面板/列表的排序不应因为改名而变）。
     *
     * @return 旧组不存在或新名已被占用时返回 false，注册表不变
     */
    public boolean rename(String from, String to) {
        ChunkGroup group = groups.get(from);
        if (group == null || groups.containsKey(to)) {
            return false;
        }
        Map<String, ChunkGroup> rebuilt = new LinkedHashMap<>();
        for (Map.Entry<String, ChunkGroup> entry : groups.entrySet()) {
            if (entry.getKey().equals(from)) {
                group.name = to;
                rebuilt.put(to, group);
            } else {
                rebuilt.put(entry.getKey(), entry.getValue());
            }
        }
        groups.clear();
        groups.putAll(rebuilt);
        return true;
    }

    public void init(Path path) {
        savePath = path;
        lastSaved = null;
        writesEnabled = false;
        groups.clear();
        Teams.prepareLoad(null, null).apply();
    }

    public Path path() {
        return savePath;
    }

    /** Monotonic count of successful full-store writes; runtime only, never persisted. */
    public long saveEpoch() {
        return saveEpoch;
    }

    /** 同维度归属查询（线性扫描，单次查询用）。 */
    public String ownerOf(String dim, int x, int z) {
        for (ChunkGroup group : groups.values()) {
            if (!group.dimension.equals(dim)) {
                continue;
            }
            for (ChunkCoordinate chunk : group.chunks()) {
                if (chunk.x() == x && chunk.z() == z) {
                    return group.name;
                }
            }
        }
        return null;
    }

    /**
     * 一次性归属快照，语义与逐格调用 {@link #ownerOf} 相同（组按插入顺序、首见优先）。
     *
     * <p>供 {@code /cg fillat}、地图面板和成本采样使用：把 O(格子数 × 总区块数) 的重复扫描
     * 降为一次 O(总区块数)，结果不变。
     */
    /**
     * 清掉同一维度内的重复区块条目（同组内重复，或一格被多个组同时持有）。
     *
     * <p>不变量：**一格只能属于一个组，且一个组内同一格只能出现一次**。历史上有两条路径会造出同格——
     * 旧的 {@code copy} 把源组的区块原样塞进新组、以及手改存档；rank 语义上 {@link #ownerOf} 是
     * "首见优先"，于是这类格子在面板/地图上会"显示另一个组"，怎么点都对不上。
     *
     * <p>这里按与 {@code ownerOf} 一致的顺序（组插入顺序、组内区块顺序）保留第一条，
     * 把同组内以及后续组里的重复项跳过；不同维度的同坐标互不影响。由于
     * {@link ChunkGroup#removeChunk(int, int)} 会删除该坐标的所有条目，重建列表而不是逐条删除，
     * 避免把同组首条有效区块一并删掉。返回实际移除的重复条目数。
     */
    public int dedupe() {
        Set<ChunkIdentity> seen = new HashSet<>();
        int removed = 0;
        for (ChunkGroup group : groups.values()) {
            List<ChunkCoordinate> chunks = group.chunks();
            List<ChunkCoordinate> kept = new ArrayList<>(chunks.size());
            for (ChunkCoordinate chunk : chunks) {
                if (seen.add(new ChunkIdentity(group.dimension, chunk.x(), chunk.z()))) {
                    kept.add(chunk);
                }
            }
            if (kept.size() != chunks.size()) {
                removed += chunks.size() - kept.size();
                group.replaceChunks(kept);
            }
        }
        if (removed > 0) {
            chunkgroups.GroupMod.LOG.warn("chunkgroups.json 里有 {} 个重复区块条目，已按首见优先清理",
                    removed);
            save();
        }
        return removed;
    }

    /** 去重键：同一维度内的坐标才视为重复。 */
    private record ChunkIdentity(String dimension, int x, int z) {
    }

    /**
     * 诊断：列出所有"被多个组持有"的格（不清）。
     * 给 {@code /cg dup} 用，便于玩家核对是不是自己的存档里有历史脏数据。
     */
    public java.util.List<String> duplicates(int limit) {
        java.util.Map<String, java.util.Map<Long, java.util.List<String>>> seen = new java.util.HashMap<>();
        for (ChunkGroup group : groups.values()) {
            java.util.Map<Long, java.util.List<String>> byDim = seen.computeIfAbsent(
                    group.dimension, k -> new java.util.HashMap<>());
            for (ChunkCoordinate c : group.chunks()) {
                long key = ChunkCoordinates.pack(c.x(), c.z());
                byDim.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(group.name);
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, java.util.Map<Long, java.util.List<String>>> dim : seen.entrySet()) {
            for (java.util.Map.Entry<Long, java.util.List<String>> e : dim.getValue().entrySet()) {
                if (e.getValue().size() < 2) {
                    continue;
                }
                if (out.size() >= limit) {
                    return out;
                }
                int x = ChunkCoordinates.x(e.getKey());
                int z = ChunkCoordinates.z(e.getKey());
                out.add("[" + x + "," + z + "] " + dim.getKey() + " -> " + String.join(" / ", e.getValue()));
            }
        }
        return out;
    }

    public Map<Long, String> ownerSnapshot(String dim) {
        Map<Long, String> snapshot = new LinkedHashMap<>();
        for (ChunkGroup group : groups.values()) {
            if (!group.dimension.equals(dim)) {
                continue;
            }
            for (ChunkCoordinate chunk : group.chunks()) {
                snapshot.putIfAbsent(pack(chunk.x(), chunk.z()), group.name);
            }
        }
        return snapshot;
    }

    /**
     * Legacy entry point: writes when possible, logs and swallows {@link IOException}, and lets
     * {@link RuntimeException} propagate to the caller, exactly as before.
     */
    public void save() {
        save(false);
    }

    /** Periodic save. Compare every persisted field, including time and deferred events. */
    public void saveIfChanged() {
        save(true);
    }

    private void save(boolean onlyIfChanged) {
        if (!writesEnabled || savePath == null) {
            warnDisabled();
            return;
        }
        try {
            saveInternal(onlyIfChanged);
        } catch (IOException e) {
            GroupMod.LOG.error("save failed", e);
        }
    }

    /**
     * Writes once and reports the outcome of this call. Unlike {@link #save()}, exceptions are
     * returned as {@link SaveResult} values instead of escaping.
     */
    public SaveResult saveWithResult() {
        if (!writesEnabled || savePath == null) {
            warnDisabled();
            return SaveResult.DISABLED;
        }
        try {
            saveInternal(false);
            return SaveResult.OK;
        } catch (IOException e) {
            GroupMod.LOG.error("save failed", e);
            return SaveResult.IO_ERROR;
        } catch (RuntimeException e) {
            GroupMod.LOG.error("save failed", e);
            return SaveResult.RUNTIME_ERROR;
        }
    }

    /** Shared single write; both {@link #save()} and {@link #saveWithResult()} use it once. */
    private void saveInternal(boolean onlyIfChanged) throws IOException {
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        for (ChunkGroup g : groups.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", g.name);
            o.addProperty("dimension", g.dimension);
            o.addProperty("owner", g.owner);
            o.addProperty("state", g.state.name());
            o.addProperty("speed", g.speedPercent);
            o.addProperty("randomTicks", g.randomTicks);
            o.addProperty("radius", g.nearRadius);
            o.addProperty("budget", g.budgetChunks);
            o.addProperty("activate", g.activate);
            if (g.color != null) {
                o.addProperty("color", g.color);
            }
            o.addProperty("dueTick", g.dueTick);
            if (g.runtime.pendingShift > 0) {
                o.addProperty("pendingShift", g.runtime.pendingShift);
            }
            if (g.dueState != null) {
                o.addProperty("dueState", g.dueState.name());
            }
            JsonArray chunks = new JsonArray();
            for (ChunkCoordinate c : g.chunks()) {
                JsonArray one = new JsonArray();
                one.add(c.x());
                one.add(c.z());
                chunks.add(one);
            }
            o.add("chunks", chunks);
            arr.add(o);
        }
        root.addProperty("version", DATA_VERSION);
        root.add("groups", arr);
        root.add("teams", Teams.toJson());
        root.add("quota", Teams.configJson());
        var deferredShifts = chunkgroups.execution.minecraft.ShiftRegistry.saveDeferred();
        if (!deferredShifts.isEmpty()) {
            root.add("deferredScheduledShifts", deferredShifts);
        }
        var shiftProgress = chunkgroups.execution.minecraft.ShiftRegistry.saveProgress();
        if (!shiftProgress.isEmpty()) {
            root.add("scheduledShiftProgress", shiftProgress);
        }
        var deferredBlockEvents = chunkgroups.Groups.saveDeferredBlockEvents();
        if (!deferredBlockEvents.isEmpty()) {
            root.add("deferredBlockEvents", deferredBlockEvents);
        }
        if (onlyIfChanged && root.equals(lastSaved)) {
            return;
        }
        write(root);
        lastSaved = root;
        saveEpoch++;
    }

    /** Writes and replaces the JSON file; the migration write-back also uses this helper. */
    private WriteMode write(JsonObject root) throws IOException {
        // 存档路径正常是 <world>/chunkgroups.json（父目录一定存在）；
        // 但迁移脚本/单测里可能传相对路径，getParent() 为 null 时 createDirectories 会 NPE。
        Path parent = savePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = savePath.resolveSibling(savePath.getFileName() + ".tmp");
        Files.writeString(tmp, gson.toJson(root), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, savePath, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            return WriteMode.ATOMIC;
        } catch (AtomicMoveNotSupportedException e) {
            Diag.atomicFallbacks++;
            if (!atomicFallbackWarned) {
                atomicFallbackWarned = true;
                GroupMod.LOG.info("atomic move unsupported; used non-atomic replace for {}", savePath);
            }
            Files.move(tmp, savePath, StandardCopyOption.REPLACE_EXISTING);
            return WriteMode.REPLACE;
        }
    }

    private void warnDisabled() {
        Diag.disabledSaves++;
        if (disabledWarned) {
            return;
        }
        disabledWarned = true;
        if (savePath == null) {
            GroupMod.LOG.warn("chunkgroups.json not writable yet: save path is null; "
                    + "changes stay in memory and disk state is unconfirmed");
        } else {
            GroupMod.LOG.warn("chunkgroups.json not writable (load failed or version unsupported); "
                    + "changes stay in memory and disk state is unconfirmed");
        }
    }

    private enum WriteMode {
        ATOMIC,
        REPLACE
    }

    /**
     * 读取配置。返回 false 表示“文件存在但版本高于本模组支持”，调用方应保留旧数据并报错；
     * 解析失败同样返回 false，但不会清空内存里的旧组（先完整解析到临时 Map，成功后才替换）。
     */
    public boolean load() {
        try {
            var plan = parseOnly();
            com.google.gson.JsonArray deferred = null;
            if (!plan.fileMissing && plan.root.has("deferredScheduledShifts")
                    && !plan.root.get("deferredScheduledShifts").isJsonNull()) {
                deferred = plan.root.getAsJsonArray("deferredScheduledShifts");
            }
            boolean applied = applyParsed(plan);
            if (applied) {
                chunkgroups.execution.minecraft.ShiftRegistry.loadDeferred(
                        deferred != null ? deferred : new com.google.gson.JsonArray());
                chunkgroups.execution.minecraft.ShiftRegistry.loadProgress(plan.fileMissing ? null
                        : plan.root.getAsJsonArray("scheduledShiftProgress"));
                chunkgroups.Groups.loadDeferredBlockEvents(plan.fileMissing ? null
                        : plan.root.getAsJsonArray("deferredBlockEvents"));
            }
            return applied;
        } catch (Exception e) {
            writesEnabled = false;
            GroupMod.LOG.error("load failed", e);
            return false;
        }
    }

    /** Keep rejected on-disk data intact until a later successful load. */
    public void suspendWrites() {
        writesEnabled = false;
    }

    /**
     * 只解析、不修改当前 store 的两阶段入口。
     *
     * <p>供 {@code Groups.reload} 在替换对象前做 fault 成员/状态预检。解析失败抛异常，
     * 当前 {@code groups} 与 {@code Teams} 均保持不变；调用方不得把异常吞掉后继续 apply。
     *
     * <p>文件不存在时返回 empty plan，并保留当前内存中的组（与既有 {@link #load()} 行为一致）。
     */
    public LoadPlan parseOnly() throws IOException {
        if (savePath == null) {
            throw new IllegalStateException("GroupStore.init must be called before parseOnly");
        }
        if (Files.notExists(savePath)) {
            return LoadPlan.missing();
        }
        try {
            JsonObject root = JsonParser.parseString(
                    Files.readString(savePath, StandardCharsets.UTF_8)).getAsJsonObject();
            int version = root.has("version") ? root.get("version").getAsInt() : 0;
            if (!migrate(root, version)) {
                throw new IllegalStateException("unsupported chunkgroups.json version: " + version);
            }
            JsonArray groupsJson = root.getAsJsonArray("groups");
            Map<String, ChunkGroup> parsed = groupsJson == null
                    ? new LinkedHashMap<>()
                    : parseGroups(groupsJson);
            Teams.LoadedSettings teams = Teams.prepareLoad(root.getAsJsonArray("teams"),
                    root.getAsJsonObject("quota"));
            return new LoadPlan(parsed, teams, version, root, false);
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        }
    }

    /**
     * 应用一个已经解析完成的 plan。先应用队伍配置，再替换组表；组表替换本身不会失败。
     *
     * <p>只允许在调用方完成全部预检（尤其是 fault 成员冻结）后调用。
     */
    public boolean applyParsed(LoadPlan plan) {
        if (plan.fileMissing) {
            writesEnabled = true;
            return true;
        }
        plan.teams.apply();
        lastSaved = plan.root == null ? null : plan.root.deepCopy();
        groups.clear();
        groups.putAll(plan.groups);
        writesEnabled = true;
        if (plan.version < DATA_VERSION) {
            try {
                plan.root.addProperty("version", DATA_VERSION);
                write(plan.root);
                lastSaved = null;
            } catch (Exception e) {
                // 迁移写回失败不阻止加载；下一次 save 还会再写。
                GroupMod.LOG.warn("migration write-back failed: {}", e.toString());
            }
        }
        return true;
    }

    /**
     * 两阶段加载的只读解析快照。字段私有，避免调用方绕过 {@link #applyParsed}.
     */
    public static final class LoadPlan {
        private final Map<String, ChunkGroup> groups;
        private final Teams.LoadedSettings teams;
        private final int version;
        private final JsonObject root;
        private final boolean fileMissing;

        private LoadPlan(Map<String, ChunkGroup> groups, Teams.LoadedSettings teams,
                         int version, JsonObject root, boolean fileMissing) {
            this.groups = groups;
            this.teams = teams;
            this.version = version;
            this.root = root;
            this.fileMissing = fileMissing;
        }

        private static LoadPlan missing() {
            return new LoadPlan(new LinkedHashMap<>(), null, DATA_VERSION, null, true);
        }

        /** 新配置的组表快照；只读，不能拿它直接替换 store。 */
        public Map<String, ChunkGroup> groups() {
            return java.util.Collections.unmodifiableMap(groups);
        }

        public boolean fileMissing() {
            return fileMissing;
        }
    }

    /**
     * 版本迁移入口。当前 schema 只有 v1；v0 → v1 是兼容的，不需要改写字段。
     * 未来新增字段时在这里按版本补默认值，不要在业务代码里散落“缺字段就猜”。
     */
    private static boolean migrate(JsonObject root, int version) {
        if (version > DATA_VERSION) {
            GroupMod.LOG.error("chunkgroups.json version {} > supported {}; refusing to load",
                    version, DATA_VERSION);
            return false;
        }
        if (version < DATA_VERSION) {
            GroupMod.LOG.info("migrating chunkgroups.json {} -> {}", version, DATA_VERSION);
            // v0..v2 -> v3: 新增局部时间结算进度与延迟事件字段，旧文件按空状态读取。
        }
        return true;
    }

    private Map<String, ChunkGroup> parseGroups(JsonArray arr) {
        Map<String, ChunkGroup> parsed = new LinkedHashMap<>();
        for (var element : arr) {
            ChunkGroup group = parseGroup(element.getAsJsonObject());
            if (parsed.putIfAbsent(group.name, group) != null) {
                throw new IllegalArgumentException("duplicate group: " + group.name);
            }
        }
        return parsed;
    }

    private static ChunkGroup parseGroup(JsonObject o) {
        ChunkGroup g = new ChunkGroup(o.get("name").getAsString());
        if (o.has("dimension")) {
            g.dimension = o.get("dimension").getAsString();
        }
        if (net.minecraft.resources.Identifier.tryParse(g.dimension) == null) {
            throw new IllegalArgumentException("invalid dimension for group " + g.name + ": " + g.dimension);
        }
        if (o.has("owner")) {
            g.owner = o.get("owner").getAsString();
        }
        if (o.has("state")) {
            try {
                g.state = GroupMode.valueOf(o.get("state").getAsString());
            } catch (IllegalArgumentException ignored) {
                g.state = GroupMode.NORMAL;
            }
        }
        if (o.has("speed")) {
            g.speedPercent = Math.max(0, Math.min(chunkgroups.logic.GroupPolicy.MAX_SPEED_PERCENT,
                    o.get("speed").getAsInt()));
        }
        if (o.has("randomTicks")) {
            g.randomTicks = Math.max(-1, o.get("randomTicks").getAsInt());
        }
        if (o.has("radius")) {
            g.nearRadius = Math.max(0, Math.min(32, o.get("radius").getAsInt()));
        }
        if (o.has("budget")) {
            g.budgetChunks = Math.max(0, o.get("budget").getAsInt());
        }
        if (o.has("activate")) {
            g.activate = o.get("activate").getAsBoolean();
        }
        if (o.has("dueTick")) {
            g.dueTick = o.get("dueTick").getAsLong();
        }
        if (o.has("pendingShift")) {
            g.runtime.pendingShift = o.get("pendingShift").getAsLong();
            if (g.runtime.pendingShift < 0) {
                throw new IllegalArgumentException("negative pendingShift for group " + g.name);
            }
        }
        if (o.has("color")) {
            String color = o.get("color").getAsString();
            if (color.matches("#[0-9A-Fa-f]{6}")) {
                g.color = color.toUpperCase(java.util.Locale.ROOT);
            }
        }
        if (o.has("dueState")) {
            try {
                g.dueState = GroupMode.valueOf(o.get("dueState").getAsString());
            } catch (IllegalArgumentException ignored) {
                // 归档里的状态名可能是旧版本留下的，忽略即可
            }
        }
        JsonArray chunks = o.getAsJsonArray("chunks");
        if (chunks != null) {
            for (var one : chunks) {
                JsonArray pair = one.getAsJsonArray();
                g.addChunk(pair.get(0).getAsInt(), pair.get(1).getAsInt());
            }
        }
        return g;
    }

    private static long pack(int x, int z) {
        return ChunkCoordinates.pack(x, z);
    }
}
