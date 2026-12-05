package chunkgroups.command;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.core.Teams;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import java.util.Locale;

/** 命令层的小工具：统一失败/成功反馈，避免每个子命令重复样板。 */
public final class CommandSupport {
    private CommandSupport() {
    }

    public static ServerLevel level(CommandSourceStack src) {
        return src.getLevel();
    }

    /** 系统消息通道 + 返回 0（不是 sendFailure，颜色与旧命令一致）。 */
    public static int fail(CommandSourceStack src, String message) {
        src.sendSystemMessage(Component.literal(message));
        return 0;
    }

    /** 成功反馈（不广播给其他管理员）+ 返回 1。 */
    public static int ok(CommandSourceStack src, String message) {
        src.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    public static int noGroup(CommandSourceStack src) {
        return fail(src, "no such group");
    }

    /** 是否 OP（权限等级 2 / GAMEMASTER）；控制台与 RCON 恒为真。 */
    public static boolean isOp(CommandSourceStack src) {
        try {
            return src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        } catch (Throwable t) {
            // 权限查询异常时必须保守：当作"不是 OP"
            return false;
        }
    }

    /** 执行者所属队伍；控制台/RCON 归 server。 */
    public static String teamOf(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            return isOp(src) ? Teams.SERVER_TEAM : "";
        }
        return Teams.teamOf(player.getUUID(), player.getName().getString()).name;
    }

    /** 能管理这个组：OP，或组属于执行者的队伍。 */
    public static boolean canManage(CommandSourceStack src, ChunkGroup group) {
        if (group == null) {
            return false;
        }
        if (isOp(src)) {
            return true;
        }
        String team = teamOf(src);
        return !team.isEmpty() && group.owner.equals(team);
    }

    /** 越权提示。 */
    public static int notYours(CommandSourceStack src, ChunkGroup group) {
        return fail(src, "这个组属于队伍 " + group.owner + "；只有该队成员或 OP 能改");
    }

    /** 扫描类命令的体积上限（方块数）：防止一次命令扫穿整张图把服务端卡死。 */
    public static final long MAX_SCAN_VOLUME = 1_000_000L;

    /** fillat 的区块面积上限（区块数）：防止一次建出几万个区块的组。 */
    public static final long MAX_FILL_CHUNKS = 4096L;

    /** 只看“组体积上限”（同时校验单组预算与全局组上限）。 */
    public static String groupBudget(ChunkGroup group, int adding) {
        if (adding <= 0) {
            return null;
        }
        if (group.budgetChunks > 0 && group.chunkCount() + adding > group.budgetChunks) {
            return String.format(Locale.ROOT,
                    "组内预算上限 %d（当前 %d，本次 +%d）",
                    group.budgetChunks, group.chunkCount(), adding);
        }
        if (Teams.maxChunksPerGroup > 0 && group.chunkCount() + adding > Teams.maxChunksPerGroup) {
            return String.format(Locale.ROOT,
                    "组区块上限 %d（当前 %d，本次 +%d）",
                    Teams.maxChunksPerGroup, group.chunkCount(), adding);
        }
        return null;
    }

    /** 开启常加载（ALWAYS）前的服务器 MSPT 预算检查；未超限返回 null。 */
    public static String alwaysBudgetError(CommandSourceStack src) {
        double serverMs = chunkgroups.core.ServerLoad.avgMs(src.getServer());
        if (serverMs > Teams.serverBudgetMs) {
            return String.format(Locale.ROOT,
                    "服务器 MSPT 超预算（%.1f / %dms），先降载再加常加载",
                    serverMs, Teams.serverBudgetMs);
        }
        return null;
    }

    /** 只看“队伍总区块上限”（个人队即个人上限）。 */
    public static String teamBudget(Teams.Team team, int adding) {
        if (adding <= 0 || team == null || team.isServer() || Teams.maxChunksPerTeam <= 0) {
            return null;
        }
        long owned = Teams.chunkCount(team);
        long cap = (long) Teams.maxChunksPerTeam + team.extraChunks;
        if (owned + adding > cap) {
            return String.format(Locale.ROOT,
                    "区块上限 %d（当前 %d，本次 +%d）；可用 /cg apply chunks 申请提高",
                    cap, owned, adding);
        }
        return null;
    }

    /** 组上限 + 队伍上限的组合检查；返回第一条错误，或 null。 */
    public static String chunkBudget(ChunkGroup group, int adding) {
        String groupError = groupBudget(group, adding);
        return groupError != null ? groupError : teamBudget(Teams.get(group.owner), adding);
    }

    /** 闭区间跨度（含两端）；先提升到 long，避免 {@code x2 - x1} 在 int 上溢出。 */
    public static long span(int a, int b) {
        return Math.abs((long) b - a) + 1;
    }

