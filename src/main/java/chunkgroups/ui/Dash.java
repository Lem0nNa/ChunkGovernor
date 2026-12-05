package chunkgroups.ui;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.command.TeamNameArgument;
import chunkgroups.command.CommandSupport;
import chunkgroups.core.CostService;
import chunkgroups.execution.minecraft.GroupReport;
import chunkgroups.core.ServerLoad;
import chunkgroups.core.Teams;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 聊天框面板（单条消息、亮色、可点击）。
 *
 * <p>设计约束：
 * <ul>
 *   <li><b>一条消息</b>：整块面板用一个 Component（内部 \n 分行），不刷屏；</li>
 *   <li><b>不用黑/灰</b>：只用 §e 标题、§f 文本、§a/§e/§c 状态、§b 按钮、§d 次要点；</li>
 *   <li><b>点击即刷新</b>：每个按钮执行一条 /cg 命令，命令处理完会重新打印同一个面板，
 *       第一行显示"本次操作"结果，数字随之更新。</li>
 * </ul>
 */
public final class Dash {

    private Dash() {
    }

    // ---------------------------------------------------------------- 组件工具

    private static MutableComponent text(String s) {
        return Component.literal(s);
    }

    private static MutableComponent btn(String label, String command) {
        MutableComponent c = Component.literal(label);
        c.setStyle(c.getStyle().withClickEvent(new ClickEvent.RunCommand(command)));
        return c;
    }

    /** 用量颜色：低绿、中黄、高红。 */
    private static String tone(double used, double limit) {
        if (limit <= 0) {
            return used > 0 ? "\u00a7c" : "\u00a7a";
        }
        double ratio = used / limit;
        if (ratio >= 0.9) {
            return "\u00a7c";
        }
        if (ratio >= 0.6) {
            return "\u00a7e";
        }
        return "\u00a7a";
    }

    private static MutableComponent bar(double used, double limit) {
        return text("\u00a7f" + chunkgroups.command.Fmt.bar(used, limit));
    }


    private static String pct(double used, double limit) {
        if (limit <= 0) {
            return "--";
        }
        return String.format(Locale.ROOT, "%.0f%%", used / limit * 100);
    }

    /** 单条消息输出。 */
    private static void send(CommandSourceStack src, MutableComponent panel) {
        src.sendSuccess(() -> panel, false);
    }

    // ---------------------------------------------------------------- 玩家面板

    /** 玩家自己的队伍面板：配额 + 我的组排行 + 常用操作。 */
    public static void player(CommandSourceStack src, String note) {
        ServerPlayer player = src.getPlayer();
        if (player == null && !CommandSupport.isOp(src)) {
            CommandSupport.fail(src, "权限不足");
            return;
        }
        Teams.Team team = player == null
                ? Teams.serverTeam()
                : Teams.teamOf(player.getUUID(), player.getName().getString());

        double used = Teams.usedMs(team);
        double quota = team.isServer() ? Teams.serverBudgetMs : team.quotaMs;
        List<ChunkGroup> groups = new ArrayList<>(Teams.groupsOf(team));
        groups.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());

