package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.Audit;
import chunkgroups.ext.RandomTickControl;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.Locale;
import net.minecraft.server.level.ServerPlayer;

/** /cg randomtick：组级随机刻倍率与全局模式。 */
final class RandomTickCommand {
    private RandomTickCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> randomTick() {
        return Commands.literal("randomtick")
                .then(Commands.literal("mode")
                        .requires(CommandSupport::isOp)
                        .executes(ctx -> CommandSupport.ok(ctx.getSource(),
                                "随机刻模式=" + RandomTickControl.INSTANCE.modeLabel()
                                        + " max=" + RandomTickControl.INSTANCE.max()))
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .executes(ctx -> setMode(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "mode")))))
                .then(Commands.literal("max")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 8))
                                .executes(ctx -> {
                                    int n = IntegerArgumentType.getInteger(ctx, "n");
                                    RandomTickControl.INSTANCE.setMax(n);
                                    Groups.save();
                                    return CommandSupport.ok(ctx.getSource(),
                                            "randomtick max = " + RandomTickControl.INSTANCE.max());
                                })))
                .then(Commands.argument("group", StringArgumentType.word())
                        .executes(ctx -> show(ctx.getSource(),
                                StringArgumentType.getString(ctx, "group")))
                        .then(Commands.argument("value", StringArgumentType.word())
                                .executes(ctx -> setValue(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "group"),
                                        StringArgumentType.getString(ctx, "value")))));
    }

    private static int show(CommandSourceStack src, String name) {
        ChunkGroup group = Groups.get(name);
        if (group == null) {
            return CommandSupport.noGroup(src);
        }
        return CommandSupport.ok(src, name + " 随机刻 " + RandomTickControl.INSTANCE.show(
                group.randomTicks, group.speedPercent)
                + "  全局=" + RandomTickControl.INSTANCE.mode()
                + " max=" + RandomTickControl.INSTANCE.max());
    }

    private static int setValue(CommandSourceStack src, String name, String raw) {
        ChunkGroup group = Groups.get(name);
        if (group == null) {
            return CommandSupport.noGroup(src);
        }
        if (!CommandSupport.canManage(src, group)) {
            return CommandSupport.notYours(src, group);
        }
        if (chunkgroups.core.Teams.isVanillaLocked()) {
            return CommandSupport.fail(src,
                    "当前已启用纯原版模式（" + chunkgroups.core.Teams.vanillaModeLabel()
                            + "），随机刻已锁定为原版 1×");
        }
        if (Groups.hasAccountingFault(group)) {
            return CommandSupport.fail(src, "组存在未确认的账务故障，请先 /cg ack");
        }
        Integer value = RandomTickControl.INSTANCE.parse(raw);
        if (value == null) {
            return CommandSupport.fail(src,
                    "randomtick 只支持 auto / 0 / 1 / 2 / 4（上限 " + RandomTickControl.INSTANCE.max() + "）");
        }
        int old = group.randomTicks;
        group.randomTicks = value;
        Groups.save();
        if (value != 0 && value != old) {
            chunkgroups.core.QuotaAdmission.recordCommittedExpansion(group);
        }
        Audit.log(actor(src), "随机刻 " + name, old + " -> " + value);
        return CommandSupport.ok(src, name + " 随机刻 " + RandomTickControl.INSTANCE.show(
                group.randomTicks, group.speedPercent));
    }

    private static int setMode(CommandSourceStack src, String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        RandomTickControl.Mode mode = switch (normalized) {
            case "follow-speed", "followspeed" -> RandomTickControl.Mode.FOLLOW_SPEED;
            case "vanilla-parity", "vanilla" -> RandomTickControl.Mode.VANILLA_PARITY;
            case "off" -> RandomTickControl.Mode.OFF;
            default -> null;
        };
        if (mode == null) {
            return CommandSupport.fail(src, "模式只支持 follow-speed / vanilla-parity / off");
        }
        if (chunkgroups.core.Teams.isVanillaLocked() && mode != RandomTickControl.Mode.VANILLA_PARITY) {
            return CommandSupport.fail(src,
                    "当前已启用纯原版模式，随机刻锁定为 vanilla-parity；如需切换请先 /cg vanilla off");
        }
        RandomTickControl.INSTANCE.setMode(mode);
        Groups.save();
        Audit.log("admin", "随机刻模式", mode.name());
        return CommandSupport.ok(src, "随机刻模式 -> " + RandomTickControl.INSTANCE.modeLabel());
    }

    private static String actor(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        return player != null ? player.getName().getString() : "console";
    }
}
