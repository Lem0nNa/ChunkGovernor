package chunkgroups.command;

import chunkgroups.Groups;
import chunkgroups.core.Teams;
import chunkgroups.ui.Dash;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.Locale;

/** /cg quota：额度模式、预算、默认额度、池。 */
final class QuotaAdminCommands {
    private QuotaAdminCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> quota() {
        return Commands.literal("quota")
                .requires(CommandSupport::isOp)
                .then(Commands.literal("set")
                        .then(Commands.argument("team", StringArgumentType.string())
                                .then(Commands.argument("ms", DoubleArgumentType.doubleArg(0, 10_000))
                                        .executes(ctx -> {
                                            Teams.Team team = Teams.resolve(
                                                    StringArgumentType.getString(ctx, "team"));
                                            if (team == null) {
                                                return CommandSupport.fail(ctx.getSource(), "no such team");
                                            }
                                            if (team.isServer()) {
                                                return CommandSupport.fail(ctx.getSource(), "server 队配额不限，不能手动设置");
                                            }
                                            team.quotaExplicit = true;
                                            team.quotaMs = DoubleArgumentType.getDouble(ctx, "ms");
                                            Groups.save();
                                            chunkgroups.core.Audit.log("admin", "额度设置 " + team.name,
                                                    team.quotaMs + "ms（手动）");
                                            Dash.team(ctx.getSource(), team,
                                                    "额度已设为 " + team.quotaMs + " ms");
                                            return 1;
                                        }))))
                .then(Commands.literal("add")
                        .then(Commands.argument("team", StringArgumentType.string())
                                .then(Commands.argument("delta", StringArgumentType.word())
                                        .executes(ctx -> {
                                            Teams.Team team = Teams.resolve(
                                                    StringArgumentType.getString(ctx, "team"));
                                            if (team == null) {
                                                return CommandSupport.fail(ctx.getSource(),
                                                        "没有这个队伍");
                                            }
                                            if (team.isServer()) {
                                                return CommandSupport.fail(ctx.getSource(), "server 队配额不限，不能调整");
                                            }
                                            double delta = parseDelta(
                                                    StringArgumentType.getString(ctx, "delta"));
                                            if (!Double.isFinite(delta)) {
                                                return CommandSupport.fail(ctx.getSource(),
                                                        "额度参数要写成 +0.1 / -1 / 10");
                                            }
                                            team.quotaExplicit = true;
                                            team.quotaMs = Math.max(0,
                                                    Math.min(10_000, team.quotaMs + delta));
                                            Groups.save();
                                            Dash.team(ctx.getSource(), team,
                                                    "额度 " + (delta >= 0 ? "+" : "") + delta
                                                            + " → " + team.quotaMs + " ms");
                                            return 1;
                                        }))))
                .then(Commands.literal("auto")
                        .then(Commands.argument("team", StringArgumentType.string())
                                .executes(ctx -> {
                                    Teams.Team team = Teams.resolve(
                                            StringArgumentType.getString(ctx, "team"));
                                    if (team == null) {
                                        return CommandSupport.fail(ctx.getSource(), "没有这个队伍");
                                    }
                                    if (team.isServer()) {
                                        return CommandSupport.fail(ctx.getSource(), "server 队配额不限，无需自动计算");
                                    }
                                    team.quotaExplicit = false;
                                    Teams.recompute(team);
                                    Groups.save();
                                    Dash.team(ctx.getSource(), team, String.format(
                                            java.util.Locale.ROOT,
                                            "改为自动：%d人 × 默认 %.1f = %.1f ms",
                                            Math.max(1, team.members.size()), Teams.defaultQuotaMs,
                                            team.quotaMs));
                                    return 1;
                                })))
                .then(Commands.literal("pool")
                        .then(Commands.argument("ms", IntegerArgumentType.integer(0, 500))
                                .executes(ctx -> {
                                    int pool = IntegerArgumentType.getInteger(ctx, "ms");
                                    Teams.serverBudgetMs = (int) Math.min(Integer.MAX_VALUE, (long) pool + Teams.reserveMs);
                                    Groups.save();
                                    chunkgroups.core.Audit.log("admin", "可分配池",
                                            pool + "ms（总 " + Teams.serverBudgetMs + "）");
                                    Dash.admin(ctx.getSource(), String.format(
                                            java.util.Locale.ROOT,
                                            "可分配池 → %d ms（总预算 %d = 池 %d + 预留 %d）",
                                            pool, Teams.serverBudgetMs, pool,
                                            Teams.reserveMs));
                                    return 1;
                                })))
                .then(Commands.literal("mode")
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .executes(ctx -> {
                                    String raw = StringArgumentType.getString(ctx, "mode")
                                            .toUpperCase(Locale.ROOT);
                                    try {
                                        Teams.quotaMode = Teams.QuotaMode.valueOf(raw);
                                    } catch (IllegalArgumentException e) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "模式只支持 off / soft / enforce");
                                    }
                                    Groups.save();
                                    String desc = switch (Teams.quotaMode) {
                                        case OFF -> "只统计，不干预";
                                        case SOFT -> "告警 + 降速，不停机";
                                        case ENFORCE -> "弹性：超支放行并提示，算力紧缺时触发限制";
                                    };
                                    chunkgroups.core.Audit.log("admin", "额度模式",
                                            Teams.quotaMode + "（" + desc + "）");
                                    Dash.admin(ctx.getSource(), "额度模式 → " + Teams.quotaMode
                                            + "（" + desc + "）");
                                    return 1;
                                })))
                .then(Commands.literal("default")
                        .then(Commands.argument("value", StringArgumentType.word())
                                .executes(ctx -> {
                                    String raw = StringArgumentType.getString(ctx, "value").trim();
                                    boolean relative = raw.startsWith("+") || raw.startsWith("-");
                                    double value;
                                    try {
                                        value = Double.parseDouble(raw);
                                    } catch (NumberFormatException e) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "参数要写成 +0.2 / -0.2 / 2.5");
                                    }
                                    if (!Double.isFinite(value)) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "参数必须是有限数字（例如 +0.2 / -0.2 / 2.5）");
                                    }
                                    Teams.defaultQuotaMs = Math.max(0, Math.min(1000,
                                            relative ? Teams.defaultQuotaMs + value : value));
                                    Teams.recomputeAll();
                                    Groups.save();
                                    Dash.admin(ctx.getSource(), String.format(Locale.ROOT,
                                            "默认额度 → %.1f ms", Teams.defaultQuotaMs));
                                    return 1;
                                })))
                .then(Commands.literal("budget")
                        .then(Commands.argument("ms", IntegerArgumentType.integer(0, 500))
                                .executes(ctx -> {
                                    Teams.serverBudgetMs = IntegerArgumentType.getInteger(ctx, "ms");
                                    Groups.save();
                                    Dash.admin(ctx.getSource(),
                                            "服务器预算 → " + Teams.serverBudgetMs + " ms");
                                    return 1;
                                })))
                .then(Commands.literal("reserve")
                        .then(Commands.argument("ms", IntegerArgumentType.integer(0, 50))
                                .executes(ctx -> {
                                    Teams.reserveMs = IntegerArgumentType.getInteger(ctx, "ms");
                                    Groups.save();
                                    chunkgroups.core.Audit.log("admin", "预留",
                                            Teams.reserveMs + "ms");
                                    Dash.admin(ctx.getSource(), "预留 → " + Teams.reserveMs
                                            + " ms（可分配池 " + Math.max(0, Teams.serverBudgetMs - Teams.reserveMs)
                                            + " ms）");
                                    return 1;
                                })))
                .then(Commands.literal("list").executes(ctx -> {
                    double allocated = 0;
                    for (Teams.Team team : Teams.all().values()) {
                        if (!team.isServer()) {
                            allocated += team.quotaMs;
                        }
                    }
                    int pool = Math.max(0, Teams.serverBudgetMs - Teams.reserveMs);
                    StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                            "=== 配额：总 %d = 池 %d + 预留 %d；已分配 %.1f/%dms；默认 %.1fms/人 ===",
                            Teams.serverBudgetMs, pool, Teams.reserveMs, allocated, pool,
                            Teams.defaultQuotaMs));
                    for (Teams.Team team : Teams.all().values()) {
                        if (team.isServer()) {
                            continue;
                        }
                        double used = Teams.usedMs(team);
                        sb.append(String.format(Locale.ROOT, "%n%s %5.1f/%.1fms %s %s",
                                team.name, used, team.quotaMs, Fmt.bar(used, team.quotaMs),
                                team.quotaExplicit ? "(自定)"
                                        : "(自动 " + Math.max(1, team.members.size()) + "人)"));
                    }
                    if (allocated > pool) {
                        sb.append("\n").append("超分：已分配超过可用池 ")
                                .append(allocated - pool).append("ms");
                    }
                    return CommandSupport.ok(ctx.getSource(), sb.toString());
                }));
    }


    private static double parseDelta(String raw) {
        try {
            double value = Double.parseDouble(raw.trim());
            return Double.isFinite(value) ? value : Double.NaN;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

}
