package chunkgroups.core;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;


import java.util.List;

/**
 * 一个组的“可逆快照”：只含会被撤销/重建影响到的持久属性 + 区块集合。
 *
 * <p>来源：{@code GroupEditor.delete} 的可逆删组要在撤销时把整组重建回来。1.1.0 之前它是
 * 逐个本地变量捕获的，漏了 {@code color}，撤销后颜色变回“按名字散列”，玩家会以为撤销没生效。
 * 把这段改成显式的 record 之后：
 * <ul>
 *   <li>字段有名字、编译期检查，漏一个会在 {@code of}/{@code applyTo} 里一眼看出来；</li>
 *   <li>不碰 {@code ServerLevel}，可以直接单测“快照 → 恢复 → 属性一致”。</li>
 * </ul>
 *
 * <p><b>完备性由测试锁死</b>：{@code GroupSnapshotTest.snapshotCoversEveryPersistentField} 用反射
 * 遍历 {@code ChunkGroup} 的所有“非 static / 非 transient / 非 final”字段，要求每一个都在
 * 本 record 里有同名分量。也就是说：以后往 {@code Group} 加持久字段却忘了加进快照，测试会
 * 直接失败——这正是 1.2.0 遗留的漏洞（{@code budgetChunks / dueTick / dueState} 当时没进快照，
 * 撤销后配额上限和预定的状态切换会静默丢失）。
 *
 * <p>刻意<b>不</b>包含运行时字段（{@code active / dutyCounter / holding / pendingShift /
 * lastGuard*} 等，均为 {@code transient}）：那些由 {@code GroupTicker} 在下一 tick 重新推导，
 * 快照里带上反而会把陈旧状态写回去。
 */
public record GroupSnapshot(
        String name,
        String dimension,
        String owner,
        GroupMode state,
        int speedPercent,
        int randomTicks,
        int budgetChunks,
        boolean activate,
        int nearRadius,
        String color,
        long dueTick,
        GroupMode dueState,
        List<ChunkCoordinate> chunks) {

    /** 取不可变成员快照，后续增删不会改变撤销数据。 */
    public static GroupSnapshot of(ChunkGroup group) {
        return new GroupSnapshot(
                group.name,
                group.dimension,
                group.owner,
                group.state,
                group.speedPercent,
                group.randomTicks,
                group.budgetChunks,
                group.activate,
                group.nearRadius,
                group.color,
                group.dueTick,
                group.dueState,
                List.copyOf(group.chunks()));
    }

    /**
     * 把快照写回一个（通常是刚 create 出来的）组：先属性、后区块。
     *
     * <p>顺序有意义：{@code addChunk} 之外还有归属表，调用方随后要按 {@code target.chunks()}
     * 逐格 {@code Groups.apply(...)}，所以区块必须已经进组。
     */
    public void applyTo(ChunkGroup target) {
        target.name = name;
        target.dimension = dimension;
        target.owner = owner;
        target.state = state;
        target.speedPercent = Teams.normalizeSpeedForMode(speedPercent, Teams.vanillaMode);
        target.randomTicks = randomTicks;
        target.budgetChunks = budgetChunks;
        target.activate = activate;
        target.nearRadius = nearRadius;
        target.color = color;
        target.dueTick = dueTick;
        target.dueState = dueState;
        for (ChunkCoordinate c : chunks) {
            target.addChunk(c.x(), c.z());
        }
    }
}
