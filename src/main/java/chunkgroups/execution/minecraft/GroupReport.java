package chunkgroups.execution.minecraft;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.core.CostService;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.Groups;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;

/**
 * /cg status、/cg probe 与状态词的文本拼装。
 *
 * <p>输出格式（含中文标签、颜色码、字段顺序）与重构前逐字符一致。
 */
public final class GroupReport {
    private final DimStore dims;
    private final TicketService tickets;

    public GroupReport(DimStore dims, TicketService tickets) {
        this.dims = dims;
        this.tickets = tickets;
    }

    /**
     * 组状态单行。
     *
     * <p>维度从组本身取（1.1.0 修复）：旧签名收一个 {@code level}，调用方传的却是执行者所在地，
     * 站在主世界查下界的组时，每个区块都会显示“未加载”，看起来像组坏了。
     */
    public String status(ChunkGroup group) {
        ServerLevel level = Groups.levelOfGroup(group);
        StringBuilder sb = new StringBuilder();
        sb.append(group.name).append(" [").append(modeLabel(group)).append("] ")
                .append(shortDim(group.dimension));
        if (group.activate) {
            sb.append(" 自动");
        }
        sb.append(" 区块=").append(group.chunkCount()).append("/")
                .append(group.budgetChunks == 0 ? "不限" : String.valueOf(group.budgetChunks));
        sb.append(" 速度=").append(group.speedPercent).append("%");
        if (group.state == GroupMode.PAUSED) {
            sb.append(" 半径=").append(group.nearRadius <= 0 ? "默认" : group.nearRadius + " 区块");
            int dist = level == null ? -1 : nearestPlayerDistance(level, group);
            sb.append(" 最近玩家=").append(dist < 0 ? "无" : dist + " 格");
        }
        if (!"server".equals(group.owner)) {
            sb.append(" 队=").append(group.owner);
            sb.append(String.format(java.util.Locale.ROOT, " ≈%.2fms", CostService.estimateMs(group)));
        }
        if (group.speedPercent > 100) {
            sb.append(" 加速=+" + (Math.min(4, Math.max(1, group.speedPercent / 100 - 1))) + "x");
        }
        if (group.runtime.dutyCounter > 0) {
            sb.append(" 节拍=").append(group.runtime.dutyCounter);
        }
        if (group.runtime.pendingShift > 0) {
            sb.append(" 待接轴=").append(group.runtime.pendingShift).append("t");
        }
        String dim = group.dimension;
        // 逐格明细只在小组上有意义：一个 4056 格的组把这个列表全打出来，
        // 控制台会刷满几十屏、客户端也会被这一行撑爆，所以只列前 48 格并汇总其余。
        int shown = 0;
        int total = 0;
        for (ChunkCoordinate chunk : group.chunks()) {
            total++;
            if (shown >= STATUS_CHUNK_LIMIT) {
                continue;
            }
            shown++;
            sb.append(" (").append(chunk.x()).append(',').append(chunk.z()).append(")=");
            long key = ChunkPos.asLong(chunk.x(), chunk.z());
            if (level == null || !level.getChunkSource().hasChunk(chunk.x(), chunk.z())) {
                sb.append("未加载");
            } else if (group.runtime.holding) {
                sb.append("冻结");
            } else if (dims.gated(dim).contains(key)) {
                sb.append("门控");
            } else {
                sb.append("运行");
            }
        }
        if (total > shown) {
            sb.append(" …另有 ").append(total - shown).append(" 格（明细用 /cg admin chunks ")
                    .append(group.name).append("）");
        }
        return sb.toString();
    }

    /** status 单行里最多列多少格明细。 */
    private static final int STATUS_CHUNK_LIMIT = 48;

    /** 对外显示用的状态词（不再暴露 31/32/33 这种内部等级）。 */
    public String modeLabel(ChunkGroup group) {
        if (group.state == GroupMode.UNLOADED) {
            return "未加载";
        }
        if (group.runtime.holding) {
            return group.state == GroupMode.PAUSED ? "暂停·冻结" : "冻结";
        }
        if (group.runtime.active) {
            return group.state == GroupMode.ALWAYS ? "常加载" : "运行";
        }
        return "原版";
    }

    /** 最近玩家到该组最近区块的水平距离（格）；无玩家返回 -1。 */
    private int nearestPlayerDistance(ServerLevel level, ChunkGroup group) {
        int best = -1;
        for (ServerPlayer player : level.players()) {
            if (FakePlayers.isFake(player) || player.isSpectator()
                    || player.hasDisconnected() || player.isRemoved()) {
                continue;
            }
            ChunkPos chunkPos = player.chunkPosition();
            for (ChunkCoordinate chunk : group.chunks()) {
                long dx = Math.max(0L, Math.abs((long) chunkPos.x - chunk.x()) - 1L);
                long dz = Math.max(0L, Math.abs((long) chunkPos.z - chunk.z()) - 1L);
                int distance = (int) Math.min(Integer.MAX_VALUE,
                        Math.round(Math.sqrt((double) dx * dx + (double) dz * dz) * 16));
                if (best < 0 || distance < best) {
                    best = distance;
                }
            }
        }
        return best;
    }

    public static String shortDim(String dim) {
        int i = dim.indexOf(':');
        return i >= 0 ? dim.substring(i + 1) : dim;
    }

    /** 诊断：票、两个传播器等级、实际状态。 */
    public String diag(ServerLevel level, ChunkPos pos) {
        long key = pos.toLong();
        String dim = Groups.dim(level);
        DimStore.Dim state = dims.state(dim);
        try {
            var distanceManager = level.getChunkSource().chunkMap.getDistanceManager();
            TicketStorage storage = tickets.storage(level);
            var holder = level.getChunkSource().chunkMap.getUpdatingChunkIfPresent(key);
            String status = level.getChunkSource().hasChunk(pos.x, pos.z)
                    ? String.valueOf(level.getChunk(pos.x, pos.z).getFullStatus()) : "UNLOADED";
            return "(" + pos.x + "," + pos.z + ")"
                    + " dim=" + shortDim(dim)
                    + " holderLvl=" + (holder == null ? "null" : holder.getTicketLevel())
                    + " status=" + status
                    + " run=" + state.tickets.running().contains(key)
                    + " gate=" + state.gated.contains(key)
                    + " loadLvl=" + distanceManager.getChunkLevel(key, false)
                    + " simLvl=" + distanceManager.getChunkLevel(key, true)
                    + " ticketLoad=" + storage.getTicketLevelAt(key, false)
                    + " ticketSim=" + storage.getTicketLevelAt(key, true)
                    + " simEntity=" + distanceManager.inEntityTickingRange(key)
                    + " tickets=" + storage.getTicketDebugString(key, false);
        } catch (Throwable t) {
            return "diag failed: " + t;
        }
    }
}
