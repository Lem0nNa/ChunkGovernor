package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import net.minecraft.server.MinecraftServer;

/**
 * 服务器整体 MSPT 观测与"超预算"判定。
 *
 * <p>数据源：{@code MinecraftServer.getAverageTickTimeNanos()}（最近约 100 tick 平均）。
 * 用途：① `/cg cost` / `/cg diag` 展示；② 超过 {@link Teams#serverBudgetMs} 时拒绝新的
 * {@code always} 准入，并每 600 tick 最多广播一次告警。
 */
public final class ServerLoad {
    private static volatile long lastWarnTick = -10_000;

    private ServerLoad() {
    }

    /** 最近一次读到的 MSPT（ms），供成本估算做"不得超过一个 tick"的归一。 */
    private static volatile double lastMs;

    public static double avgMs(MinecraftServer server) {
        if (server == null) {
            return lastMs;
        }
        try {
            double ms = server.getAverageTickTimeNanos() / 1_000_000.0;
            lastMs = ms;
            return ms;
        } catch (Throwable t) {
            return lastMs;
        }
    }

    /** 最近一次观测到的 MSPT；没观测过返回 0。 */
    public static double lastMs() {
        return lastMs;
    }

    public static void reset() {
        lastWarnTick = -10_000;
        lastMs = 0;
    }

    public static boolean overBudget(MinecraftServer server) {
        return avgMs(server) > Teams.serverBudgetMs;
    }

    public static boolean warnIfNeeded(MinecraftServer server) {
        if (server == null || !overBudget(server)) {
            return false;
        }
        long now = server.overworld() == null ? 0 : server.overworld().getGameTime();
        if (now - lastWarnTick < 200) {
            return false;
        }
        lastWarnTick = now;
        double ms = avgMs(server);
        String message = String.format(java.util.Locale.ROOT,
                "[cg] 服务器 MSPT 超预算：%.1f / %dms（组占用 %.1fms），建议降低 speed 或暂停部分组",
                ms, Teams.serverBudgetMs, usedMs(server));
        chunkgroups.GroupMod.LOG.warn(message);
        chunkgroups.core.Say.broadcast(server, message);
        return true;
    }

    public static double usedMs(MinecraftServer server) {
        double sum = 0;
        for (ChunkGroup group : Groups.all().values()) {
            sum += CostService.estimateMs(group);
        }
        return sum;
    }
}
