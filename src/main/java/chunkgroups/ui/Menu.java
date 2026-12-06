package chunkgroups.ui;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import chunkgroups.core.Cooldown;
import chunkgroups.core.Teams;
import chunkgroups.core.CostService;
import chunkgroups.execution.minecraft.GroupReport;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 聊天内操作面板。
 *
 * <p>默认就是“按键 + 地图”：{@code /cg menu} 在组里打开面板，按任意键后重新输出同一块面板。
 * 面板只发两条消息，常用模式和速度操作紧贴地图底部，避免被地图行挤出聊天窗口。
 * 不在任何组里时打印本维度的组列表（组名本身就是按键）。
 */
public final class Menu {
    private static final int RADIUS = 6;
    /** 同一玩家两次打印的最小间隔（tick），防止连点刷屏被踢。 */
    private static final int PRINT_COOLDOWN_TICKS = 4;
    /** 冷却记录的上限：进过服的玩家 UUID 只增不减，慢慢就是一个"永不清理"的内存泄漏。 */
    private static final int MAX_TRACKED = 128;
    private static final Map<UUID, Long> LAST_PRINT = new HashMap<>();

    private Menu() {
    }

    /** 切换服务端运行实例时清空冷却表，避免新服 tick 较小导致面板被锁死。 */
    public static void clearCooldowns() {
        LAST_PRINT.clear();
    }

    private static MutableComponent btn(String label, String cmd) {
        MutableComponent button = Component.literal(label);
        button.setStyle(button.getStyle().withClickEvent(new ClickEvent.RunCommand(cmd)));
        return button;
    }

    private static void line(CommandSourceStack src, MutableComponent text) {
        src.sendSuccess(() -> text, false);
    }