        MutableComponent p = text("\u00a7e=== 我的队伍 \u00a7f" + team.name + " \u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f配额 \u00a7a%.2f\u00a7f/%.1fms \u00a7f(%s) ",
                used, quota, pct(used, quota))));
        p.append(bar(used, quota));
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f组 \u00a7a%d\u00a7f  区块 \u00a7a%d\u00a7f  成员 \u00a7a%d\u00a7f  服务器 \u00a7a%.1f\u00a7f/%.0fms",
                groups.size(), chunkCount(groups), team.members.size(),
                ServerLoad.avgMs(src.getServer()), (double) Teams.serverBudgetMs)));

        p.append(text("\n"));
        if (CommandSupport.isOp(src)) {
            p.append(btn("\u00a7b[管理面板] ", "/cg admin"));
        } else {
            p.append(text("\u00a7f管理面板：\u00a7b/cg admin\u00a7f（需要 OP） "));
        }
        p.append(btn("\u00a7b[刷新] ", "/cg my"));
        p.append(btn("\u00a7b[全部组] ", "/cg my groups"));
        p.append(btn("\u00a7b[我的组排行] ", "/cg my top"));
        p.append(btn("\u00a7b[队伍列表] ", "/cg team list"));
        p.append(btn("\u00a7b[队伍面板] ", "/cg panel team " + TeamNameArgument.quote(team.name)));
        p.append(btn("\u00a7b[我的申请] ", "/cg apply list"));
        p.append(btn("\u00a7b[申请额度+2ms] ", "/cg apply quota 2"));

        double maxGroup = 0;
        for (ChunkGroup g : groups) {
            maxGroup = Math.max(maxGroup, CostService.estimateMs(g));
        }
        if (groups.isEmpty()) {
            p.append(text("\n\u00a7f还没有组："));
            p.append(btn("\u00a7b[+ 用脚下区块建组]", "/cg new"));
        } else {
            int i = 1;
            for (ChunkGroup g : groups) {
                if (i > 10) {
                    break;
                }
                double ms = CostService.estimateMs(g);
                p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
                p.append(btn("\u00a7b" + g.name, "/cg menu " + g.name + " map"));
                p.append(text(String.format(Locale.ROOT,
                        "\u00a7f %d区块 %d%% %s%.2fms ", g.chunkCount(), g.speedPercent,
                        tone(ms, team.quotaMs), ms)));
                p.append(bar(ms, Math.max(maxGroup, 0.001)));
            }
        }
        send(src, p);
    }

    /** 我的组排行（单行紧凑）。 */
    public static void myTop(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null && !CommandSupport.isOp(src)) {
            CommandSupport.fail(src, "权限不足");
            return;
        }
        Teams.Team team = player == null
                ? Teams.serverTeam()
                : Teams.teamOf(player.getUUID(), player.getName().getString());
        List<ChunkGroup> groups = new ArrayList<>(Teams.groupsOf(team));
        groups.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());

        MutableComponent p = text("\u00a7e=== 我的组·按消耗排序 \u00a7f" + team.name + " \u00a7e===");
        double total = 0;
        for (ChunkGroup g : groups) {
            total += CostService.estimateMs(g);
        }
        int i = 1;
        for (ChunkGroup g : groups) {
            double ms = CostService.estimateMs(g);
            p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p.append(btn("\u00a7b" + g.name, "/cg menu " + g.name + " map"));
            p.append(text(String.format(Locale.ROOT, "\u00a7f %d区块 %d%% %s%.2fms ",
                    g.chunkCount(), g.speedPercent, tone(ms, team.quotaMs), ms)));
            p.append(bar(ms, Math.max(total, 0.001)));
        }
        if (groups.isEmpty()) {
            p.append(text("\n\u00a7f（没有组）"));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", "/cg my"));
        send(src, p);
    }

    // ---------------------------------------------------------------- 管理面板

    /** 服务器总览（OP）。 */
    public static void admin(CommandSourceStack src, String note) {
        double groupsUsed = 0;
        int groupCount = 0;
        int chunkCount = 0;
        for (ChunkGroup g : Groups.all().values()) {
            groupsUsed += CostService.estimateMs(g);
            groupCount++;
            chunkCount += g.chunkCount();
        }
        double allocated = 0;
        int teams = 0;
        for (Teams.Team t : Teams.all().values()) {
            if (!t.isServer()) {
                allocated += t.quotaMs;
                teams++;
            }
        }
        int pool = Math.max(0, Teams.serverBudgetMs - Teams.reserveMs);
        double mspt = ServerLoad.avgMs(src.getServer());

        MutableComponent p = text("\u00a7e=== 服务器配额 \u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f组占用 \u00a7a%.2f\u00a7f/%.0fms \u00a7f(%s) ",
                groupsUsed, (double) Teams.serverBudgetMs,
                pct(groupsUsed, Teams.serverBudgetMs))));
        p.append(bar(groupsUsed, Teams.serverBudgetMs));
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f服务器MSPT %s%.2f\u00a7f ms   \u00a7f预留 \u00a7a%d\u00a7f ms   可分配 \u00a7a%d\u00a7f/已分配 \u00a7a%.1f\u00a7f ms",
                tone(mspt, Teams.serverBudgetMs), mspt, Teams.reserveMs, pool, allocated)));
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f队伍 \u00a7a%d\u00a7f   组 \u00a7a%d\u00a7f   区块 \u00a7a%d\u00a7f"
                        + "   默认 \u00a7a%.1f\u00a7f ms/人   池 \u00a7a%d\u00a7f ms",
                teams, groupCount, chunkCount, Teams.defaultQuotaMs, pool)));
        if (allocated > pool) {
            p.append(text(String.format(Locale.ROOT,
                    "\u00a7c\n超分 %.1fms：配额之和超过了可分配池", allocated - pool)));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[server 队] ", "/cg panel server"));
        p.append(btn("\u00a7b[全部组] ", "/cg admin groups"));
        if (chunkgroups.core.Apply.size() > 0) {
            p.append(btn("\u00a7a[审批 " + chunkgroups.core.Apply.size() + "] ", "/cg apply list"));
        }
        p.append(btn("\u00a7b[日志] ", "/cg log"));
        p.append(btn("\u00a7b[日志统计] ", "/cg log stat"));
        p.append(btn("\u00a7b[导出日志] ", "/cg log export"));
        p.append(btn("\u00a7b[JSON 列表] ", "/cg list json"));
        p.append(Component.literal("\n\u00a7f[一刀切] "));
        p.append(btn("\u00a7a[全部冻结] ", "/cg state PAUSED *"));
        p.append(btn("\u00a7e[全部常载] ", "/cg state ALWAYS *"));
        p.append(btn("\u00a77[全部原版] ", "/cg state NORMAL *"));
        p.append(btn("\u00a7c[全部卸载] ", "/cg state UNLOADED *"));
        p.append(btn("\u00a7e[关超频] ", "/cg limit speed 100"));
        p.append(btn("\u00a7e[随机刻归一] ", "/cg limit rand 1"));
        p.append(btn("\u00a7b[组排行] ", "/cg top groups"));
        p.append(btn("\u00a7b[区块排行] ", "/cg top chunks"));
        p.append(btn("\u00a7b[队伍排行] ", "/cg top teams"));
        p.append(btn("\u00a7b[队伍列表] ", "/cg team list"));
        p.append(btn("\u00a7b[默认额度+0.2] ", "/cg quota default +0.2"));
        p.append(btn("\u00a7b[默认额度-0.2] ", "/cg quota default -0.2"));
        p.append(text("\n\u00a7f成本 \u00a7a精确（常开） "));
        String rtMode = chunkgroups.ext.RandomTickControl.INSTANCE.modeLabel();
        p.append(text("\n\u00a7f随机刻模式 \u00a7a" + rtMode + " "));
        p.append(btn("\u00a7a[follow-speed] ", "/cg randomtick mode follow-speed"));
        p.append(btn("\u00a7e[原版] ", "/cg randomtick mode vanilla-parity"));
        p.append(btn("\u00a77[off] ", "/cg randomtick mode off"));
        p.append(btn("\u00a7b[刷新] ", "/cg admin"));
        send(src, p);
    }

    /** 全服组排行（OP）。 */
    public static void topGroups(CommandSourceStack src, int n) {
        List<ChunkGroup> groups = CostService.rankedGroups();
        double total = 0;
        for (ChunkGroup g : groups) {
            total += CostService.estimateMs(g);
        }
        MutableComponent p = text("\u00a7e=== 全服组排行·按消耗 \u00a7e===");
        int i = 1;
        for (ChunkGroup g : groups) {
            if (i > n) {
                break;
            }
            double ms = CostService.estimateMs(g);
            p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p.append(btn("\u00a7b" + g.name, "/cg menu " + g.name + " map"));
            p.append(text(String.format(Locale.ROOT,
                    "\u00a7f %d区块 %d%% %s%.2fms \u00a7f队=%s ",
                    g.chunkCount(), g.speedPercent, tone(ms, total), ms, g.owner)));
            p.append(bar(ms, Math.max(total, 0.001)));
        }
        if (groups.isEmpty()) {
            p.append(text("\n\u00a7f（没有组）"));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", "/cg admin"));
        send(src, p);
    }

    /** 全服区块排行（OP）：最热的单区块。 */
    public static void topChunks(CommandSourceStack src, int n) {
        List<CostService.ChunkStat> stats = CostService.topChunks(n);
        MutableComponent p = text("\u00a7e=== 全服区块排行·按消耗 \u00a7e===");
        int i = 1;
        double top = stats.isEmpty() ? 0 : stats.get(0).us();
        for (CostService.ChunkStat stat : stats) {
            p.append(text(String.format(Locale.ROOT,
                    "%n\u00a7f%d. \u00a7a%s\u00a7f %d,%d \u00a7f%.0f\u00b5s ",
                    i++, shortDim(stat.dim()), stat.x(), stat.z(), stat.us())));
            p.append(bar(stat.us(), Math.max(top, 0.001)));
        }
        if (stats.isEmpty()) {
            p.append(text("\n\u00a7f（还没有采样，跑一会儿再看）"));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", "/cg admin"));
        send(src, p);
    }

    /** 全服队伍排行（OP）。 */
    public static void topTeams(CommandSourceStack src, int n) {
        List<Teams.Team> teams = new ArrayList<>();
        for (Teams.Team t : Teams.all().values()) {
            if (!t.isServer()) {
                teams.add(t);
            }
        }
        teams.sort(Comparator.comparingDouble(Teams::usedMs).reversed());
        MutableComponent p = text("\u00a7e=== 队伍排行·按已用 \u00a7e===");
        int i = 1;
        for (Teams.Team t : teams) {
            if (n > 0 && i > n) {
                break;
            }
            double used = Teams.usedMs(t);
            p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p.append(btn("\u00a7b" + t.name, "/cg panel team " + TeamNameArgument.quote(t.name)));
            p.append(text(String.format(Locale.ROOT, "\u00a7f %.2f/%.1fms ", used, t.quotaMs)));
            p.append(bar(used, Math.max(t.quotaMs, 0.001)));
            p.append(text(String.format(Locale.ROOT, "\u00a7f %d组", Teams.groupsOf(t).size())));
        }
        if (teams.isEmpty()) {
            p.append(text("\n\u00a7f（还没有队伍）"));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", "/cg admin"));
        send(src, p);
    }

    /** 全量组列表（玩家：自己的；OP：全服）。 */
    public static void groups(CommandSourceStack src, boolean ownOnly, String note) {
        ServerPlayer player = src.getPlayer();
        if (player == null && !CommandSupport.isOp(src)) {
            CommandSupport.fail(src, "权限不足");
            return;
        }
        Teams.Team team = player == null
                ? Teams.serverTeam()
                : Teams.teamOf(player.getUUID(), player.getName().getString());
        List<ChunkGroup> list = new ArrayList<>();
        for (ChunkGroup g : Groups.all().values()) {
            if (!ownOnly || team.isServer() || team.name.equals(g.owner)) {
                list.add(g);
            }
        }
        list.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());

        String scope = !ownOnly || team.isServer() ? "全服" : team.name;
        MutableComponent p = text("\u00a7e=== 全部组（" + scope
                + "，共 " + list.size() + " 个）\u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        for (ChunkGroup g : list) {
            double ms = CostService.estimateMs(g);
            p.append(text("\n"));
            p.append(btn("\u00a7b" + g.name, "/cg panel group " + g.name));
            p.append(text(String.format(Locale.ROOT, "\u00a7f %d区块 %d%% %s%.2fms \u00a7f队=%s",
                    g.chunkCount(), g.speedPercent, tone(ms, Math.max(ms, 0.001)), ms,
                    g.owner)));
            p.append(text(" "));
            p.append(btn("\u00a7b[地图] ", "/cg menu " + g.name + " map"));
            p.append(btn("\u00a7b[区块] ", "/cg " + (ownOnly ? "my" : "admin")
                    + " chunks " + g.name));
        }
        if (list.isEmpty()) {
            p.append(text("\n\u00a7f（没有组）"));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", ownOnly ? "/cg my" : "/cg admin"));
        send(src, p);
    }

    /** 某个组的全部区块（带每区块成本，点击可切换归属）。 */
    public static void chunks(CommandSourceStack src, ChunkGroup group, String note) {
        chunks(src, group, note, 1);
    }

    /**
     * 组的区块清单，带分页（每页 200）。
     *
     * <p>以前固定只打前 200 条 + "还有 N 个未显示"，于是 3000 格的组永远有一千多格既看不到、
     * 也点不到。现在 {@code /cg admin chunks <组> page <n>} 能一页页翻完，客户端也能照页码拉全。
     */
    public static void chunks(CommandSourceStack src, ChunkGroup group, String note, int page) {
        int size = 200;
        int total = group.chunkCount();
        int pages = Math.max(1, (total + size - 1) / size);
        int p = Math.max(1, Math.min(page, pages));
        MutableComponent p2 = text("\u00a7e=== 组 " + group.name + " 的区块（"
                + total + "）" + (pages > 1 ? "  第 " + p + "/" + pages + " 页" : "") + "\u00a7e===");
        if (note != null) {
            p2.append(text("\n\u00a7a\u2714 " + note));
        }
        List<ChunkCoordinate> chunks = group.chunks();
        int from = (p - 1) * size;
        int to = Math.min(total, from + size);
        int i = from + 1;
        for (int idx = from; idx < to; idx++) {
            ChunkCoordinate c = chunks.get(idx);
            double us = CostService.chunkUs(group.dimension,
                    net.minecraft.world.level.ChunkPos.asLong(c.x(), c.z()));
            p2.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p2.append(btn(String.format("\u00a7b[%d,%d] ", c.x(), c.z()),
                    "/cg toggle " + group.name + " " + c.x() + " " + c.z()));
            p2.append(text(String.format(Locale.ROOT, "\u00a7f%.0f\u00b5s", us)));
        }
        if (total == 0) {
            p2.append(text("\n\u00a7f（组里没有区块）"));
        }
        boolean op = CommandSupport.isOp(src);
        String pageCmd = op ? "/cg admin chunks " : "/cg dump ";
        if (pages > 1) {
            p2.append(text(String.format(Locale.ROOT, "\n\u00a77第 %d/%d 页（共 %d 格） ", p, pages, total)));
            if (p > 1) {
                p2.append(btn("\u00a7b[上一页] ", pageCmd + group.name + " page " + (p - 1)));
            }
            if (p < pages) {
                p2.append(btn("\u00a7b[下一页] ", pageCmd + group.name + " page " + (p + 1)));
            }
        }
        p2.append(text("\n\u00a7f点击坐标 = 从该组移出/加入\n"));
        p2.append(btn("\u00a7b[返回组面板] ", "/cg panel group " + group.name));
        p2.append(btn("\u00a7b[全部组] ", op ? "/cg admin groups" : "/cg my groups"));
        send(src, p2);
    }

    /** server 队管理面板：不限额度，逻辑与小队的队伍面板一致。 */
    public static void serverTeam(CommandSourceStack src, String note) {
        Teams.Team server = Teams.serverTeam();
        List<ChunkGroup> groups = new ArrayList<>(Teams.groupsOf(server));
        groups.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());
        double used = Teams.usedMs(server);

        MutableComponent p = text("\u00a7e=== server 队（不限额度）\u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f组 \u00a7a%d\u00a7f  区块 \u00a7a%d\u00a7f  占用 \u00a7a%.2f\u00a7f ms"
                        + "  服务器 MSPT \u00a7a%.2f\u00a7f/%dms",
                groups.size(), chunkCount(groups), used,
                ServerLoad.avgMs(src.getServer()), Teams.serverBudgetMs)));
        p.append(text("\n"));
        p.append(btn("\u00a7b[+ 脚下建组] ", "/cg admin newgroup"));
        p.append(btn("\u00a7b[全部组] ", "/cg admin groups"));
        p.append(btn("\u00a7b[刷新] ", "/cg panel server"));
        p.append(btn("\u00a7b[返回] ", "/cg admin"));

        int i = 1;
        double maxGroup = 0;
        for (ChunkGroup g : groups) {
            maxGroup = Math.max(maxGroup, CostService.estimateMs(g));
        }
        for (ChunkGroup g : groups) {
            if (i > 10) {
                break;
            }
            double ms = CostService.estimateMs(g);
            p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p.append(btn("\u00a7b" + g.name, "/cg menu " + g.name + " map"));
            p.append(text(String.format(Locale.ROOT, "\u00a7f %d区块 %d%% %s%.2fms ",
                    g.chunkCount(), g.speedPercent, tone(ms, Math.max(maxGroup, 0.001)), ms)));
            p.append(bar(ms, Math.max(maxGroup, 0.001)));
            p.append(text(" "));
            p.append(btn("\u00a7b[+区块] ", "/cg admin addchunk " + g.name));
            p.append(btn("\u00a7b[-区块] ", "/cg admin removechunk " + g.name));
        }
        if (groups.isEmpty()) {
            p.append(text("\n\u00a7f（还没有 server 组）"));
        }
        send(src, p);
    }

    /** 单个队伍详情（OP 或本队成员）。 */
    public static void team(CommandSourceStack src, Teams.Team team, String note) {
        double used = Teams.usedMs(team);
        List<ChunkGroup> groups = new ArrayList<>(Teams.groupsOf(team));
        groups.sort(Comparator.comparingDouble(CostService::estimateMs).reversed());

        MutableComponent p = text("\u00a7e=== 队伍 \u00a7f" + team.name + " \u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        p.append(text(String.format(Locale.ROOT, "\n\u00a7f已用 \u00a7a%.2f\u00a7f/%.1fms \u00a7f%s ",
                used, team.quotaMs,
                team.quotaExplicit ? "(自定)" : "(自动 " + Math.max(1, team.members.size()) + "人)")));
        p.append(bar(used, Math.max(team.quotaMs, 0.001)));
        p.append(text(String.format(Locale.ROOT, " \u00a7f组 \u00a7a%d\u00a7f 区块 \u00a7a%d",
                groups.size(), chunkCount(groups))));
        boolean op = CommandSupport.isOp(src);
        p.append(text("\n"));
        if (op) {
            p.append(btn("\u00a7b[额度+1] ", "/cg quota add " + TeamNameArgument.quote(team.name) + " +1"));
            p.append(btn("\u00a7b[额度+0.1] ", "/cg quota add " + TeamNameArgument.quote(team.name) + " +0.1"));
            p.append(btn("\u00a7b[额度-0.1] ", "/cg quota add " + TeamNameArgument.quote(team.name) + " -0.1"));
            p.append(btn("\u00a7b[额度-1] ", "/cg quota add " + TeamNameArgument.quote(team.name) + " -1"));
            p.append(btn("\u00a7b[设为5] ", "/cg quota set " + TeamNameArgument.quote(team.name) + " 5"));
            p.append(btn("\u00a7b[设为10] ", "/cg quota set " + TeamNameArgument.quote(team.name) + " 10"));
        }
        p.append(btn("\u00a7b[返回] ", op ? "/cg admin" : "/cg my"));
        int i = 1;
        for (ChunkGroup g : groups) {
            double ms = CostService.estimateMs(g);
            p.append(text(String.format(Locale.ROOT, "%n\u00a7f%d. ", i++)));
            p.append(btn("\u00a7b" + g.name, "/cg menu " + g.name + " map"));
            p.append(text(String.format(Locale.ROOT,
                    "\u00a7f %d区块 %d%% %s%.2fms", g.chunkCount(), g.speedPercent,
                    tone(ms, team.quotaMs), ms)));
        }
        if (groups.isEmpty()) {
            p.append(text("\n\u00a7f（这个队伍还没有组）"));
        }
        send(src, p);
    }

    /** 单个组详情：玩家直接开"带地图"的组面板（Menu），控制台退回文本面板。 */
    public static void group(CommandSourceStack src, ChunkGroup group, String note) {
        if (src.getPlayer() != null) {
            if (note != null) {
                src.sendSystemMessage(text("\u00a7a\u2714 " + note));
            }
            Menu.panel(src, group, true);
            return;
        }
        MutableComponent p = text("\u00a7e=== 组 \u00a7f" + group.name + " \u00a7e===");
        if (note != null) {
            p.append(text("\n\u00a7a\u2714 " + note));
        }
        double ms = CostService.estimateMs(group);
        p.append(text(String.format(Locale.ROOT,
                "\n\u00a7f%s \u00a7f%d区块 \u00a7f%d%% \u00a7f%.2fms \u00a7f队=%s",
                Groups.modeLabel(group), group.chunkCount(), group.speedPercent, ms,
                group.owner)));
        Teams.Team ownerTeam = Teams.get(group.owner);
        if (ownerTeam != null && !ownerTeam.isServer()) {
            p.append(text(String.format(Locale.ROOT,
                    "\n\u00a7f额度 \u00a7a%.2f\u00a7f/%.1fms \u00a7f%s",
                    ms, ownerTeam.quotaMs,
                    ownerTeam.quotaExplicit ? "(自定)"
                            : "(自动 " + Math.max(1, ownerTeam.members.size()) + "人)")));
        }
        if (group.runtime.lastGuardReason != null) {
            net.minecraft.server.level.ServerLevel groupLevel = Groups.levelOfGroup(group);
            long nowTick = groupLevel != null ? groupLevel.getGameTime() : src.getLevel().getGameTime();
            long ago = Math.max(0, (nowTick - group.runtime.lastGuardTick) / 20);
            p.append(text("\n\u00a7e上次降级 \u00a7f" + ago + " 秒前："
                    + group.runtime.lastGuardReason));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[暂停] ", "/cg pause " + group.name));
        p.append(btn("\u00a7b[常加载] ", "/cg always " + group.name));
        p.append(btn("\u00a7b[原版] ", "/cg normal " + group.name));
        p.append(text("\n\u00a7f速度 "));
        for (int step : new int[]{0, 10, 25, 50, 75, 100, 200, 500}) {
            p.append(btn("\u00a7b[" + step + "%] ",
                    "/cg speed " + group.name + " " + step));
        }
        p.append(text("\n"));
        p.append(btn("\u00a7b[全部区块] ",
                (CommandSupport.isOp(src) ? "/cg admin chunks " : "/cg dump ") + group.name));
        p.append(btn("\u00a7c[删除组] ", "/cg delete " + group.name));
        p.append(text("\n"));
        p.append(btn("\u00a7b[返回] ", "/cg my"));
        send(src, p);
    }

    // ---------------------------------------------------------------- 小工具

    private static int chunkCount(List<ChunkGroup> groups) {
        int n = 0;
        for (ChunkGroup g : groups) {
            n += g.chunkCount();
        }
        return n;
    }

    public static String shortDim(String dim) {
        return GroupReport.shortDim(dim);
    }
}
