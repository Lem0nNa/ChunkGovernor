package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.Teams;
import chunkgroups.ui.Dash;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.UUID;

/** /cg team：队伍成员/邀请/归属管理。 */
final class TeamCommands {
    private TeamCommands() {
    }

    /** 队伍管理（OP）：建/删/加入/移除/踢/列表。 */
    static LiteralArgumentBuilder<CommandSourceStack> team() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("team");
        for (LiteralArgumentBuilder<CommandSourceStack> sub : java.util.List.of(
                teamCreate(),
                teamDelete(),
                teamJoin(),
                teamAdd(),
                teamKick(),
                teamRemove(),
                teamList(),
                teamInvite(),
                teamLeave(),
                teamAccept(),
                teamDeny(),
                teamInfo(),
                teamOwn())) {
            root.then(sub);
        }
        return root;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamCreate() {
        return Commands.literal("create")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> create(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name"), 0, false))
                                .then(Commands.argument("ms", DoubleArgumentType.doubleArg(0, 10_000))
                                        .executes(ctx -> create(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name"),
                                                DoubleArgumentType.getDouble(ctx, "ms"), true))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamDelete() {
        return Commands.literal("delete")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "name");
                                    Teams.Team resolved = Teams.resolve(name);
                                    if (resolved == null) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "no such team: " + name);
                                    }
                                    name = resolved.name;
                                    int owned = Teams.groupsOf(Teams.get(name)).size();
                                    if (!Teams.delete(name)) {
                                        return CommandSupport.fail(ctx.getSource(), "不能删除 server 队伍");
                                    }
                                    if (owned > 0) {
                                        return CommandSupport.ok(ctx.getSource(),
                                                "已删除队伍 " + name + "；其 " + owned
                                                        + " 个组已收归 server 队（可 /cg team own 重新分配）");
                                    }
                                    Groups.save();
                                    return CommandSupport.ok(ctx.getSource(), "deleted team " + name);
                                }));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamJoin() {
        return Commands.literal("join")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> join(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name"), null)));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamAdd() {
        return Commands.literal("add")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> join(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "player")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamKick() {
        return Commands.literal("kick")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> kick(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "player")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamRemove() {
        return Commands.literal("remove")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> kick(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "player"), false))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamList() {
        return Commands.literal("list").executes(ctx -> {
                    StringBuilder sb = new StringBuilder("=== 队伍 ===");
                    for (Teams.Team team : Teams.all().values()) {
                        if (team.isServer()) {
                            continue;
                        }
                        sb.append(String.format(Locale.ROOT,
                                "%n%s  %.1f/%.1fms  组=%d  成员=%d  待邀请=%d",
                                team.name, Teams.usedMs(team), team.quotaMs,
                                Teams.groupsOf(team).size(), team.members.size(),
                                Teams.invitesOf(team.name).size()));
                    }
                    return CommandSupport.ok(ctx.getSource(), sb.toString());
                });
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamInvite() {
        return Commands.literal("invite")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .executes(ctx -> invite(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "player")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamLeave() {
        return Commands.literal("leave").executes(ctx -> leave(ctx.getSource()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamAccept() {
        return Commands.literal("accept").executes(ctx -> accept(ctx.getSource()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamDeny() {
        return Commands.literal("deny").executes(ctx -> deny(ctx.getSource()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamInfo() {
        return Commands.literal("info")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> {
                                    Teams.Team team = Teams.resolve(StringArgumentType.getString(ctx, "name"));
                                    if (team == null) {
                                        return CommandSupport.fail(ctx.getSource(), "no such team");
                                    }
                                    Dash.team(ctx.getSource(), team, null);
                                    return 1;
                                }));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> teamOwn() {
        return Commands.literal("own")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("group", StringArgumentType.word())
                                .then(Commands.argument("team", StringArgumentType.string())
                                        .executes(ctx -> {
                                            ChunkGroup group = Groups.get(
                                                    StringArgumentType.getString(ctx, "group"));
                                            Teams.Team team = Teams.resolve(
                                                    StringArgumentType.getString(ctx, "team"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            if (team == null) {
                                                return CommandSupport.fail(ctx.getSource(), "no such team");
                                            }
                                            if (!Groups.transferOwner(group, team.name, ChunkOps.actor(ctx.getSource()))) {
                                                return CommandSupport.fail(ctx.getSource(), "转移归属保存失败");
                                            }
                                            return CommandSupport.ok(ctx.getSource(),
                                                    group.name + " -> " + team.name);
                                        })));
    }


    private static int create(CommandSourceStack src, String name, double quota, boolean explicit) {
        if (name == null || name.isBlank() || name.startsWith("@")
                || Teams.SERVER_TEAM.equalsIgnoreCase(name)
                || !name.matches("[A-Za-z0-9_.\\-\\u4e00-\\u9fa5]+")) {
            return CommandSupport.fail(src, "队名不合法（禁止空串、@ 开头、保留名 server 或特殊字符）");
        }
        if (Teams.get(name) != null) {
            return CommandSupport.fail(src, "team exists: " + name);
        }
        Teams.create(name, quota, explicit);
        Groups.save();
        return CommandSupport.ok(src, "created team " + name + " quota="
                + (explicit ? String.format(Locale.ROOT, "%.1fms（自定）", quota) : "自动/人"));
    }

    private static int join(CommandSourceStack src, String teamName, String playerName) {
        Teams.Team team = Teams.resolve(teamName);
        if (team == null) {
            return CommandSupport.fail(src, "no such team: " + teamName);
        }
        ServerPlayer player = playerName == null
                ? src.getPlayer()
                : src.getServer().getPlayerList().getPlayerByName(playerName);
        if (player == null) {
            return CommandSupport.fail(src, "player not online");
        }
        if (!Teams.addMember(team.name, player.getUUID(), player.getName().getString())) {
            return CommandSupport.fail(src, "cannot add to " + team.name);
        }
        Groups.save();
        return CommandSupport.ok(src, player.getName().getString() + " -> " + team.name);
    }

    private static int invite(CommandSourceStack src, String teamName, String playerName) {
        Teams.Team team = Teams.resolve(teamName);
        if (team == null) {
            return CommandSupport.fail(src, "no such team: " + teamName);
        }
        ServerPlayer player = src.getServer().getPlayerList().getPlayerByName(playerName);
        if (player == null) {
            return CommandSupport.fail(src, "玩家不在线: " + playerName);
        }
        ServerPlayer self = src.getPlayer();
        if (!CommandSupport.isOp(src) && (self == null || !team.hasMember(self.getUUID()))) {
            return CommandSupport.fail(src, "只有该队成员或 OP 能邀请");
        }
        String error = Teams.invite(player.getUUID(), team.name);
        if (error != null) {
            return CommandSupport.fail(src, error);
        }
        Groups.save();
        player.sendSystemMessage(Component.literal(
                "\u00a7e队伍 \u00a7f" + team.name + " \u00a7e邀请你加入： "));
        player.sendSystemMessage(Component.literal("\u00a7a[接受] ").withStyle(style ->
                style.withClickEvent(new ClickEvent.RunCommand("/cg team accept"))));
        player.sendSystemMessage(Component.literal("\u00a7c[拒绝] ").withStyle(style ->
                style.withClickEvent(new ClickEvent.RunCommand("/cg team deny"))));
        return CommandSupport.ok(src, "已邀请 " + playerName + " 加入 " + team.name);
    }

    private static int leave(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return CommandSupport.fail(src, "只有玩家能离开队伍");
        }
        Teams.Team team = Teams.leave(player.getUUID());
        if (team == null) {
            return CommandSupport.fail(src, "你不在任何队伍里");
        }
        Groups.save();
        chunkgroups.core.Audit.log(player.getName().getString(), "离开队伍", team.name);
        return CommandSupport.ok(src, "已离开队伍 " + team.name);
    }

    /** OP 踢人：小队内部没有踢人权限，必须由 OP 执行。 */
    private static int kick(CommandSourceStack src, String teamName, String playerName) {
        return kick(src, teamName, playerName, true);
    }

    /** notify=false：等同 remove（不通知被踢的人）。 */
    private static int kick(CommandSourceStack src, String teamName, String playerName, boolean notify) {
        Teams.Team team = Teams.resolve(teamName);
        if (team == null) {
            return CommandSupport.fail(src, "no such team: " + teamName);
        }
        ServerPlayer player = src.getServer().getPlayerList().getPlayerByName(playerName);
        UUID id;
        if (player != null) {
            id = player.getUUID();
        } else {
            UUID cached = Teams.memberIdByName(team.name, playerName);
            if (cached == null) {
                return CommandSupport.fail(src, "玩家不在线，且队伍里没有这个名字");
            }
            id = cached;
        }
        if (!Teams.removeMember(team.name, id)) {
            return CommandSupport.fail(src, "该玩家不在此队伍");
        }
        Groups.save();
        if (notify && player != null) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "\u00a7e[cg] 你已被移出队伍 " + team.name));
        }
        ServerPlayer kicker = src.getPlayer();
        chunkgroups.core.Audit.log(kicker != null
                ? kicker.getName().getString() : "console",
                "踢人 " + team.name, playerName);
        return CommandSupport.ok(src, "已把 " + playerName + " 移出 " + team.name);
    }

    private static int accept(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return CommandSupport.fail(src, "只有玩家能接受邀请");
        }
        Teams.Team team = Teams.accept(player.getUUID(), player.getName().getString());
        if (team == null) {
            return CommandSupport.fail(src, "没有待处理的邀请");
        }
        Groups.save();
        chunkgroups.core.Audit.log(player.getName().getString(), "加入队伍", team.name);
        return CommandSupport.ok(src, "已加入队伍 " + team.name);
    }

    private static int deny(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return CommandSupport.fail(src, "只有玩家能回应邀请");
        }
        if (!Teams.deny(player.getUUID())) {
            return CommandSupport.fail(src, "没有待处理的邀请");
        }
        Groups.save();
        return CommandSupport.ok(src, "已拒绝邀请");
    }

}
