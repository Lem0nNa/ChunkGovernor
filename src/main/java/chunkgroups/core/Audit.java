package chunkgroups.core;

import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审计日志门面：老调用点不变，内部全部落到 {@link OpLog}。
 *
 * <p>历史上这里只有"最近 200 条 + 一行文本"，于是 {@code /cg log} 既翻不到历史，
 * 也没法按区块/组过滤。现在：
 * <ul>
 *   <li>每条都带分类、组名、维度、区块坐标（旧调用点按文字自动推断，新调用点显式传）；</li>
 *   <li>内存只做缓存，真正的历史在 {@code world/chunkgroups-oplog.jsonl}，可无限翻页；</li>
 *   <li>同时继续写 {@code world/chunkgroups-audit.log}，老的 grep/tail 工作流不受影响。</li>
 * </ul>
 */
public final class Audit {
    /** 坐标形如 "12,34"（区块坐标），只在明细里出现时抓取。 */
    private static final Pattern POS = Pattern.compile("(?<![\\d-])(-?\\d+)\\s*,\\s*(-?\\d+)(?!\\d)");

    private Audit() {
    }

    public static void bind(MinecraftServer server) {
        OpLog.bind(server);
    }

    /** 老 API：只有一行文字，分类/组名/坐标靠推断。 */
    public static void log(String actor, String action, String detail) {
        String text = (action == null ? "" : action) + " " + (detail == null ? "" : detail);
        OpLog.record(OpLog.infer(action, detail), actor, guessGroup(action, detail),
                action, detail, null, posX(text), posZ(text));
    }

    /** 新区块操作：带坐标与组名，之后能用 {@code /cg log chunk <x> <z>} 精确翻出来。 */
    public static void logChunk(String actor, String group, String action, String detail,
                                String dim, int x, int z) {
        OpLog.record(OpLog.Cat.CHUNK, actor, group, action, detail, dim, x, z);
    }

    public static void logGroup(String actor, String group, String action, String detail) {
        OpLog.record(OpLog.Cat.GROUP, actor, group, action, detail, null, null, null);
    }

    public static void logTick(String actor, String group, String action, String detail) {
        OpLog.record(OpLog.Cat.TICK, actor, group, action, detail, null, null, null);
    }

    /** 通用：显式指定分类（team/quota/apply/admin 用）。 */
    public static void logCat(OpLog.Cat cat, String actor, String group, String action,
                              String detail, String dim, Integer x, Integer z) {
        OpLog.record(cat, actor, group, action, detail, dim, x, z);
    }

    /** 最近 n 条（新的在前）的纯文本，供 {@code /cg log} 老用法与面板使用。 */
    public static List<String> recent(int n) {
        List<OpLog.Entry> entries = OpLog.recent(Math.max(1, n));
        List<String> out = new java.util.ArrayList<>(entries.size());
        for (OpLog.Entry e : entries) {
            out.add(e.text());
        }
        return out;
    }

    public static List<OpLog.Entry> entries(int n) {
        return OpLog.recent(Math.max(1, n));
    }

    public static int size() {
        return OpLog.memSize();
    }

    public static long total() {
        return OpLog.total();
    }

    /** 从动作文字里猜组名：逐个 token 去注册表里查，命中就用它。 */
    private static String guessGroup(String action, String detail) {
        String text = (action == null ? "" : action) + " " + (detail == null ? "" : detail);
        try {
            for (String token : text.split("\\s+")) {
                String name = token.trim();
                if (name.isEmpty() || name.length() > 64) {
                    continue;
                }
                if (chunkgroups.Groups.get(name) != null) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
            // 启动早期注册表还没就绪：不猜，留空
        }
        return null;
    }

    private static Integer posX(String text) {
        Matcher m = POS.matcher(text);
        if (!m.find()) {
            return null;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer posZ(String text) {
        Matcher m = POS.matcher(text);
        if (!m.find()) {
            return null;
        }
        try {
            return Integer.parseInt(m.group(2));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
