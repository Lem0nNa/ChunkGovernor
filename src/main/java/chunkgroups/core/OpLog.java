package chunkgroups.core;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.GroupMod;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * 操作日志（完整落盘）：区块 / tick / 组 / 队伍 / 配额 / 申请 / 管理 都记在这里。
 *
 * <p>与旧的 {@link Audit} 的区别：
 * <ul>
 *   <li>旧实现只在内存里留 200 条、{@code /cg log} 最多看 50 条，重启后剩不下，翻不到历史；</li>
 *   <li>这里每条都同时写<b>结构化 JSONL</b>（{@code world/chunkgroups-oplog.jsonl}）与人类可读的
 *       {@code world/chunkgroups-audit.log}，按 8MB 滚动保留 8 份；</li>
 *   <li>查询直接<b>从磁盘尾部倒着读</b>，所以 {@code /cg log page 120} 也能翻到几天前，
 *       不需要把几十 MB 日志读进内存。</li>
 * </ul>
 *
 * <p>每条记录带：序号、时间、分类、操作者、组、维度、区块坐标、动作、明细。
 * 有了序号，"内存尾巴"与"磁盘历史"能精确拼接，不会漏条也不会重条。
 */
public final class OpLog {
    /** 分类。命令里用简写（chunk/tick/group/team/quota/apply/admin/system）。 */
    public enum Cat {
        CHUNK, TICK, GROUP, TEAM, QUOTA, APPLY, ADMIN, SYSTEM;

        public static Cat of(String raw) {
            Cat parsed = parseOrNull(raw);
            return parsed != null ? parsed : SYSTEM;
        }

        public static Cat parseOrNull(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "chunk", "chunks", "区块" -> CHUNK;
                case "tick", "speed", "刻", "速度" -> TICK;
                case "group", "groups", "组" -> GROUP;
                case "team", "teams", "队", "队伍" -> TEAM;
                case "quota", "配额", "额度" -> QUOTA;
                case "apply", "申请" -> APPLY;
                case "admin", "管理" -> ADMIN;
                case "system", "sys", "系统" -> SYSTEM;
                default -> null;
            };
        }

