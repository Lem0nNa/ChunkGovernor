package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.QuotaPolicy;

import chunkgroups.Groups;
import chunkgroups.GroupMod;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配额运行时守护：每 {@code checkIntervalTicks} 检查实际占用，连续超支则按阶梯降速，
 * 降到 0 仍超就暂停（只降不升，避免振荡）。
 *
 * <p>准入（改速度/模式/加区块前是否放行）在 {@link QuotaAdmission}。
 */
public final class Quotas {
    private static final Map<String, Integer> STRIKES = new HashMap<>();
    private static int tickCounter;
    private static int emergencyStrikes;
    private static long LAST_EMERGENCY_TICK = -10_000;
    private static long LAST_HINT_TICK = -10_000;
    /** 自动降级时绕过准入检查。 */
    private static boolean internal;

    /** 降级前的测量与实际执行结果。面板和审计共用这一份判定说明。 */
    private record GuardDecision(String reason, double observedMs, double limitMs,
                                 CostService.CostEstimateDetails details, CostService.Billed billed,
                                 int fromSpeed, GroupMode fromMode, String action) {
        void publish(ChunkGroup group, long tick, String actor) {
            CostService.Estimate raw = details.estimate();
            String detail = String.format(java.util.Locale.ROOT,
                    "%s %.2f/%.2fms，组计费 %.2fms（%s %.2f + 推断 %.2fms，已载 %d/%d%s），"
                            + "%s %d%% → %s %d%%（%s）",
                    reason, observedMs, limitMs, billed.ms(),
                    CostService.hasInjected(group.name) ? "调试注入折算" : "实测",
                    raw.measuredUs() / 1000.0, raw.inferredUs() / 1000.0,
                    raw.loadedChunks(), raw.totalChunks(), billed.capped() ? "，已封顶" : "",
                    fromMode, fromSpeed, group.state, group.speedPercent, action);
            group.runtime.lastGuardTick = tick;
            group.runtime.lastGuardReason = detail;
            Audit.log(actor, "降级 " + group.name, detail + "（队=" + group.owner + "）");
        }
    }

    private Quotas() {
    }

    public static boolean internalChange() {
        return internal;
    }

    /** 让调用方临时绕过准入（撤销/内部调整用）。 */
    public static void setInternal(boolean value) {
        internal = value;
    }

    /** reload / 手动重置时清空超支计数。 */
    public static void clearTeamStrikes(String teamName) {
        if (teamName != null) {
            STRIKES.remove(teamName);
        }
    }

    public static void clearStrikes() {
        STRIKES.clear();
        tickCounter = 0;
        EXPANSIONS.clear();
        emergencyStrikes = 0;
        LAST_EMERGENCY_TICK = -10_000;
        LAST_HINT_TICK = -10_000;
    }

    // ------------------------------------------------------------ 运行时守护

    private record Expansion(Teams.Team team, GroupMode state, int speed,
                             boolean activate, List<chunkgroups.logic.ChunkCoordinate> chunks, boolean capped) {
        boolean stillApplies(ChunkGroup group) {
            return Groups.get(group.name) == group && Teams.get(group.owner) == team
                    && group.state == state && group.speedPercent == speed && group.activate == activate
                    && chunks.equals(group.chunks());
        }
    }

    private static final Map<ChunkGroup, Expansion> EXPANSIONS = new java.util.LinkedHashMap<>();

    static void noteExpansion(Teams.Team team, ChunkGroup expanded, CostService.Billed target) {
        double projected = target.ms();
        for (ChunkGroup group : Teams.groupsOf(team)) {
            if (group != expanded) {
                projected += CostService.estimateMs(group);
            }
        }
        if (target.capped()) {
            Diag.guardCappedUpgrades++;
        }
        if (target.capped() || projected > team.quotaMs + 1e-6) {
            EXPANSIONS.put(expanded, new Expansion(team, expanded.state, expanded.speedPercent,
                    expanded.activate, List.copyOf(expanded.chunks()), target.capped()));
        } else {
            EXPANSIONS.remove(expanded);
        }
    }

