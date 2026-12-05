package chunkgroups.f06;

import chunkgroups.core.GroupRef;
import chunkgroups.core.LevelInstanceId;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * F06 对 F07 发布的唯一普通维度推进事实。
 *
 * <p>事件只保存 levelInstanceId 和 GroupRef，不保存 ServerLevel、ChunkGroup 或
 * pendingShift。列表按 groupRuntimeId 稳定排序，且 gated 与 faulted 不允许相交。
 */
public record DimensionTickConfirmed(
        ResourceKey<Level> dimension,
        LevelInstanceId levelInstanceId,
        long confirmedGameTime,
        long dimensionTickSequence,
        int serverTick,
        List<GroupRef> gatedGroups,
        List<GroupRef> faultedGroups,
        AccountingStatus accountingStatus,
        TickReason reason) {

    public DimensionTickConfirmed {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(levelInstanceId, "levelInstanceId");
        Objects.requireNonNull(accountingStatus, "accountingStatus");
        Objects.requireNonNull(reason, "reason");
        gatedGroups = stableSorted(gatedGroups, "gatedGroups");
        faultedGroups = stableSorted(faultedGroups, "faultedGroups");
        Set<UUID> faultedIds = new HashSet<>();
        for (GroupRef ref : faultedGroups) {
            faultedIds.add(ref.groupRuntimeId());
        }
        for (GroupRef ref : gatedGroups) {
            if (faultedIds.contains(ref.groupRuntimeId())) {
                throw new IllegalArgumentException("gated group also faulted: " + ref.groupRuntimeId());
            }
        }
        if (dimensionTickSequence <= 0) {
            throw new IllegalArgumentException("dimensionTickSequence must be positive");
        }
    }

    private static List<GroupRef> stableSorted(List<GroupRef> input, String field) {
        Objects.requireNonNull(input, field);
        List<GroupRef> copy = new ArrayList<>(input);
        copy.sort(Comparator.comparing(GroupRef::groupRuntimeId));
        return List.copyOf(copy);
    }
}
