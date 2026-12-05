package chunkgroups.command;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import chunkgroups.core.Teams;
import chunkgroups.core.Undo;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;

/** 批量区块操作：fill / clear / copy / merge / undo / limit。 */
public final class BulkCommands {
    private BulkCommands() {
    }

    private static String actor(CommandSourceStack src) {
        return ChunkOps.actor(src);
    }

    // ------------------------------------------------------------ fill

    static LiteralArgumentBuilder<CommandSourceStack> fill() {
        return Commands.literal("fill")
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
                                                            ChunkOps.Result r = ChunkOps.addRect(
                                                                    ctx.getSource(), group,
                                                                    IntegerArgumentType.getInteger(ctx, "x1"),
                                                                    IntegerArgumentType.getInteger(ctx, "z1"),
                                                                    IntegerArgumentType.getInteger(ctx, "x2"),
                                                                    IntegerArgumentType.getInteger(ctx, "z2"));
                                                            if (!r.ok()) {
                                                                return ChunkOps.report(ctx.getSource(), r);
                                                            }
                                                            return CommandSupport.ok(ctx.getSource(),
                                                                    r.message() + "  (/cg undo 可撤销)");
                                                        }))))));
    }

    // ------------------------------------------------------------ clear

    static LiteralArgumentBuilder<CommandSourceStack> clear() {
        // 名字改成 greedy：/cg clear g1 与 /cg clear g1 g2 g3 都走这一条
        // （单个名字时行为、文案、撤销记录都和以前一模一样）
        return Commands.literal("clear")
                .then(Commands.argument("names", StringArgumentType.greedyString())
                        .executes(ctx -> clearMany(ctx.getSource(),
                                StringArgumentType.getString(ctx, "names"))));
    }

    private static int clearMany(CommandSourceStack src, String raw) {
        java.util.Set<ChunkGroup> targets = new java.util.LinkedHashSet<>();
        List<String> missing = new ArrayList<>();
        for (String token : raw.trim().split("\\s+")) {
            if (token.isEmpty()) {
                continue;
            }
            ChunkGroup group = Groups.get(token);
            if (group == null) {
                missing.add(token);
            } else {
                targets.add(group);
            }
        }
        if (targets.isEmpty()) {
            return CommandSupport.fail(src, missing.isEmpty() ? "没填组名"
                    : "no such group: " + String.join(" ", missing));
        }
        int cleared = 0;
        List<String> unsettled = new ArrayList<>();
        List<String> denied = new ArrayList<>();
        for (ChunkGroup group : targets) {
            if (!CommandSupport.canManage(src, group)) {
                denied.add(group.name);
                continue;
            }
            if (group.chunkCount() == 0) {
                continue;
            }
            List<ChunkCoordinate> removed = new ArrayList<>();
            if (Groups.hasAccountingFault(group) || !Groups.settleBeforeMembershipChange(group)) {
                unsettled.add(group.name);
                continue;
            }
            for (ChunkCoordinate c : List.copyOf(group.chunks())) {
                if (Groups.removeChunk(group, c.x(), c.z())) {
                    removed.add(c);
                }
            }
            if (removed.isEmpty()) {
                continue;
            }
            Groups.save();
            cleared += removed.size();
            String desc = "clear " + group.name + " -" + removed.size();
            Undo.pushMemberEdit(actor(src), ChunkOps.actorId(src), group, null, desc, () -> {
                if (Groups.get(group.name) != group) {
                    throw new IllegalStateException("组已删除或替换：" + group.name);
                }
                ChunkOps.requireUndoAddReady(group, removed, removed.size());
                for (ChunkCoordinate c : removed) {
                    Groups.addChunk(group, c.x(), c.z());
                }
                Groups.save();
                chunkgroups.core.QuotaAdmission.recordCommittedExpansion(group);
            });
            chunkgroups.core.Audit.logGroup(actor(src), group.name, "清空组",
                    "-" + removed.size() + " 区块");
            chunkgroups.core.OpLog.recordBatch(chunkgroups.core.OpLog.Cat.CHUNK, actor(src),
                    group.name, "清空移出", "clear", group.dimension, removed, true);
        }
        StringBuilder sb = new StringBuilder("cleared " + cleared + " chunk(s)");
        if (targets.size() > 1) {
            sb.append(" in ").append(targets.size()).append(" group(s)");
        }
        if (!denied.isEmpty()) {
            sb.append("；无权限：").append(String.join(" ", denied));
        }
        if (!unsettled.isEmpty()) {
            sb.append("；计划刻未结算：").append(String.join(" ", unsettled));
        }
        if (!missing.isEmpty()) {
            sb.append("；不存在：").append(String.join(" ", missing));
        }
        if (cleared > 0) {
            sb.append("  (/cg undo 可撤销)");
        }
        return CommandSupport.ok(src, sb.toString());
    }

    // ------------------------------------------------------------ copy / merge

    static LiteralArgumentBuilder<CommandSourceStack> copy() {
        return Commands.literal("copy")
                .then(Commands.argument("source", StringArgumentType.word())
                        .then(Commands.argument("target", StringArgumentType.word())
                                .executes(ctx -> {
                                    ChunkGroup src = Groups.get(
                                            StringArgumentType.getString(ctx, "source"));
                                    String targetName = StringArgumentType.getString(ctx, "target");
                                    if (src == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (!targetName.matches("[A-Za-z0-9_.\\-]+")) {
                                        return CommandSupport.fail(ctx.getSource(),
                                                "组名只能包含字母、数字和 _ . -");
                                    }
                                    if (Groups.get(targetName) != null) {
                                        return CommandSupport.fail(ctx.getSource(), "目标组已存在");
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), src)) {
                                        return CommandSupport.notYours(ctx.getSource(), src);
                                    }
                                    // copy 只克隆参数、不复制区块（新组为 0 区块），不套用源组的区块上限与配额检查。
                                    if (src.state == GroupMode.ALWAYS) {
                                        String budgetErr = CommandSupport.alwaysBudgetError(ctx.getSource());
                                        if (budgetErr != null) {
                                            return CommandSupport.fail(ctx.getSource(), budgetErr);
                                        }
                                    }
                                    final ChunkGroup copy = Groups.create(targetName, src.dimension, src.owner);
                                    copy.state = src.state;
                                    copy.speedPercent = src.speedPercent;
                                    copy.randomTicks = src.randomTicks;
                                    copy.activate = src.activate;
                                    copy.nearRadius = src.nearRadius;
                                    Groups.save();
                                    Undo.pushMemberEdit(actor(ctx.getSource()), ChunkOps.actorId(ctx.getSource()), copy, null,
                                            "copy " + src.name + " -> " + targetName,
                                            () -> {
                                                if (Groups.get(copy.name) != copy) {
                                                    throw new IllegalStateException("组已删除或替换：" + copy.name);
                                                }
                                                Groups.delete(copy.name);
                                                Groups.save();
                                            });
                                    chunkgroups.core.Audit.log(actor(ctx.getSource()),
                                            "复制组 " + src.name, "-> " + targetName
                                                    + "（参数克隆，区块不复制）");
                                    return CommandSupport.ok(ctx.getSource(),
                                            "copied " + src.name + " -> " + targetName
                                                    + "（参数克隆，区块不复制）");
                                })));
    }

    static LiteralArgumentBuilder<CommandSourceStack> merge() {
        return Commands.literal("merge")
                .then(Commands.argument("source", StringArgumentType.word())
                        .then(Commands.argument("target", StringArgumentType.word())
                                .executes(ctx -> {
                                    ChunkGroup src = Groups.get(
                                            StringArgumentType.getString(ctx, "source"));
                                    ChunkGroup dst = Groups.get(
                                            StringArgumentType.getString(ctx, "target"));
                                    if (src == null || dst == null) {
                                        return CommandSupport.noGroup(ctx.getSource());
                                    }
                                    if (src == dst) {
                                        return CommandSupport.fail(ctx.getSource(), "源和目标相同");
                                    }
                                    if (!src.dimension.equals(dst.dimension)) {
                                        return CommandSupport.fail(ctx.getSource(), "只能合并同一维度的组");
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), src)) {
                                        return CommandSupport.notYours(ctx.getSource(), src);
                                    }
                                    if (!CommandSupport.canManage(ctx.getSource(), dst)) {
                                        return CommandSupport.notYours(ctx.getSource(), dst);
                                    }
                                    // 合并：跨队时目标队总量会增加
                                    String budget = CommandSupport.groupBudget(dst, src.chunkCount());
                                    if (budget == null && !src.owner.equals(dst.owner)) {
                                        budget = CommandSupport.teamBudget(
                                                Teams.get(dst.owner), src.chunkCount());
                                    }
                                    if (budget != null) {
                                        return CommandSupport.fail(ctx.getSource(), budget);
                                    }
                                    List<ChunkCoordinate> moved = new ArrayList<>(src.chunks());
                                    String quota = chunkgroups.core.QuotaAdmission.admitChunks(
                                            dst, moved);
                                    if (quota != null) {
                                        return CommandSupport.fail(ctx.getSource(), quota);
                                    }
                                    var original = chunkgroups.core.GroupSnapshot.of(src);
                                    Teams.Team sourceTeam = Teams.get(original.owner());
                                    String failure = Groups.mergeMembers(src, dst);
                                    if (failure != null) {
                                        return CommandSupport.fail(ctx.getSource(), failure);
                                    }
                                    chunkgroups.core.QuotaAdmission.recordCommittedExpansion(dst);
                                    Undo.pushMemberEdit(actor(ctx.getSource()), ChunkOps.actorId(ctx.getSource()), dst,
                                            sourceTeam != null ? sourceTeam : Teams.serverTeam(),
                                            "merge " + src.name + " -> " + dst.name,
                                            () -> Groups.undoMerge(original, dst));
                                    chunkgroups.core.Audit.log(actor(ctx.getSource()),
                                            "合并组 " + src.name, "-> " + dst.name
                                                    + "（" + moved.size() + " 区块）");
                                    return CommandSupport.ok(ctx.getSource(),
                                            "merged " + moved.size() + " chunk(s) into " + dst.name);
                                })));
    }

    // ------------------------------------------------------------ undo

    static LiteralArgumentBuilder<CommandSourceStack> undo() {
        return Commands.literal("undo")
                .executes(ctx -> ExtraCommands.undoNth(ctx.getSource(), 1))
                // /cg undo list —— 看清撤销栈里有什么（以前只能盲撤最近一条）
                .then(Commands.literal("list").executes(ctx -> {
                    ExtraCommands.undoList(ctx.getSource());
                    return 1;
                }))
                // /cg undo <n> —— 撤指定的一条
                .then(Commands.argument("n", IntegerArgumentType.integer(1, 20))
                        .executes(ctx -> ExtraCommands.undoNth(ctx.getSource(),
                                IntegerArgumentType.getInteger(ctx, "n"))));
    }

    // ------------------------------------------------------------ limits

    static LiteralArgumentBuilder<CommandSourceStack> limit() {
        return Commands.literal("limit")
                .requires(CommandSupport::isOp)
                .executes(ctx -> show(ctx.getSource()))
                .then(Commands.literal("chunks")
                        .then(Commands.argument("n", IntegerArgumentType.integer(0, 100000))
                                .executes(ctx -> {
                                    Teams.maxChunksPerGroup = IntegerArgumentType.getInteger(ctx, "n");
                                    Groups.save();
                                    chunkgroups.core.Audit.log("admin", "组区块上限",
                                            String.valueOf(Teams.maxChunksPerGroup));
                                    return show(ctx.getSource());
                                })))
                .then(Commands.literal("team")
                        .then(Commands.argument("n", IntegerArgumentType.integer(0, 100000))
                                .executes(ctx -> {
                                    Teams.maxChunksPerTeam = IntegerArgumentType.getInteger(ctx, "n");
                                    Groups.save();
                                    chunkgroups.core.Audit.log("admin", "每队区块上限",
                                            String.valueOf(Teams.maxChunksPerTeam));
                                    return show(ctx.getSource());
                                })))
                // /cg limit speed <上限> —— 一刀切"关掉所有超过上限的加速"：只降不升
                .then(Commands.literal("speed")
                        .then(Commands.argument("cap", IntegerArgumentType.integer(0, Groups.MAX_SPEED))
                                .executes(ctx -> capSpeed(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "cap")))))
                // /cg limit rand <n> —— 一刀切"随机刻统一成 n"（默认 1 = 原版每区块 1 次/刻量级）
                .then(Commands.literal("rand")
                        .then(Commands.argument("n", IntegerArgumentType.integer(0, 8))
                                .executes(ctx -> forceRandTicks(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "n")))));
    }

    /**
     * 全局限速：把**所有 speed 大于 cap 的组**降到 cap。
     *
     * <p>只降不升是刻意的：这条命令的语义是"关掉超频"，不是"统一速度"——
     * 已经低于上限的组（0% 冻结、25%/50% 降速）不该被它顺手拉高。
     */
    private static int capSpeed(CommandSourceStack src, int cap) {
        int changed = 0;
        int failed = 0;
        int skipped = 0;
        for (ChunkGroup group : Groups.all().values()) {
            if (group.speedPercent <= cap) {
                skipped++;
                continue;
            }
            if (Groups.hasAccountingFault(group)) {
                failed++;
                continue;
            }
            ServerLevel level = Groups.levelOf(group.dimension);
            if (level == null) {
                // 维度还没加载/不在服上：通过校验后直接写字段，等它下次挂票时按新速度生效
                int prev = group.speedPercent;
                group.speedPercent = cap;
                changed++;
                chunkgroups.core.Audit.logGroup("admin", group.name, "限速",
                        prev + " -> " + cap + "（维度未加载）");
                continue;
            }
            boolean prevInternal = chunkgroups.core.Quotas.internalChange();
            chunkgroups.core.Quotas.setInternal(true);
            String err;
            try {
                err = Groups.setSpeed(group, cap);
            } finally {
                chunkgroups.core.Quotas.setInternal(prevInternal);
            }
            if (err != null) {
                failed++;
                continue;
            }
            changed++;
            chunkgroups.core.Audit.logGroup("admin", group.name, "限速",
                    "-> " + cap);
        }
        Groups.save();
        return CommandSupport.ok(src, String.format(java.util.Locale.ROOT,
                "全局限速 · 上限 %d%%：改动 %d 组，未超限 %d 组%s",
                cap, changed, skipped, failed > 0 ? "，失败 " + failed + " 组" : ""));
    }

    /**
     * 全局随机刻归一：把**所有 randomTicks != n 的组**设成 n。
     *
     * <p>{@code -1}（面板上的 auto）也算"不等于 1"，所以这条命令会把 auto/0/2/4/5 全部拉回 n。
     * 为什么直接改字段而不是走 {@code RandomTickCommand.setValue}：那条是"单组 + 权限 + 回执"的
     * 玩家命令路径，这里是管理员批量口径，改完统一 save + 审计，逐组刷一屏回执没有意义。
     */
    private static int forceRandTicks(CommandSourceStack src, int value) {
        int maxAllowed = chunkgroups.ext.RandomTickControl.INSTANCE.max();
        if (value > maxAllowed) {
            return CommandSupport.fail(src, "超过当前随机刻上限：" + value + " > " + maxAllowed);
        }
        int changed = 0;
        int skipped = 0;
        int faulted = 0;
        for (ChunkGroup group : Groups.all().values()) {
            if (Groups.hasAccountingFault(group)) {
                faulted++;
                continue;
            }
            if (group.randomTicks == value) {
                skipped++;
                continue;
            }
            int old = group.randomTicks;
            group.randomTicks = value;
            changed++;
            if (value != 0) {
                chunkgroups.core.QuotaAdmission.recordCommittedExpansion(group);
            }
            chunkgroups.core.Audit.logGroup("admin", group.name, "随机刻",
                    (old == -1 ? "auto" : String.valueOf(old)) + " -> " + value);
        }
        Groups.save();
        String tail = faulted > 0 ? String.format(java.util.Locale.ROOT, "，跳过故障组 %d 个", faulted) : "";
        return CommandSupport.ok(src, String.format(java.util.Locale.ROOT,
                "全局随机刻 · 统一 %d×：改动 %d 组，本来一致 %d 组%s", value, changed, skipped, tail));
    }

    private static int show(CommandSourceStack src) {
        return CommandSupport.ok(src, String.format(java.util.Locale.ROOT,
                "=== 区块上限 ===%n每组 %s  每队 %s（0 = 不限）%n/cg limit chunks <n>  /cg limit team <n>"
                        + "%n/cg limit speed <上限>   只降不升：speed>上限 的组压到上限"
                        + "%n/cg limit rand <n>      随机刻归一：≠n 的组（含 auto）改成 n",
                Teams.maxChunksPerGroup == 0 ? "不限" : Teams.maxChunksPerGroup + "",
                Teams.maxChunksPerTeam == 0 ? "不限" : Teams.maxChunksPerTeam + ""));
    }
}
