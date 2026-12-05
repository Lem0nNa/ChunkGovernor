package chunkgroups.f06;

import chunkgroups.mixin.LevelChunkTickQueueAccessor;
import chunkgroups.mixin.LevelTicksAccessor;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelChunkTicks;

import java.util.Objects;
import java.util.Set;

/**
 * ACK 的只读计划刻审计。
 *
 * <p>只检查 faultRecord.affectedChunkKeys 指定的完整成员集合，不 force-load，
 * 不调用 pack()，不把 UNKNOWN 当 EMPTY。UNKNOWN 包括区块未加载、block/fluid
 * 容器缺失、pendingTicks 尚未 unpack 或读取失败。
 */
public final class ScheduledTickAudit {

    public record Report(
            AuditStatus status,
            int checkedBlockContainers,
            int checkedFluidContainers,
            int pendingScheduledTicks,
            int uninspectedChunks,
            int affectedChunks) {

        public Report {
            Objects.requireNonNull(status, "status");
        }

        public boolean completeEmpty() {
            return status == AuditStatus.COMPLETE_EMPTY;
        }

        public static Report unknown(int affectedChunks) {
            return new Report(AuditStatus.UNKNOWN, 0, 0, 0, affectedChunks, affectedChunks);
        }
    }

    private ScheduledTickAudit() {
    }

    public static Report inspect(ServerLevel level, Set<Long> affectedChunkKeys) {
        Objects.requireNonNull(affectedChunkKeys, "affectedChunkKeys");
        if (level == null) {
            return Report.unknown(affectedChunkKeys.size());
        }

        LevelTicksAccessor blockAccessor = (LevelTicksAccessor) (Object) level.getBlockTicks();
        LevelTicksAccessor fluidAccessor = (LevelTicksAccessor) (Object) level.getFluidTicks();
        int checkedBlocks = 0;
        int checkedFluids = 0;
        int pending = 0;
        int uninspected = 0;
        boolean hasPending = false;
        boolean unknown = false;

        for (long packed : affectedChunkKeys) {
            int x = ChunkPos.getX(packed);
            int z = ChunkPos.getZ(packed);
            if (level.getChunkSource().getChunkNow(x, z) == null) {
                uninspected++;
                unknown = true;
                continue;
            }
            LevelChunkTicks<?> block = blockAccessor.chunkgroups$allContainers().get(packed);
            LevelChunkTicks<?> fluid = fluidAccessor.chunkgroups$allContainers().get(packed);
            if (block == null || fluid == null) {
                uninspected++;
                unknown = true;
                continue;
            }

            ContainerState blockState = inspectContainer(block);
            ContainerState fluidState = inspectContainer(fluid);
            if (blockState == ContainerState.UNKNOWN || fluidState == ContainerState.UNKNOWN) {
                uninspected++;
                unknown = true;
                continue;
            }
            checkedBlocks++;
            checkedFluids++;
            if (blockState == ContainerState.PENDING || fluidState == ContainerState.PENDING) {
                hasPending = true;
                pending += block.count();
                pending += fluid.count();
            }
        }

        AuditStatus status;
        if (unknown) {
            status = AuditStatus.UNKNOWN;
        } else if (hasPending) {
            status = AuditStatus.HAS_PENDING;
        } else {
            status = AuditStatus.COMPLETE_EMPTY;
        }
        return new Report(status, checkedBlocks, checkedFluids, pending, uninspected, affectedChunkKeys.size());
    }

    private enum ContainerState {
        EMPTY,
        PENDING,
        UNKNOWN
    }

    @SuppressFBWarnings(value = "BC_UNCONFIRMED_CAST",
            justification = "Mixin accessor is intentionally attached to LevelChunkTicks; "
                    + "the cast is guarded by the runtime container type and only reads pendingTicks.")
    private static ContainerState inspectContainer(LevelChunkTicks<?> container) {
        try {
            LevelChunkTickQueueAccessor<?> accessor =
                    (LevelChunkTickQueueAccessor<?>) (Object) container;
            // 非 null 表示尚未 unpack；不能把它当空队列，也不能调用 pack() 做只读检查。
            if (accessor.chunkgroups$pendingTicks() != null) {
                return ContainerState.UNKNOWN;
            }
            return container.count() > 0 ? ContainerState.PENDING : ContainerState.EMPTY;
        } catch (RuntimeException failure) {
            return ContainerState.UNKNOWN;
        }
    }
}
