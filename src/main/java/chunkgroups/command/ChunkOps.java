package chunkgroups.command;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.core.Audit;
import chunkgroups.core.OpLog;
import chunkgroups.core.QuotaAdmission;
import chunkgroups.core.Undo;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 区块增删的公共实现（单格 / 矩形 / 翻转），带配额准入、撤销、审计与操作日志。
 *
 * <p>三条不变量贯穿全文：
 * <ol>
 *   <li><b>维度取自组，不取自执行者</b>：命令在哪个世界敲的不重要，票必须挂在组自己的维度上。</li>
 *   <li><b>先准入后写入</b>：预算/队伍配额/组上限任一不过就直接返回，不留下半截状态。</li>
 *   <li><b>能撤的都撤</b>：成功写入必压一条撤销记录，与增量对称。</li>
 * </ol>
 */
public final class ChunkOps {
    private ChunkOps() {
    }

    /** 命令动作结果：消息 + 成败（失败消息为空表示“已经提示过了”）。 */
    public record Result(boolean ok, String message) {
        static Result ok(String message) {
            return new Result(true, message);
        }

        static Result fail(String message) {
            return new Result(false, message);
        }
    }

    static java.util.UUID actorId(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        return player == null ? null : player.getUUID();
    }

    static String actor(CommandSourceStack src) {
        // 先取一次：getPlayer() 是活查询（玩家可能在两次调用之间掉线），
        // 写成两次调用在理论上就会在“第二次返回 null”时 NPE。
        ServerPlayer player = src.getPlayer();
        return player != null ? player.getName().getString() : "console";
    }

    /**
     * 组所属维度的 level；未加载时返回 null。
     *
     * <p>这是 1.1.0 修复的核心：旧代码一律用 {@code CommandSupport.level(src)}（执行者所在的维度），
     * 站在主世界改下界的组时，RUN 票会挂到主世界——那边凭空常加载一片区块，
     * 真正的组反而永远拿不到票、也永远释放不掉。
     */
    static ServerLevel levelFor(ChunkGroup group) {
        return Groups.levelOfGroup(group);
    }

    private static Result noDimension(ChunkGroup group) {
        return Result.fail("组所在维度未加载：" + group.dimension + "（先让该维度加载再改）");
    }

    /** 加一个区块（脚下/坐标/管理员入口共用）。 */
    public static Result addOne(CommandSourceStack src, ChunkGroup group, int x, int z) {
        ServerLevel level = levelFor(group);
        if (level == null) {
            return noDimension(group);
        }
        String owner = Groups.ownerOf(group.dimension, x, z);
        if (owner != null && !owner.equals(group.name)) {
            return Result.fail("chunk already in group " + owner);
        }
        if (group.containsChunk(x, z)) {
            return Result.ok("already in group");
        }
        Result precheck = precheckMembershipChange(group);
        if (precheck != null) {
            return precheck;
        }
        String budget = CommandSupport.chunkBudget(group, 1);
        if (budget != null) {
            return Result.fail(budget);
        }
        String quota = QuotaAdmission.admitChunks(group,
                List.of(new ChunkCoordinate(x, z)));
        if (quota != null) {
            return Result.fail(quota);
        }
        Groups.addChunk(group, x, z);
        Groups.save();
        QuotaAdmission.recordCommittedExpansion(group);
        Undo.pushMemberEdit(actor(src), actorId(src), group, null, "add " + group.name + " " + x + "," + z, () -> {
            requireSameGroup(group);
            requireUndoRemoveReady(group);
            if (group.containsChunk(x, z) && !Groups.removeChunk(group, x, z)) {
                throw new Undo.RetryLater("计划刻尚未结算，暂无法撤销加入：" + group.name);
            }
            Groups.save();
        });
        Audit.logChunk(actor(src), group.name, "加入区块", null, group.dimension, x, z);
        return Result.ok("added chunk " + x + "," + z);
    }

    /** 移出一个区块。 */
    public static Result removeOne(CommandSourceStack src, ChunkGroup group, int x, int z) {
        if (!group.containsChunk(x, z)) {
            return Result.ok("not in group");
        }
        if (levelFor(group) == null) {
            return Result.fail("组所在维度未加载：" + group.dimension);
        }
        Result precheck = precheckMembershipChange(group);
        if (precheck != null) {
            return precheck;
        }
        if (!Groups.removeChunk(group, x, z)) {
            return Result.fail("无法移出区块（计划刻未结算或组状态异常）");
        }
        Groups.save();
        Undo.pushMemberEdit(actor(src), actorId(src), group, null, "remove " + group.name + " " + x + "," + z, () -> {
            requireSameGroup(group);
            requireUndoAddReady(group, List.of(new ChunkCoordinate(x, z)), 1);
            Groups.addChunk(group, x, z);
            Groups.save();
            QuotaAdmission.recordCommittedExpansion(group);
        });
        Audit.logChunk(actor(src), group.name, "移出区块", null, group.dimension, x, z);
        return Result.ok("removed chunk " + x + "," + z);
    }

