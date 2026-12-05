package chunkgroups.core;

import chunkgroups.Groups;
import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.ProjectionContext;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 配额“准入”判断：改速度/模式/加区块之前，先算改完后的<b>完整目标集合</b>。
 *
 * <p>与 {@link Quotas} 的运行时守护分开：
 * <ul>
 *   <li>本类只做“是否放行 + 给玩家看的原因”，不降级；</li>
 *   <li>{@link Quotas} 负责每 40 tick 的实测超支与阶梯降速。</li>
 * </ul>
 *
 * <p><b>F03 的四段式</b>：早退（0 次扫描）→ {@code details(group)} 一次 → 构造
 * {@link ProjectionContext} → {@code project → bill} → {@code others + target}。
 * 目标组只扫一次，且 {@code Projection} 已归因，绝不能再走 {@code chargedFor}。
 */
public final class QuotaAdmission {
    private QuotaAdmission() {
    }

    // ------------------------------------------------------------ 预览（纯投影，不判配额）

    /** 估算“把组改成 speed 后”该组成本（ms/tick）。 */
    public static double projectedMs(ChunkGroup group, int speed) {
        return previewSpeed(group, speed).ms();
    }

    public static CostService.Billed previewSpeed(ChunkGroup group, int speed) {
        return preview(group, ProjectionContext.speedOnly(group, speed));
    }

    public static CostService.Billed previewState(ChunkGroup group, GroupMode state) {
        return preview(group, ProjectionContext.stateChange(group, state));
    }

    public static CostService.Billed previewChunks(ChunkGroup group, List<ChunkCoordinate> added) {
        List<ChunkCoordinate> fresh = freshChunks(group, added);
        return preview(group, ProjectionContext.addChunks(group, fresh.size(),
                loadedAmong(group.dimension, fresh)));
    }

    private static CostService.Billed preview(ChunkGroup group, ProjectionContext context) {
        CostService.CostEstimateDetails details = CostService.details(group);
        return CostService.bill(CostService.project(details, context));
    }

    // ------------------------------------------------------------ 准入

    /** 检查速度变更是否超配额；弹性准入下放行并在提交成功后由 {@link #recordCommittedExpansion} 复查。 */
    public static String admitSpeed(ChunkGroup group, int speed) {
        return null;
    }

    /** 加区块前检查；弹性准入下放行并在提交成功后由 {@link #recordCommittedExpansion} 复查。 */
    public static String admitChunks(ChunkGroup group, List<ChunkCoordinate> added) {
        return null;
    }

    /** 检查模式变更（PAUSED/ALWAYS/NORMAL）是否超配额；提交成功后由 {@link #recordCommittedExpansion} 复查。 */
    public static String admitState(ChunkGroup group, GroupMode state) {
        return null;
    }

    /** 变更提交成功后调用：仅在 ENFORCE 模式下将已生效的扩容记入延迟复查队列。 */
    public static void recordCommittedExpansion(ChunkGroup group) {
        if (!guardActive() || group == null) {
            return;
        }
        Teams.Team team = teamOf(group);
        if (team == null) {
            return;
        }
        CostService.CostEstimateDetails details = CostService.details(group);
        Quotas.noteExpansion(team, group, details.billed());
    }

    // ------------------------------------------------------------ 内部

    private static boolean guardActive() {
        return Teams.quotaMode == Teams.QuotaMode.ENFORCE && !Quotas.internalChange();
    }

    private static Teams.Team teamOf(ChunkGroup group) {
        Teams.Team team = Teams.get(group.owner);
        return team == null || team.isServer() ? null : team;
    }

    /** 去重并剔除"已经在组里"的坐标：新增数量必须是真实增量。 */
    static List<ChunkCoordinate> freshChunks(ChunkGroup group, List<ChunkCoordinate> added) {
        if (added == null || added.isEmpty()) {
            return List.of();
        }
        Set<Long> existing = new HashSet<>();
        for (ChunkCoordinate chunk : group.chunks()) {
            existing.add(net.minecraft.world.level.ChunkPos.asLong(chunk.x(), chunk.z()));
        }
        Set<Long> seen = new HashSet<>();
        List<ChunkCoordinate> fresh = new ArrayList<>();
        for (ChunkCoordinate chunk : added) {
            long key = net.minecraft.world.level.ChunkPos.asLong(chunk.x(), chunk.z());
            // 去重 + 剔除已有成员：O(n+m)，不逐格调 containsChunk（大组上那是 O(n·m)）
            if (!seen.add(key) || existing.contains(key)) {
                continue;
            }
            fresh.add(chunk);
        }
        return fresh;
    }

    /** 新增坐标里当前已经加载的数量：NORMAL 无票组会对它们立刻执行 Turbo。 */
    private static int loadedAmong(String dim, List<ChunkCoordinate> chunks) {
        ServerLevel level = Groups.levelOf(dim);
        if (level == null || chunks.isEmpty()) {
            return 0;
        }
        int loaded = 0;
        for (ChunkCoordinate chunk : chunks) {
            if (level.getChunkSource().hasChunk(chunk.x(), chunk.z())) {
                loaded++;
            }
        }
        return loaded;
    }


}
