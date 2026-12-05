package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.Apply;
import chunkgroups.core.Teams;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;

/** /cg apply：玩家申请（额度/区块上限/开新组）+ OP 审批。 */
public final class ApplyCommands {
    private ApplyCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> apply() {
        return Commands.literal("apply")
                .executes(ctx -> list(ctx.getSource()))
                .then(Commands.literal("quota")
                        .then(Commands.argument("ms", DoubleArgumentType.doubleArg(0.1, 500))
                                .executes(ctx -> request(ctx.getSource(), "quota",
                                        DoubleArgumentType.getDouble(ctx, "ms"), null))))
                .then(Commands.literal("chunks")
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 10000))
                                .executes(ctx -> request(ctx.getSource(), "chunks",
                                        IntegerArgumentType.getInteger(ctx, "n"), null))))
                .then(Commands.literal("group")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(ctx -> request(ctx.getSource(), "group", 1,
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("list")
                        .executes(ctx -> list(ctx.getSource()))
                        // /cg apply list json：给脚本/外部工具，避免解析中文表格
                        .then(Commands.literal("json").executes(ctx -> listJson(ctx.getSource()))))
                .then(Commands.literal("history")
                        .requires(CommandSupport::isOp)
                        .executes(ctx -> history(ctx.getSource())))
                .then(Commands.literal("approve")
                        .requires(CommandSupport::isOp)
                        // /cg apply approve all：一次性批掉所有待处理申请
                        .then(Commands.literal("all").executes(ctx -> approveAll(ctx.getSource())))
                        .then(Commands.argument("id", LongArgumentType.longArg(1))
                                .executes(ctx -> decide(ctx.getSource(),
                                        LongArgumentType.getLong(ctx, "id"), true))))
                .then(Commands.literal("reject")
                        .requires(CommandSupport::isOp)
                        .then(Commands.argument("id", LongArgumentType.longArg(1))
                                .executes(ctx -> decide(ctx.getSource(),
                                        LongArgumentType.getLong(ctx, "id"), false))));
    }

    /** {@code /cg apply list json}：待处理申请的结构化快照。 */
    private static int listJson(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        boolean op = CommandSupport.isOp(src);
        java.util.List<Apply.Request> list = op
                ? Apply.all()
                : (player == null ? java.util.List.of() : Apply.of(player.getUUID().toString()));
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        root.addProperty("cg", "apply");
        root.addProperty("version", 1);
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        for (Apply.Request r : list) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("id", r.id());
            o.addProperty("player", r.player());
            o.addProperty("type", r.type());
            o.addProperty("amount", r.amount());
            o.addProperty("target", r.target());
            o.addProperty("dim", r.dim());
            o.addProperty("cx", r.cx());
            o.addProperty("cz", r.cz());
            arr.add(o);
        }
        root.add("requests", arr);
        return CommandSupport.ok(src, root.toString());
    }

    /** {@code /cg apply approve all}：一次性批掉所有待处理申请（逐条走同一个 decide 逻辑）。 */
    private static int approveAll(CommandSourceStack src) {
        java.util.List<Apply.Request> pending = Apply.all();
        if (pending.isEmpty()) {
            return CommandSupport.fail(src, "没有待处理申请");
        }
        int ok = 0;
        int fail = 0;
        for (Apply.Request r : new java.util.ArrayList<>(pending)) {
            if (Apply.get(r.id()) == null) {
                continue;
            }
            if (decide(src, r.id(), true) > 0) {
                ok++;
            } else {
                fail++;
            }
        }
        return CommandSupport.ok(src, "approved " + ok + (fail > 0 ? " · 失败 " + fail : ""));
    }

    private static int history(CommandSourceStack src) {        java.util.List<String> lines = Apply.history(20);
        StringBuilder sb = new StringBuilder("\u00a7e=== 申请历史（最近 " + lines.size() + "）\u00a7e===");
        if (lines.isEmpty()) {
            sb.append("\n\u00a7f（还没有处理过的申请）");
        }
        for (String line : lines) {
            sb.append("\n\u00a7f").append(line);
        }
        return CommandSupport.ok(src, sb.toString());
    }

    private static final int MAX_PENDING_PER_PLAYER = 10;

    private static int request(CommandSourceStack src, String type, double amount, String target) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return CommandSupport.fail(src, "只有玩家能提交申请");
        }
        if (Apply.of(player.getUUID().toString()).size() >= MAX_PENDING_PER_PLAYER) {
            return CommandSupport.fail(src,
                    "待处理申请已达上限（" + MAX_PENDING_PER_PLAYER + " 条），请等待管理员审批");
        }
        if ("group".equals(type) && (target == null || !target.matches("[A-Za-z0-9_.\\-]+"))) {
            return CommandSupport.fail(src, "组名只能包含字母、数字和 _ . -");
        }
        String dim = Groups.dim(src.getLevel());
        int cx = player.chunkPosition().x;
        int cz = player.chunkPosition().z;
        Apply.Request r = Apply.add(player.getName().getString(), player.getUUID().toString(),
                type, amount, target == null ? "" : target, dim, cx, cz, "");
        if (r == null) {
            return CommandSupport.fail(src, "申请保存失败（申请文件只读或不可写），请通知管理员检查日志");
        }
        chunkgroups.core.Audit.log(player.getName().getString(), "提交申请 #" + r.id(),
                type + " " + (target == null ? String.format(java.util.Locale.ROOT, "%.1f", amount) : target));
        String label = switch (type) {
            case "quota" -> String.format(java.util.Locale.ROOT, "额外 %.1f ms 额度", amount);
            case "chunks" -> (int) amount + " 个区块上限";
            default -> "新建组 " + target;
        };
        return CommandSupport.ok(src, "已提交申请 #" + r.id() + "（" + label + "），等待 OP 审批");
    }

    private static int list(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        boolean op = CommandSupport.isOp(src);
        java.util.List<Apply.Request> list = op
                ? Apply.all()
                : (player == null ? java.util.List.of() : Apply.of(player.getUUID().toString()));

        net.minecraft.network.chat.MutableComponent panel =
                net.minecraft.network.chat.Component.literal(
                        "\u00a7e=== 申请单（" + list.size() + "）\u00a7e===");
        if (list.isEmpty()) {
            panel.append(net.minecraft.network.chat.Component.literal(
                    "\n\u00a7f（没有待处理申请）"));
        }
        for (Apply.Request r : list) {
            String label = switch (r.type()) {
                case "quota" -> String.format(java.util.Locale.ROOT, "%.1fms", r.amount());
                case "chunks" -> (int) r.amount() + "区块";
                default -> "建组 " + r.target();
            };
            panel.append(net.minecraft.network.chat.Component.literal(
                    "\n\u00a7f#" + r.id() + "  \u00a7b" + r.player()
                            + "  \u00a7f" + label + "  "));
            if (op) {
                panel.append(net.minecraft.network.chat.Component.literal("\u00a7a[批准] ")
                        .withStyle(style -> style.withClickEvent(
                                new net.minecraft.network.chat.ClickEvent.RunCommand(
                                        "/cg apply approve " + r.id()))));
                panel.append(net.minecraft.network.chat.Component.literal("\u00a7c[驳回]")
                        .withStyle(style -> style.withClickEvent(
                                new net.minecraft.network.chat.ClickEvent.RunCommand(
                                        "/cg apply reject " + r.id()))));
            }
        }
        if (op && !list.isEmpty()) {
            panel.append(net.minecraft.network.chat.Component.literal(
                    "\n\u00a7f点按钮即可；也可用 /cg apply approve <id>"));
        }
        src.sendSuccess(() -> panel, false);
        return 1;
    }

    private static int decide(CommandSourceStack src, long id, boolean approve) {
        Apply.Request r = Apply.get(id);
        if (r == null) {
            return CommandSupport.fail(src, "没有这个申请 #" + id);
        }
        // getPlayer() 是活查询，调两次会在掉线瞬间拿到 null
        ServerPlayer approver = src.getPlayer();
        String actor = approver != null ? approver.getName().getString() : "console";
        String requestKey = r.id() + ":" + r.created() + ":" + r.uuid();
        if (Teams.isRequestProcessed(requestKey)) {
            if (!finishApproval(id, requestKey)) {
                return CommandSupport.fail(src, "申请 #" + id + " 已处理过，但清理队列失败（请检查写权限）");
            }
            return CommandSupport.ok(src, "申请 #" + id + " 已处理过，已清理重复项");
        }
        if (!approve) {
            if (Apply.remove(id) == null) {
                return CommandSupport.fail(src, "驳回保存失败，申请仍待处理");
            }
            chunkgroups.core.Audit.log(actor, "驳回申请 #" + id, r.player() + " " + r.type());
            Apply.record(r, "驳回", actor);
            notify(src, r, "\u00a7c你的申请 #" + id + " 被驳回");
            return CommandSupport.ok(src, "已驳回 #" + id);
        }
        java.util.UUID applicantId;
        try {
            applicantId = java.util.UUID.fromString(r.uuid());
        } catch (IllegalArgumentException badUuid) {
            return CommandSupport.fail(src, "申请 #" + id + " 的玩家 UUID 无效");
        }
        Teams.Team team = Teams.teamOf(applicantId, r.player());
        switch (r.type()) {
            case "quota" -> {
                if (!Double.isFinite(r.amount()) || r.amount() <= 0) {
                    return CommandSupport.fail(src, "申请 #" + id + " 的额度数值无效");
                }
                boolean prevExplicit = team.quotaExplicit;
                double prevQuota = team.quotaMs;
                team.quotaExplicit = true;
                team.quotaMs = Math.max(0, Math.min(10_000, team.quotaMs + r.amount()));
                Teams.markRequestProcessed(requestKey);
                if (Groups.saveWithResult() != chunkgroups.core.SaveResult.OK) {
                    team.quotaExplicit = prevExplicit;
                    team.quotaMs = prevQuota;
                    Teams.unmarkRequestProcessed(requestKey);
                    return CommandSupport.fail(src, "保存队伍配置失败，批准已回滚");
                }
                notify(src, r, String.format(java.util.Locale.ROOT,
                        "\u00a7a申请 #%d 已批准：额度 → %.1f ms", id, team.quotaMs));
            }
            case "chunks" -> {
                if (!Double.isFinite(r.amount()) || r.amount() < 1) {
                    return CommandSupport.fail(src, "申请 #" + id + " 的区块数值无效");
                }
                int prevExtra = team.extraChunks;
                int add = (int) Math.min(Integer.MAX_VALUE, r.amount());
                team.extraChunks = (int) Math.min(Integer.MAX_VALUE, (long) prevExtra + add);
                Teams.markRequestProcessed(requestKey);
                if (Groups.saveWithResult() != chunkgroups.core.SaveResult.OK) {
                    team.extraChunks = prevExtra;
                    Teams.unmarkRequestProcessed(requestKey);
                    return CommandSupport.fail(src, "保存队伍配置失败，批准已回滚");
                }
                notify(src, r, "\u00a7a申请 #" + id + " 已批准：区块上限 +" + add);
            }
            case "group" -> {
                if (r.target() == null || r.target().isBlank()) {
                    return CommandSupport.fail(src, "申请 #" + id + " 缺少目标组名");
                }
                if (Groups.get(r.target()) != null) {
                    notify(src, r, "\u00a7c申请 #" + id + " 无法执行：组名已存在");
                    return CommandSupport.fail(src, "组名已存在: " + r.target());
                }
                String existingOwner = Groups.ownerOf(r.dim(), r.cx(), r.cz());
                if (existingOwner != null) {
                    String reason = "申请区块已属于组 " + existingOwner;
                    notify(src, r, "\u00a7c申请 #" + id + " 无法执行：" + reason);
                    return CommandSupport.fail(src, reason);
                }
                ChunkGroup group = Groups.create(r.target(), r.dim(), team.name);
                Groups.addChunk(group, r.cx(), r.cz());
                Teams.markRequestProcessed(requestKey);
                if (Groups.saveWithResult() != chunkgroups.core.SaveResult.OK) {
                    Groups.delete(r.target(), false);
                    Teams.unmarkRequestProcessed(requestKey);
                    return CommandSupport.fail(src, "保存组配置失败，批准已回滚");
                }
                notify(src, r, "\u00a7a申请 #" + id + " 已批准：已建组 " + r.target());
            }
            default -> {
                return CommandSupport.fail(src, "未知申请类型: " + r.type());
            }
        }
        boolean cleaned = finishApproval(id, requestKey);
        chunkgroups.core.Audit.log(actor, "批准申请 #" + id,
                r.player() + " " + r.type() + " → " + team.name);
        Apply.record(r, "批准", actor);
        String tail = cleaned ? "" : "（注意：待审队列落盘清理失败，重审时将自动幂等跳过）";
        return CommandSupport.ok(src, "已批准 #" + id + "（" + r.player() + " 的 " + r.type() + "）" + tail);
    }

    private static boolean finishApproval(long id, String requestKey) {
        // Keep the marker until the queue no longer contains the request on disk.
        if (Apply.remove(id) != null) {
            Teams.unmarkRequestProcessed(requestKey);
            return true;
        }
        return false;
    }

    private static void notify(CommandSourceStack src, Apply.Request r, String message) {
        try {
            ServerPlayer player = src.getServer().getPlayerList()
                    .getPlayer(java.util.UUID.fromString(r.uuid()));
            if (player != null) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(message));
            }
        } catch (Throwable ignored) {
            // 玩家不在线就只记日志
        }
        chunkgroups.GroupMod.LOG.info("[apply] {} {}", r.player(), message);
    }
}