    /** 矩形批量加入（跳过别组/已存在），并压一条撤销记录。 */
    public static Result addRect(CommandSourceStack src, ChunkGroup group,
                                 int x1, int z1, int x2, int z2) {
        return addRect(src, group, x1, z1, x2, z2, true);
    }

    /**
     * 矩形批量加入。
     *
     * @param pushUndo false 时由调用方自己接管撤销（{@code createfill} 要把“建组”一起撤）
     */
    public static Result addRect(CommandSourceStack src, ChunkGroup group,
                                 int x1, int z1, int x2, int z2, boolean pushUndo) {
        if (!CommandSupport.areaOk(src, x1, z1, x2, z2)) {
            return Result.fail("");
        }
        ServerLevel level = levelFor(group);
        if (level == null) {
            return noDimension(group);
        }
        int want = area(x1, z1, x2, z2);
        // 先算"真正要新增的坐标"再做准入：只有数量的话，无法分辨新增区块当前是否已加载，
        // NORMAL 组就会把"已被玩家加载的区块"当成免费。
        List<ChunkCoordinate> candidates = rectCandidates(group, x1, z1, x2, z2);
        String budget = CommandSupport.chunkBudget(group, candidates.size());
        if (budget != null) {
            return Result.fail(budget);
        }
        if (!candidates.isEmpty()) {
            Result precheck = precheckMembershipChange(group);
            if (precheck != null) {
                return precheck;
            }
        }
        String quota = QuotaAdmission.admitChunks(group, candidates);
        if (quota != null) {
            return Result.fail(quota);
        }
        List<ChunkCoordinate> added = applyCandidates(group, candidates);
        Groups.save();
        // 框选里已经属于别的组（或本来就在本组）的格子不会进入候选。
        int skipped = want - added.size();
        String tail = skipped > 0
                ? "，跳过 " + skipped + " 格（已属于别的组或本组已有）"
                : "";
        if (added.isEmpty()) {
            return Result.ok("没有新增区块" + tail);
        }
        QuotaAdmission.recordCommittedExpansion(group);
        if (pushUndo) {
            Undo.pushMemberEdit(actor(src), actorId(src), group, null, "fill " + group.name + " +" + added.size(), () -> {
                requireSameGroup(group);
                requireUndoRemoveReady(group);
                for (ChunkCoordinate c : added) {
                    if (group.containsChunk(c.x(), c.z()) && !Groups.removeChunk(group, c.x(), c.z())) {
                        throw new Undo.RetryLater("计划刻尚未结算，暂无法撤销填充：" + group.name);
                    }
                }
                Groups.save();
            });
        }
        Audit.logGroup(actor(src), group.name, "批量填充",
                String.format("矩形 %d,%d → %d,%d（+%d 区块）", x1, z1, x2, z2, added.size()));
        // 每格一条：这样 /cg log chunk <x> <z> 能翻到"这块地在哪次批量操作里被加了"
        OpLog.recordBatch(OpLog.Cat.CHUNK, actor(src), group.name, "批量加入",
                String.format("矩形 %d,%d→%d,%d", x1, z1, x2, z2),
                group.dimension, added, true);
        return new Result(true, "added " + added.size() + " chunk(s)" + tail);
    }

