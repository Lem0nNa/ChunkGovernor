package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import chunkgroups.core.CostService;
import chunkgroups.core.OpLog;
import chunkgroups.core.ServerLoad;
import chunkgroups.core.Teams;
import chunkgroups.core.Undo;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.RandomTickControl;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 补齐旧命令树缺的那一批（见 cgmap README §12），外加"单区块 / 区域占用查询"。
 *
 * <p>单独成文件而不是继续往 {@code ChunkCommands} 里塞：这些命令多为"批量/查询"语义，
 * 和逐个区块的增删不是一类；集中在这里也便于对照 README 的清单逐条核对。
 *
 * <p>所有新命令都保持老命令的三条规矩：权限先判、失败给中文原因、成功进 undo（能撤的就撤）。
 */
public final class ExtraCommands {
    private ExtraCommands() {
    }

    private static String actor(CommandSourceStack src) {
        return ChunkOps.actor(src);
    }

    // ---------------------------------------------------------------- removefillat

    /** {@code /cg removefillat <组> <x1> <z1> <x2> <z2>}：矩形移除（一条命令顶几千条 removeat）。 */
    static LiteralArgumentBuilder<CommandSourceStack> removeFillAt() {
        return Commands.literal("removefillat")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                        .executes(ctx -> {
                                                            ChunkGroup group = Groups.get(
                                                                    StringArgumentType.getString(ctx, "name"));
                                                            if (group == null) {
                                                                return CommandSupport.noGroup(ctx.getSource());
                                                            }
                                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                                return CommandSupport.notYours(ctx.getSource(), group);
                                                            }
                                                            ChunkOps.Result r = ChunkOps.removeRect(
                                                                    ctx.getSource(), group,
                                                                    arg(ctx, "x1"), arg(ctx, "z1"),
                                                                    arg(ctx, "x2"), arg(ctx, "z2"));
                                                            if (!r.ok()) {
                                                                return ChunkOps.report(ctx.getSource(), r);
                                                            }
                                                            return CommandSupport.ok(ctx.getSource(),
                                                                    r.message() + "  (/cg undo 可撤销)");
                                                        }))))));
    }

    // ---------------------------------------------------------------- xorbit

    /** {@code /cg xorbit <组> <x1> <z1> <x2> <z2>}：选区翻转（本组的删掉、空闲的加进来）。 */
    static LiteralArgumentBuilder<CommandSourceStack> xorBit() {
        return Commands.literal("xorbit")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                        .executes(ctx -> {
                                                            ChunkGroup group = Groups.get(
                                                                    StringArgumentType.getString(ctx, "name"));
                                                            if (group == null) {
                                                                return CommandSupport.noGroup(ctx.getSource());
                                                            }
                                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                                return CommandSupport.notYours(ctx.getSource(), group);
                                                            }
                                                            ChunkOps.Result r = ChunkOps.xorRect(
                                                                    ctx.getSource(), group,
                                                                    arg(ctx, "x1"), arg(ctx, "z1"),
                                                                    arg(ctx, "x2"), arg(ctx, "z2"));
                                                            if (!r.ok()) {
                                                                return ChunkOps.report(ctx.getSource(), r);
                                                            }
                                                            return CommandSupport.ok(ctx.getSource(),
                                                                    r.message() + "  (/cg undo 可撤销)");
                                                        }))))));
    }

    // ---------------------------------------------------------------- createfill

    /**
     * {@code /cg createfill <名> <x1> <z1> <x2> <z2>}：建组 + 填充一条命令。
     *
     * <p>做成原子的：填充失败（超预算/超配额/面积过大）就把刚建的组删掉，不留一个空组碍事。
     * 这正是"新建 + fillat"两步式最烦人的地方——第一步成功、第二步失败，列表里多一个垃圾组。
     */
    static LiteralArgumentBuilder<CommandSourceStack> createFill() {
        return Commands.literal("createfill")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                        .executes(ctx -> {
                                                            String name = StringArgumentType.getString(ctx, "name");
                                                            if (!name.matches("[A-Za-z0-9_.\\-]+")) {
                                                                return CommandSupport.fail(ctx.getSource(),
                                                                        "组名只能包含字母、数字和 _ . -");
                                                            }
                                                            if (Groups.get(name) != null) {
                                                                return CommandSupport.fail(ctx.getSource(),
                                                                        "组已存在: " + name);
                                                            }
                                                            // 坐标只解析一次：后面的守卫、填充、审计都用这组值，
                                                            // 避免多次 arg() 之间出现不一致（也省掉重复解析）。
                                                            int x1 = arg(ctx, "x1");
                                                            int z1 = arg(ctx, "z1");
                                                            int x2 = arg(ctx, "x2");
                                                            int z2 = arg(ctx, "z2");
                                                            // 先做选区合法性检查，再碰任何有副作用的路径：
                                                            // 非法选区在这里直接拒绝，不建组、不写盘、不记审计、不压撤销。
                                                            // addRect 内部仍保留同一道守卫，作为直接调用者的纵深防御。
                                                            if (!CommandSupport.areaOk(ctx.getSource(), x1, z1, x2, z2)) {
                                                                return 0;
                                                            }
                                                            String owner = CommandSupport.teamOf(ctx.getSource());
                                                            if (owner.isEmpty()) {
                                                                return CommandSupport.fail(ctx.getSource(), "权限不足");
                                                            }
                                                            ServerLevel level = CommandSupport.level(ctx.getSource());
                                                            String dim = Groups.dim(level);
                                                            ChunkGroup group = Groups.create(name, dim, owner);
                                                            ChunkOps.Result r = ChunkOps.addRect(ctx.getSource(), group,
                                                                    x1, z1, x2, z2, false);
                                                            if (!r.ok() || group.chunkCount() == 0) {
                                                                // 回滚：组刚建出来就要删干净（不留空组）
                                                                Groups.delete(name, false);
                                                                Groups.save();
                                                                return r.ok()
                                                                        ? CommandSupport.fail(ctx.getSource(),
                                                                                "所选区域没有可加入的区块，已取消建组")
                                                                        : ChunkOps.report(ctx.getSource(), r);
                                                            }
                                                            Groups.save();
                                                            Undo.pushMemberEdit(actor(ctx.getSource()), ChunkOps.actorId(ctx.getSource()),
                                                                    group, null, "createfill " + name, () -> {
                                                                        if (Groups.get(group.name) != group) {
                                                                            throw new IllegalStateException(
                                                                                    "组已删除或替换：" + group.name);
                                                                        }
                                                                        Groups.delete(group.name, false);
                                                                        Groups.save();
                                                                    });
                                                            chunkgroups.core.Audit.logGroup(actor(ctx.getSource()),
                                                                    name, "建组+填充",
                                                                    String.format("矩形 %d,%d → %d,%d",
                                                                            x1, z1, x2, z2));
                                                            return CommandSupport.ok(ctx.getSource(),
                                                                    "created " + name + " · " + r.message()
                                                                            + "  (/cg undo 可撤销建组)");
                                                        }))))));
    }

    // ---------------------------------------------------------------- state（批量）

    /**
     * {@code /cg state <PAUSED|ALWAYS|NORMAL|UNLOADED> <组...>}：批量改状态。
     *
     * <p>过载时最常用的一条：一次把五个组冻结／一次把临时组全交回原版。
     * {@code *} 表示"当前维度里我能管的全部组"，OP 用 {@code *} 等于"全服降载"。
     */
    static LiteralArgumentBuilder<CommandSourceStack> state() {
        return Commands.literal("state")
                .then(Commands.argument("target", StringArgumentType.word())
                        .then(Commands.argument("names", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    GroupMode state;
                                    try {
                                        state = parseState(StringArgumentType.getString(ctx, "target"));
                                    } catch (IllegalArgumentException e) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "状态只能是 PAUSED / ALWAYS / NORMAL / UNLOADED");
                                    }
                                    List<ChunkGroup> targets = resolveGroups(ctx.getSource(),
                                            StringArgumentType.getString(ctx, "names"));
                                    if (targets.isEmpty()) {
                                        return CommandSupport.fail(ctx.getSource(), "没有匹配的组");
                                    }
                                    if (state == GroupMode.ALWAYS) {
                                        double serverMs = ServerLoad.avgMs(ctx.getSource().getServer());
                                        if (serverMs > Teams.serverBudgetMs) {
                                            return CommandSupport.fail(ctx.getSource(), String.format(Locale.ROOT,
                                                    "服务器 MSPT 超预算（%.1f / %dms），先降载再加常加载",
                                                    serverMs, Teams.serverBudgetMs));
                                        }
                                    }
                                    int ok = 0;
                                    List<String> errors = new ArrayList<>();
                                    for (ChunkGroup group : targets) {
                                        if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                            errors.add(group.name + "（属于 " + group.owner + "）");
                                            continue;
                                        }
                                        String err = Groups.setState(group, state);
                                        if (err != null) {
                                            errors.add(group.name + "：" + err);
                                        } else {
                                            ok++;
                                        }
                                    }
                                    StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                                            "%s × %d 组", state.name(), ok));
                                    if (!errors.isEmpty()) {
                                        sb.append("；失败 ").append(errors.size()).append("：");
                                        sb.append(String.join("；", errors.subList(0, Math.min(3, errors.size()))));
                                        if (errors.size() > 3) {
                                            sb.append("…");
                                        }
                                        CommandSupport.ok(ctx.getSource(), sb.toString());
                                        return ok > 0 ? 1 : 0;
                                    }
                                    return CommandSupport.ok(ctx.getSource(), sb.toString());
                                })));
    }

    private static GroupMode parseState(String raw) {
        return switch (raw.toUpperCase(Locale.ROOT)) {
            case "PAUSED", "PAUSE", "冻结" -> GroupMode.PAUSED;
            case "ALWAYS", "常加载" -> GroupMode.ALWAYS;
            case "NORMAL", "原版" -> GroupMode.NORMAL;
            case "UNLOADED", "UNLOAD", "卸载" -> GroupMode.UNLOADED;
            default -> throw new IllegalArgumentException(raw);
        };
    }

    /** 名字列表 → 组对象；支持 {@code *}（当前维度、我能管的全部）。 */
    private static List<ChunkGroup> resolveGroups(CommandSourceStack src, String raw) {
        String dim = Groups.dim(src.getLevel());
        java.util.Set<ChunkGroup> out = new java.util.LinkedHashSet<>();
        for (String token : raw.trim().split("\\s+")) {
            if (token.isEmpty()) {
                continue;
            }
            if (token.equals("*") || token.equalsIgnoreCase("all")) {
                for (ChunkGroup group : Groups.all().values()) {
                    if (group.dimension.equals(dim) && CommandSupport.canManage(src, group)) {
                        out.add(group);
                    }
                }
                continue;
            }
            ChunkGroup group = Groups.get(token);
            if (group != null) {
                out.add(group);
            }
        }
        return new ArrayList<>(out);
    }

    // ---------------------------------------------------------------- rename

    /** {@code /cg rename <旧> <新>}：只换名字，区块/状态/速度/颜色全部原样带过去。 */
    static LiteralArgumentBuilder<CommandSourceStack> rename() {
        return Commands.literal("rename")
                .then(Commands.argument("from", StringArgumentType.word())
                        .then(Commands.argument("to", StringArgumentType.word())
                                .executes(ctx -> {
                                    String from = StringArgumentType.getString(ctx, "from");
                                    String to = StringArgumentType.getString(ctx, "to");
                                    ChunkGroup group = Groups.get(from);
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    if (!to.matches("[A-Za-z0-9_.\\-]+")) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "组名只能包含字母、数字和 _ . -");
                                    }
                                    if (Groups.get(to) != null) {
                                        return CommandSupport.fail(ctx.getSource(), "目标组名已存在: " + to);
                                    }
                                    String actor = actor(ctx.getSource());
                                    if (!Groups.rename(from, to, actor)) {
                                        return CommandSupport.fail(ctx.getSource(), "改名失败");
                                    }
                                    Undo.pushMemberEdit(actor, ChunkOps.actorId(ctx.getSource()), group, null,
                                            "改名 " + from + " -> " + to, () -> {
                                        if (Groups.get(to) != group || !to.equals(group.name)) {
                                            throw new IllegalStateException("组已改名、删除或被替换：" + to);
                                        }
                                        if (!Groups.rename(to, from, actor)) {
                                            throw new IllegalStateException("无法恢复原组名：" + from);
                                        }
                                    });
                                    return CommandSupport.ok(ctx.getSource(),
                                            "renamed " + from + " -> " + to + "  (/cg undo 可撤销)");
                                })));
    }

    // ---------------------------------------------------------------- color

    /** {@code /cg color <组> <#RRGGBB|none>}：给组指定颜色，客户端地图/热力都用它。 */
    static LiteralArgumentBuilder<CommandSourceStack> color() {
        return Commands.literal("color")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            ChunkGroup group = Groups.get(StringArgumentType.getString(ctx, "name"));
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            return CommandSupport.ok(ctx.getSource(), group.name + " 颜色 "
                                    + (group.color == null ? "自动（按名字散列）" : group.color));
                        })
                        // 这里必须用 greedyString：Brigadier 的 word() 走 readUnquotedString()，
                        // 允许字符集里没有 '#'（引号也救不了它，因为 word() 压根不读引号），
                        // 所以 "#FF8800" 用 word() 必然报 "Expected whitespace to end one argument"。
                        // greedy 吃剩下的原文，什么字符都收；进来再统一剥引号、补 '#'。
                        .then(Commands.argument("value", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ChunkGroup group = Groups.get(StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    String raw = StringArgumentType.getString(ctx, "value").trim()
                                            .replace("\"", "").replace("'", "").trim();
                                    String old = group.color;
                                    if (raw.equalsIgnoreCase("none") || raw.equalsIgnoreCase("auto")
                                            || raw.equalsIgnoreCase("clear")) {
                                        group.color = null;
                                    } else {
                                        String hex = raw.startsWith("#") ? raw : "#" + raw;
                                        if (!hex.matches("#[0-9A-Fa-f]{6}")) {
                                            return CommandSupport.fail(ctx.getSource(),
                                                    "颜色要写成 #RRGGBB（例如 #4C8DFF）或 none");
                                        }
                                        group.color = hex.toUpperCase(Locale.ROOT);
                                    }
                                    Groups.save();
                                    chunkgroups.core.Audit.logGroup(actor(ctx.getSource()), group.name,
                                            "组颜色", (old == null ? "auto" : old) + " -> "
                                                    + (group.color == null ? "auto" : group.color));
                                    return CommandSupport.ok(ctx.getSource(), group.name + " 颜色 → "
                                            + (group.color == null ? "自动" : group.color));
                                })));
    }

    // ---------------------------------------------------------------- cost chunk / area

    /**
     * {@code /cg cost chunk [x z]}：单区块占用。
     *
     * <p>回答"这块地到底谁在吃 CPU"：归属组、状态、票级、实体/方块实体/计划刻、
     * EWMA 微秒、换算成的 ms/tick、在本维度的成本排名。
     */
    static void costChunk(CommandSourceStack src, int x, int z) {
        ServerLevel level = CommandSupport.level(src);
        String dim = Groups.dim(level);
        ChunkPos pos = new ChunkPos(x, z);
        long key = pos.toLong();
        String owner = Groups.ownerOf(dim, x, z);
        ChunkGroup group = owner == null ? null : Groups.get(owner);
        boolean loaded = level.getChunkSource().hasChunk(x, z);
        // 1.0.4 起只有真实计时一个数据源（近似估算已删），这里不再做数据源分派
        CostMeter meter = CostMeter.INSTANCE;
        CostMeter.Sources byClass = meter.chunkSources(dim, key);
        boolean sampled = meter.hasSample(dim, key);
        double dimAvg = CostService.dimAvgUs(dim);
        double us = byClass.totalUs();
        if (!RandomTickControl.INSTANCE.charge()) {
            us -= byClass.randomUs();   // 关掉随机刻折算时不计随机刻那部分
        }
        int rank = meter.rankOf(dim, key);
        int sampledCount = meter.sampledChunks(dim);
        // 不再用旧的 factor 折算：份额来自 Raw Billing，未采样区块按"组内归一化单轮成本 ×
        // 有效轮数"补，与 /cg cost 的 charged 口径一致。
        double share = 1.0;
        double inferredUs = dimAvg;
        if (group != null) {
            CostService.CostEstimateDetails d = CostService.details(group);
            share = d.billing().share();
            inferredUs = d.basePassUs() * d.executionPasses();
        }
        if (!sampled) {
            us = inferredUs;
        }
        double ms = us * share / 1000.0;
        double peak = group == null ? us : meter.maxChunkUs(group.name);

        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "=== 占用 · 区块 [%d,%d] · %s · 方块 %d,%d ===",
                x, z, shortDim(dim), x * 16 + 8, z * 16 + 8));
        if (group == null) {
            sb.append(String.format(Locale.ROOT,
                    "%n归属 空闲（不属于任何组） 队=- 速度=-"));
        } else {
            sb.append(String.format(Locale.ROOT,
                    "%n归属 %s [%s] 队=%s 速度=%d%% 随机刻=%s",
                    group.name, Groups.modeLabel(group), group.owner, group.speedPercent,
                    randomTickText(group)));
        }
        sb.append(String.format(Locale.ROOT, "%n加载 %s", Groups.diag(level, pos)));
        if (!loaded) {
            sb.append(String.format(Locale.ROOT,
                    "%n成本 未加载 → 本 tick 不 tick，成本记 0（组估算也只算已加载区块）"));
        } else {
            sb.append(String.format(Locale.ROOT,
                    "%n成本 %.3fms/tick · 本区块 %.0fµs（%s）· 归因 %.2f · 峰值 %.0fµs",
                    ms, us, sampled ? "实测样本" : "按组内单轮成本推断", share, peak));
        }
        if (rank > 0) {
            sb.append(String.format(Locale.ROOT, " · 全维第 %d/%d%s", rank, sampledCount,
                    sampled ? "" : "（推断位次）"));
        }
        if (!sampled) {
            sb.append(String.format(Locale.ROOT,
                    "%n样本 本区块还没有样本，推断基线 %.0fµs（本维度已采样 %d 块）",
                    dimAvg, sampledCount));
        }
        sb.append(String.format(Locale.ROOT,
                "%n分类 随机刻 %.0fµs · 实体 %.0fµs · 方块实体 %.0fµs · 计划刻 %.0fµs",
                byClass.randomUs(), byClass.entityUs(), byClass.beUs(), byClass.scheduledUs()));
        if (group != null) {
            CostService.Estimate est = CostService.estimate(group);
            sb.append(String.format(Locale.ROOT,
                    "%n全组 %.2fms（实测 %.0fµs + 推断 %.0fµs，已载 %d/%d 区块%s）",
                    CostService.estimateMs(group), est.measuredUs(), est.inferredUs(),
                    est.loadedChunks(), est.totalChunks(),
                    CostService.estimateCapped(group) ? "，已按 MSPT 归一" : ""));
        }
        sb.append(String.format(Locale.ROOT,
                "%n提示 /cg cost area %d %d %d %d 可看周围一片的合计",
                x - 1, z - 1, x + 1, z + 1));
        CommandSupport.ok(src, sb.toString());
    }

    /**
     * {@code /cg cost area <x1> <z1> <x2> <z2> [速度%]}：区域占用。
     *
     * <p>用来回答"把这一片 32×32 都加进来，服务器顶不顶得住"：合计 ms、占预算比例、
     * 归属分布、最贵的几格、以及按当前速度折算后的数字。
     */
    static void costArea(CommandSourceStack src, int x1, int z1, int x2, int z2, int speed) {
        if (!CommandSupport.areaOk(src, x1, z1, x2, z2)) {
            return;
        }
        ServerLevel level = CommandSupport.level(src);
        String dim = Groups.dim(level);
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);
        // 面积用饱和 long 计算：旧写法 (maxX-minX+1)*(maxZ-minZ+1) 在 int 上会溢出成 0/负数
        long total = CommandSupport.area(x1, z1, x2, z2);
        Map<Long, String> owners = Groups.ownerSnapshot(dim);
        double sumUs = 0;
        double inferredUs = 0;
        double peakUs = 0;
        int loaded = 0;
        int[] peakAt = {0, 0};
        int free = 0;
        double avgUs = CostService.dimAvgUs(dim);
        Map<String, Integer> byGroup = new LinkedHashMap<>();
        List<Object[]> hot = new ArrayList<>();
        // long 循环变量：maxX/maxZ 为 Integer.MAX_VALUE 时 int 的 x++ 会回绕成负数，永不结束
        for (long xl = minX; xl <= maxX; xl++) {
            int x = (int) xl;
            for (long zl = minZ; zl <= maxZ; zl++) {
                int z = (int) zl;
                long key = ChunkPos.asLong(x, z);
                boolean loadedHere = level.getChunkSource().hasChunk(x, z);
                double us = 0;
                if (loadedHere) {
                    loaded++;
                    if (CostService.hasSample(dim, key)) {
                        us = CostService.chunkUs(dim, key);
                        sumUs += us;
                    } else {
                        us = avgUs;
                        inferredUs += us;
                    }
                    if (us > peakUs) {
                        peakUs = us;
                        peakAt[0] = x;
                        peakAt[1] = z;
                    }
                }
                String owner = owners.get(key);
                if (owner == null) {
                    free++;
                } else {
                    byGroup.merge(owner, 1, Integer::sum);
                }
                hot.add(new Object[]{x, z, us, owner});
            }
        }
        double factor = CostService.factorOfSpeed(Math.max(0, Math.min(Groups.MAX_SPEED, speed)));
        double ms = (sumUs + inferredUs) * factor / 1000.0;
        double serverMs = ServerLoad.avgMs(src.getServer());
        double budget = Math.max(1, Teams.serverBudgetMs);
        double usedAll = 0;
        for (ChunkGroup g : Groups.all().values()) {
            if (g.dimension.equals(dim)) {
                usedAll += CostService.estimateMs(g);
            }
        }
        double perChunkUs = (sumUs + inferredUs) / Math.max(1, loaded);

        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "=== 占用 · 区域 [%d,%d] → [%d,%d] · %s · %d 区块（已载 %d） ===",
                minX, minZ, maxX, maxZ, shortDim(dim), total, loaded));
        StringBuilder ownerLine = new StringBuilder();
        for (Map.Entry<String, Integer> e : byGroup.entrySet()) {
            if (!ownerLine.isEmpty()) {
                ownerLine.append(" · ");
            }
            ownerLine.append(e.getKey()).append(' ').append(e.getValue());
        }
        ownerLine.append(" · 空闲 ").append(free);
        sb.append(String.format(Locale.ROOT, "%n归属 %s", ownerLine));
        sb.append(String.format(Locale.ROOT,
                "%n合计 %.2fms/tick（%d%% 口径 ×%.2f）· 实测 %.2fms + 推断 %.2fms",
                ms, Math.max(0, Math.min(Groups.MAX_SPEED, speed)), factor,
                sumUs * factor / 1000.0, inferredUs * factor / 1000.0));
        sb.append(String.format(Locale.ROOT,
                "%n每区块 已载均 %.0fµs / 折算 %.0fµs · 峰值 %.0fµs [%d,%d] · 未载区块按 0 计",
                perChunkUs, perChunkUs * factor, peakUs, peakAt[0], peakAt[1]));
        sb.append(String.format(Locale.ROOT,
                "%n占比 服务器预算 %.0f%%（MSPT %.2f/%.0fms · 组已占 %.2fms）",
                ms / budget * 100, serverMs, budget, usedAll));
        double effectiveUs = perChunkUs * factor;
        sb.append(String.format(Locale.ROOT, "%n准入 剩余预算 %.2fms ≈ %s 区块（按本区折算均值估）",
                Math.max(0, budget - usedAll), chunksByBudget(budget - usedAll, effectiveUs)));

        // 队伍额度：控制器（玩家）自己没有队就不显示
        Teams.Team team = Teams.get(CommandSupport.teamOf(src));
        if (team != null && !team.isServer()) {
            double used = Teams.usedMs(team);
            sb.append(String.format(Locale.ROOT,
                    "%n队伍 %s %.2f/%.1fms · 剩余 %.2fms ≈ %s 区块",
                    team.name, used, team.quotaMs, Math.max(0, team.quotaMs - used),
                    chunksByBudget(team.quotaMs - used, effectiveUs)));
        }

        hot.sort(Comparator.comparingDouble((Object[] a) -> (double) a[2]).reversed());
        StringBuilder hotLine = new StringBuilder();
        for (int i = 0; i < Math.min(5, hot.size()); i++) {
            Object[] h = hot.get(i);
            // 先拆箱成局部 double：直接写 (double) h[2] 会“拆箱再装箱”，白跑一次 valueOf
            double cost = ((Number) h[2]).doubleValue();
            if (cost <= 0) {
                break;
            }
            if (!hotLine.isEmpty()) {
                hotLine.append(" · ");
            }
            hotLine.append(String.format(Locale.ROOT, "[%d,%d] %.0fµs %s",
                    h[0], h[1], h[2],
                    h[3] == null ? "空闲" : h[3]));
        }
        if (!hotLine.isEmpty()) {
            sb.append(String.format(Locale.ROOT, "%n最贵 %s", hotLine));
        }
        sb.append(String.format(Locale.ROOT,
                "%n提示 /cg cost chunk <x> <z> 看单格；速度参数可试 /cg cost area .. 200"));
        CommandSupport.ok(src, sb.toString());
    }

    private static String randomTickText(ChunkGroup group) {
        int value = chunkgroups.ext.RandomTickControl.INSTANCE.resolveValue(
                group.randomTicks, group.speedPercent);
        return (group.randomTicks < 0 ? "auto→" : "") + value + "x";
    }

    private static String shortDim(String dim) {
        return chunkgroups.execution.minecraft.GroupReport.shortDim(dim);
    }

    /**
     * 剩余预算能再塞多少区块。
     *
     * <p>按“本区已载均值”折算，没有样本时均值是 0，除下去会得到 5e10 这种天文数字
     * （旧输出就直接这么印）。没有样本就老实说"暂无样本"，别编一个数出来。
     */
    private static String chunksByBudget(double remainingMs, double perChunkUs) {
        if (perChunkUs < 0.05) {
            return "暂无样本";
        }
        return String.format(Locale.ROOT, "%.0f", Math.max(0, remainingMs) * 1000.0 / perChunkUs);
    }

    private static int arg(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, String name) {
        return IntegerArgumentType.getInteger(ctx, name);
    }

    /**
     * {@code /cg list json}：给脚本/外部工具/客户端用的全量快照（客户端不必解析中文）。
     *
     * <p>1.0.5 起这条不只是"导出"：客户端把它当<b>1 秒一次的高频通道</b>用
     * （见 cgmap 的 {@code CostData.feedJson}），所以这里要把面板渲染真正需要的量都带上——
     * mspt、预算、每组总 ms 与四类分项、峰值、已载区块数。以前只有 estMs，
     * 客户端拿到也没法画分项，只能干等 {@code /cg cost} 那张人读表。
     */
    static void listJsonPrint(CommandSourceStack src) {
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        root.addProperty("cg", "groups");
        root.addProperty("version", 2);
        root.addProperty("dim", Groups.dim(src.getLevel()));
        root.addProperty("mspt", ServerLoad.avgMs(src.getServer()));
        root.addProperty("budgetMs", Math.max(1.0, Teams.serverBudgetMs));
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        double allMs = 0;
        for (ChunkGroup group : Groups.all().values()) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", group.name);
            o.addProperty("dim", group.dimension);
            o.addProperty("owner", group.owner);
            o.addProperty("state", group.state.name());
            o.addProperty("label", Groups.modeLabel(group));
            o.addProperty("speed", group.speedPercent);
            o.addProperty("randomTicks", group.randomTicks);
            o.addProperty("chunks", group.chunkCount());
            o.addProperty("budget", group.budgetChunks);
            o.addProperty("radius", group.nearRadius);
            o.addProperty("activate", group.activate);
            if (group.color != null) {
                o.addProperty("color", group.color);
            }
            CostService.CostEstimateDetails d = CostService.details(group);
            CostService.Estimate est = d.estimate();
            double estMs = d.billed().ms();
            o.addProperty("estMs", estMs);
            allMs += estMs;
            // 未归因的**实况合计**（µs/事件 + µs/tick 的历史兼容口径）。
            // 归因份额为 0 的组 estMs 恒为 0——那是"CG 没在给它记账"，不是"它不耗资源"。
            // 客户端拿这个数兜底，才不会把正在跑的组显示成 0.00ms。
            o.addProperty("realMs", est.totalUs() / 1000.0);
            o.addProperty("factor", CostService.factor(group));
            o.addProperty("measuredMs", est.measuredUs() / 1000.0);
            o.addProperty("inferredMs", est.inferredUs() / 1000.0);
            o.addProperty("loaded", est.loadedChunks());
            o.addProperty("peakUs", CostService.maxChunkUs(group));
            o.addProperty("capped", d.billed().capped());
            // F03 新增：归因份额 + 两种**Effective** 轮数。倍率徽标只准用 executionPasses。
            o.addProperty("attributable", d.billing().share());
            o.addProperty("executionPasses", d.executionPasses());
            o.addProperty("measuredPasses", d.measuredPasses());
            com.google.gson.JsonObject sources = new com.google.gson.JsonObject();
            CostMeter.Sources s = CostMeter.INSTANCE.sourcesOf(group.name);
            sources.addProperty("randomMs", s.randomUs() / 1000.0);
            sources.addProperty("entityMs", s.entityUs() / 1000.0);
            sources.addProperty("blockEntityMs", s.beUs() / 1000.0);
            sources.addProperty("scheduledMs", s.scheduledUs() / 1000.0);
            o.add("sources", sources);
            arr.add(o);
        }
        root.addProperty("totalMs", allMs);
        root.add("groups", arr);
        CommandSupport.ok(src, root.toString());
    }

    /** {@code /cg undo list} / {@code /cg undo <n>} 的展示与执行。 */
    static void undoList(CommandSourceStack src) {
        boolean op = CommandSupport.isOp(src);
        List<Undo.Entry> entries = Undo.entries(actor(src), ChunkOps.actorId(src), op);
        StringBuilder sb = new StringBuilder("\u00a7e=== 撤销栈（" + entries.size() + " 条，1 = 最近）\u00a7e===");
        if (entries.isEmpty()) {
            sb.append("\n\u00a7f（没有可撤销的操作）");
        }
        for (int i = 0; i < entries.size(); i++) {
            Undo.Entry e = entries.get(i);
            sb.append(String.format(Locale.ROOT, "%n\u00a7f%d. %s\u00a7f  由 %s",
                    i + 1, e.description(), e.actor()));
        }
        if (!entries.isEmpty()) {
            sb.append("\n\u00a7f/cg undo <n> 撤销第 n 条；/cg undo 撤销最近一条");
        }
        CommandSupport.ok(src, sb.toString());
    }

    static int undoNth(CommandSourceStack src, int n) {
        boolean op = CommandSupport.isOp(src);
        var entries = Undo.entries(actor(src), ChunkOps.actorId(src), op);
        if (n > entries.size()) {
            return CommandSupport.fail(src, "没有第 " + n + " 条可撤销操作");
        }
        Undo.Entry entry = entries.get(n - 1);
        try {
            entry.revert().run();
        } catch (Undo.RetryLater e) {
            return CommandSupport.fail(src, e.getMessage());
        } catch (RuntimeException e) {
            Undo.remove(entry);
            return CommandSupport.fail(src, "撤销失败: " + e);
        }
        Undo.remove(entry);
        chunkgroups.core.Audit.log(actor(src), "撤销", entry.description());
        return CommandSupport.ok(src, "已撤销：" + entry.description());
    }

    /** 供 {@code /cg log} 用的分类名（空格分隔显示）。 */
    static String catList() {
        StringBuilder sb = new StringBuilder();
        for (OpLog.Cat cat : OpLog.Cat.values()) {
            if (!sb.isEmpty()) {
                sb.append('/');
            }
            sb.append(cat.name().toLowerCase(Locale.ROOT));
        }
        return sb.toString();
    }
}