    /** 连点保护：同一个玩家在冷却内不再重复打印（动作仍然生效）。 */
    private static boolean allowPrint(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return true;
        }
        long now = src.getServer().getTickCount();
        return Cooldown.allow(LAST_PRINT, player.getUUID(), now, PRINT_COOLDOWN_TICKS, MAX_TRACKED);
    }

    /** /cg menu：在组里就是面板，不在组里就是本维度的组列表。 */
    public static int open(CommandSourceStack src) {
        ServerLevel level = src.getLevel();
        ServerPlayer player = src.getPlayer();
        if (player != null) {
            ChunkPos pos = player.chunkPosition();
            String owner = Groups.ownerOf(Groups.dim(level), pos.x, pos.z);
            if (owner != null) {
                ChunkGroup group = Groups.get(owner);
                if (group != null && chunkgroups.command.CommandSupport.canManage(src, group)) {
                    panel(src, group);
                    return 1;
                }
            }
        }
        list(src);
        return 1;
    }

    /** 本维度的组列表；组名本身就是按键。 */
    public static void list(CommandSourceStack src) {
        if (!allowPrint(src)) {
            return;
        }
        String dim = Groups.dim(src.getLevel());
        boolean any = false;
        MutableComponent out = Component.literal("\u00a76=== 本维度组 (" + GroupReport.shortDim(dim) + ") ===");
        for (ChunkGroup group : Groups.all().values()) {
            if (!group.dimension.equals(dim)) {
                continue;
            }
            any = true;
            String color = group.runtime.holding ? "\u00a7b" : (group.runtime.active ? "\u00a7a" : "\u00a77");
            out.append(Component.literal("\n"));
            out.append(btn(color + group.name, "/cg menu " + group.name));
            out.append(Component.literal("\u00a77  [" + Groups.modeLabel(group) + "]"
                    + (group.speedPercent != 100 ? "  \u00a7e速度 " + group.speedPercent + "%" : "")
                    + "  \u00a7f" + group.chunkCount() + " 区块"));
        }
        if (!any) {
            out.append(Component.literal("\n\u00a77（本维度还没有组）"));
        }
        out.append(Component.literal("\n"));
        out.append(btn("\u00a7a[+ NEW] ", "/cg new"));
        out.append(btn("\u00a77[刷新] ", "/cg menu"));
        line(src, out);
    }

    /** 面板：先按键，地图在最下面；一共两条消息。 */
    public static void panel(CommandSourceStack src, ChunkGroup group) {
        panel(src, group, false);
    }

    /** force=true 时跳过防刷屏冷却（用户主动点击后必须看到新状态）。 */
    public static void panel(CommandSourceStack src, ChunkGroup group, boolean force) {
        ServerPlayer player = src.getPlayer();
        ChunkPos center = player == null ? new ChunkPos(0, 0) : player.chunkPosition();
        panel(src, group, center.x, center.z, RADIUS, force);
    }

    private static int panel(CommandSourceStack src, ChunkGroup group, int centerX, int centerZ,
                              int radius, boolean force) {
        if (!force && !allowPrint(src)) {
            return 0;
        }
        if (force) {
            ServerPlayer player = src.getPlayer();
            if (player != null) {
                // 主动点击：刷新时间戳（顺便走一次容量裁剪，按正常冷却窗口保留冷却中的玩家）
                Cooldown.touch(LAST_PRINT, player.getUUID(), src.getServer().getTickCount(),
                        PRINT_COOLDOWN_TICKS, MAX_TRACKED);
            }
        }
        String dim = Groups.dim(src.getLevel());
        boolean sameDim = group.dimension.equals(dim);

        MutableComponent top = Component.literal("\u00a76===== \u00a7f" + group.name
                + " \u00a7b[" + Groups.modeLabel(group) + "]"
                + " \u00a77" + GroupReport.shortDim(group.dimension)
                + " \u00a7e" + group.speedPercent + "%"
                + " \u00a7f" + group.chunkCount() + " 区块"
                + (group.budgetChunks == 0 ? "" : "/" + group.budgetChunks)
                + " \u00a76=====");
        if (!sameDim) {
            top.append(Component.literal("\n\u00a7c注意：这个组属于 "
                    + GroupReport.shortDim(group.dimension) + "，不在当前维度"));
        }

        Teams.Team owner = Teams.get(group.owner);
        if (owner != null && !owner.isServer()) {
            double used = CostService.estimateMs(group);
            top.append(Component.literal(String.format(java.util.Locale.ROOT,
                    "\n\u00a7f额度 \u00a7a%.2f\u00a7f/%.1fms \u00a7f%s",
                    used, owner.quotaMs,
                    owner.quotaExplicit ? "(自定)" : "(自动 " + Math.max(1, owner.members.size()) + "人)")));
        }
        if (group.runtime.lastGuardReason != null) {
            ServerLevel groupLevel = Groups.levelOfGroup(group);
            long nowTick = groupLevel != null ? groupLevel.getGameTime() : src.getLevel().getGameTime();
            long ago = Math.max(0, (nowTick - group.runtime.lastGuardTick) / 20);
            top.append(Component.literal(String.format(java.util.Locale.ROOT,
                    "\n\u00a7e上次降级 \u00a7f%d 秒前：%s", ago, group.runtime.lastGuardReason)));
        }
        appendControls(src, group, top, sameDim);
        line(src, top);
        MutableComponent map = mapComponent(group, centerX, centerZ, radius);
        appendModeAndSpeed(group, map);
        line(src, map);
        return 1;
    }

    private static void appendControls(CommandSourceStack src, ChunkGroup group,
                                       MutableComponent top, boolean sameDim) {
        if (chunkgroups.core.Teams.isVanillaLocked()) {
            top.append(Component.literal("\n\u00a77[随机刻] 原版锁定（1x）"));
        } else {
            top.append(Component.literal("\n\u00a7f[随机刻] "));
            top.append(btn("\u00a7a[auto] ", "/cg menu " + group.name + " rtauto"));
            int rtMax = chunkgroups.ext.RandomTickControl.INSTANCE.max();
            for (int v : new int[]{0, 1, 2, 4, 5}) {
                if (v > rtMax) {
                    continue;
                }
                String color = switch (v) {
                    case 0 -> "\u00a7c";
                    case 1 -> "\u00a7f";
                    case 2 -> "\u00a7b";
                    case 4 -> "\u00a7d";
                    default -> "\u00a7e";
                };
                top.append(btn(color + "[" + v + "] ", "/cg menu " + group.name + " rt" + v));
            }
        }
        top.append(Component.literal(" \u00a77当前 "
                + chunkgroups.ext.RandomTickControl.INSTANCE.show(
                        group.randomTicks, group.speedPercent)
                + "  \u00a77全局="
                + chunkgroups.ext.RandomTickControl.INSTANCE.modeLabel()
                + (chunkgroups.ext.RandomTickControl.INSTANCE.mode()
                        == chunkgroups.ext.RandomTickControl.Mode.FOLLOW_SPEED
                        ? "" : " \u00a7e（全局覆盖组设置）")));

        top.append(Component.literal("\n\u00a7f[区块] "));
        top.append(btn("\u00a7a[+ 脚下] ", "/cg menu " + group.name + " add"));
        top.append(btn("\u00a7c[- 脚下] ", "/cg menu " + group.name + " remove"));
        top.append(btn("\u00a7d[MAP] ", "/cg menu " + group.name + " map"));

        // v1.7：把新命令也做成"点一下就发"的聊天按钮，不装地图模组的人一样能用
        java.util.List<ChunkCoordinate> cells = group.chunks();
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (ChunkCoordinate c : cells) {
            minX = Math.min(minX, c.x());
            maxX = Math.max(maxX, c.x());
            minZ = Math.min(minZ, c.z());
            maxZ = Math.max(maxZ, c.z());
        }
        boolean op = chunkgroups.command.CommandSupport.isOp(src);
        top.append(Component.literal("\n\u00a7f[区域] "));
        if (op && sameDim && !cells.isEmpty()) {
            // 「本组占用」用组内区块的包围盒：直接回答"这一组这一片值多少 ms、塞不塞得下"
            top.append(btn("\u00a7b[本组占用] ", "/cg cost area " + minX + " " + minZ + " " + maxX + " " + maxZ));
        }
        if (op) {
            top.append(btn("\u00a7b[脚下占用] ", "/cg cost chunk"));
        }
        ServerPlayer self = src.getPlayer();
        if (self != null) {
            top.append(btn("\u00a7b[以我为中心] ", "/cg map " + group.name + " "
                    + self.chunkPosition().x + " " + self.chunkPosition().z + " 9"));
        }

        top.append(Component.literal("\n\u00a7f[颜色] "));
        String[][] palette = {
                {"FF5555", "红"}, {"55FF55", "绿"}, {"5599FF", "蓝"},
                {"FFD24C", "黄"}, {"C07CFF", "紫"}, {"4CFFD2", "青"},
        };
        for (String[] c : palette) {
            top.append(btn("\u00a7f[" + c[1] + "] ", "/cg color " + group.name + " #" + c[0]));
        }
        top.append(btn("\u00a77[自动] ", "/cg color " + group.name + " none"));

        top.append(Component.literal("\n\u00a7f[记录] "));
        if (op) {
            top.append(btn("\u00a7b[本组日志] ", "/cg log group " + group.name));
        }
        top.append(btn("\u00a7b[撤销栈] ", "/cg undo list"));
        top.append(btn("\u00a7c[撤销1] ", "/cg undo 1"));
        top.append(btn("\u00a7b[全部区块] ", (op ? "/cg admin chunks " : "/cg dump ") + group.name));

        top.append(Component.literal("\n\u00a7f[组] "));
        top.append(btn("\u00a7a[+ NEW] ", "/cg new"));
        top.append(btn("\u00a7c[DELETE] ", "/cg menu " + group.name + " delete"));
        top.append(btn("\u00a77[< 列表] ", "/cg menu"));
    }

    private static void appendModeAndSpeed(ChunkGroup group, MutableComponent top) {
        top.append(Component.literal("\n\u00a7f[状态] "));
        top.append(btn("\u00a7a[pause·冻结] ", "/cg menu " + group.name + " pause"));
        top.append(btn("\u00a7b[always·常加载] ", "/cg menu " + group.name + " always"));
        top.append(btn("\u00a7e[normal·原版] ", "/cg menu " + group.name + " normal"));
        top.append(btn("\u00a77[unload·卸载] ", "/cg menu " + group.name + " unload"));

        top.append(Component.literal("\n\u00a7f[速度 " + group.speedPercent + "%] "));
        if (chunkgroups.core.Teams.isStrictVanilla()) {
            top.append(btn("\u00a7a[100%·原速] ", "/cg menu " + group.name + " s100"));
            top.append(btn("\u00a7c[0%·冻结] ", "/cg menu " + group.name + " s0"));
        } else if (chunkgroups.core.Teams.vanillaMode == chunkgroups.core.Teams.VanillaMode.THROTTLE) {
            top.append(btn("\u00a7e[-25%] ", "/cg menu " + group.name + " sdown"));
            top.append(btn("\u00a7a[+25%] ", "/cg menu " + group.name + " sup"));
            top.append(btn("\u00a7a[100%] ", "/cg menu " + group.name + " s100"));
            top.append(btn("\u00a7b[75%] ", "/cg menu " + group.name + " s75"));
            top.append(btn("\u00a7e[50%] ", "/cg menu " + group.name + " s50"));
            top.append(btn("\u00a76[25%] ", "/cg menu " + group.name + " s25"));
            top.append(btn("\u00a7c[0%] ", "/cg menu " + group.name + " s0"));
        } else {
            top.append(btn("\u00a7e[-25%] ", "/cg menu " + group.name + " sdown"));
            top.append(btn("\u00a7a[+25%] ", "/cg menu " + group.name + " sup"));
            top.append(btn("\u00a7a[100%] ", "/cg menu " + group.name + " s100"));
            top.append(btn("\u00a7e[50%] ", "/cg menu " + group.name + " s50"));
            top.append(btn("\u00a76[25%] ", "/cg menu " + group.name + " s25"));
            top.append(btn("\u00a7c[0%] ", "/cg menu " + group.name + " s0"));
            top.append(btn("\u00a7d[200%] ", "/cg menu " + group.name + " s200"));
            top.append(btn("\u00a75[500%] ", "/cg menu " + group.name + " s500"));
        }
    }

    /**
     * 任意中心 + 任意半径的地图（{@code /cg map <组> <cx> <cz> [半径]}）。
     *
     * <p>原来只能在玩家脚下出图，想看一眼"三百格外那块地"就只能跑过去。
     * 半径限制 1..12：再大就不是"地图"而是一屏字符了。
     */
    public static int mapAt(CommandSourceStack src, ChunkGroup group, int centerX, int centerZ,
                            int radius) {
        if (group == null) {
            src.sendSystemMessage(Component.literal("no such group"));
            return 0;
        }
        if (!chunkgroups.command.CommandSupport.canManage(src, group)
                && !chunkgroups.command.CommandSupport.isOp(src)) {
            src.sendSystemMessage(Component.literal("这个组属于 " + group.owner
                    + "，只有该队成员或 OP 能看它的地图"));
            return 0;
        }
        return panel(src, group, centerX, centerZ, Math.max(1, Math.min(12, radius)), true);
    }

    private static MutableComponent mapComponent(ChunkGroup group, int centerX, int centerZ, int radius) {
        String dim = group.dimension;
        Map<Long, String> owners = Groups.ownerSnapshot(dim);
        Set<Long> mine = new HashSet<>();
        for (ChunkCoordinate chunk : group.chunks()) {
            mine.add(ChunkPos.asLong(chunk.x(), chunk.z()));
        }
        MutableComponent out = Component.literal("\n");
        for (int dz = -radius; dz <= radius; dz++) {
            if (dz > -radius) {
                out.append(Component.literal("\n"));
            }
            for (int dx = -radius; dx <= radius; dx++) {
                int x = centerX + dx;
                int z = centerZ + dz;
                long key = ChunkPos.asLong(x, z);
                boolean in = mine.contains(key);
                String owner = owners.get(key);
                boolean other = owner != null && !owner.equals(group.name);
                boolean center = (dx == 0 && dz == 0);
                String color;
                if (other) {
                    color = "\u00a7" + othersColor(owner);
                } else if (in) {
                    color = group.runtime.active ? "\u00a7a" : "\u00a7e";
                } else {
                    color = "\u00a7f";
                }
                String symbol = center ? "+" : (other ? "X" : "#");
                String command = in ? "removeat" : "addat";
                out.append(other ? Component.literal(color + symbol)
                        : btn(color + symbol, "/cg " + command + " " + group.name + " " + x + " " + z));
            }
        }
        // 图例：把颜色 → 组名写出来。否则玩家只能看到"一片一片不同颜色"，
        // 却不知道哪片是哪个组（这正是"没被选中的占用格都是一个颜色"的另一半问题）。
        java.util.List<String> others = new java.util.ArrayList<>();
        java.util.Map<Character, String> legend = new java.util.LinkedHashMap<>();
        for (String owner : owners.values()) {
            if (owner != null && !owner.equals(group.name)) {
                others.add(owner);
            }
        }
        for (String owner : others) {
            legend.putIfAbsent(othersColor(owner), owner);
        }
        if (!legend.isEmpty()) {
            MutableComponent line = Component.literal("\n\u00a78· 别的组：");
            boolean first = true;
            for (java.util.Map.Entry<Character, String> e : legend.entrySet()) {
                if (!first) {
                    line.append(Component.literal("\u00a77 / "));
                }
                first = false;
                line.append(Component.literal("\u00a7" + e.getKey() + e.getValue()));
            }
            out.append(line);
        }
        out.append(Component.literal("\n\u00a77点击本组格移除，空白格加入；中心坐标 \u00a7f"
                + centerX + "," + centerZ + "\u00a77，之后输入 \u00a7f/cg menu " + group.name));
        return out;
    }

    /**
     * "别的组"的稳定色号：按组名散列到一组可在深色底上分辨的颜色。
     *
     * <p>以前所有别人的组都写 §c，客户端就分不出"这片是 perf4、那片是 g2"，
     * 只能糊成一个红。改成按名字取色以后，同一组永远是同一个颜色。
     */
    static char othersColor(String owner) {
        char[] palette = {'c', 'b', '6', 'd', '9', '2', '5', '4', '3'};
        return palette[Math.floorMod(owner.hashCode(), palette.length)];
    }

    private static void setRandomTicks(CommandSourceStack src, ChunkGroup group, int value) {
        if (chunkgroups.core.Teams.isVanillaLocked()) {
            src.sendSystemMessage(Component.literal("当前已启用纯原版模式，随机刻已锁定为原版 1×"));
            return;
        }
        if (Groups.hasAccountingFault(group)) {
            src.sendSystemMessage(Component.literal("组存在未确认的账务故障，请先 /cg ack"));
            return;
        }
        int old = group.randomTicks;
        int clamped = value < 0 ? -1
                : Math.min(value, chunkgroups.ext.RandomTickControl.INSTANCE.max());
        group.randomTicks = clamped;
        Groups.save();
        if (clamped != 0 && clamped != old) {
            chunkgroups.core.QuotaAdmission.recordCommittedExpansion(group);
        }
        // 先取一次 player：getPlayer() 是活查询，写两次在玩家掉线瞬间会 NPE
        ServerPlayer player = src.getPlayer();
        chunkgroups.core.Audit.log(player != null ? player.getName().getString() : "console",
                "随机刻 " + group.name, old + " -> " + clamped);
    }

    /** 面板按键的动作；做完之后重新输出面板（按键在上、地图在下）。 */
    public static int act(CommandSourceStack src, String name, String action) {
        ChunkGroup group = Groups.get(name);
        if (group == null) {
            src.sendSystemMessage(Component.literal("no such group"));
            return 0;
        }
        ServerLevel level = Groups.levelOf(src.getServer(), group.dimension);
        if (level == null) {
            src.sendSystemMessage(Component.literal("dimension not loaded: " + group.dimension));
            return 0;
        }
        if (!chunkgroups.command.CommandSupport.canManage(src, group)) {
            src.sendSystemMessage(Component.literal(
                    "这个组属于 " + group.owner + "，不是你的队伍"));
            return 0;
        }
        String quotaError = null;
        switch (action) {
            case "pause" -> quotaError = Groups.setState(group, GroupMode.PAUSED);
            case "always" -> {
                String budgetErr = chunkgroups.command.CommandSupport.alwaysBudgetError(src);
                quotaError = budgetErr != null ? budgetErr : Groups.setState(group, GroupMode.ALWAYS);
            }
            case "normal" -> quotaError = Groups.setState(group, GroupMode.NORMAL);
            case "unload" -> quotaError = Groups.setState(group, GroupMode.UNLOADED);
            case "sdown" -> quotaError = Groups.setSpeed(group, Math.max(0, group.speedPercent - 25));
            case "sup" -> quotaError = Groups.setSpeed(group,
                    Math.min(Teams.isVanillaLocked() ? 100 : Groups.MAX_SPEED, group.speedPercent + 25));
            case "s100" -> quotaError = Groups.setSpeed(group, 100);
            case "s75" -> quotaError = Groups.setSpeed(group, 75);
            case "s50" -> quotaError = Groups.setSpeed(group, 50);
            case "s25" -> quotaError = Groups.setSpeed(group, 25);
            case "s0" -> quotaError = Groups.setSpeed(group, 0);
            case "s200" -> quotaError = Groups.setSpeed(group, 200);
            case "s500" -> quotaError = Groups.setSpeed(group, 500);
            case "rtauto" -> setRandomTicks(src, group, -1);
            case "rt0" -> setRandomTicks(src, group, 0);
            case "rt1" -> setRandomTicks(src, group, 1);
            case "rt2" -> setRandomTicks(src, group, 2);
            case "rt4" -> setRandomTicks(src, group, 4);
            case "rt5" -> setRandomTicks(src, group, 5);
            case "add" -> {
                ServerPlayer player = src.getPlayer();
                if (player != null) {
                    String playerDim = Groups.dim(player.level());
                    if (!playerDim.equals(group.dimension)) {
                        src.sendSystemMessage(Component.literal(
                                "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致"));
                    } else {
                        net.minecraft.world.level.ChunkPos pos = player.chunkPosition();
                        chunkgroups.command.ChunkOps.Result r = chunkgroups.command.ChunkOps
                                .addOne(src, group, pos.x, pos.z);
                        src.sendSystemMessage(Component.literal(r.message()));
                    }
                }
            }
            case "remove" -> {
                ServerPlayer player = src.getPlayer();
                if (player != null) {
                    String playerDim = Groups.dim(player.level());
                    if (!playerDim.equals(group.dimension)) {
                        src.sendSystemMessage(Component.literal(
                                "当前维度（" + playerDim + "）与组维度（" + group.dimension + "）不一致"));
                    } else {
                        ChunkPos pos = player.chunkPosition();
                        chunkgroups.command.ChunkOps.Result r = chunkgroups.command.ChunkOps
                                .removeOne(src, group, pos.x, pos.z);
                        src.sendSystemMessage(Component.literal(r.message()));
                    }
                }
            }
            case "list" -> {
                list(src);
                return 1;
            }
            case "delete" -> {
                try {
                    Groups.delete(name, true);
                } catch (IllegalStateException e) {
                    src.sendSystemMessage(Component.literal(e.getMessage()));
                    return 0;
                }
                Groups.save();
                src.sendSuccess(() -> Component.literal("\u00a7c已删除 " + name), false);
                list(src);
                return 1;
            }
            case "map" -> {
                panel(src, group, true);
                return 1;
            }
            default -> {
                src.sendSystemMessage(Component.literal("unknown action: " + action));
                return 0;
            }
        }
        if (quotaError != null) {
            src.sendSystemMessage(Component.literal(quotaError));
            return 0;
        }
        panel(src, group, true);
        return 1;
    }
}
