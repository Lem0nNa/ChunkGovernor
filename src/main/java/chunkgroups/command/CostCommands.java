package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.CostService;
import chunkgroups.core.Teams;
import chunkgroups.ext.CostMeter;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** /cg cost：成本表、JSON、排行。 */
final class CostCommands {
    private CostCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> cost() {
        return Commands.literal("cost")
                .requires(CommandSupport::isOp)
                .executes(ctx -> table(ctx.getSource(), null))
                .then(Commands.literal("reset").executes(ctx -> {
                    CostService.reset();
                    CostMeter.INSTANCE.reset();
                    return CommandSupport.ok(ctx.getSource(), "cost samples cleared");
                }))
                // /cg cost chunk [x z]：单区块占用（谁在吃 CPU、多少 µs、排第几）
                .then(Commands.literal("chunk")
                        .executes(ctx -> {
                            net.minecraft.server.level.ServerPlayer player =
                                    ctx.getSource().getPlayer();
                            if (player == null) {
                                return CommandSupport.fail(ctx.getSource(),
                                        "控制台请写坐标：/cg cost chunk <x> <z>");
                            }
                            chunkgroups.command.ExtraCommands.costChunk(ctx.getSource(),
                                    player.chunkPosition().x, player.chunkPosition().z);
                            return 1;
                        })
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            chunkgroups.command.ExtraCommands.costChunk(ctx.getSource(),
                                                    IntegerArgumentType.getInteger(ctx, "x"),
                                                    IntegerArgumentType.getInteger(ctx, "z"));
                                            return 1;
                                        }))))
                // /cg cost area <x1> <z1> <x2> <z2> [速度%]：一片地的合计占用与准入评估
                .then(Commands.literal("area")
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                        .executes(ctx -> {
                                                            chunkgroups.command.ExtraCommands.costArea(
                                                                    ctx.getSource(),
                                                                    IntegerArgumentType.getInteger(ctx, "x1"),
                                                                    IntegerArgumentType.getInteger(ctx, "z1"),
                                                                    IntegerArgumentType.getInteger(ctx, "x2"),
                                                                    IntegerArgumentType.getInteger(ctx, "z2"),
                                                                    100);
                                                            return 1;
                                                        })
                                                        .then(Commands.argument("speed",
                                                                        IntegerArgumentType.integer(1, 1000))
                                                                .executes(ctx -> {
                                                                    chunkgroups.command.ExtraCommands.costArea(
                                                                            ctx.getSource(),
                                                                            IntegerArgumentType.getInteger(ctx, "x1"),
                                                                            IntegerArgumentType.getInteger(ctx, "z1"),
                                                                            IntegerArgumentType.getInteger(ctx, "x2"),
                                                                            IntegerArgumentType.getInteger(ctx, "z2"),
                                                                            IntegerArgumentType.getInteger(ctx, "speed"));
                                                                    return 1;
                                                                })))))))
                .then(Commands.literal("real")
                        .then(Commands.argument("state", StringArgumentType.word())
                                .executes(ctx -> {
                                    String raw = StringArgumentType.getString(ctx, "state")
                                            .toLowerCase(java.util.Locale.ROOT);
                                    boolean on;
                                    if (raw.equals("on") || raw.equals("true")) {
                                        on = true;
                                    } else if (raw.equals("off") || raw.equals("false")) {
                                        on = false;
                                    } else {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "用法：/cg cost real on|off");
                                    }
                                    if (!on) {
                                        // 1.0.4 删掉了近似估算：关掉精确计时就等于没有任何成本数据，
                                        // 这里不再真的关，只明确告诉管理员。
                                        return CommandSupport.fail(ctx.getSource(),
                                                "1.0.4 起精确计时常开（近似估算已删除），off 已无意义");
                                    }
                                    CostMeter.INSTANCE.setRealEnabled(true);
                                    CostMeter.INSTANCE.reset();
                                    CostService.reset();
                                    Groups.rebuildScheduledCostIndex(ctx.getSource().getServer());
                                    Groups.save();
                                    chunkgroups.core.Audit.log("admin", "真实成本", "开");
                                    return CommandSupport.ok(ctx.getSource(),
                                            "真实成本 -> 开（精确计时，清空旧样本）");
                                })))
                .then(Commands.literal("json").executes(ctx -> {
                    com.google.gson.JsonObject root = new com.google.gson.JsonObject();
                    com.google.gson.JsonArray teams = new com.google.gson.JsonArray();
                    for (Teams.Team team : Teams.all().values()) {
                        if (team.isServer()) {
                            continue;
                        }
                        com.google.gson.JsonObject t = new com.google.gson.JsonObject();
                        t.addProperty("name", team.name);
                        t.addProperty("usedMs", Teams.usedMs(team));
                        t.addProperty("quotaMs", team.quotaMs);
                        com.google.gson.JsonArray groups = new com.google.gson.JsonArray();
                        for (ChunkGroup group : Teams.groupsOf(team)) {
                            com.google.gson.JsonObject g = new com.google.gson.JsonObject();
                            g.addProperty("name", group.name);
                            g.addProperty("chunks", group.chunkCount());
                            g.addProperty("speed", group.speedPercent);
                            g.addProperty("randomTicks", group.randomTicks);
                            g.addProperty("randomTicksResolved",
                                    chunkgroups.ext.RandomTickControl.INSTANCE.resolveValue(
                                            group.randomTicks, group.speedPercent));
                            if (CostMeter.INSTANCE.realEnabled()) {
                                CostMeter.Sources s = CostMeter.INSTANCE.sourcesOf(group.name);
                                com.google.gson.JsonObject src = new com.google.gson.JsonObject();
                                src.addProperty("randomMs", s.randomUs() / 1000.0);
                                src.addProperty("entityMs", s.entityUs() / 1000.0);
                                src.addProperty("blockEntityMs", s.beUs() / 1000.0);
                                src.addProperty("scheduledMs", s.scheduledUs() / 1000.0);
                                g.add("sources", src);
                            }
                            CostService.CostEstimateDetails d = CostService.details(group);
                            g.addProperty("estMs", d.billed().ms());
                            g.addProperty("capped", d.billed().capped());
                            // 与 /cg cost json 的组条目同口径：份额 + 两种 Effective 轮数
                            g.addProperty("attributable", d.billing().share());
                            g.addProperty("executionPasses", d.executionPasses());
                            g.addProperty("measuredPasses", d.measuredPasses());
                            groups.add(g);
                        }
                        t.add("groups", groups);
                        teams.add(t);
                    }
                    root.add("teams", teams);
                    root.addProperty("real", CostMeter.INSTANCE.realEnabled());
                    return CommandSupport.ok(ctx.getSource(), root.toString());
                }))
                .then(Commands.literal("top")
                        .executes(ctx -> top(ctx.getSource(), 5))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 50))
                                .executes(ctx -> top(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "n")))))
                .then(Commands.argument("team", StringArgumentType.string())
                        .executes(ctx -> table(ctx.getSource(),
                                StringArgumentType.getString(ctx, "team"))));
    }

    private static int table(CommandSourceStack src, String filter) {
        boolean byGroup = filter != null && Groups.get(filter) != null;
        Teams.Team resolvedTeam = (!byGroup && filter != null) ? Teams.resolve(filter) : null;
        String teamFilter = resolvedTeam != null ? resolvedTeam.name : filter;
        List<ChunkGroup> groups = new ArrayList<>();
        for (ChunkGroup group : Groups.all().values()) {
            if (!byGroup && !group.dimension.equals(Groups.dim(src.getLevel()))) {
                continue;
            }
            if (filter == null
                    || (byGroup ? filter.equals(group.name) : teamFilter.equals(group.owner))) {
                groups.add(group);
            }
        }
        if (groups.isEmpty()) {
            return CommandSupport.ok(src, "没有组可统计");
        }
        groups.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());
        double total = 0;
        double rawTotal = 0;
        double sumMeasured = 0;
        double sumInferred = 0;
        int sumLoaded = 0;
        int sumChunks = 0;
        boolean anyCapped = false;
        double detachedMs = 0;
        for (ChunkGroup group : groups) {
            CostService.CostEstimateDetails d = CostService.details(group);
            CostService.Estimate est = d.estimate();
            double share = d.billing().share();
            total += d.billed().ms();
            rawTotal += est.totalUs() * share / 1000.0;
            sumMeasured += est.measuredUs() * share;
            sumInferred += est.inferredUs() * share;
            sumLoaded += est.loadedChunks();
            sumChunks += est.totalChunks();
            anyCapped |= d.billed().capped();
            // 归因份额是 0 的组（原版/暂停）：CG 不给它记账，但服务器照样在为它们花时间。
            // 单独累计，免得"合计 0.21ms"和行内实测对不上。
            if (share <= 0 && est.totalUs() > 0) {
                detachedMs += est.totalUs() / 1000.0;
            }
        }
        boolean charge = chunkgroups.ext.RandomTickControl.INSTANCE.charge();
        double mspt = chunkgroups.core.ServerLoad.avgMs(src.getServer());
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "=== 成本（%s，%s%s）合计 %.2fms/tick，占预算 %.1f%%；服务器 MSPT %.2f/%dms ===",
                filter == null ? "全部" : filter,
                CostMeter.INSTANCE.realEnabled() ? "精确" : "估算",
                charge ? "" : "，random 不计费",
                total, Teams.serverBudgetMs > 0 ? total / Teams.serverBudgetMs * 100 : 0.0,
                mspt, Teams.serverBudgetMs));
        sb.append(String.format(Locale.ROOT,
                "%n口径 只算已加载区块（已载 %d/%d）：实测 %.2fms + 推断 %.2fms，"
                        + "合计占总 MSPT %.1f%%",
                sumLoaded, sumChunks, sumMeasured / 1000.0, sumInferred / 1000.0,
                mspt > 0.01 ? total / mspt * 100 : 0));
        if (anyCapped) {
            sb.append(String.format(Locale.ROOT,
                    "%n说明 未归一的原始折算值 %.2fms（%s），显示值已按 MSPT %.2fms 封顶；"
                            + "加速>100%% 或多线程(c2me)时 CPU 时间本来就能超过墙钟 tick",
                    rawTotal, mspt > 0.01
                            ? String.format(Locale.ROOT, "= %d%% MSPT", (int) (rawTotal / mspt * 100))
                            : "MSPT 未采到", mspt));
        }
        if (detachedMs > 0) {
            sb.append(String.format(Locale.ROOT,
                    "%n未归属 %.2fms（原版/暂停的组不归因，只在实况里计）", detachedMs));
        }
        for (ChunkGroup group : groups) {
            CostService.CostEstimateDetails d = CostService.details(group);
            CostService.Estimate est = d.estimate();
            double share = d.billing().share();
            double ms = d.billed().ms();
            boolean detached = share <= 0 && est.totalUs() > 0;
            if (detached) {
                ms = est.totalUs() / 1000.0;
            }
            sb.append(String.format(Locale.ROOT,
                    "%n%-10s %-8s %3d区块 %4d%% %6.2fms %s  已载%d/%d 实测%.0f+推断%.0fµs 峰值%.0fµs",
                    group.name, Groups.modeLabel(group), group.chunkCount(), group.speedPercent,
                    ms, Fmt.bar(ms, Math.max(total + detachedMs, 1e-6)), est.loadedChunks(), est.totalChunks(),
                    est.measuredUs(), est.inferredUs(),
                    CostService.maxChunkUs(group)));
            if (detached) {
                sb.append(" 未归属(仅实况)");
            }
            if (d.billed().capped()) {
                sb.append(String.format(Locale.ROOT, " 已归一(原值%.1fms)",
                        est.totalUs() * share / 1000.0));
            }
            if (CostMeter.INSTANCE.realEnabled()) {
                CostMeter.Sources s = CostMeter.INSTANCE.sourcesOf(group.name);
                sb.append(String.format(Locale.ROOT, "  R%s=%.2f E=%.2f BE=%.2f S=%.2f",
                        charge ? "" : "*",
                        s.randomUs() / 1000.0, s.entityUs() / 1000.0,
                        s.beUs() / 1000.0, s.scheduledUs() / 1000.0));
            }
            sb.append(" 队=").append(group.owner);
        }
        return CommandSupport.ok(src, sb.toString());
    }

    private static int top(CommandSourceStack src, int n) {
        List<ChunkGroup> groups = CostService.rankedGroups();
        StringBuilder sb = new StringBuilder("=== 最贵的组 ===");
        for (int i = 0; i < Math.min(n, groups.size()); i++) {
            ChunkGroup group = groups.get(i);
            sb.append(String.format(Locale.ROOT, "%n%d. %s %.2fms %d区块 %d%% 队=%s",
                    i + 1, group.name, CostService.estimateMs(group), group.chunkCount(),
                    group.speedPercent, group.owner));
        }
        return CommandSupport.ok(src, sb.toString());
    }

}