    // Run after the command has applied the expansion, outside its mutation and save path.
    private static void checkAdmittedExpansions(MinecraftServer server,
                                                java.util.Set<String> mitigatedTeams) {
        if (EXPANSIONS.isEmpty()) {
            return;
        }
        var pending = new java.util.LinkedHashMap<Teams.Team, Boolean>();
        EXPANSIONS.forEach((group, expansion) -> {
            if (expansion.stillApplies(group)) {
                pending.merge(expansion.team(), expansion.capped(), Boolean::logicalOr);
            }
        });
        EXPANSIONS.clear();
        if (server == null || Teams.quotaMode != Teams.QuotaMode.ENFORCE) {
            return;
        }
        double mspt = ServerLoad.avgMs(server);
        boolean scarce = mspt >= Teams.serverBudgetMs;
        for (var entry : pending.entrySet()) {
            Teams.Team team = entry.getKey();
            double used = Teams.usedMs(team);
            boolean stillOver = used > team.quotaMs * Teams.overFactor;
            if (!stillOver && !entry.getValue()) {
                continue;
            }
            String message = String.format(java.util.Locale.ROOT,
                    "[cg] 队伍 %s 的扩张已放行，当前估算 %.2f/%.2fms%s%s",
                    team.name, used, team.quotaMs, entry.getValue() ? "（估算触顶）" : "",
                    (scarce && stillOver) ? "，服务器算力紧缺，立即检查限速" : "");
            GroupMod.LOG.info(message);
            for (java.util.UUID id : team.members) {
                var player = server.getPlayerList().getPlayer(id);
                if (player != null) {
                    Say.to(player, message);
                }
            }
            if (scarce && stillOver && mitigatedTeams.add(team.name)) {
                mitigate(server, team, used);
            }
        }
    }

    public static void tick(MinecraftServer server) {
        java.util.Set<String> mitigatedTeams = new java.util.HashSet<>();
        checkAdmittedExpansions(server, mitigatedTeams);
        tickCounter++;
        if (Teams.quotaMode != Teams.QuotaMode.OFF
                && tickCounter % Math.max(1, Teams.emergencyIntervalTicks) == 0) {
            emergencyTick(server, mitigatedTeams);
        }
        if (tickCounter % Math.max(1, Teams.checkIntervalTicks) != 0) {
            return;
        }
        chunkgroups.core.ServerLoad.warnIfNeeded(server);
        chunkgroups.core.Diag.guardChecks++;
        if (Teams.quotaMode == Teams.QuotaMode.OFF) {
            return;
        }
        for (Teams.Team team : Teams.all().values()) {
            if (team.isServer() || mitigatedTeams.contains(team.name)) {
                continue;
            }
            if (ServerLoad.avgMs(server) < Teams.serverBudgetMs) {
                STRIKES.remove(team.name);
                continue;
            }
            double used = Teams.usedMs(team);
            double limit = team.quotaMs * Teams.overFactor;
            if (used <= limit) {
                STRIKES.remove(team.name);
                continue;
            }
            chunkgroups.core.Diag.guardOver++;
            int strikes = STRIKES.merge(team.name, 1, Integer::sum);
            if (strikes < Teams.overStrikes) {
                continue;
            }
            STRIKES.remove(team.name);
            mitigatedTeams.add(team.name);
            mitigate(server, team, used);
        }
    }

    private static void emergencyTick(MinecraftServer server,
                                      java.util.Set<String> mitigatedTeams) {
        if (server == null) {
            return;
        }
        chunkgroups.core.Diag.emergencyChecks++;
        double mspt = ServerLoad.avgMs(server);
        double limit = Teams.serverBudgetMs * Teams.emergencyMsptFactor;
        if (mspt <= limit) {
            emergencyStrikes = 0;
            return;
        }
        if (++emergencyStrikes < Math.max(1, Teams.emergencyStrikes)) {
            return;
        }
        emergencyStrikes = 0;
        long now = server.getTickCount();
        if (now - LAST_EMERGENCY_TICK < 200) {
            return; // 给上一次降级 10 秒生效时间
        }
        LAST_EMERGENCY_TICK = now;
        emergencyMitigate(server, mspt, limit, mitigatedTeams);
    }

