package chunkgroups.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 每玩家"静默"开关：把服务端的**主动推送**（守护降级、紧急降载、配额提示、装载告警）
 * 对这个玩家关掉，但**他自己发命令的回执**照常发。
 *
 * <p>为什么要区分这两种：客户端靠解析 <code>/cg …</code> 的回执取数，
 * 如果连回执都吞掉，地图就白了；而守护广播是"没人要的推送"，正是刷屏的来源。
 *
 * <p>状态落在世界目录的 {@code chunkgroups-quiet.json}，重启后仍然有效。
 */
public final class Quiet {
    private Quiet() {
    }

    private static final Map<UUID, Boolean> FLAGS = new HashMap<>();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path path;
    /** 本 tick 内被静默丢弃的推送条数（诊断用）。 */
    public static long suppressed;

    public static void init(MinecraftServer server) {
        try {
            path = server.getWorldPath(LevelResource.ROOT).resolve("chunkgroups-quiet.json");
        } catch (Throwable t) {
            path = null;
        }
        FLAGS.clear();
        load();
    }

    private static void load() {
        if (path == null || !Files.isRegularFile(path)) {
            return;
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            for (String key : root.keySet()) {
                try {
                    FLAGS.put(UUID.fromString(key), root.get(key).getAsBoolean());
                } catch (RuntimeException ignored) {
                    // 坏键直接跳过，不影响其他人
                }
            }
        } catch (IOException | RuntimeException e) {
            chunkgroups.GroupMod.LOG.warn("chunkgroups-quiet.json 读取失败：{}", e.toString());
        }
    }

    public static void save() {
        if (path == null) {
            return;
        }
        JsonObject root = new JsonObject();
        for (Map.Entry<UUID, Boolean> e : FLAGS.entrySet()) {
            root.addProperty(e.getKey().toString(), e.getValue());
        }
        try {
            Path dir = path.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            chunkgroups.GroupMod.LOG.warn("chunkgroups-quiet.json 写入失败：{}", e.toString());
        }
    }

    /** 这个玩家是否静默；没设置过 = 不静默（保持旧行为）。 */
    public static boolean isQuiet(UUID id) {
        return id != null && Boolean.TRUE.equals(FLAGS.get(id));
    }

    public static boolean isQuiet(ServerPlayer player) {
        return player != null && isQuiet(player.getUUID());
    }

    /** 设置并落盘。 */
    public static void set(ServerPlayer player, boolean quiet) {
        if (player == null) {
            return;
        }
        if (quiet) {
            FLAGS.put(player.getUUID(), Boolean.TRUE);
        } else {
            FLAGS.remove(player.getUUID());
        }
        save();
    }

    public static int size() {
        return FLAGS.size();
    }
}
