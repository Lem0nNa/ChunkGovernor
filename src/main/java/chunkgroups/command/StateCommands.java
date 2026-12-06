package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** 状态/参数类子命令：pause、always、speed、radius、later、budget 等。 */
final class StateCommands {
    private StateCommands() {
    }

    private static LiteralArgumentBuilder<CommandSourceStack> stateCommand(String literal,
                                                                            GroupMode state,
                                                                            String messagePrefix) {
        return Commands.literal(literal)
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            ChunkGroup group = Groups.get(name);
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            String err = Groups.setState(group, state);
                            if (err != null) {
                                return CommandSupport.fail(ctx.getSource(), err);
                            }
                            echoPanel(ctx.getSource(), group);
                            return CommandSupport.ok(ctx.getSource(), messagePrefix + name);
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> pause() {
        return stateCommand("pause", GroupMode.PAUSED, "paused ");
    }

    static LiteralArgumentBuilder<CommandSourceStack> resume() {
        return Commands.literal("resume")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            ChunkGroup group = Groups.get(name);
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            String budgetErr = CommandSupport.alwaysBudgetError(ctx.getSource());
                            if (budgetErr != null) {
                                return CommandSupport.fail(ctx.getSource(), budgetErr);
                            }
                            String err = Groups.setState(group, GroupMode.ALWAYS);
                            if (err != null) {
                                return CommandSupport.fail(ctx.getSource(), err);
                            }
                            echoPanel(ctx.getSource(), group);
                            return CommandSupport.ok(ctx.getSource(), "resumed " + name);
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> always() {
        return Commands.literal("always")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            ChunkGroup group = Groups.get(name);
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            String budgetErr = CommandSupport.alwaysBudgetError(ctx.getSource());
                            if (budgetErr != null) {
                                return CommandSupport.fail(ctx.getSource(), budgetErr);
                            }
                            String err = Groups.setState(group, GroupMode.ALWAYS);
                            if (err != null) {
                                return CommandSupport.fail(ctx.getSource(), err);
                            }
                            echoPanel(ctx.getSource(), group);
                            return CommandSupport.ok(ctx.getSource(),
                                    "group " + name + " is now always-loaded");
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> normal() {
        return Commands.literal("normal")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            ChunkGroup group = Groups.get(name);
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            String err = Groups.setState(group, GroupMode.NORMAL);
                            if (err != null) {
                                return CommandSupport.fail(ctx.getSource(), err);
                            }
                            echoPanel(ctx.getSource(), group);
                            return CommandSupport.ok(ctx.getSource(), "group " + name + " is now NORMAL");
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> unload() {
        return Commands.literal("unload")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            ChunkGroup group = Groups.get(StringArgumentType.getString(ctx, "name"));
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            String err = Groups.setState(group, GroupMode.UNLOADED);
                            if (err != null) {
                                return CommandSupport.fail(ctx.getSource(), err);
                            }
                            echoPanel(ctx.getSource(), group);
                            return CommandSupport.ok(ctx.getSource(), "unloaded " + group.name);
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> radius() {
        return Commands.literal("radius")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("chunks", IntegerArgumentType.integer(0, 32))
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "name");
                                    ChunkGroup group = Groups.get(name);
                                    if (group == null) {
                                        // 保持与原实现一致：失败走 sendFailure（红色样式）
                                        ctx.getSource().sendFailure(
                                                net.minecraft.network.chat.Component.literal(
                                                        "no such group: " + name));
                                        return 0;
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    int chunks = IntegerArgumentType.getInteger(ctx, "chunks");
                                    Groups.setRadius(group, chunks);
                                    chunkgroups.core.Audit.logTick(actor(ctx.getSource()), group.name,
                                            "激活半径", String.valueOf(chunks));
                                    return CommandSupport.ok(ctx.getSource(), "group " + name
                                            + " 激活半径 = "
                                            + (chunks == 0 ? "默认(sim+2)" : chunks + " 区块"));
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> speed() {
        return Commands.literal("speed")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("percent", IntegerArgumentType.integer(0, Groups.MAX_SPEED))
                                .executes(ctx -> {
                                    ChunkGroup group =
                                            Groups.get(StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    String err = Groups.setSpeed(group,
                                            IntegerArgumentType.getInteger(ctx, "percent"));
                                    if (err != null) {
                                        return CommandSupport.fail(ctx.getSource(), err);
                                    }
                                    // 玩家点了状态/速度之后，客户端面板必须立刻看到"服务端认为的结果"。
                                    // 只回一行 "speed 175%" 的话，客户端镜像要等下一次 cg list 才刷新，
                                    // 观感就是"点了没反应 / 还显示原版"。这里顺手回一份权威面板。
                                    return CommandSupport.ok(ctx.getSource(),
                                            "speed " + group.name + " = " + group.speedPercent + "%"
                                                    + (group.state == GroupMode.NORMAL
                                                    ? (group.speedPercent > 100
                                                    ? "（原版组不主动加载区块，但已被加载的区块按此速度加速并计费）"
                                                    : "（原版组不主动加载区块，已加载的区块按此速度门控）")
                                                    : ""));
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> auto() {
        // 帮助里写的是 on|off，但旧实现只挂了 BoolArgumentType（只认 true/false），
        // 照帮助敲就会报 "Invalid boolean" —— 两条都认。
        return Commands.literal("auto")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.literal("on").executes(ctx -> setAuto(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> setAuto(ctx, false)))
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(ctx -> setAuto(ctx,
                                        BoolArgumentType.getBool(ctx, "value")))));
    }

    /** {@code /cg auto <组> <on|off|true|false>} 的公共动作。 */
    private static int setAuto(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                               boolean on) {
        ChunkGroup group = Groups.get(StringArgumentType.getString(ctx, "name"));
        if (group == null) {
            return CommandSupport.noGroup(ctx.getSource());
        }
        if (!CommandSupport.canManage(ctx.getSource(), group)) {
            return CommandSupport.notYours(ctx.getSource(), group);
        }
        String err = Groups.setActivate(group, on);
        if (err != null) {
            return CommandSupport.fail(ctx.getSource(), err);
        }
        chunkgroups.core.Audit.logTick(actor(ctx.getSource()), group.name,
                "组级激活", on ? "on" : "off");
        return CommandSupport.ok(ctx.getSource(),
                "group-activate=" + on + " (" + group.name + ")");
    }

    static LiteralArgumentBuilder<CommandSourceStack> later() {
        return Commands.literal("later")
                .then(Commands.argument("name", StringArgumentType.word())
                        // /cg later <组> off —— 取消已排的定时切换（原来是"只能设、不能撤"）
                        .then(Commands.literal("off").executes(ctx -> {
                            ChunkGroup group =
                                    Groups.get(StringArgumentType.getString(ctx, "name"));
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                return CommandSupport.notYours(ctx.getSource(), group);
                            }
                            boolean had = group.dueTick >= 0 || group.dueState != null;
                            group.dueTick = -1;
                            group.dueState = null;
                            Groups.save();
                            chunkgroups.core.Audit.logTick(actor(ctx.getSource()), group.name,
                                    "取消定时", had ? "scheduled state cleared" : "本来就没有定时");
                            return CommandSupport.ok(ctx.getSource(), had
                                    ? "cancelled scheduled state (" + group.name + ")"
                                    : "no scheduled state on " + group.name);
                        }))
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 86400))
                                .then(Commands.argument("state", StringArgumentType.word())
                                        .executes(ctx -> {
                                            ChunkGroup group =
                                                    Groups.get(StringArgumentType.getString(ctx, "name"));
                                            if (group == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                                return CommandSupport.notYours(ctx.getSource(), group);
                                            }
                                            GroupMode state;
                                            try {
                                                state = GroupMode.valueOf(
                                                        StringArgumentType.getString(ctx, "state")
                                                                .toUpperCase(java.util.Locale.ROOT));
                                            } catch (IllegalArgumentException e) {
                                                return CommandSupport.fail(ctx.getSource(),
                                                        "PAUSED/ALWAYS/NORMAL/UNLOADED");
                                            }
                                            if (Groups.hasAccountingFault(group)) {
                                                return CommandSupport.fail(ctx.getSource(),
                                                        "组存在未确认的账务故障，请先 /cg ack");
                                            }
                                            if (state == GroupMode.ALWAYS) {
                                                String budgetErr = CommandSupport.alwaysBudgetError(ctx.getSource());
                                                if (budgetErr != null) {
                                                    return CommandSupport.fail(ctx.getSource(), budgetErr);
                                                }
                                            }
                                            int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            ServerLevel groupLevel = Groups.levelOfGroup(group);
                                            if (groupLevel == null) {
                                                return CommandSupport.fail(ctx.getSource(),
                                                        "组所在维度未加载：" + group.dimension);
                                            }
                                            group.dueTick = groupLevel.getGameTime() + seconds * 20L;
                                            group.dueState = state;
                                            Groups.save();
                                            chunkgroups.core.Audit.logTick(actor(ctx.getSource()),
                                                    group.name, "定时切换",
                                                    state + " in " + seconds + "s");
                                            return CommandSupport.ok(ctx.getSource(),
                                                    "scheduled " + state + " in " + seconds + "s");
                                        }))));
    }

    private static String actor(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        return player != null ? player.getName().getString() : "console";
    }

    /**
     * 状态变更后给玩家补一份"权威面板"。
     *
     * <p>为什么必须补：客户端地图是**镜像**，它靠解析聊天里的面板行来更新状态/速度标签。
     * 老实现只回一行 {@code paused xxx}，镜像不认，于是出现"服务端已经冻结了，客户端还显示原版"。
     * 这里改完状态就把面板打一遍，镜像下一次解析就对齐了（客户端自己也会主动请求一次，双保险）。
     *
     * <p>只对玩家打：控制台/RCON 打面板纯属噪声。
     */
    private static void echoPanel(CommandSourceStack src, ChunkGroup group) {
        if (src.getPlayer() == null || group == null) {
            return;
        }
        try {
            chunkgroups.ui.Menu.panel(src, group, true);
        } catch (Throwable t) {
            // 面板只是"顺手同步"，它挂了不能把状态变更也带崩
            chunkgroups.GroupMod.LOG.warn("echoPanel 失败：{}", t.toString());
        }
    }

    static LiteralArgumentBuilder<CommandSourceStack> budget() {
        return Commands.literal("budget")
                .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("chunks", IntegerArgumentType.integer(0, 4096))
                                .executes(ctx -> {
                                    ChunkGroup group =
                                            Groups.get(StringArgumentType.getString(ctx, "name"));
                                    if (group == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), group)) {
                                        return CommandSupport.notYours(ctx.getSource(), group);
                                    }
                                    group.budgetChunks = IntegerArgumentType.getInteger(ctx, "chunks");
                                    Groups.save();
                                    chunkgroups.core.Audit.logTick(actor(ctx.getSource()), group.name,
                                            "区块预算", group.budgetChunks == 0 ? "不限"
                                                    : String.valueOf(group.budgetChunks));
                                    return CommandSupport.ok(ctx.getSource(),
                                            "budget " + (group.budgetChunks == 0 ? "unlimited"
                                                    : group.budgetChunks));
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> sync() {
        return Commands.literal("sync")
                .requires(CommandSupport::isOp)
                .executes(ctx -> {
                    Groups.syncAll(CommandSupport.level(ctx.getSource()));
                    return 1;
                });
    }

    /**
     * {@code /cg quiet} / {@code /cg quiet on|off|status}
     *
     * <p>只关"主动推送"（守护降级、紧急降载、配额提示、MSPT 告警），不关"你自己命令的回执"。
     * 这一点很关键：cgmap 取数全靠命令回执，连回执一起吞了地图就白了。
     * 所以用客户端时你想彻底不刷屏，应该是"服务端 quiet + 客户端自带隐藏"两条一起用。
     */
    static LiteralArgumentBuilder<CommandSourceStack> quiet() {
        return Commands.literal("quiet")
                .executes(StateCommands::quietStatus)
                .then(Commands.literal("on").executes(ctx -> quietSet(ctx, true)))
                .then(Commands.literal("off").executes(ctx -> quietSet(ctx, false)))
                .then(Commands.literal("status").executes(StateCommands::quietStatus));
    }

    private static int quietStatus(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            return CommandSupport.fail(ctx.getSource(),
                    "控制台没有聊天栏：静默只对玩家生效（控制台看 console 日志即可）");
        }
        boolean on = chunkgroups.core.Quiet.isQuiet(player);
        return CommandSupport.ok(ctx.getSource(), "quiet=" + (on ? "on" : "off")
                + "（只关主动推送，命令回执照发；共 " + chunkgroups.core.Quiet.size() + " 人开启）");
    }

    private static int quietSet(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                boolean on) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            return CommandSupport.fail(ctx.getSource(),
                    "控制台没有聊天栏：静默只对玩家生效");
        }
        chunkgroups.core.Quiet.set(player, on);
        chunkgroups.core.Audit.logTick(player.getName().getString(), "-", "静默",
                on ? "on" : "off");
        return CommandSupport.ok(ctx.getSource(), on
                ? "已开启静默：守护/紧急/配额提示不再进你的聊天栏（命令回执照发，客户端照常取数）"
                : "已关闭静默：恢复接收守护/紧急/配额提示");
    }

    /** /cg vanilla [off|throttle|strict]：纯原版治理三态模式（OP）。 */
    static LiteralArgumentBuilder<CommandSourceStack> vanilla() {
        return Commands.literal("vanilla")
                .requires(CommandSupport::isOp)
                .executes(ctx -> CommandSupport.ok(ctx.getSource(),
                        "纯原版模式 = " + chunkgroups.core.Teams.vanillaModeLabel()))
                .then(Commands.literal("off")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.OFF)))
                .then(Commands.literal("full")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.OFF)))
                .then(Commands.literal("throttle")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.THROTTLE)))
                .then(Commands.literal("slow")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.THROTTLE)))
                .then(Commands.literal("strict")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.STRICT)))
                .then(Commands.literal("on")
                        .executes(ctx -> setVanillaMode(ctx.getSource(),
                                chunkgroups.core.Teams.VanillaMode.STRICT)));
    }

    private static int setVanillaMode(CommandSourceStack src, chunkgroups.core.Teams.VanillaMode mode) {
        chunkgroups.core.Teams.VanillaMode prev = chunkgroups.core.Teams.vanillaMode;
        for (ChunkGroup group : Groups.all().values()) {
            if (Groups.hasAccountingFault(group)
                    && chunkgroups.core.Teams.normalizeSpeedForMode(group.speedPercent, mode) != group.speedPercent) {
                return CommandSupport.fail(src, "请先处理组 " + group.name + " 的账务故障，再切换原版模式");
            }
        }
        chunkgroups.core.Teams.vanillaMode = mode;
        int adjusted = 0;
        if (mode != chunkgroups.core.Teams.VanillaMode.OFF) {
            chunkgroups.ext.RandomTickControl.INSTANCE.setMode(
                    chunkgroups.ext.RandomTickControl.Mode.VANILLA_PARITY);
            boolean previousInternal = chunkgroups.core.Quotas.internalChange();
            chunkgroups.core.Quotas.setInternal(true);
            try {
                for (ChunkGroup group : Groups.all().values()) {
                    int target = chunkgroups.core.Teams.normalizeSpeedForMode(group.speedPercent, mode);
                    if (target != group.speedPercent && !Groups.hasAccountingFault(group)) {
                        String err = Groups.setSpeed(group, target);
                        if (err == null) {
                            adjusted++;
                        }
                    }
                }
            } finally {
                chunkgroups.core.Quotas.setInternal(previousInternal);
            }
        }
        Groups.save();
        chunkgroups.core.Audit.log("admin", "纯原版模式", prev.name() + " -> " + mode.name()
                + (adjusted > 0 ? "（已收敛 " + adjusted + " 个组）" : ""));
        return CommandSupport.ok(src, "纯原版模式 -> " + chunkgroups.core.Teams.vanillaModeLabel()
                + (adjusted > 0 ? "（已收敛 " + adjusted + " 个现有组速度）" : ""));
    }
}
