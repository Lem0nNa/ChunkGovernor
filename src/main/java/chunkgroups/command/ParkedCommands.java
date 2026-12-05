package chunkgroups.command;

import chunkgroups.Groups;
import chunkgroups.core.Audit;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

/** Operator-only inspection and bounded, explicit recovery for parked scheduled ticks. */
final class ParkedCommands {
    private ParkedCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> parked() {
        return Commands.literal("parked").requires(CommandSupport::isOp)
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(ParkedCommands::inspect)
                                .then(Commands.literal("block").then(recover(false)))
                                .then(Commands.literal("fluid").then(recover(true)))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> recover(boolean fluid) {
        return Commands.literal("recover")
                .then(Commands.argument("delay", IntegerArgumentType.integer(1, 1200))
                        .then(Commands.argument("limit", IntegerArgumentType.integer(1, 256))
                                .executes(ctx -> restore(ctx, fluid))));
    }

    private static int inspect(CommandContext<CommandSourceStack> ctx) {
        var level = ctx.getSource().getLevel();
        int x = IntegerArgumentType.getInteger(ctx, "x");
        int z = IntegerArgumentType.getInteger(ctx, "z");
        try {
            return CommandSupport.ok(ctx.getSource(), "暂存计划刻 方块="
                    + Groups.parkedCount(level, x, z, false) + " 流体="
                    + Groups.parkedCount(level, x, z, true));
        } catch (IllegalStateException e) {
            return CommandSupport.fail(ctx.getSource(), e.getMessage());
        }
    }

    private static int restore(CommandContext<CommandSourceStack> ctx, boolean fluid) {
        var source = ctx.getSource();
        var level = source.getLevel();
        int x = IntegerArgumentType.getInteger(ctx, "x");
        int z = IntegerArgumentType.getInteger(ctx, "z");
        int delay = IntegerArgumentType.getInteger(ctx, "delay");
        int limit = IntegerArgumentType.getInteger(ctx, "limit");
        int restored;
        try {
            restored = Groups.restoreParked(level, x, z, fluid, delay, limit);
        } catch (IllegalStateException | ArithmeticException e) {
            return CommandSupport.fail(source, "恢复失败：" + e.getMessage());
        }
        if (restored > 0) {
            Audit.logCat(chunkgroups.core.OpLog.Cat.ADMIN, source.getTextName(), Groups.ownerOf(Groups.dim(level), x, z),
                    "恢复暂存计划刻", (fluid ? "流体" : "方块") + " " + restored + " 条，延迟 " + delay + " tick",
                    Groups.dim(level), x, z);
        }
        return CommandSupport.ok(source, "已恢复 " + restored + " 条暂存计划刻，延迟 " + delay + " tick");
    }
}