        public String label() {
            return switch (this) {
                case CHUNK -> "区块";
                case TICK -> "刻";
                case GROUP -> "组";
                case TEAM -> "队伍";
                case QUOTA -> "配额";
                case APPLY -> "申请";
                case ADMIN -> "管理";
                case SYSTEM -> "系统";
            };
        }
    }

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");
    /** 内存里只留最近这么多条做"热查询"，更早的从磁盘读。 */
    private static final int MEM_KEEP = 2000;
    /** 单个日志文件上限。 */
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    /** 滚动保留份数（含当前文件）。 */
    private static final int MAX_FILES = 8;
    /** 倒读时一次读多少字节。 */
    private static final int READ_BLOCK = 64 * 1024;

    private static final Object LOCK = new Object();
    private static final Deque<Entry> MEM = new ArrayDeque<>();
    private static Path dir;
    private static Path jsonl;
    private static Path text;

    /** 单调递增序号：用来精确拼接"内存尾巴"和"磁盘历史"。 */
    private static long seqCounter;
    private static long total;
    private static boolean recoverLineBoundary;

    private OpLog() {
    }

    public record Entry(long seq, long time, Cat cat, String actor, String group, String action,
                        String detail, String dim, int x, int z) {
        /** x/z 都有效才有坐标。 */
        public boolean hasPos() {
            return x != Integer.MIN_VALUE && z != Integer.MIN_VALUE;
        }

        public String timeText() {
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(time), ZoneId.systemDefault()).format(TS);
        }

        /** 单行展示：给 {@code /cg log}、客户端日志面板用。 */
        public String text() {
            StringBuilder sb = new StringBuilder(96);
            sb.append(timeText())
                    .append("  ").append(String.format("%-4s", cat.label()))
                    .append("  ").append(clip(actor, 14))
                    .append("  ").append(clip(action, 24));
            if (detail != null && !detail.isEmpty()) {
                sb.append("  ").append(detail);
            }
            if (group != null && !group.isEmpty()) {
                sb.append("  g=").append(group);
            }
            if (hasPos()) {
                sb.append("  ").append(x).append(',').append(z);
            }
            return sb.toString();
        }

        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("n", seq);
            o.addProperty("t", time);
            o.addProperty("ts", timeText());
            o.addProperty("cat", cat.name());
            o.addProperty("by", actor);
            o.addProperty("act", action);
            o.addProperty("d", detail == null ? "" : detail);
            if (group != null && !group.isEmpty()) {
                o.addProperty("g", group);
            }
            if (dim != null && !dim.isEmpty()) {
                o.addProperty("dim", dim);
            }
            if (hasPos()) {
                o.addProperty("x", x);
                o.addProperty("z", z);
            }
            return o;
        }

        static Entry parse(String line) {
            try {
                JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                if (!o.has("t")) {
                    return null;
                }
                return new Entry(o.has("n") ? Long.parseLong(o.get("n").getAsString()) : 0L,
                        o.get("t").getAsLong(),
                        Cat.valueOf(o.has("cat") ? o.get("cat").getAsString() : "SYSTEM"),
                        o.has("by") ? o.get("by").getAsString() : "?",
                        o.has("g") ? o.get("g").getAsString() : null,
                        o.has("act") ? o.get("act").getAsString() : "?",
                        o.has("d") ? o.get("d").getAsString() : "",
                        o.has("dim") ? o.get("dim").getAsString() : null,
                        o.has("x") ? o.get("x").getAsInt() : Integer.MIN_VALUE,
                        o.has("z") ? o.get("z").getAsInt() : Integer.MIN_VALUE);
            } catch (Throwable t) {
                // 半行（进程被杀）或坏数据：跳过一条，不让它毁掉整次查询
                return null;
            }
        }

        boolean matches(String needle) {
            return text().toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
        }
    }

    // ---------------------------------------------------------------- 生命周期

    public static void bind(MinecraftServer server) {
        bind(server.getWorldPath(LevelResource.ROOT));
    }

    static void bind(Path worldRoot) {
        Path root = worldRoot.toAbsolutePath().normalize();
        synchronized (LOCK) {
            if (root.equals(dir)) {
                return;
            }
            unbind();
            dir = root;
            jsonl = dir.resolve("chunkgroups-oplog.jsonl");
            text = dir.resolve("chunkgroups-audit.log");
            recoverLineBoundary = true;
            for (Path file : filesNewestFirst()) {
                try {
                    if (Files.notExists(file)) {
                        continue;
                    }
                    HistoryScan scan = scanHistory(file);
                    seqCounter = Math.max(seqCounter, scan.maxSequence());
                    total += scan.count();
                } catch (IOException e) {
                    // Unknown high-water mark. Keep queries available and refuse new sequences.
                    seqCounter = Long.MAX_VALUE;
                    GroupMod.LOG.warn("Cannot recover operation log sequence from {}", file, e);
                }
            }
        }
    }

    public static void unbind() {
        synchronized (LOCK) {
            MEM.clear();
            dir = null;
            jsonl = null;
            text = null;
            seqCounter = 0;
            total = 0;
            recoverLineBoundary = false;
        }
    }

    private record HistoryScan(long maxSequence, long count) {
    }

    private static HistoryScan scanHistory(Path file) throws IOException {
        long invalid = 0;
        long maxSequence = 0;
        long count = 0;
        try (var reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                Entry entry = Entry.parse(line);
                if (entry == null) {
                    invalid++;
                    continue;
                }
                maxSequence = Math.max(maxSequence, entry.seq());
                count++;
            }
        }
        if (invalid > 0) {
            GroupMod.LOG.warn("Skipped {} malformed operation log entries in {}", invalid, file.getFileName());
        }
        return new HistoryScan(maxSequence, count);
    }

    private static boolean hasSequenceCapacity(int count) {
        if (count <= Long.MAX_VALUE - seqCounter) {
            return true;
        }
        GroupMod.LOG.warn("Operation log sequence unavailable or exhausted in {}", dir);
        return false;
    }

    /** append 是同步写，没有缓冲区；保留方法给生命周期调用，语义明确。 */
    public static void flush() {
    }

    // ---------------------------------------------------------------- 写入

    public static void record(Cat cat, String actor, String group, String action, String detail,
                              String dim, Integer x, Integer z) {
        List<ChunkCoordinate> one = List.of(new ChunkCoordinate(x == null ? Integer.MIN_VALUE : x,
                z == null ? Integer.MIN_VALUE : z));
        recordBatch(cat, actor, group, action, detail, dim, one, false);
    }

    /**
     * 严格审计写入：返回 true 表示 JSONL 主日志已经落盘。
     *
     * <p>用于 ACK 这类“审计失败必须保留 fault”的路径；普通操作日志继续用
     * {@link #record}，沿用“日志失败不影响主流程”的旧语义。
     */
    public static boolean recordChecked(Cat cat, String actor, String group, String action,
                                        String detail, String dim, Integer x, Integer z) {
        long now = System.currentTimeMillis();
        String by = actor == null || actor.isEmpty() ? "system" : actor;
        synchronized (LOCK) {
            if (jsonl == null || !hasSequenceCapacity(1)) {
                return false;
            }
            long seq = seqCounter + 1;
            Entry entry = new Entry(seq, now, cat == null ? Cat.SYSTEM : cat, by,
                    group, action == null ? "" : action, detail, dim,
                    x == null ? Integer.MIN_VALUE : x,
                    z == null ? Integer.MIN_VALUE : z);
            String json = entry.json() + "\n";
            if (!appendJsonChecked(json, entry.text())) {
                return false;
            }
            seqCounter = seq;
            MEM.addLast(entry);
            while (MEM.size() > MEM_KEEP) {
                MEM.removeFirst();
            }
            total++;
            return true;
        }
    }

    /**
     * 批量写（矩形/批量操作一次落盘，避免 4096 次开关文件把 tick 拖住）。
     *
     * @param coords     每格一条；坐标无效的用 Integer.MIN_VALUE
     * @param detailLine 每条都一样的明细
     */
    public static void recordBatch(Cat cat, String actor, String group, String action,
                                   String detailLine, String dim, List<ChunkCoordinate> coords,
                                   boolean strictPos) {
        if (coords.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String by = actor == null || actor.isEmpty() ? "system" : actor;
        List<Entry> entries = new ArrayList<>(coords.size());
        StringBuilder textLines = new StringBuilder(64);
        synchronized (LOCK) {
            if (jsonl == null || !hasSequenceCapacity(coords.size())) {
                return;
            }
            StringBuilder json = new StringBuilder(coords.size() * 160);
            long nextSeq = seqCounter;
            for (ChunkCoordinate c : coords) {
                Entry e = new Entry(++nextSeq, now, cat == null ? Cat.SYSTEM : cat, by,
                        group, action == null ? "" : action, detailLine, dim, c.x(), c.z());
                entries.add(e);
                json.append(e.json()).append('\n');
            }
            textLines.append(entries.get(0).text()).append("  ×").append(entries.size());
            if (!appendJsonChecked(json.toString(), textLines.toString())) {
                return;
            }
            seqCounter = nextSeq;
            for (Entry e : entries) {
                MEM.addLast(e);
                total++;
            }
            while (MEM.size() > MEM_KEEP) {
                MEM.removeFirst();
            }
        }
    }

    /** 严格写入 JSONL 主日志；text 副本失败不影响返回值。 */
    private static boolean appendJsonChecked(String jsonPayload, String textLine) {
        if (jsonl == null) {
            return false;
        }
        try {
            rotateIfNeeded();
            if (recoverLineBoundary && Files.exists(jsonl)) {
                try (var file = new RandomAccessFile(jsonl.toFile(), "r")) {
                    if (file.length() > 0) {
                        file.seek(file.length() - 1);
                        if (file.read() != '\n') {
                            jsonPayload = "\n" + jsonPayload;
                        }
                    }
                }
            }
            Files.writeString(jsonl, jsonPayload, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            recoverLineBoundary = false;
        } catch (Throwable t) {
            recoverLineBoundary = true;
            GroupMod.LOG.debug("oplog strict write failed: {}", t.toString());
            return false;
        }
        // 人类可读副本：老工具（grep、tail）仍然能直接看
        try {
            if (text != null && Files.exists(text) && Files.size(text) > MAX_FILE_BYTES) {
                Files.move(text, text.resolveSibling("chunkgroups-audit.log.1"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            Files.writeString(text, textLine + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable ignored) {
            // 副本写失败不影响 JSONL 主日志
        }
        return true;
    }

    /** 满 8MB 就滚动：oplog.jsonl.7 ← .6 ← … ← 当前文件。 */
    private static void rotateIfNeeded() {
        try {
            if (!Files.exists(jsonl) || Files.size(jsonl) < MAX_FILE_BYTES) {
                return;
            }
            Path oldest = jsonl.resolveSibling("chunkgroups-oplog.jsonl." + (MAX_FILES - 1));
            if (Files.isRegularFile(oldest)) {
                long removed = scanHistory(oldest).count();
                if (Files.deleteIfExists(oldest)) {
                    total = Math.max(0, total - removed);
                }
            }
            for (int i = MAX_FILES - 2; i >= 1; i--) {
                Path from = jsonl.resolveSibling("chunkgroups-oplog.jsonl." + i);
                Path to = jsonl.resolveSibling("chunkgroups-oplog.jsonl." + (i + 1));
                if (Files.exists(from)) {
                    Files.move(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Files.move(jsonl, jsonl.resolveSibling("chunkgroups-oplog.jsonl.1"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            GroupMod.LOG.debug("oplog rotate failed: {}", t.toString());
        }
    }

    // ---------------------------------------------------------------- 查询

    /** 内存里最近 n 条（新的在前）。 */
    public static List<Entry> recent(int n) {
        synchronized (LOCK) {
            List<Entry> out = new ArrayList<>(Math.min(n, MEM.size()));
            var it = MEM.descendingIterator();
            while (it.hasNext() && out.size() < n) {
                out.add(it.next());
            }
            return out;
        }
    }

    public static int memSize() {
        synchronized (LOCK) {
            return MEM.size();
        }
    }

    /** 总条数（含滚动文件）。 */
    public static long total() {
        synchronized (LOCK) {
            return total;
        }
    }

    /**
     * 从"最新"往旧翻：跳过 offset 条匹配项后取 limit 条。
     *
     * @param cat    null = 全部分类
     * @param needle 文本过滤（含组名/坐标/操作者），null = 不过滤
     */
    public static List<Entry> newest(Cat cat, String needle, long offset, int limit) {
        return query(cat, e -> needle == null || needle.isEmpty() || e.matches(needle),
                offset, limit);
    }

    /**
     * 结构化查询入口：从最新往旧翻，跳过 offset 条命中，取 limit 条。
     *
     * <p>{@code /cg log chunk <x> <z>}、{@code /cg log since <分钟>} 都走这里，
     * 不靠"在文本里搜子串"（那会把 112,34 也搜出 12,34）。
     */
    public static List<Entry> query(Cat cat, Predicate<Entry> keep, long offset, int limit) {
        synchronized (LOCK) {
            if (limit <= 0) {
                return List.of();
            }
            List<Entry> out = new ArrayList<>(Math.min(limit, 64));
            long[] skipped = {0};
            Predicate<Entry> keepBoth = e -> (cat == null || e.cat() == cat) && keep.test(e);

            // 1) 内存尾巴先给：进程刚启动、文件还没写完时也能查到
            List<Entry> mem = recent(MEM_KEEP);
            long minMemSeq = Long.MAX_VALUE;
            for (Entry e : mem) {
                minMemSeq = Math.min(minMemSeq, e.seq());
            }
            for (Entry e : mem) {
                if (!keepBoth.test(e)) {
                    continue;
                }
                if (skipped[0] < offset) {
                    skipped[0]++;
                    continue;
                }
                out.add(e);
                if (out.size() >= limit) {
                    return out;
                }
            }

            long floor = minMemSeq;
            final int maxDiskLines = 50_000;
            int[] scanned = {0};
            // 2) 再倒读磁盘；序号 >= 内存最小序号的条目已经在上面给过了，跳过；限制单次同步扫描行数防卡服
            for (Path file : filesNewestFirst()) {
                if (scanned[0] >= maxDiskLines) {
                    break;
                }
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                readFileReverse(file, line -> {
                    if (++scanned[0] > maxDiskLines) {
                        return false;
                    }
                    Entry e = Entry.parse(line);
                    if (e == null || (!mem.isEmpty() && e.seq() >= floor)) {
                        return true;
                    }
                    if (!keepBoth.test(e)) {
                        return true;
                    }
                    if (skipped[0] < offset) {
                        skipped[0]++;
                        return true;
                    }
                    out.add(e);
                    return out.size() < limit;
                });
                if (out.size() >= limit) {
                    break;
                }
            }
            return out;
        }
    }

    /** 按页码取（page 从 1 开始，1 = 最新）。 */
    public static List<Entry> page(Cat cat, String needle, int page, int size) {
        return page(cat, needle, page, size, false);
    }

    public static List<Entry> page(Cat cat, String needle, int page, int size, boolean lookAhead) {
        long p = Math.max(1, page);
        int s = Math.max(1, Math.min(200, size));
        return newest(cat, needle, (p - 1) * s, s + (lookAhead ? 1 : 0));
    }

    /** 全部导出到文件（返回写出的行数与路径）。 */
    public static Dump dumpAll() {
        synchronized (LOCK) {
            if (dir == null) {
                return new Dump(null, 0);
            }
            // 归一化成绝对路径：dir 是 "./world171" 这种相对路径，直接打印会出现 ".\world171\.\xxx" 的丑陋回显
            Path target = dir.resolve("chunkgroups-oplog-export-"
                    + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".jsonl")
                    .toAbsolutePath().normalize();
            long lines = 0;
            try (var writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                for (Path file : filesOldestFirst()) {
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.isBlank()) {
                                continue;
                            }
                            writer.write(line);
                            writer.write('\n');
                            lines++;
                        }
                    }
                }
            } catch (Throwable t) {
                GroupMod.LOG.warn("oplog export failed: {}", t.toString());
                try {
                    Files.deleteIfExists(target);
                } catch (Throwable ignored) {
                }
                return new Dump(null, 0);
            }
            return new Dump(target, lines);
        }
    }

    public record Dump(Path path, long lines) {
    }

    /** 分类计数（最近 sample 条里各有多少）。 */
    public static java.util.Map<Cat, Integer> catCounts(int sample) {
        java.util.Map<Cat, Integer> counts = new java.util.EnumMap<>(Cat.class);
        for (Entry e : recent(Math.max(1, sample))) {
            counts.merge(e.cat(), 1, Integer::sum);
        }
        return counts;
    }

    // ---------------------------------------------------------------- 倒读文件

    private static List<Path> filesNewestFirst() {
        List<Path> files = new ArrayList<>();
        if (jsonl == null) {
            return files;
        }
        files.add(jsonl);
        for (int i = 1; i < MAX_FILES; i++) {
            files.add(jsonl.resolveSibling("chunkgroups-oplog.jsonl." + i));
        }
        return files;
    }

    private static List<Path> filesOldestFirst() {
        List<Path> files = new ArrayList<>(filesNewestFirst());
        Collections.reverse(files);
        return files;
    }

    /**
     * 从文件尾往前按块读，遇到完整行就回调；回调返回 false 表示停止。
     * 这样查第 5000 条不需要把整个文件读进内存。
     */
    private static void readFileReverse(Path file, Predicate<String> onLine) {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long pos = raf.length();
            byte[] block = new byte[READ_BLOCK];
            var reversed = new ByteArrayOutputStream();
            while (pos > 0) {
                int read = (int) Math.min(block.length, pos);
                pos -= read;
                raf.seek(pos);
                raf.readFully(block, 0, read);
                for (int i = read - 1; i >= 0; i--) {
                    if (block[i] == '\n') {
                        if (!emitLine(reversed, onLine)) {
                            return;
                        }
                    } else {
                        reversed.write(block[i]);
                    }
                }
            }
            emitLine(reversed, onLine);
        } catch (IOException e) {
            GroupMod.LOG.debug("oplog read failed {}: {}", file.getFileName(), e.toString());
        }
    }

    private static boolean emitLine(ByteArrayOutputStream reversed, Predicate<String> onLine) {
        if (reversed.size() == 0) {
            return true;
        }
        byte[] bytes = reversed.toByteArray();
        reversed.reset();
        for (int i = 0, j = bytes.length - 1; i < j; i++, j--) {
            byte first = bytes[i];
            bytes[i] = bytes[j];
            bytes[j] = first;
        }
        String line = new String(bytes, StandardCharsets.UTF_8).trim();
        return line.isEmpty() || onLine.test(line);
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "-";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    // ---------------------------------------------------------------- 旧 API 兼容

    /** 旧 {@link Audit#log} 只有一行文本：按动作文字猜分类。 */
    static Cat infer(String action, String detail) {
        String text = (action == null ? "" : action) + " " + (detail == null ? "" : detail);
        if (text.contains("区块") || text.contains("fillat") || text.contains("removeat")
                || text.contains("chunk")) {
            return Cat.CHUNK;
        }
        if (text.contains("速度") || text.contains("随机刻") || text.contains("状态")
                || text.contains("定时") || text.contains("later") || text.contains("speed")) {
            return Cat.TICK;
        }
        if (text.contains("建组") || text.contains("删组") || text.contains("复制组")
                || text.contains("合并组") || text.contains("改名") || text.contains("清空组")) {
            return Cat.GROUP;
        }
        if (text.contains("队伍") || text.contains("入队") || text.contains("踢")) {
            return Cat.TEAM;
        }
        if (text.contains("额度") || text.contains("配额") || text.contains("池")
                || text.contains("预留")) {
            return Cat.QUOTA;
        }
        if (text.contains("申请")) {
            return Cat.APPLY;
        }
        if (text.contains("reload") || text.contains("成本") || text.contains("上限")) {
            return Cat.ADMIN;
        }
        return Cat.SYSTEM;
    }
}
