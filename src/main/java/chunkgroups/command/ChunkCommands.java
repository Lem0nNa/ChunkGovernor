package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.ui.Menu;
import net.minecraft.server.level.ServerPlayer;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.world.level.ChunkPos;


/** /cg 的组/区块增删与面板入口。 */
final class ChunkCommands {
    private ChunkCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> create() {
        return Commands.literal("create")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            if (!name.matches("[A-Za-z0-9_.\\-]+")) {
                                return CommandSupport.fail(ctx.getSource(),
                                        "组名只能包含字母、数字和 _ . -");
                            }
                            if (Groups.get(name) != null) {
                                return CommandSupport.fail(ctx.getSource(), "group exists: " + name);
                            }
                            String owner = CommandSupport.teamOf(ctx.getSource());
                            if (owner.isEmpty()) {
                                return CommandSupport.fail(ctx.getSource(), "权限不足");
                            }
                            Groups.create(name, Groups.dim(CommandSupport.level(ctx.getSource())), owner);
                            Groups.save();
                            return CommandSupport.ok(ctx.getSource(), "created group " + name);
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> delete() {
        // 批量：/cg delete g1 g2 g3（单个名字的行为与以前完全一致）
        return Commands.literal("delete")
                .then(Commands.argument("names", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String raw = StringArgumentType.getString(ctx, "names");
                            int deleted = 0;
                            java.util.List<String> missing = new java.util.ArrayList<>();
                            java.util.List<String> denied = new java.util.ArrayList<>();
                            java.util.List<String> failed = new java.util.ArrayList<>();
                            for (String token : raw.trim().split("\\s+")) {
                                if (token.isEmpty()) {
                                    continue;
                                }
                                ChunkGroup group = Groups.get(token);
                                if (group == null) {
                                    missing.add(token);
                                    continue;
                                }
                                if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                    denied.add(token);
                                    continue;
                                }
                                try {
                                    Groups.delete(token, true);
                                    deleted++;
                                } catch (IllegalStateException e) {
                                    failed.add(token);
                                }
                            }
                            if (deleted > 0) {
                                Groups.save();
                            }
                            StringBuilder sb = new StringBuilder("deleted " + deleted + " group(s)");
                            if (!denied.isEmpty()) {
                                sb.append("；无权限：").append(String.join(" ", denied));
                            }
                            if (!failed.isEmpty()) {
                                sb.append("；未结算/故障：").append(String.join(" ", failed));
                            }
                            if (!missing.isEmpty()) {
                                sb.append("；不存在：").append(String.join(" ", missing));
                            }
                            if (deleted > 0) {
                                sb.append("  (/cg undo 可撤销)");
                            }
                            return deleted > 0
                                    ? CommandSupport.ok(ctx.getSource(), sb.toString())
                                    : CommandSupport.fail(ctx.getSource(), sb.toString());
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> add() {
        return Commands.literal("add")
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
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            String playerDim = Groups.dim(player.level());
                            if (!playerDim.equals(group.dimension)) {
                                return CommandSupport.fail(ctx.getSource(),
                                        "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致，请用 /cg addat");
                            }
                            ChunkPos pos = player.chunkPosition();
                            return ChunkOps.report(ctx.getSource(),
                                    ChunkOps.addOne(ctx.getSource(), group, pos.x, pos.z));
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> remove() {
        return Commands.literal("remove")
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
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            String playerDim = Groups.dim(player.level());
                            if (!playerDim.equals(group.dimension)) {
                                return CommandSupport.fail(ctx.getSource(),
                                        "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致，请用 /cg removeat");
                            }
                            ChunkPos pos = player.chunkPosition();
                            return ChunkOps.report(ctx.getSource(),
                                    ChunkOps.removeOne(ctx.getSource(), group, pos.x, pos.z));
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> addAt() {
        return Commands.literal("addat")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ChunkGroup group = Groups.get(
                                                    StringArgumentType.getString(ctx, "name"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                return CommandSupport.notYours(ctx.getSource(), group);
                                            }
                                            return ChunkOps.report(ctx.getSource(),
                                                    ChunkOps.addOne(ctx.getSource(), group,
                                                            IntegerArgumentType.getInteger(ctx, "x"),
                                                            IntegerArgumentType.getInteger(ctx, "z")));
                                        }))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> removeAt() {
        return Commands.literal("removeat")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ChunkGroup group = Groups.get(
                                                    StringArgumentType.getString(ctx, "name"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                return CommandSupport.notYours(ctx.getSource(), group);
                                            }
                                            return ChunkOps.report(ctx.getSource(),
                                                    ChunkOps.removeOne(ctx.getSource(), group,
                                                            IntegerArgumentType.getInteger(ctx, "x"),
                                                            IntegerArgumentType.getInteger(ctx, "z")));
                                        }))));
    }

