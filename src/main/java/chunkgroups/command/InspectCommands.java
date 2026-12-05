package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.debug.SelfTest;
import chunkgroups.core.Diag;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** 查询/调试类子命令：list、status、probe、diag、blocks、count、find、mem、help、selftest。 */
final class InspectCommands {
    private InspectCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> list() {
        return Commands.literal("list")
                .executes(ctx -> {
                    chunkgroups.ui.Menu.list(ctx.getSource());
                    return 1;
                })
                // /cg list json：结构化全量组表（脚本/外部工具/客户端都可以不再解析中文）
                .then(Commands.literal("json").executes(ctx -> {
                    chunkgroups.command.ExtraCommands.listJsonPrint(ctx.getSource());
                    return 1;
                }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> status() {
        return Commands.literal("status")
                .executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        return CommandSupport.fail(ctx.getSource(), "usage: /cg status <name>");
                    }
                    ChunkPos pos = player.chunkPosition();
                    String owner = Groups.ownerOf(
                            Groups.dim(CommandSupport.level(ctx.getSource())), pos.x, pos.z);
                    if (owner == null) {
                        return CommandSupport.ok(ctx.getSource(),
                                "\u00a77chunk " + pos.x + "," + pos.z + " not in any group");
                    }
                    ChunkGroup group = Groups.get(owner);
                    if (group == null) {
                        return CommandSupport.noGroup(ctx.getSource());
                    }
                    ServerLevel level = Groups.levelOf(ctx.getSource().getServer(), group.dimension);
                    if (level == null) {
                        // 修复：维度未加载时给出明确提示，而不是在 Groups.status 里 NPE
                        return CommandSupport.fail(ctx.getSource(),
                                "dimension not loaded: " + group.dimension);
                    }
                    return CommandSupport.ok(ctx.getSource(), Groups.status(group));
                })
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            ChunkGroup group = Groups.get(name);
                            if (group == null) {
                                return CommandSupport.noGroup(ctx.getSource());
                            }
                            ServerLevel level = Groups.levelOf(ctx.getSource().getServer(),
                                    group.dimension);
                            if (level == null) {
                                return CommandSupport.fail(ctx.getSource(),
                                        "dimension not loaded: " + group.dimension);
                            }
                            return CommandSupport.ok(ctx.getSource(), Groups.status(group));
                        }));
    }

    /**
     * /cg dup：列出"被多个组同时持有"的区块（OP 诊断）。
     *
     * <p>不变量是一格只属于一个组；这条命令只读，用来核对存档里有没有历史脏数据
     * （旧的 /cg copy 会造出同格）。启动时 GroupStore.dedupe() 已经自动清过一遍。
     */
    static LiteralArgumentBuilder<CommandSourceStack> duplicates() {
        return Commands.literal("dup")
                .requires(CommandSupport::isOp)
                .executes(ctx -> {
            java.util.List<String> list = Groups.duplicates(50);
            if (list.isEmpty()) {
                ctx.getSource().sendSystemMessage(
                        net.minecraft.network.chat.Component.literal("\u00a7a没有多组同格的区块（一格只属于一个组）"));
                return 1;
            }
            StringBuilder sb = new StringBuilder("\u00a7c被多个组持有的区块（" + list.size() + " 条，最多显示 50）：");
            for (String s : list) {
                sb.append("\n\u00a7f").append(s);
            }
            ctx.getSource().sendSystemMessage(net.minecraft.network.chat.Component.literal(sb.toString()));
            return 1;
        });
    }

    /** /cg ack <name>：严格恢复 fault 组；任何前置条件不满足都保留 fault。 */
    static LiteralArgumentBuilder<CommandSourceStack> ack() {
        return Commands.literal("ack")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            String actor = ctx.getSource().getTextName();
                            chunkgroups.f06.FaultAckValidator.Code code =
                                    Groups.acknowledgeAccountingFault(name, actor, true,
                                            (who, fault, report, result) -> {
                                                String detail = "seq=" + fault.firstSequence()
                                                        + " gameTime=" + fault.firstGameTime()
                                                        + " reason=" + fault.reason()
                                                        + " chunks=" + fault.affectedChunkKeys().size()
                                                        + " blockChecked=" + report.checkedBlockContainers()
                                                        + " fluidChecked=" + report.checkedFluidContainers()
                                                        + " uninspected=" + report.uninspectedChunks()
                                                        + " pending=" + report.pendingScheduledTicks()
                                                        + " status=" + report.status()
                                                        + " result=" + result;
                                                return chunkgroups.core.OpLog.recordChecked(
                                                        chunkgroups.core.OpLog.Cat.ADMIN,
                                                        who, name, "ack", detail, null, null, null);
                                            });
                            if (code == chunkgroups.f06.FaultAckValidator.Code.OK) {
                                return CommandSupport.ok(ctx.getSource(), "ACK OK：" + name);
                            }
                            return CommandSupport.fail(ctx.getSource(), "ACK rejected：" + code.name());
                        }));
    }

    static LiteralArgumentBuilder<CommandSourceStack> blocks() {
        return Commands.literal("blocks")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("x1", IntegerArgumentType.integer())
                        .then(Commands.argument("y1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                .executes(ctx -> {
                                                                    int x1 = IntegerArgumentType.getInteger(ctx, "x1");
                                                                    int y1 = IntegerArgumentType.getInteger(ctx, "y1");
                                                                    int z1 = IntegerArgumentType.getInteger(ctx, "z1");
                                                                    int x2 = IntegerArgumentType.getInteger(ctx, "x2");
                                                                    int y2 = IntegerArgumentType.getInteger(ctx, "y2");
                                                                    int z2 = IntegerArgumentType.getInteger(ctx, "z2");
                                                                    if (!CommandSupport.volumeOk(
                                                                            ctx.getSource(),
                                                                            x1, y1, z1, x2, y2, z2)) {
                                                                        return 0;
                                                                    }
                                                                    ServerLevel level =
                                                                            CommandSupport.level(ctx.getSource());
                                                                    StringBuilder sb = new StringBuilder();
                                                                    int[] n = {0};
                                                                    final int maxOut = 200;
                                                                    // forEachBlock 内部用 long 循环变量：int 在 Integer.MAX_VALUE 上会回绕
                                                                    CommandSupport.forEachBlock(
                                                                            x1, y1, z1, x2, y2, z2, (x, y, z) -> {
                                                                                if (!level.getChunkSource()
                                                                                        .hasChunk(x >> 4, z >> 4)) {
                                                                                    return;
                                                                                }
                                                                                BlockState state =
                                                                                        level.getBlockState(
                                                                                                new BlockPos(x, y, z));
                                                                                if (state.isAir()) {
                                                                                    return;
                                                                                }
                                                                                if (n[0] < maxOut) {
                                                                                    sb.append(x).append(',').append(y)
                                                                                            .append(',').append(z)
                                                                                            .append('=')
                                                                                            .append(BuiltInRegistries.BLOCK
                                                                                                    .getKey(state.getBlock()))
                                                                                            .append(' ');
                                                                                }
                                                                                n[0]++;
                                                                            });
                                                                    if (n[0] > maxOut) {
                                                                        sb.append("... (+").append(n[0] - maxOut).append(" more)");
                                                                    }
                                                                    String out = "blocks(" + n[0] + "): " + sb;
                                                                    chunkgroups.GroupMod.LOG.info(out);
                                                                    return CommandSupport.ok(ctx.getSource(), out);
                                                                })))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> count() {
        return Commands.literal("count")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("x1", IntegerArgumentType.integer())
                        .then(Commands.argument("y1", IntegerArgumentType.integer())
                                .then(Commands.argument("z1", IntegerArgumentType.integer())
                                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                .then(Commands.argument("block",
                                                                                IdentifierArgument.id())
                                                                        .executes(ctx -> {
                                                                            int x1 = IntegerArgumentType.getInteger(ctx, "x1");
                                                                            int y1 = IntegerArgumentType.getInteger(ctx, "y1");
                                                                            int z1 = IntegerArgumentType.getInteger(ctx, "z1");
                                                                            int x2 = IntegerArgumentType.getInteger(ctx, "x2");
                                                                            int y2 = IntegerArgumentType.getInteger(ctx, "y2");
                                                                            int z2 = IntegerArgumentType.getInteger(ctx, "z2");
                                                                    if (!CommandSupport.volumeOk(
                                                                            ctx.getSource(),
                                                                            x1, y1, z1, x2, y2, z2)) {
                                                                        return 0;
                                                                    }
                                                                            Identifier blockId =
                                                                                    IdentifierArgument.getId(ctx, "block");
                                                                            String blockName = blockId.toString();
                                                                            Block target = BuiltInRegistries.BLOCK
                                                                                    .get(blockId)
                                                                                    .map(r -> r.value())
                                                                                    .orElse(null);
                                                                            if (target == null) {
                                                                                return CommandSupport.fail(
                                                                                        ctx.getSource(),
                                                                                        "unknown block " + blockName);
                                                                            }
                                                                            ServerLevel level =
                                                                                    CommandSupport.level(ctx.getSource());
                                                                            int[] n = {0};
                                                                            // 边界只算一次；long 循环变量防止 int 在 MAX_VALUE 上回绕
                                                                            CommandSupport.forEachBlock(
                                                                                    x1, y1, z1, x2, y2, z2, (x, y, z) -> {
                                                                                        if (!level.getChunkSource()
                                                                                                .hasChunk(x >> 4, z >> 4)) {
                                                                                            return;
                                                                                        }
                                                                                        if (level.getBlockState(
                                                                                                new BlockPos(x, y, z)).is(target)) {
                                                                                            n[0]++;
                                                                                        }
                                                                                    });
                                                                            chunkgroups.GroupMod.LOG.info(
                                                                                    "count " + blockName + " = " + n[0]);
                                                                            return CommandSupport.ok(ctx.getSource(),
                                                                                    blockName + " = " + n[0]);
                                                                        }))))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> find() {
        return Commands.literal("find")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("block", IdentifierArgument.id())
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                                .then(Commands.argument("y1", IntegerArgumentType.integer())
                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                        .then(Commands.argument("y2", IntegerArgumentType.integer())
                                                                .then(Commands.argument("z2",
                                                                                IntegerArgumentType.integer())
                                                                        .executes(ctx -> {
                                                                            Identifier blockId =
                                                                                    IdentifierArgument.getId(ctx, "block");
                                                                            Block target = BuiltInRegistries.BLOCK
                                                                                    .get(blockId)
                                                                                    .map(r -> r.value())
                                                                                    .orElse(null);
                                                                            if (target == null) {
                                                                                return CommandSupport.fail(
                                                                                        ctx.getSource(),
                                                                                        "unknown block " + blockId);
                                                                            }
                                                                            int x1 = IntegerArgumentType.getInteger(ctx, "x1");
                                                                            int y1 = IntegerArgumentType.getInteger(ctx, "y1");
                                                                            int z1 = IntegerArgumentType.getInteger(ctx, "z1");
                                                                            int x2 = IntegerArgumentType.getInteger(ctx, "x2");
                                                                            int y2 = IntegerArgumentType.getInteger(ctx, "y2");
                                                                            int z2 = IntegerArgumentType.getInteger(ctx, "z2");
                                                                    if (!CommandSupport.volumeOk(
                                                                            ctx.getSource(),
                                                                            x1, y1, z1, x2, y2, z2)) {
                                                                        return 0;
                                                                    }
                                                                            ServerLevel level =
                                                                                    CommandSupport.level(ctx.getSource());
                                                                            StringBuilder sb = new StringBuilder();
                                                                            int n = 0;
                                                                            int xa = Math.min(x1, x2);
                                                                            int xb = Math.max(x1, x2);
                                                                            int ya = Math.min(y1, y2);
                                                                            int yb = Math.max(y1, y2);
                                                                            int za = Math.min(z1, z2);
                                                                            int zb = Math.max(z1, z2);
                                                                            outer:
                                                                            for (long xl = xa; xl <= xb; xl++) {
                                                                                int x = (int) xl;
                                                                                for (long yl = ya; yl <= yb; yl++) {
                                                                                    int y = (int) yl;
                                                                                    for (long zl = za; zl <= zb; zl++) {
                                                                                        int z = (int) zl;
                                                                                        if (!level.getChunkSource()
                                                                                                .hasChunk(x >> 4, z >> 4)) {
                                                                                            continue;
                                                                                        }
                                                                                        if (level.getBlockState(
                                                                                                new BlockPos(x, y, z)).is(target)) {
                                                                                            sb.append(x).append(',')
                                                                                                    .append(y).append(',')
                                                                                                    .append(z).append(' ');
                                                                                            if (++n >= 60) {
                                                                                                break outer;
                                                                                            }
                                                                                        }
                                                                                    }
                                                                                }
                                                                            }
                                                                            String out = "find " + blockId + " ("
                                                                                    + n + "): " + sb;
                                                                            chunkgroups.GroupMod.LOG.info(out);
                                                                            return CommandSupport.ok(ctx.getSource(), out);
                                                                        }))))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> mem() {
        return Commands.literal("mem")
                .requires(CommandSupport::isOp).executes(ctx -> {
            System.gc();
            try {
                Thread.sleep(50);
            } catch (InterruptedException ignored) {
                // 与原实现一致：忽略中断
            }
            Runtime runtime = Runtime.getRuntime();
            long used = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
            long total = runtime.totalMemory() / (1024 * 1024);
            long max = runtime.maxMemory() / (1024 * 1024);
            String out = "heap_used_mb=" + used + " heap_total_mb=" + total + " heap_max_mb=" + max;
            chunkgroups.GroupMod.LOG.info(out);
            return CommandSupport.ok(ctx.getSource(), out);
        });
    }

    static LiteralArgumentBuilder<CommandSourceStack> help() {
        return Commands.literal("help").executes(ctx -> {
            String[] lines = {
                    "\u00a7e=== ChunkGroups 帮助 ===",
                    "\u00a7f/cg menu                 \u00a7e- 面板：地图 + 按键（默认就是地图）",
                    "\u00a7f/cg menu <名>            \u00a7e- 直接打开某个组的面板",
                    "\u00a7f/cg list                 \u00a7e- 本维度的组列表（点组名进面板）",
                    "\u00a7f/cg new                  \u00a7e- 在当前维度新建一个组",
                    "\u00a7f/cg create <名>          \u00a7e- 在当前维度新建指定名字的组",
                    "\u00a7f/cg delete <名>          \u00a7e- 删除组（区块会释放）",
                    "\u00a7f/cg add <名>             \u00a7e- 把脚下区块加入组",
                    "\u00a7f/cg remove <名>          \u00a7e- 把脚下区块移出组",
                    "\u00a7f/cg addat <名> <x> <z>   \u00a7e- 按区块坐标加入",
                    "\u00a7f/cg removeat <名> <x> <z>\u00a7e- 按区块坐标移出",
                    "\u00a7f/cg fillat <名> <x1> <z1> <x2> <z2> \u00a7e- 矩形批量加入",
                    "\u00a7f/cg pause <名>           \u00a7e- 暂停：走远即冻结（保持加载但不 tick），靠近立即恢复",
                    "\u00a7f/cg always <名>          \u00a7e- 常加载：整组常驻运行，无需玩家在附近",
                    "\u00a7f/cg normal <名>          \u00a7e- 纯原版：原地卸载/加载，不进组内钳制",
                    "\u00a7f/cg unload <名>          \u00a7e- 卸载：撤票，区块真正卸载",
                    "\u00a7f/cg speed <名> <0-500>   \u00a7e- 只改 tick 速率（0=冻结，<100 降速，>100 加速，500%=5×）",
                    "\u00a7f/cg auto <名> <on|off>   \u00a7e- NORMAL 是否整组激活（默认 off=纯原版）",
                    "\u00a7f/cg later <名> <秒> <状态> \u00a7e- 定时切换（秒；1s=20t；"
                            + "状态写 PAUSED/ALWAYS/NORMAL/UNLOADED，或 \u00a7f/cg later <名> off\u00a7e 取消）",
                    "\u00a7f/cg budget <名> <n>      \u00a7e- 组内区块上限，0=不限",
                    "\u00a7f/cg toggle <名> <x> <z>  \u00a7e- 加入/移出单个区块（地图点击走它）",
                    "\u00a7f/cg map <名> [cx cz r]  \u00a7e- 13×13 面板地图（# 空闲 / X 别的组 / + 中心）",
                    "\u00a7f/cg dump <名> [page n]  \u00a7e- 该组全部区块坐标（200/页，任何玩家可用）",
                    "\u00a7f/cg copy <源> <新>       \u00a7e- 复制参数（状态/速度/随机刻/邻近半径）；区块不复制",
                    "\u00a7f/cg merge <源> <目标>    \u00a7e- 把源组的区块并进目标组，源组删除",
                    "\u00a7f/cg rename <旧> <新>     \u00a7e- 组改名（区块跟着走）",
                    "\u00a78  一格只能属于一个组：加入时被别人占着的格会被跳过，回执里会写跳过几格",
                    "\u00a7f/cg status [名]          \u00a7e- 查看状态，缺省为当前区块所在组",
                    "\u00a7f/cg probe (OP)           \u00a7e- 排查：holder 等级/票据/传播器等级",
                    "\u00a7f/cg diag|sync (OP)       \u00a7e- 计数器 / 强制按状态重挂票",
                    "\u00a7f/cg dup (OP)            \u00a7e- 诊断：列出被多个组同时持有的格（启动时已自动清理）",
                    "\u00a7f/cg selftest (OP)        \u00a7e- 自测（冻结/恢复）",
                    "\u00a7f/cg debug cost (OP)       \u00a7e- debug cost <组> <ms> | clear：注入成本测试守护",
                    "\u00a7f/cg team ...  (OP)      \u00a7e- 队伍：create/delete/join/add/remove/list/info/own",
                    "\u00a7f/cg quota set (OP)       \u00a7e- 队伍配额（0 = 只能暂停）",
                    "\u00a7f/cg quota reserve (OP)   \u00a7e- 给非组内容预留（默认 20ms）",
                    "\u00a7f/cg quota budget (OP)    \u00a7e- 服务器总预算（默认 50ms；0 = 强制超预算测试）",
                    "\u00a7f/cg quota default (OP)   \u00a7e- 默认额度，支持小数：2.5 / +0.2 / -0.2",
                    "\u00a7f/cg quota pool (OP)      \u00a7e- 可分配池（总预算 = 池 + 预留）",
                    "\u00a7f/cg quota auto (OP)      \u00a7e- 队伍改回\"默认/人 × 人数\"",
                    "\u00a7f/cg quota list (OP)      \u00a7e- 配额总览（已用/配额 + 柱状）",
                    "\u00a7f/cg my                     \u00a7e- 我的队伍面板（配额/我的组排行/一键操作）",
                    "\u00a7f/cg admin (OP)              \u00a7e- 服务器总览（含 [server 队] 管理面板）",
                    "\u00a7f/cg reload (OP)             \u00a7e- 重读 chunkgroups.json（不重启）",
                    "\u00a7f/cg apply ...               \u00a7e- 申请：quota/chunks/group，history 看历史",
                    "\u00a7f/cg panel server (OP)         \u00a7e- server 队面板：建组/加删脚下区块/组管理",
                    "\u00a7f/cg team invite|accept|deny  \u00a7e- 邀请入队 / 接受 / 拒绝（玩家可自助回应）",
                    "\u00a7f/cg team leave              \u00a7e- 离开当前队伍（个人队会自动重建）",
                    "\u00a7f/cg team kick <队> <玩家>   \u00a7e- OP 踢人（队内无踢人权限；离线也能踢）",

                    "\u00a7f/cg top groups|chunks|teams (OP) \u00a7e- 全服消耗排行",
                    "\u00a7f/cg cost (OP)            \u00a7e- 成本表：组/模式/速度/估算/峰值",
                    "\u00a7f/cg cost top|json (OP)   \u00a7e- 最贵的组 / JSON 导出",
            };
            for (String line : lines) {
                ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(line), false);
            }
            return 1;
        });
    }

    static LiteralArgumentBuilder<CommandSourceStack> probe() {
        return Commands.literal("probe")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(ctx -> {
                                    String out = Groups.diag(
                                            CommandSupport.level(ctx.getSource()),
                                            new ChunkPos(IntegerArgumentType.getInteger(ctx, "x"),
                                                    IntegerArgumentType.getInteger(ctx, "z")));
                                    return CommandSupport.ok(ctx.getSource(), out);
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> diag() {
        return Commands.literal("diag")
                .requires(CommandSupport::isOp).executes(ctx -> {
            String out = String.format(java.util.Locale.ROOT, "mspt=%.2f ",
                    chunkgroups.core.ServerLoad.avgMs(ctx.getSource().getServer()))
                    + "scheduleRejects=" + Diag.scheduleRejects
                    + " settleFixes=" + Diag.settleFixes
                    + " turboPasses=" + Diag.turboPasses
                    + " turboTicks=" + Diag.turboTicks
                    + " turboSnapshots=" + Diag.turboSnapshots
                    + " headTicks=" + Diag.headTicks
                    + " tailTicks=" + Diag.tailTicks
                    + " guardChecks=" + Diag.guardChecks
                    + " guardOver=" + Diag.guardOver
                    + " guardMitigations=" + Diag.guardMitigations
                    + " guardCappedUpgrades=" + Diag.guardCappedUpgrades
                    + " emergencyChecks=" + Diag.emergencyChecks
                    + " emergencyMitigations=" + Diag.emergencyMitigations
                    + " costReal=" + (chunkgroups.ext.CostMeter.INSTANCE.realEnabled() ? "on" : "off")
                    + " costSample=" + (chunkgroups.ext.CostMeter.INSTANCE.samplingThisTick() ? "on" : "off")
                    + " schedIndex=" + chunkgroups.ext.ScheduledCostIndex.size()
                    + " deferredDepth=" + Groups.deferredDepth()
                    + " deferredDropped=" + Groups.deferredDropped()
                    + " schedShift=" + chunkgroups.core.Diag.shiftRuns + "/"
                    + chunkgroups.core.Diag.shiftTicks + "t/"
                    + chunkgroups.core.Diag.shiftEntries
                    + " " + chunkgroups.ext.Metrics.summary()
                    + " " + chunkgroups.ext.TickThread.summary();
            return CommandSupport.ok(ctx.getSource(), out);
        });
    }

    static LiteralArgumentBuilder<CommandSourceStack> debug() {
        return Commands.literal("debug")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(ctx -> {
                                    int x = IntegerArgumentType.getInteger(ctx, "x");
                                    int z = IntegerArgumentType.getInteger(ctx, "z");
                                    ServerLevel level = CommandSupport.level(ctx.getSource());
                                    boolean loaded = level.getChunkSource().hasChunk(x, z);
                                    String status = loaded
                                            ? String.valueOf(level.getChunk(x, z).getFullStatus())
                                            : "UNLOADED";
                                    return CommandSupport.ok(ctx.getSource(),
                                            "loaded=" + loaded + " status=" + status);
                                })))
                .then(Commands.literal("belist").executes(ctx -> {
                    ServerLevel level = CommandSupport.level(ctx.getSource());
                    java.util.List<net.minecraft.world.level.block.entity.TickingBlockEntity> list =
                            ((chunkgroups.mixin.LevelAccessor) (Object) level).chunkgroups$blockEntityTickers();
                    int size = list.size();
                    int pass = 0;
                    int removed = 0;
                    int nullPos = 0;
                    java.util.Map<String, Integer> byClass = new java.util.LinkedHashMap<>();
                    StringBuilder head = new StringBuilder();
                    int shown = 0;
                    for (net.minecraft.world.level.block.entity.TickingBlockEntity t : list) {
                        String cls = t.getClass().getName();
                        byClass.merge(cls, 1, Integer::sum);
                        BlockPos p = t.getPos();
                        if (t.isRemoved()) {
                            removed++;
                        }
                        if (p == null) {
                            nullPos++;
                        } else if (level.shouldTickBlocksAt(p)) {
                            pass++;
                        }
                        if (shown < 6) {
                            head.append("\n  ").append(cls)
                                    .append(" pos=").append(p)
                                    .append(" gate=").append(p != null && level.shouldTickBlocksAt(p))
                                    .append(" removed=").append(t.isRemoved());
                            shown++;
                        }
                    }
                    return CommandSupport.ok(ctx.getSource(),
                            "tickers=" + size + " passGate=" + pass + " removed=" + removed
                                    + " nullPos=" + nullPos + " classes=" + byClass + head);
                }))
                .then(Commands.literal("cost")
                        .then(Commands.literal("clear").executes(ctx -> {
                            chunkgroups.core.CostService.reset();
                            return CommandSupport.ok(ctx.getSource(), "injected cost cleared");
                        }))
                        .then(Commands.argument("group", StringArgumentType.word())
                                .then(Commands.argument("ms",
                                                com.mojang.brigadier.arguments.DoubleArgumentType
                                                        .doubleArg(0, 1000))
                                        .executes(ctx -> {
                                            String group = StringArgumentType.getString(ctx, "group");
                                            if (Groups.get(group) == null) {
                                                return CommandSupport.noGroup(ctx.getSource());
                                            }
                                            double ms = com.mojang.brigadier.arguments.DoubleArgumentType
                                                    .getDouble(ctx, "ms");
                                            chunkgroups.core.CostService.injectCost(group, ms);
                                            return CommandSupport.ok(ctx.getSource(),
                                                    "注入 " + group + " 成本 = " + ms
                                                            + "ms（仅本次运行，/cg debug cost clear 清除）");
                                        }))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> testNear() {
        return Commands.literal("testnear")
                .requires(CommandSupport::isOp)
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(ctx -> {
                                    Groups.setTestPos(new ChunkPos(
                                            IntegerArgumentType.getInteger(ctx, "x"),
                                            IntegerArgumentType.getInteger(ctx, "z")));
                                    return CommandSupport.ok(ctx.getSource(), "test near position set");
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> testNearClear() {
        return Commands.literal("testnearclear")
                .requires(CommandSupport::isOp)
                .executes(ctx -> {
                    Groups.setTestPos(null);
                    return CommandSupport.ok(ctx.getSource(), "test near cleared");
                });
    }

    static LiteralArgumentBuilder<CommandSourceStack> selfTest() {
        return Commands.literal("selftest")
                .requires(CommandSupport::isOp)
                .executes(ctx -> {
                    SelfTest.start(ctx.getSource().getServer());
                    return CommandSupport.ok(ctx.getSource(), "selftest started");
                });
    }
}