    /**
     * 快速跳闸：MSPT 持续超过 2× 预算时，全局挑最贵的活跃组降一档。
     * 不依赖队伍配额；只处理非 server 队，避免误伤控制台显式管理的组。
     *
     * <p>候选判据与普通守护<b>共用</b> {@link QuotaPolicy#selectCandidates}——两条路径各自写一份
     * 条件时，其中一条会继续对 NORMAL 视而不见（F03 修复前的真实缺陷）。
     */
    private static void emergencyMitigate(MinecraftServer server, double mspt, double limit,
                                          java.util.Set<String> mitigatedTeams) {
        List<ChunkGroup> pool = new ArrayList<>();
        for (Teams.Team team : Teams.all().values()) {
            if (!team.isServer() && !mitigatedTeams.contains(team.name)) {
                pool.addAll(Teams.groupsOf(team));
            }
        }
        Map<ChunkGroup, CostService.CostEstimateDetails> snapshots = new IdentityHashMap<>();
        List<ChunkGroup> candidates = selectCandidates(
                pool, Teams.quotaMode == Teams.QuotaMode.SOFT, snapshots);
        ChunkGroup worst = worstOf(candidates, snapshots);
        if (worst == null) {
            GroupMod.LOG.warn(String.format(java.util.Locale.ROOT,
                    "emergency MSPT %.1f/%.1fms but no active group to downgrade", mspt, limit));
            return;
        }
        int from = worst.speedPercent;
        GroupMode fromMode = worst.state;
        long savedDueTick = worst.dueTick;
        GroupMode savedDueState = worst.dueState;
        CostService.CostEstimateDetails details = snapshots.get(worst);
        CostService.Billed billed = details.billed();
        String action;
        internal = true;
        try {
            ServerLevelRef ref = levelOf(worst);
            if (ref == null) {
                return;
            }
            int next = QuotaPolicy.nextSpeed(from);
            if (next >= 0) {
                Groups.setSpeed(worst, next);
                action = "降到 " + next + "%";
            } else {
                Groups.setState(worst, GroupMode.PAUSED);
                action = "已暂停";
            }
            if (worst.state == fromMode && worst.speedPercent == from) {
                return;
            }
            rememberGuardEdit(worst, fromMode, from, savedDueTick, savedDueState);
            new GuardDecision("紧急 MSPT", mspt, limit, details, billed, from, fromMode, action)
                    .publish(worst, ref.level().getGameTime(), "emergency");
        } finally {
            internal = false;
        }
        STRIKES.remove(worst.owner);
        mitigatedTeams.add(worst.owner);
        chunkgroups.core.Diag.emergencyMitigations++;
        String message = String.format(java.util.Locale.ROOT,
                "[cg] 紧急降载：MSPT %.1f > %.1fms（%.1f× 预算），已把 %s %s",
                mspt, limit, Teams.emergencyMsptFactor, worst.name, action);
        GroupMod.LOG.warn(message);
        Say.broadcast(server, message);
    }