    /**
     * 饱和乘法：任一边为 0 返回 0；乘积超出 long 时返回 {@link Long#MAX_VALUE}，绝不回绕。
     *
     * <p>只用于"判断是否超过上限"的面积/体积计算——具体数值已经不重要，只要保证结果是
     * "很大"而不是负数或 0 即可。
     */
    private static long mulSaturated(long a, long b) {
        if (a <= 0 || b <= 0) {
            return 0;
        }
        if (a > Long.MAX_VALUE / b) {
            return Long.MAX_VALUE;
        }
        return a * b;
    }

    /** 闭区间矩形面积（区块数）；结果超出 long 时饱和，不会溢出成 0 或负数。 */
    public static long area(int x1, int z1, int x2, int z2) {
        return mulSaturated(span(x1, x2), span(z1, z2));
    }

    /** 闭区间长方体体积（方块数）；结果超出 long 时饱和，不会溢出成 0 或负数。 */
    public static long volume(int x1, int y1, int z1, int x2, int y2, int z2) {
        return mulSaturated(mulSaturated(span(x1, x2), span(y1, y2)), span(z1, z2));
    }

    /** 面积超限时的提示文本；未超限返回 null。 */
    public static String areaError(int x1, int z1, int x2, int z2) {
        long area = area(x1, z1, x2, z2);
        if (area > MAX_FILL_CHUNKS) {
            if (area == Long.MAX_VALUE) {
                // 饱和值是"算不出来"的标记，不是精确面积：不要把它印成 9223372036854775807
                return "区域太大：面积超出可计算范围，单次上限 " + MAX_FILL_CHUNKS + " 区块";
            }
            return "区域太大：" + area + " 区块，单次上限 " + MAX_FILL_CHUNKS;
        }
        return null;
    }

    /** 体积超限时的提示文本；未超限返回 null。 */
    public static String volumeError(int x1, int y1, int z1, int x2, int y2, int z2) {
        long volume = volume(x1, y1, z1, x2, y2, z2);
        if (volume > MAX_SCAN_VOLUME) {
            if (volume == Long.MAX_VALUE) {
                return "区域太大：体积超出可计算范围，单次上限 " + MAX_SCAN_VOLUME + " 方块";
            }
            return "区域太大：" + volume + " 方块，单次上限 " + MAX_SCAN_VOLUME;
        }
        return null;
    }

    public static boolean areaOk(CommandSourceStack src, int x1, int z1, int x2, int z2) {
        String error = areaError(x1, z1, x2, z2);
        if (error != null) {
            fail(src, error);
            return false;
        }
        return true;
    }

    /** 体积检查；超限时报告并返回 false（调用方应 return 0）。 */
    public static boolean volumeOk(CommandSourceStack src, int x1, int y1, int z1,
                            int x2, int y2, int z2) {
        String error = volumeError(x1, y1, z1, x2, y2, z2);
        if (error != null) {
            fail(src, error);
            return false;
        }
        return true;
    }

    /** 区块访问器；坐标已经是闭区间内的合法 int。 */
    @FunctionalInterface
    public interface ChunkVisitor {
        void visit(int x, int z);
    }

    /** 方块访问器；坐标已经是闭区间内的合法 int。 */
    @FunctionalInterface
    public interface BlockVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * 遍历闭区间矩形内的每个区块（x 外层、z 内层，顺序与旧循环一致）。
     *
     * <p><b>循环变量必须是 long</b>：{@code for (int x = max; x <= max; x++)} 在
     * {@code max == Integer.MAX_VALUE} 时执行完最后一位会回绕成 {@code Integer.MIN_VALUE}，
     * 条件仍然成立——循环永不结束。用 long 递增、再转回 int 传给访问器，就不会回绕。
     */
    public static void forEachChunk(int x1, int z1, int x2, int z2, ChunkVisitor visitor) {
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);
        for (long x = minX; x <= maxX; x++) {
            for (long z = minZ; z <= maxZ; z++) {
                visitor.visit((int) x, (int) z);
            }
        }
    }

    /** 遍历闭区间长方体（x → y → z）；long 循环变量防止在 int 边界回绕。 */
    public static void forEachBlock(int x1, int y1, int z1, int x2, int y2, int z2,
                                    BlockVisitor visitor) {
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minY = Math.min(y1, y2);
        int maxY = Math.max(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);
        for (long x = minX; x <= maxX; x++) {
            for (long y = minY; y <= maxY; y++) {
                for (long z = minZ; z <= maxZ; z++) {
                    visitor.visit((int) x, (int) y, (int) z);
                }
            }
        }
    }

}
