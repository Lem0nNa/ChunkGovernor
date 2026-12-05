package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.Teams;
import chunkgroups.ui.Dash;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

/** 聊天面板命令：/cg my、/cg admin、/cg top、/cg panel。 */
public final class DashCommands {
    private DashCommands() {
    }

    /** 执行面板渲染并捕获异常（面板出错时给出可读信息，而不是只报“未知错误”）。 */
    private static int render(CommandSourceStack src, Runnable body) {
        try {
            body.run();
            return 1;
        } catch (Throwable t) {
            src.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "\u00a7c面板错误: " + t));
            t.printStackTrace();
            return 0;
        }
    }

    /** /cg my ：玩家自己的队伍面板。 */
    static LiteralArgumentBuilder<CommandSourceStack> my() {
        return Commands.literal("my")
                .executes(ctx -> render(ctx.getSource(),
                        () -> Dash.player(ctx.getSource(), null)))
                .then(Commands.literal("top").executes(ctx -> render(ctx.getSource(),
                        () -> Dash.myTop(ctx.getSource()))))
                .then(Commands.literal("groups").executes(ctx -> render(ctx.getSource(),
                        () -> Dash.groups(ctx.getSource(), true, null))))
                .then(Commands.literal("chunks")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    ChunkGroup group = Groups.get(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    return render(ctx.getSource(),
                                            () -> Dash.chunks(ctx.getSource(), group, null));
                                })));
    }

    /** /cg admin ：服务器总览（OP）。 */
    static LiteralArgumentBuilder<CommandSourceStack> admin() {
        return Commands.literal("admin")
                .requires(CommandSupport::isOp)
                .executes(ctx -> render(ctx.getSource(),
                        () -> Dash.admin(ctx.getSource(), null)))
                .then(Commands.literal("newgroup").executes(ctx -> {
                    net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        return CommandSupport.fail(ctx.getSource(), "只有玩家能按脚下建组");
                    }
                    net.minecraft.world.level.ChunkPos pos = player.chunkPosition();
                    String name = "srv_" + pos.x + "_" + pos.z;
                    String dimension = Groups.dim(ctx.getSource().getLevel());
                    ChunkGroup group = Groups.get(name);
                    if (group != null && !group.dimension.equals(dimension)) {
                        return CommandSupport.fail(ctx.getSource(), "同名组已存在于其他维度：" + name);
                    }
                    if (group != null && !chunkgroups.core.Teams.SERVER_TEAM.equals(group.owner)) {
                        return CommandSupport.fail(ctx.getSource(),
                                "同名组已存在且属于队伍 " + group.owner + "：" + name);
                    }
                    String owner = Groups.ownerOf(dimension, pos.x, pos.z);
                    if (owner != null && !owner.equals(name)) {
                        return CommandSupport.fail(ctx.getSource(), "区块已属于组 " + owner);
                    }
                    boolean created = false;
                    if (group == null) {
                        group = Groups.create(name, dimension,
                                chunkgroups.core.Teams.SERVER_TEAM);
                        created = true;
                    }
                    if (!group.containsChunk(pos.x, pos.z)) {
                        ChunkOps.Result added = ChunkOps.addOne(ctx.getSource(), group, pos.x, pos.z);
                        if (!added.ok()) {
                            if (created) {
                                Groups.delete(name, false);
                                Groups.save();
                            }
                            return ChunkOps.report(ctx.getSource(), added);
                        }
                    } else {
                        Groups.save();
                    }
                    return render(ctx.getSource(), () -> Dash.serverTeam(ctx.getSource(),
                            "已建 server 组 " + name + "，含区块 " + pos.x + "," + pos.z));
                }))
                .then(Commands.literal("addchunk")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return CommandSupport.fail(ctx.getSource(), "只有玩家能加脚下区块");
                                    }
                                    ChunkGroup group = Groups.get(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    String playerDim = Groups.dim(player.level());
                                    if (!playerDim.equals(group.dimension)) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致");
                                    }
                                    net.minecraft.world.level.ChunkPos pos = player.chunkPosition();
                                    ChunkOps.Result r = ChunkOps.addOne(ctx.getSource(), group,
                                            pos.x, pos.z);
                                    if (!r.ok()) {
                                        return ChunkOps.report(ctx.getSource(), r);
                                    }
                                    final String note = r.message();
                                    return render(ctx.getSource(), () -> Dash.serverTeam(
                                            ctx.getSource(), note));
                                })))
                .then(Commands.literal("removechunk")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return CommandSupport.fail(ctx.getSource(), "只有玩家能移除脚下区块");
                                    }
                                    ChunkGroup group = Groups.get(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    String playerDim = Groups.dim(player.level());
                                    if (!playerDim.equals(group.dimension)) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致");
                                    }
                                    net.minecraft.world.level.ChunkPos pos = player.chunkPosition();
                                    ChunkOps.Result r = ChunkOps.removeOne(ctx.getSource(), group,
                                            pos.x, pos.z);
                                    if (!r.ok()) {
                                        return ChunkOps.report(ctx.getSource(), r);
                                    }
                                    final String note = r.message();
                                    return render(ctx.getSource(), () -> Dash.serverTeam(
                                            ctx.getSource(), note));
                                })))
                .then(Commands.literal("groups").executes(ctx -> render(ctx.getSource(),
                        () -> Dash.groups(ctx.getSource(), false, null))))
                .then(Commands.literal("chunks")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    ChunkGroup group = Groups.get(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    return render(ctx.getSource(),
                                            () -> Dash.chunks(ctx.getSource(), group, null, 1));
                                })
                                // /cg admin chunks <组> page <n>：200 条之外也能翻到
                                .then(Commands.literal("page")
                                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                                .executes(ctx -> {
                                                    ChunkGroup group = Groups.get(
                                                            StringArgumentType.getString(ctx, "name"));
                                                    if (group == null) {
                                                        return CommandSupport.noGroup(ctx.getSource());
                                                    }
                                                    int page = IntegerArgumentType.getInteger(ctx, "page");
                                                    return render(ctx.getSource(),
                                                            () -> Dash.chunks(ctx.getSource(), group, null, page));
                                                })))));
    }

    /**
     * /cg dump &lt;组&gt; [page &lt;n&gt;]：**任何玩家都能用的全量区块清单**。
     *
     * <p>为什么单开一条：{@code cg admin chunks} 要求权限等级 ≥2，普通玩家拿不到，
     * 于是客户端（cgmap）只有"自己队伍那点数据"，别人的组全糊成一个颜色、远处整片画成空闲。
     * 全量坐标本身不是秘密（13×13 地图里本来就逐格可见，只是分页限制看不见全貌），
     * 所以这里放开权限，只读、分页、和 admin 版本共用同一份渲染。
     *
     * <p>客户端就是靠它把"每组自己的颜色 + 全量归属"拉到本地，普通玩家也能看到。
     */
    static LiteralArgumentBuilder<CommandSourceStack> dump() {
        return Commands.literal("dump")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            ChunkGroup group = Groups.get(StringArgumentType.getString(ctx, "name"));
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            return render(ctx.getSource(),
                                    () -> Dash.chunks(ctx.getSource(), group, null, 1));
                        })
                        .then(Commands.literal("page")
                                .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> {
                                            ChunkGroup group = Groups.get(
                                                    StringArgumentType.getString(ctx, "name"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            int page = IntegerArgumentType.getInteger(ctx, "page");
                                            return render(ctx.getSource(),
                                                    () -> Dash.chunks(ctx.getSource(), group, null, page));
                                        }))));
    }

    /** /cg log：完整操作日志（OP）。 */
    static LiteralArgumentBuilder<CommandSourceStack> log() {
        return Commands.literal("log")
                .requires(CommandSupport::isOp)
                .executes(ctx -> show(ctx.getSource(), null, null, 1, 15))
                .then(Commands.argument("n", IntegerArgumentType.integer(1, 100))
                        .executes(ctx -> show(ctx.getSource(), null, null, 1,
                                IntegerArgumentType.getInteger(ctx, "n"))))
                // 翻页：/cg log page 3（每页 20，1 = 最新）
                .then(Commands.literal("page")
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                .executes(ctx -> show(ctx.getSource(), null, null,
                                        IntegerArgumentType.getInteger(ctx, "page"), 20))))
                // 分类：/cg log cat chunk 30
                .then(Commands.literal("cat")
                        .then(Commands.argument("cat", StringArgumentType.word())
                                .executes(ctx -> showCat(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "cat"), 20))
                                .then(Commands.argument("n", IntegerArgumentType.integer(1, 100))
                                        .executes(ctx -> showCat(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "cat"),
                                                IntegerArgumentType.getInteger(ctx, "n"))))))
                // 关键字：/cg log find g1
                .then(Commands.literal("find")
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> show(ctx.getSource(), null,
                                        StringArgumentType.getString(ctx, "text"), 1, 20))))
                // 按组：/cg log group g1 [page]
                .then(Commands.literal("group")
                        .then(Commands.argument("group", StringArgumentType.word())
                                .executes(ctx -> query(ctx.getSource(), 1,
                                        "group=" + StringArgumentType.getString(ctx, "group")))
                                .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> query(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "page"),
                                                "group=" + StringArgumentType.getString(ctx, "group"))))))
                // 按区块：/cg log chunk 12 34 [page] —— 回答"这块地谁动过"
                .then(Commands.literal("chunk")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> query(ctx.getSource(), 1,
                                                "chunk=" + IntegerArgumentType.getInteger(ctx, "x")
                                                        + "," + IntegerArgumentType.getInteger(ctx, "z")))
                                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                                .executes(ctx -> query(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "page"),
                                                        "chunk=" + IntegerArgumentType.getInteger(ctx, "x")
                                                                + "," + IntegerArgumentType.getInteger(ctx, "z")))))))
                // 按操作者：/cg log by Steve [page]
                .then(Commands.literal("by")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> query(ctx.getSource(), 1,
                                        "by=" + StringArgumentType.getString(ctx, "name")))
                                .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> query(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "page"),
                                                "by=" + StringArgumentType.getString(ctx, "name"))))))
                // 统一查询：/cg log q <page> [cat=xx] [by=玩家] [group=组] [chunk=x,z] [since=分钟] [文字]
                .then(Commands.literal("q")
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                .executes(ctx -> query(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "page"), ""))
                                .then(Commands.argument("spec", StringArgumentType.greedyString())
                                        .executes(ctx -> query(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "page"),
                                                StringArgumentType.getString(ctx, "spec"))))))
                // 最近 N 分钟：/cg log since 60 [page]
                .then(Commands.literal("since")
                        .then(Commands.argument("minutes", IntegerArgumentType.integer(1, 100000))
                                .executes(ctx -> query(ctx.getSource(), 1,
                                        "since=" + IntegerArgumentType.getInteger(ctx, "minutes")))
                                .then(Commands.argument("page", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> query(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "page"),
                                                "since=" + IntegerArgumentType.getInteger(ctx, "minutes"))))))
                .then(Commands.literal("stat").executes(ctx -> stat(ctx.getSource())))
                .then(Commands.literal("json").executes(ctx -> json(ctx.getSource(), 5))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 50))
                                .executes(ctx -> json(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "n")))))
                .then(Commands.literal("export").executes(ctx -> export(ctx.getSource())));
    }

    /**
     * 分页展示日志。
     *
     * <p>“共 N 条”只在<b>不带过滤</b>时才敢写：{@code OpLog.total()} 是整库行数（走的是文件行数统计，
     * 常数代价），而分类/关键词过滤要命中总数就得把 8×8MB 全扫一遍，翻一页日志付不起这个代价。
     * 所以过滤态改成“再多取一条”判断是否还有下一页——多读 1 条是常数代价，结论一样可靠。
     */
    private static int show(CommandSourceStack src, chunkgroups.core.OpLog.Cat cat,
                            String needle, int page, int size) {
        boolean filtered = cat != null || (needle != null && !needle.isBlank());
        // 多取 1 条当“还有下一页”的探针
        java.util.List<chunkgroups.core.OpLog.Entry> probe =
                chunkgroups.core.OpLog.page(cat, needle, page, size, true);
        boolean hasMore = probe.size() > size;
        java.util.List<chunkgroups.core.OpLog.Entry> entries =
                hasMore ? probe.subList(0, size) : probe;
        long total = chunkgroups.core.OpLog.total();
        StringBuilder sb = new StringBuilder(String.format(java.util.Locale.ROOT,
                filtered
                        ? "\u00a7e=== 操作日志 · %s%s · 第 %d 页（本页 %d 条）\u00a7e==="
                        : "\u00a7e=== 操作日志 · %s%s · 第 %d 页 · 共 %d 条\u00a7e===",
                cat == null ? "全部" : cat.label(),
                needle == null ? "" : "（含“" + needle + "”）",
                page, filtered ? entries.size() : total));
        if (entries.isEmpty()) {
            sb.append("\n\u00a7f（这一页没有记录）");
        }
        for (chunkgroups.core.OpLog.Entry entry : entries) {
            sb.append("\n\u00a77").append(entry.text());
        }
        sb.append("\n\u00a7f").append(pageHint(cat, needle, page, size, total, filtered, hasMore));
        src.sendSuccess(() -> net.minecraft.network.chat.Component.literal(sb.toString()), false);
        return 1;
    }

    private static int showCat(CommandSourceStack src, String rawCat, int size) {
        chunkgroups.core.OpLog.Cat parsed = chunkgroups.core.OpLog.Cat.parseOrNull(rawCat);
        if (parsed == null) {
            return CommandSupport.fail(src, "未知分类：" + rawCat + "（可选：" + ExtraCommands.catList() + "）");
        }
        return show(src, parsed, null, 1, size);
    }

    private static String pageHint(chunkgroups.core.OpLog.Cat cat, String needle, int page,
                                   int size, long total, boolean filtered, boolean hasMore) {
        long pages = Math.max(1, (total + size - 1) / size);
        boolean more = filtered ? hasMore : page < pages;
        if (more) {
            String nextCmd;
            if (filtered) {
                StringBuilder spec = new StringBuilder();
                if (cat != null) {
                    spec.append(" cat=").append(cat.name().toLowerCase(java.util.Locale.ROOT));
                }
                if (needle != null) {
                    spec.append(" ").append(needle);
                }
                nextCmd = "/cg log q " + (page + 1) + spec;
            } else {
                nextCmd = "/cg log page " + (page + 1);
            }
            return "下一页 " + nextCmd
                    + " · 分类 " + ExtraCommands.catList() + " · 导出 /cg log export";
        }
        return (filtered ? "已到最后一页" : "已到最后一页（共 " + pages + " 页）")
                + " · 分类 " + ExtraCommands.catList() + " · 导出 /cg log export";
    }

    /**
     * 统一日志查询：{@code /cg log q <page> [spec]} 与所有过滤子命令共用的实现。
     *
     * <p>spec 里每个词二选一：{@code key=value}（cat/by/group/chunk/since）或裸文字（全文包含）。
     * 例：{@code /cg log q 2 by=Steve group=g1}。分页与 {@link #show} 一样用"多取一条"判有无下一页，
     * 所以过滤态不会为了统计总数把整个日志扫一遍。
     */
    private static int query(CommandSourceStack src, int page, String spec) {
        chunkgroups.core.OpLog.Cat cat = null;
        String by = null;
        String group = null;
        Integer cx = null;
        Integer cz = null;
        long after = Long.MIN_VALUE;
        java.util.List<String> words = new java.util.ArrayList<>();
        if (spec != null) {
            for (String raw : spec.trim().split("\\s+")) {
                if (raw.isEmpty()) {
                    continue;
                }
                String key;
                String value;
                int eq = raw.indexOf('=');
                if (eq > 0) {
                    key = raw.substring(0, eq).toLowerCase(java.util.Locale.ROOT);
                    value = raw.substring(eq + 1);
                } else {
                    key = "";
                    value = raw;
                }
                switch (key) {
                    case "cat" -> {
                        chunkgroups.core.OpLog.Cat parsed = chunkgroups.core.OpLog.Cat.parseOrNull(value);
                        if (parsed == null) {
                            return CommandSupport.fail(src,
                                    "未知分类：" + value + "（可选：" + ExtraCommands.catList() + "）");
                        }
                        cat = parsed;
                    }
                    case "by", "actor", "player" -> by = value;
                    case "group", "g" -> group = value;
                    case "chunk" -> {
                        int comma = value.indexOf(',');
                        try {
                            int parsedX = Integer.parseInt(comma >= 0 ? value.substring(0, comma) : value);
                            Integer parsedZ = comma >= 0 ? Integer.valueOf(value.substring(comma + 1)) : null;
                            cx = parsedX;
                            cz = parsedZ;
                        } catch (NumberFormatException e) {
                            words.add(raw);
                        }
                    }
                    case "since" -> {
                        try {
                            long mins = Long.parseLong(value);
                            if (mins < 1 || mins > 525_600L) {
                                return CommandSupport.fail(src, "since 分钟数必须在 1..525600 之间");
                            }
                            after = System.currentTimeMillis() - mins * 60_000L;
                        } catch (NumberFormatException e) {
                            words.add(raw);
                        }
                    }
                    case "" -> words.add(value);
                    default -> words.add(raw);
                }
            }
        }
        String needle = words.isEmpty() ? null : String.join(" ", words).toLowerCase(java.util.Locale.ROOT);

        int size = 20;
        chunkgroups.core.OpLog.Cat fCat = cat;
        String fBy = by;
        String fGroup = group;
        Integer fx = cx;
        Integer fz = cz;
        long fAfter = after;
        java.util.function.Predicate<chunkgroups.core.OpLog.Entry> keep = e -> {
            if (fCat != null && e.cat() != fCat) {
                return false;
            }
            if (fBy != null && !fBy.equalsIgnoreCase(e.actor())) {
                return false;
            }
            if (fGroup != null && !fGroup.equalsIgnoreCase(e.group())) {
                return false;
            }
            if (fx != null
                    && !(e.hasPos() && e.x() == fx && (fz == null || e.z() == fz))) {
                return false;
            }
            if (fAfter != Long.MIN_VALUE && e.time() < fAfter) {
                return false;
            }
            return needle == null || e.text().toLowerCase(java.util.Locale.ROOT).contains(needle);
        };

        java.util.List<chunkgroups.core.OpLog.Entry> probe = chunkgroups.core.OpLog.query(
                null, keep, (page - 1L) * size, size + 1);
        boolean hasMore = probe.size() > size;
        java.util.List<chunkgroups.core.OpLog.Entry> entries =
                hasMore ? new java.util.ArrayList<>(probe.subList(0, size)) : probe;

        StringBuilder label = new StringBuilder();
        if (cat != null) {
            label.append("分类 ").append(cat.label());
        }
        if (by != null) {
            label.append(label.isEmpty() ? "" : " · ").append("操作者 ").append(by);
        }
        if (group != null) {
            label.append(label.isEmpty() ? "" : " · ").append("组 ").append(group);
        }
        if (cx != null) {
            label.append(label.isEmpty() ? "" : " · ")
                    .append("区块 [").append(cx).append(',')
                    .append(cz == null ? "?" : cz).append(']');
        }
        if (after != Long.MIN_VALUE) {
            label.append(label.isEmpty() ? "" : " · ").append("最近 ")
                    .append((System.currentTimeMillis() - after) / 60_000L).append(" 分钟");
        }
        if (needle != null) {
            label.append(label.isEmpty() ? "" : " · ").append('“').append(needle).append('”');
        }
        if (label.isEmpty()) {
            label.append("全部");
        }

        StringBuilder sb = new StringBuilder(String.format(java.util.Locale.ROOT,
                "\u00a7e=== 操作日志 · %s · 第 %d 页（本页 %d 条）\u00a7e===",
                label, page, entries.size()));
        if (entries.isEmpty()) {
            sb.append("\n\u00a7f（没有符合条件的记录）");
        }
        for (chunkgroups.core.OpLog.Entry entry : entries) {
            sb.append("\n\u00a77").append(entry.text());
        }
        String nextSpec = spec == null ? "" : " " + spec.trim();
        sb.append("\n\u00a7f").append(hasMore
                ? "下一页 /cg log q " + (page + 1) + nextSpec
                : "已到最后一页");
        sb.append(" · 过滤键 cat=/by=/group=/chunk=x,z/since=分钟");
        src.sendSuccess(() -> net.minecraft.network.chat.Component.literal(sb.toString()), false);
        return 1;
    }

    private static int stat(CommandSourceStack src) {
        StringBuilder sb = new StringBuilder("\u00a7e=== 日志统计 ===\u00a7e");
        sb.append("\n\u00a7f总条数 ").append(chunkgroups.core.OpLog.total())
                .append(" · 内存缓存 ").append(chunkgroups.core.OpLog.memSize());
        java.util.Map<chunkgroups.core.OpLog.Cat, Integer> counts =
                chunkgroups.core.OpLog.catCounts(chunkgroups.core.OpLog.memSize());
        sb.append("\n\u00a7f最近 ").append(chunkgroups.core.OpLog.memSize()).append(" 条分类：");
        if (counts.isEmpty()) {
            sb.append("（空）");
        }
        counts.forEach((cat, n) -> sb.append(cat.label()).append(' ').append(n).append("  "));
        sb.append("\n\u00a7f文件 world/chunkgroups-oplog.jsonl（8MB×8 滚动）"
                + "\n\u00a7f人类可读副本 world/chunkgroups-audit.log");
        return CommandSupport.ok(src, sb.toString());
    }

    private static int json(CommandSourceStack src, int n) {
        java.util.List<chunkgroups.core.OpLog.Entry> entries = chunkgroups.core.OpLog.recent(n);
        StringBuilder sb = new StringBuilder("{\"cg\":\"oplog\",\"entries\":[");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(entries.get(i).json());
        }
        sb.append("]}");
        return CommandSupport.ok(src, sb.toString());
    }

    private static int export(CommandSourceStack src) {
        chunkgroups.core.OpLog.Dump dump = chunkgroups.core.OpLog.dumpAll();
        if (dump.path() == null) {
            return CommandSupport.fail(src, "导出失败：世界目录不可用");
        }
        return CommandSupport.ok(src, "已导出 " + dump.lines() + " 条 → " + dump.path());
    }

    /** /cg top groups|chunks|teams [n] （OP）。 */
    static LiteralArgumentBuilder<CommandSourceStack> top() {
        return Commands.literal("top")
                .requires(CommandSupport::isOp)
                .executes(ctx -> render(ctx.getSource(),
                        () -> Dash.topGroups(ctx.getSource(), 10)))
                .then(Commands.literal("groups")
                        .executes(ctx -> render(ctx.getSource(),
                                () -> Dash.topGroups(ctx.getSource(), 10)))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 50))
                                .executes(ctx -> render(ctx.getSource(),
                                        () -> Dash.topGroups(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "n"))))))
                .then(Commands.literal("chunks")
                        .executes(ctx -> render(ctx.getSource(),
                                () -> Dash.topChunks(ctx.getSource(), 10)))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 50))
                                .executes(ctx -> render(ctx.getSource(),
                                        () -> Dash.topChunks(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "n"))))))
                .then(Commands.literal("teams")
                        .executes(ctx -> render(ctx.getSource(),
                                () -> Dash.topTeams(ctx.getSource(), 0)))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 50))
                                .executes(ctx -> render(ctx.getSource(),
                                        () -> Dash.topTeams(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "n"))))));
    }

    /** /cg panel group|team|admin|my ：面板跳转。 */
    static LiteralArgumentBuilder<CommandSourceStack> panel() {
        return Commands.literal("panel")
                .executes(ctx -> render(ctx.getSource(),
                        () -> Dash.player(ctx.getSource(), null)))
                .then(Commands.literal("server")
                        .requires(CommandSupport::isOp)
                        .executes(ctx -> render(ctx.getSource(),
                                () -> Dash.serverTeam(ctx.getSource(), null))))
                .then(Commands.literal("admin")
                        .requires(CommandSupport::isOp)
                        .executes(ctx -> render(ctx.getSource(),
                                () -> Dash.admin(ctx.getSource(), null))))
                .then(Commands.literal("my").executes(ctx -> render(ctx.getSource(),
                        () -> Dash.player(ctx.getSource(), null))))
                .then(Commands.literal("group")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    ChunkGroup group = Groups.get(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)
                                            && !CommandSupport.isOp(ctx.getSource())) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    final ChunkGroup target = group;
                                    return render(ctx.getSource(),
                                            () -> Dash.group(ctx.getSource(), target, null));
                                })))
                .then(Commands.literal("team")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> {
                                    Teams.Team team = Teams.resolve(
                                            StringArgumentType.getString(ctx, "name"));
                                    if (team == null) {
                                        return CommandSupport.fail(ctx.getSource(), "没有这个队伍");
                                    }
                                    if (!CommandSupport.isOp(ctx.getSource())
                                            && !team.name.equals(
                                                    CommandSupport.teamOf(ctx.getSource()))) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "只能查看自己队伍");
                                    }
                                    final Teams.Team targetTeam = team;
                                    return render(ctx.getSource(),
                                            () -> Dash.team(ctx.getSource(), targetTeam, null));
                                })));
    }
}
