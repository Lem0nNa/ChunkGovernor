package chunkgroups.execution.minecraft;

import net.minecraft.server.level.ServerPlayer;

/**
 * 假人识别（不依赖 Carpet 的编译期依赖）。
 *
 * <p>假人在本模组里的定位：<b>只有"行动"</b>——不注册玩家票据、不加载区块、不参与
 * "附近玩家"判定、也没有独立计费。它要能行动，其脚下区块必须由某个组（通常是
 * {@code always}）加载；组成本已经把这块算进去了，所以不需要任何按假人的额外统计。
 */
public final class FakePlayers {
    private FakePlayers() {
    }

    public static boolean isFake(ServerPlayer player) {
        String cls = player.getClass().getName();
        return cls.startsWith("carpet.") || cls.contains("EntityPlayerMPFake")
                || cls.contains("FakePlayer");
    }
}