    /** 矩形面积（闭区间，含两端）；超出 int 时饱和为 {@link Integer#MAX_VALUE}，绝不回绕。 */
    static int area(int x1, int z1, int x2, int z2) {
        long area = CommandSupport.area(x1, z1, x2, z2);
        return area > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) area;
    }

    /**
     * 矩形里"真正新增"的坐标（只查一次归属快照）。
     *
     * <p>{@code owner == 本组} 说明已在组里，{@code owner == 别的组} 跳过。此前这里还有一层
     * {@code group.containsChunk()}（线性扫描），大组（4000+ 格）套大选区（4096 格）时是
     * 1600 万次比较——现在每格 O(1)。
     *
     * <p>与 {@link #applyCandidates} 拆开是为了让准入拿到<b>坐标</b>而不是数量：
     * NORMAL 组新增的区块里，已加载的那部分会真的执行 Turbo。
     */
    static List<ChunkCoordinate> rectCandidates(ChunkGroup group,
                                                int x1, int z1, int x2, int z2) {
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);
        Map<Long, String> owners = Groups.ownerSnapshot(group.dimension);
        List<ChunkCoordinate> candidates = new ArrayList<>();
        // 用 CommandSupport.forEachChunk 的 long 循环变量，避免 maxX=Integer.MAX_VALUE 时 x++ 回绕
        CommandSupport.forEachChunk(minX, minZ, maxX, maxZ, (x, z) -> {
            if (owners.get(ChunkPos.asLong(x, z)) != null) {
                return;
            }
            candidates.add(new ChunkCoordinate(x, z));
        });
        return candidates;
    }

    /** 把准入通过的候选真正加入组（逐格挂票/失效旧样本由 {@link Groups#addChunk} 负责）。 */
    static List<ChunkCoordinate> applyCandidates(ChunkGroup group, List<ChunkCoordinate> candidates) {
        List<ChunkCoordinate> added = new ArrayList<>(candidates.size());
        for (ChunkCoordinate c : candidates) {
            Groups.addChunk(group, c.x(), c.z());
            added.add(c);
        }
        return added;
    }

    /** 把 Result 转成命令返回值。 */
    static int report(CommandSourceStack src, Result r) {
        return r.ok() ? CommandSupport.ok(src, r.message())
                : (r.message().isEmpty() ? 0 : CommandSupport.fail(src, r.message()));
    }

    // ------------------------------------------------------------ 矩形移除 / 翻转

    /**
     * 矩形移除（{@code /cg removefillat}）：补齐"只能逐格删"的缺口。
     *
     * <p>与 {@link #addRect} 对称：同样的面积上限、同一条撤销记录、同样的落盘与日志，
     * 只是方向反过来——选区 512 格可以一条命令删掉，不必发 512 条 {@code removeat} 把聊天刷爆。
     */
    public static Result removeRect(CommandSourceStack src, ChunkGroup group,
                                    int x1, int z1, int x2, int z2) {
        if (!CommandSupport.areaOk(src, x1, z1, x2, z2)) {
            return Result.fail("");
        }
        ServerLevel level = levelFor(group);
        if (level == null) {
            return noDimension(group);
        }
        Result precheck = precheckMembershipChange(group);
        if (precheck != null) {
            return precheck;
        }
        List<ChunkCoordinate> removed = new ArrayList<>();
        CommandSupport.forEachChunk(x1, z1, x2, z2, (x, z) -> {
            if (Groups.removeChunk(group, x, z)) {
                removed.add(new ChunkCoordinate(x, z));
            }
        });
        if (removed.isEmpty()) {
            return Result.ok("没有可移除的区块");
        }
        Groups.save();
        Undo.pushMemberEdit(actor(src), actorId(src), group, null, "removefillat " + group.name + " -" + removed.size(), () -> {
            requireSameGroup(group);
            requireUndoAddReady(group, removed, removed.size());
            for (ChunkCoordinate c : removed) {
                Groups.addChunk(group, c.x(), c.z());
            }
            Groups.save();
            QuotaAdmission.recordCommittedExpansion(group);
        });
        Audit.logGroup(actor(src), group.name, "矩形移除",
                String.format("矩形 %d,%d → %d,%d（-%d 区块）", x1, z1, x2, z2, removed.size()));
        OpLog.recordBatch(OpLog.Cat.CHUNK, actor(src), group.name, "批量移出",
                String.format("矩形 %d,%d→%d,%d", x1, z1, x2, z2),
                group.dimension, removed, true);
        return Result.ok("removed " + removed.size() + " chunk(s)");
    }

    /**
     * 矩形翻转（{@code /cg xorbit}）：本组的删掉、空闲的加进来，一条命令等价于"画笔+橡皮"。
     *
     * <p>准入检查只按<b>新增格数</b>算：移除不占额度，如果按整块面积算，
     * 一个"只删不加班"的翻转会被预算无端拒绝。
     */
    public static Result xorRect(CommandSourceStack src, ChunkGroup group,
                                 int x1, int z1, int x2, int z2) {
        if (!CommandSupport.areaOk(src, x1, z1, x2, z2)) {
            return Result.fail("");
        }
        ServerLevel level = levelFor(group);
        if (level == null) {
            return noDimension(group);
        }
        Map<Long, String> owners = Groups.ownerSnapshot(group.dimension);
        List<ChunkCoordinate> add = new ArrayList<>();
        List<ChunkCoordinate> rem = new ArrayList<>();
        CommandSupport.forEachChunk(x1, z1, x2, z2, (x, z) -> {
            String owner = owners.get(ChunkPos.asLong(x, z));
            if (owner == null) {
                add.add(new ChunkCoordinate(x, z));
            } else if (owner.equals(group.name)) {
                rem.add(new ChunkCoordinate(x, z));
            }
        });
        if (add.isEmpty() && rem.isEmpty()) {
            return Result.ok("选区没有可翻转的区块");
        }
        Result precheck = precheckMembershipChange(group);
        if (precheck != null) {
            return precheck;
        }
        if (!add.isEmpty()) {
            int netAdd = Math.max(0, add.size() - rem.size());
            String budget = CommandSupport.chunkBudget(group, netAdd);
            if (budget != null) {
                return Result.fail(budget);
            }
            String quota = QuotaAdmission.admitChunks(group, add);
            if (quota != null) {
                return Result.fail(quota);
            }
        }
        for (ChunkCoordinate c : rem) {
            Groups.removeChunk(group, c.x(), c.z());
        }
        for (ChunkCoordinate c : add) {
            Groups.addChunk(group, c.x(), c.z());
        }
        Groups.save();
        if (!add.isEmpty()) {
            QuotaAdmission.recordCommittedExpansion(group);
        }
        Undo.pushMemberEdit(actor(src), actorId(src), group, null, "xorbit " + group.name + " +" + add.size() + " -" + rem.size(), () -> {
            requireSameGroup(group);
            int removable = 0;
            for (ChunkCoordinate c : add) {
                if (group.containsChunk(c.x(), c.z())) {
                    removable++;
                }
            }
            int netAdd = Math.max(0, rem.size() - removable);
            requireUndoAddReady(group, rem, netAdd);
            for (ChunkCoordinate c : add) {
                Groups.removeChunk(group, c.x(), c.z());
            }
            for (ChunkCoordinate c : rem) {
                Groups.addChunk(group, c.x(), c.z());
            }
            Groups.save();
            if (!rem.isEmpty()) {
                QuotaAdmission.recordCommittedExpansion(group);
            }
        });
        Audit.logGroup(actor(src), group.name, "矩形翻转",
                String.format("矩形 %d,%d → %d,%d（+%d / -%d）",
                        x1, z1, x2, z2, add.size(), rem.size()));
        OpLog.recordBatch(OpLog.Cat.CHUNK, actor(src), group.name, "翻转加入",
                String.format("矩形 %d,%d→%d,%d", x1, z1, x2, z2), group.dimension, add, true);
        OpLog.recordBatch(OpLog.Cat.CHUNK, actor(src), group.name, "翻转移除",
                String.format("矩形 %d,%d→%d,%d", x1, z1, x2, z2), group.dimension, rem, true);
        return Result.ok("xor: +" + add.size() + " -" + rem.size());
    }

    static void requireUndoAddReady(ChunkGroup group, List<ChunkCoordinate> toAdd, int netAdd) {
        if (levelFor(group) == null) {
            throw new IllegalStateException("组所在维度未加载：" + group.dimension);
        }
        if (Groups.hasAccountingFault(group)) {
            throw new IllegalStateException("组存在未确认的账务故障：" + group.name);
        }
        if (!Groups.settleBeforeMembershipChange(group)) {
            throw new Undo.RetryLater("计划刻尚未结算，暂无法撤销：" + group.name);
        }
        Groups.requireUnclaimedChunks(group.dimension, toAdd);
        if (netAdd > 0) {
            String budget = CommandSupport.chunkBudget(group, netAdd);
            if (budget != null) {
                throw new IllegalStateException("撤销超出区块上限：" + budget);
            }
        }
    }

    private static void requireUndoRemoveReady(ChunkGroup group) {
        if (levelFor(group) == null) {
            throw new IllegalStateException("组所在维度未加载：" + group.dimension);
        }
        Result precheck = precheckMembershipChange(group);
        if (precheck != null) {
            throw new Undo.RetryLater(precheck.message());
        }
    }

    private static Result precheckMembershipChange(ChunkGroup group) {
        if (Groups.hasAccountingFault(group)) {
            return Result.fail("组存在未确认的账务故障：" + group.name);
        }
        if (!Groups.settleBeforeMembershipChange(group)) {
            return Result.fail("计划刻结算未完成，暂无法修改区块：" + group.name);
        }
        return null;
    }

    private static void requireSameGroup(ChunkGroup group) {
        if (Groups.get(group.name) != group) {
            throw new IllegalStateException("组已删除或替换：" + group.name);
        }
    }
}
