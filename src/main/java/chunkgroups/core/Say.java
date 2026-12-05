package chunkgroups.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 主动推送的统一出口。
 *
 * <p>以前每个地方各自 {@code getPlayerList().broadcastSystemMessage(...)}，静默功能就没法一处生效。
 * 现在凡是"没人要的推送"（守护降级、紧急降载、配额提示、装载告警）都必须走这里：
 * <ul>
 *   <li>静默玩家的聊天栏不出现；</li>
 *   <li>控制台日志照写，事后照样能查；</li>
 *   <li>客户端的地图数据走命令回执，不经过这里，所以静默不影响取数。</li>
 * </ul>
 */
public final class Say {
    private Say() {
    }

    /** 全服主动推送（跳过静默玩家）。 */
    public static void broadcast(MinecraftServer server, String message) {
        if (server == null) {
            return;
        }
        Component line = Component.literal(message);
        int skipped = 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (Quiet.isQuiet(player)) {
                skipped++;
                Quiet.suppressed++;
                continue;
            }
            player.sendSystemMessage(line);
        }
        if (skipped > 0) {
            chunkgroups.GroupMod.LOG.info("[cg] 静默跳过 {} 人：{}", skipped, message);
        }
    }

    /** 定向推送（同样尊重静默）。 */
    public static void to(ServerPlayer player, String message) {
        if (player == null) {
            return;
        }
        if (Quiet.isQuiet(player)) {
            Quiet.suppressed++;
            return;
        }
        player.sendSystemMessage(Component.literal(message));
    }
}