    /** 矩形批量加入（与 /cg fill 共用同一实现）。 */
    static LiteralArgumentBuilder<CommandSourceStack> fillAt() {
        return Commands.literal("fillat")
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
                                                            return ChunkOps.report(ctx.getSource(),
                                                                    ChunkOps.addRect(ctx.getSource(), group,
                                                                            IntegerArgumentType.getInteger(ctx, "x1"),
                                                                            IntegerArgumentType.getInteger(ctx, "z1"),
                                                                            IntegerArgumentType.getInteger(ctx, "x2"),
                                                                            IntegerArgumentType.getInteger(ctx, "z2")));
                                                        }))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> toggle() {
        return Commands.literal("toggle")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ChunkGroup group = Groups.get(
                                                    StringArgumentType.getString(ctx, "name"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                return CommandSupport.notYours(ctx.getSource(), group);
                                            }
                                            int x = IntegerArgumentType.getInteger(ctx, "x");
                                            int z = IntegerArgumentType.getInteger(ctx, "z");
                                            // 增删共用一个出口：预算/配额/归属/撤销/审计/日志全在 ChunkOps 里。
                                            // 旧实现在这里又抄了一遍准入判断（顺序还反了：先扣配额再查归属），
                                            // 导致"其实加不进去"的操作也会记一次配额违约。
                                            boolean willAdd = !group.containsChunk(x, z);
                                            ChunkOps.Result r = willAdd
                                                    ? ChunkOps.addOne(ctx.getSource(), group, x, z)
                                                    : ChunkOps.removeOne(ctx.getSource(), group, x, z);
                                            if (!r.ok()) {
                                                return CommandSupport.fail(ctx.getSource(), r.message());
                                            }
                                            // 面板点击后必须看到新状态：先回执，再重绘
                                            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component
                                                    .literal((willAdd ? "added " : "removed ") + x + "," + z), false);
                                            if (ctx.getSource().getPlayer() != null) {
                                                Menu.panel(ctx.getSource(), group, true);
                                            }
                                            return 1;
                                        }))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> map() {
        return Commands.literal("map")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> Menu.act(ctx.getSource(),
                                StringArgumentType.getString(ctx, "name"), "map"))
                        // 任意中心：/cg map <组> <cx> <cz> [半径]
                        .then(Commands.argument("cx", IntegerArgumentType.integer())
                                .then(Commands.argument("cz", IntegerArgumentType.integer())
                                        .executes(ctx -> chunkgroups.ui.Menu.mapAt(ctx.getSource(),
                                                Groups.get(StringArgumentType.getString(ctx, "name")),
                                                IntegerArgumentType.getInteger(ctx, "cx"),
                                                IntegerArgumentType.getInteger(ctx, "cz"), 6))
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 12))
                                                .executes(ctx -> chunkgroups.ui.Menu.mapAt(ctx.getSource(),
                                                        Groups.get(StringArgumentType.getString(ctx, "name")),
                                                        IntegerArgumentType.getInteger(ctx, "cx"),
                                                        IntegerArgumentType.getInteger(ctx, "cz"),
                                                        IntegerArgumentType.getInteger(ctx, "radius")))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> newGroup() {
        return Commands.literal("new")
                .executes(ctx -> {
                    int i = 1;
                    while (Groups.get("g" + i) != null) {
                        i++;
                    }
                    String owner = CommandSupport.teamOf(ctx.getSource());
                    if (owner.isEmpty()) {
                        return CommandSupport.fail(ctx.getSource(), "权限不足");
                    }
                    String name = "g" + i;
                    ChunkGroup group = Groups.create(name,
                            Groups.dim(CommandSupport.level(ctx.getSource())), owner);
                    Groups.save();
                    ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component
                            .literal("\u00a7acreated " + name + " in "
                                    + Groups.dim(CommandSupport.level(ctx.getSource()))), false);
                    if (ctx.getSource().getPlayer() != null) {
                        Menu.panel(ctx.getSource(), group);
                    }
                    return 1;
                });
    }

    static LiteralArgumentBuilder<CommandSourceStack> menu() {
        return Commands.literal("menu")
                .executes(ctx -> Menu.open(ctx.getSource()))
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
                            Menu.panel(ctx.getSource(), group, true);
                            return 1;
                        })
                        .then(Commands.argument("action", StringArgumentType.word())
                                .executes(ctx -> Menu.act(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name"),
                                        StringArgumentType.getString(ctx, "action")))));
    }

    /** 执行者的队伍名；仅 OP 非玩家来源归 server。 */
    static String ownerOf(CommandSourceStack src) {
        return CommandSupport.teamOf(src);
    }
}