    private static void mitigate(MinecraftServer server, Teams.Team team, double used) {
        Map<ChunkGroup, CostService.CostEstimateDetails> snapshots = new IdentityHashMap<>();
        List<ChunkGroup> candidates = selectCandidates(Teams.groupsOf(team),
                Teams.quotaMode == Teams.QuotaMode.SOFT, snapshots);
        ChunkGroup worst = worstOf(candidates, snapshots);
        if (worst == null) {
            // 已经没有可降的组（都停了/暂停了）：只提示，不动组；提示也节流
            long now = server == null ? 0 : server.getTickCount();
            if (now - LAST_HINT_TICK >= 600) {
                LAST_HINT_TICK = now;
                String hint = String.format(java.util.Locale.ROOT,
                        "队伍 %s 超支 %.2f/%.1fms，但没有可降速的组："
                                + "请减少区块或降低速度上限",
                        team.name, used, team.quotaMs);
                GroupMod.LOG.warn(hint);
                if (server != null) {
                    Say.broadcast(server, "[cg] " + hint);
                }
            }
            return;
        }
        String action;
        int from = worst.speedPercent;
        GroupMode fromMode = worst.state;
        long savedDueTick = worst.dueTick;
        GroupMode savedDueState = worst.dueState;
        CostService.CostEstimateDetails details = snapshots.get(worst);
        CostService.Billed billed = details.billed();
        internal = true;
        try {
            int next = QuotaPolicy.nextSpeed(from);
            ServerLevelRef ref = levelOf(worst);
            if (ref == null) {
                return;
            }
            if (next >= 0) {
                Groups.setSpeed(worst, next);
                action = "降到 " + next + "%";
            } else if (Teams.quotaMode == Teams.QuotaMode.SOFT && worst.state != GroupMode.NORMAL) {
                // 软模式：最多降到 0%，不暂停
                Groups.setSpeed(worst, 0);
                action = "软模式降到 0%";
            } else {
                Groups.setState(worst, GroupMode.PAUSED);
                action = "已暂停";
            }
            if (worst.state == fromMode && worst.speedPercent == from) {
                return;
            }
            rememberGuardEdit(worst, fromMode, from, savedDueTick, savedDueState);
            new GuardDecision("队伍超支", used, team.quotaMs * Teams.overFactor,
                    details, billed, from, fromMode, action)
                    .publish(worst, ref.level().getGameTime(), "guard");
            STRIKES.remove(team.name);
            Diag.guardMitigations++;
        } finally {
            internal = false;
        }
        String message = String.format("队伍 %s 超出配额：%.2f / %.1fms，已把 %s %s",
                team.name, used, team.quotaMs, worst.name, action);
        GroupMod.LOG.warn(message);
        // 私信该队在线的成员（不再全服广播，避免刷屏）
        if (server != null) {
            boolean any = false;
            for (java.util.UUID id : team.members) {
                net.minecraft.server.level.ServerPlayer player =
                        server.getPlayerList().getPlayer(id);
                if (player != null) {
                    // 定向推送同样尊重静默：开了 /cg quiet 的玩家不该再被守护消息打扰
                    Say.to(player, "\u00a7e[cg] " + message);
                    any = true;
                }
            }
            if (!any) {
                GroupMod.LOG.info("[cg] {}（队伍无人在线，只记日志）", message);
            }
        }
    }

    private static void rememberGuardEdit(ChunkGroup group, GroupMode mode, int speed,
                                          long dueTick, GroupMode dueState) {
        Undo.pushGuard(group.name, "守卫降级 " + group.name,
                () -> Groups.restoreGuardEdit(group, mode, speed, dueTick, dueState));
    }

    /**
     * 两条守护路径共用的候选选择：判据在 {@link QuotaPolicy#selectCandidates}，这里只提供
     * “真的有区块在跑”的事实，并把快照缓存下来给“挑最贵”复用（每个候选只扫一次）。
     */
    private static List<ChunkGroup> selectCandidates(Iterable<ChunkGroup> groups, boolean softMode,
                                                     Map<ChunkGroup, CostService.CostEstimateDetails> out) {
        return QuotaPolicy.selectCandidates(groups, group -> {
            if (Groups.hasAccountingFault(group)) {
                return false;
            }
            CostService.CostEstimateDetails details = CostService.details(group);
            out.put(group, details);
            return details.estimate().loadedChunks() > 0;
        }, softMode);
    }

    private static ChunkGroup worstOf(List<ChunkGroup> candidates,
                                      Map<ChunkGroup, CostService.CostEstimateDetails> snapshots) {
        ChunkGroup worst = null;
        double worstCost = -1;
        for (ChunkGroup group : candidates) {
            double cost = snapshots.get(group).billed().ms();
            if (cost > worstCost) {
                worstCost = cost;
                worst = group;
            }
        }
        return worst;
    }

    private record ServerLevelRef(net.minecraft.server.level.ServerLevel level) {
    }

    private static ServerLevelRef levelOf(ChunkGroup group) {
        net.minecraft.server.level.ServerLevel level = Groups.levelOf(group.dimension);
        return level == null ? null : new ServerLevelRef(level);
    }

    /** 清空超支计数（配置变更时）。 */
    public static void resetStrikes() {
        STRIKES.clear();
    }
}
