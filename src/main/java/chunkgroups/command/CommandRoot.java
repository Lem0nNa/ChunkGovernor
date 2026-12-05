package chunkgroups.command;

import chunkgroups.Groups;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.List;

/**
 * /cg 命令树：只负责拼装。
 *
 * <p>分成"玩家可用"和"仅 OP"两组，新增命令时往对应的列表里加，不必再往一条长链里塞。
 */
public final class CommandRoot {
    private CommandRoot() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> refresh() {
        return Commands.literal("reload")
                .requires(CommandSupport::isOp)
                .executes(ctx -> {
                    if (!Groups.reload(ctx.getSource().getServer())) {
                        return CommandSupport.fail(ctx.getSource(),
                                "重读失败：文件损坏或版本高于模组支持，内存里仍是旧数据（检查文件或升级模组）");
                    }
                    chunkgroups.ui.Dash.admin(ctx.getSource(), "已重读 chunkgroups.json");
                    return 1;
                });
    }

    /** 玩家可用（组主/队员，受配额与归属限制）。 */
    private static List<LiteralArgumentBuilder<CommandSourceStack>> playerCommands() {
        return List.of(
                ChunkCommands.create(),
                ChunkCommands.delete(),
                ChunkCommands.add(),
                ChunkCommands.remove(),
                ChunkCommands.addAt(),
                ChunkCommands.removeAt(),
                ChunkCommands.fillAt(),
                ChunkCommands.toggle(),
                ChunkCommands.map(),
                ChunkCommands.menu(),
                ChunkCommands.newGroup(),
                StateCommands.pause(),
                StateCommands.resume(),
                StateCommands.always(),
                StateCommands.normal(),
                StateCommands.unload(),
                StateCommands.radius(),
                StateCommands.speed(),
                RandomTickCommand.randomTick(),
                StateCommands.auto(),
                StateCommands.later(),
                StateCommands.budget(),
                // 1.3.0：静默开关（只关主动推送，命令回执照发，客户端因此还能正常取数）
                StateCommands.quiet(),
                BulkCommands.fill(),
                BulkCommands.clear(),
                BulkCommands.copy(),
                BulkCommands.merge(),
                BulkCommands.undo(),
                // 新增（cgmap README §12）：矩形移除 / 选区翻转 / 建组即填充 / 批量状态 / 改名 / 组色
                ExtraCommands.removeFillAt(),
                ExtraCommands.xorBit(),
                ExtraCommands.createFill(),
                ExtraCommands.state(),
                ExtraCommands.rename(),
                ExtraCommands.color(),
                DashCommands.dump(),
                DashCommands.my(),
                DashCommands.panel(),
                ApplyCommands.apply(),
                InspectCommands.status(),
                InspectCommands.list(),
                InspectCommands.help());
    }

    /** 仅 OP。 */
    private static List<LiteralArgumentBuilder<CommandSourceStack>> adminCommands() {
        return List.of(
                InspectCommands.duplicates(),
                InspectCommands.ack(),
                ParkedCommands.parked(),
                InspectCommands.blocks(),
                InspectCommands.count(),
                InspectCommands.find(),
                InspectCommands.mem(),
                InspectCommands.probe(),
                InspectCommands.diag(),
                InspectCommands.debug(),
                InspectCommands.testNear(),
                InspectCommands.testNearClear(),
                InspectCommands.selfTest(),
                TeamCommands.team(),
                QuotaAdminCommands.quota(),
                CostCommands.cost(),
                DashCommands.admin(),
                DashCommands.top(),
                DashCommands.log(),
                BulkCommands.limit(),
                refresh(),
                StateCommands.sync());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("cg")
                .executes(ctx -> {
                    if (ctx.getSource().getPlayer() != null) {
                        chunkgroups.ui.Dash.player(ctx.getSource(), null);
                    } else if (CommandSupport.isOp(ctx.getSource())) {
                        chunkgroups.ui.Dash.admin(ctx.getSource(), null);
                    } else {
                        return CommandSupport.fail(ctx.getSource(), "权限不足");
                    }
                    return 1;
                });
        for (LiteralArgumentBuilder<CommandSourceStack> sub : playerCommands()) {
            root.then(sub);
        }
        for (LiteralArgumentBuilder<CommandSourceStack> sub : adminCommands()) {
            root.then(sub);
        }
        dispatcher.register(root);
    }
}