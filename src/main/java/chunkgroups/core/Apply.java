package chunkgroups.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家申请单：额度 / 区块上限 / 开新组。OP 在面板或命令里批准/拒绝。
 *
 * <p>落盘 {@code world/chunkgroups-apps.json}。
 */
public final class Apply {
    public record Request(long id, String player, String uuid, String type, double amount,
                          String target, String dim, int cx, int cz, String note, long created) {
    }

    private static final Map<Long, Request> PENDING = new LinkedHashMap<>();
    /** 已处理的历史（最多 100 条）。 */
    private static final java.util.Deque<String> HISTORY = new java.util.ArrayDeque<>();
    private static long nextId = 1;
    private static Path file;
    private static boolean writesEnabled = true;

    private Apply() {
    }

    public static void bind(Path worldRoot) {
        Path path = worldRoot.toAbsolutePath().normalize().resolve("chunkgroups-apps.json");
        if (path.equals(file)) {
            return;
        }
        unbind();
        file = path;
        load();
    }

    public static void unbind() {
        file = null;
        resetState();
    }

    private static void resetState() {
        PENDING.clear();
        HISTORY.clear();
        nextId = 1;
        writesEnabled = true;
    }

    public static boolean writesEnabled() {
        return writesEnabled;
    }

    public static Request add(String player, String uuid, String type, double amount,
                              String target, String dim, int cx, int cz, String note) {
        if (!writesEnabled) {
            return null;
        }
        long id = nextId;
        Request r = new Request(id, player, uuid, type, amount, target, dim, cx, cz,
                note == null ? "" : note, System.currentTimeMillis());
        PENDING.put(id, r);
        nextId = id + 1;
        if (!save()) {
            PENDING.remove(id);
            nextId = id;
            return null;
        }
        return r;
    }

    public static Request get(long id) {
        return PENDING.get(id);
    }

    public static Request remove(long id) {
        Request request = PENDING.get(id);
        if (request == null) {
            return null;
        }
        var previous = new LinkedHashMap<>(PENDING);
        PENDING.remove(id);
        if (!save()) {
            PENDING.clear();
            PENDING.putAll(previous);
            return null;
        }
        return request;
    }

    public static List<Request> of(String uuid) {
        List<Request> out = new ArrayList<>();
        for (Request r : PENDING.values()) {
            if (r.uuid().equals(uuid)) {
                out.add(r);
            }
        }
        return out;
    }

    public static List<Request> all() {
        return new ArrayList<>(PENDING.values());
    }

    /** 记一条已处理历史（文本，含决定与操作者）。 */
    public static void record(Request r, String decision, String by) {
        if (!writesEnabled) {
            return;
        }
        java.util.List<String> backup = new java.util.ArrayList<>(HISTORY);
        String line = String.format(java.util.Locale.ROOT, "#%d %s %s %.1f → %s by %s",
                r.id(), r.type(), r.player(), r.amount(), decision, by);
        HISTORY.addLast(line);
        while (HISTORY.size() > 100) {
            HISTORY.removeFirst();
        }
        if (!save()) {
            HISTORY.clear();
            HISTORY.addAll(backup);
        }
    }

    public static java.util.List<String> history(int n) {
        if (n <= 0) {
            return java.util.List.of();
        }
        java.util.List<String> all = new java.util.ArrayList<>(HISTORY);
        int from = Math.max(0, all.size() - n);
        java.util.List<String> out = new java.util.ArrayList<>(all.subList(from, all.size()));
        java.util.Collections.reverse(out);
        return out;
    }

    public static int size() {
        return PENDING.size();
    }

    public static void clear() {
        if (!writesEnabled) {
            return;
        }
        Map<Long, Request> backup = new LinkedHashMap<>(PENDING);
        PENDING.clear();
        if (!save()) {
            PENDING.putAll(backup);
        }
    }

    // ------------------------------------------------------------ 持久化

    public static boolean save() {
        if (file == null) {
            return true;
        }
        if (!writesEnabled) {
            chunkgroups.GroupMod.LOG.warn("chunkgroups-apps.json 处于只读保护模式，拒绝覆盖原文件");
            return false;
        }
        JsonObject root = new JsonObject();
        root.addProperty("nextId", nextId);
        JsonArray arr = new JsonArray();
        for (Request r : PENDING.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", r.id());
            o.addProperty("player", r.player());
            o.addProperty("uuid", r.uuid());
            o.addProperty("type", r.type());
            o.addProperty("amount", r.amount());
            o.addProperty("target", r.target());
            o.addProperty("dim", r.dim());
            o.addProperty("cx", r.cx());
            o.addProperty("cz", r.cz());
            o.addProperty("note", r.note());
            o.addProperty("created", r.created());
            arr.add(o);
        }
        root.add("requests", arr);
        JsonArray hist = new JsonArray();
        for (String line : HISTORY) {
            hist.add(line);
        }
        root.add("history", hist);
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, root.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            chunkgroups.GroupMod.LOG.error("chunkgroups-apps.json 保存失败", e);
            return false;
        }
    }

    public static void load() {
        resetState();
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(
                    Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            long parsedNextId = root.has("nextId") ? root.get("nextId").getAsLong() : 1;
            java.util.Deque<String> parsedHistory = new java.util.ArrayDeque<>();
            if (root.has("history")) {
                for (var h : root.getAsJsonArray("history")) {
                    parsedHistory.addLast(h.getAsString());
                }
            }
            Map<Long, Request> parsedPending = new LinkedHashMap<>();
            if (root.has("requests")) {
                for (var e : root.getAsJsonArray("requests")) {
                    JsonObject o = e.getAsJsonObject();
                    Request r = new Request(o.get("id").getAsLong(),
                            optString(o, "player", ""),
                            optString(o, "uuid", ""),
                            optString(o, "type", ""),
                            o.get("amount").getAsDouble(),
                            optNullableString(o, "target"),
                            optString(o, "dim", "minecraft:overworld"),
                            o.get("cx").getAsInt(), o.get("cz").getAsInt(),
                            optString(o, "note", ""), o.get("created").getAsLong());
                    parsedPending.put(r.id(), r);
                    parsedNextId = Math.max(parsedNextId, r.id() + 1);
                }
            }
            PENDING.putAll(parsedPending);
            HISTORY.addAll(parsedHistory);
            nextId = parsedNextId;
            writesEnabled = true;
        } catch (Throwable e) {
            resetState();
            writesEnabled = false;
            chunkgroups.GroupMod.LOG.error("chunkgroups-apps.json 解析失败，进入只读保护模式（原文件保留）", e);
        }
    }

    private static String optString(JsonObject o, String key, String fallback) {
        var el = o.get(key);
        return el == null || el.isJsonNull() ? fallback : el.getAsString();
    }

    private static String optNullableString(JsonObject o, String key) {
        var el = o.get(key);
        return el == null || el.isJsonNull() ? null : el.getAsString();
    }
}