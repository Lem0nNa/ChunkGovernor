package chunkgroups.execution.minecraft;

import chunkgroups.core.AccountingFaultRegistry;
import chunkgroups.core.FaultRecord;
import chunkgroups.core.GroupIdentityRegistry;
import chunkgroups.core.GroupReloadValidator;
import chunkgroups.core.GroupRuntimeId;
import chunkgroups.core.GroupStore;
import chunkgroups.f06.FaultAckValidator;
import chunkgroups.f06.ScheduledTickAudit;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.Objects;
import java.util.Set;

/**
 * 严格 ACK 的世界侧编排：设 UNLOADED → 清快照/owner → checked settle →
 * 完整成员审计 → 权限/审计 → 重新验证 → 删除 FaultRecord。
 *
 * <p>任何一步失败都保留 FaultRecord；不自动补偿历史缺失时间。
 */
public final class FaultAckService {

    @FunctionalInterface
    public interface AuditWriter {
        boolean write(String actor, FaultRecord fault, ScheduledTickAudit.Report report,
                      FaultAckValidator.Code result);
    }

    private final GroupStore store;
    private final LevelRegistry levels;
    private final GroupTicker ticker;
    private final GroupIdentityRegistry identities;
    private final AccountingFaultRegistry faults;

    public FaultAckService(GroupStore store, LevelRegistry levels, GroupTicker ticker,
                           GroupIdentityRegistry identities, AccountingFaultRegistry faults) {
        this.store = Objects.requireNonNull(store, "store");
        this.levels = Objects.requireNonNull(levels, "levels");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.identities = Objects.requireNonNull(identities, "identities");
        this.faults = Objects.requireNonNull(faults, "faults");
    }

    public FaultAckValidator.Code acknowledge(String name, String actor, boolean permission,
                                              AuditWriter auditWriter) {
        ChunkGroup group = store.get(name);
        if (group == null) {
            return FaultAckValidator.Code.GROUP_NOT_FOUND;
        }
        GroupRuntimeId id = identities.idOf(group);
        if (id == null) {
            return FaultAckValidator.Code.GROUP_IDENTITY_CHANGED;
        }
        FaultRecord fault = faults.get(id);
        if (fault == null) {
            return FaultAckValidator.Code.INSPECTION_INCOMPLETE;
        }
        ServerLevel level = levels.get(group.dimension);
        MinecraftServer server = level == null ? null : level.getServer();
        if (level == null || server == null) {
            return FaultAckValidator.Code.INSPECTION_INCOMPLETE;
        }

        if (!permission) {
            return FaultAckValidator.Code.PERMISSION_DENIED;
        }
        if (auditWriter == null) {
            return FaultAckValidator.Code.AUDIT_WRITE_FAILED;
        }
        if (!fault.groupKey().equals(chunkgroups.core.GroupKey.of(group))) {
            return FaultAckValidator.Code.GROUP_IDENTITY_CHANGED;
        }
        Set<Long> initialMembers = GroupReloadValidator.memberKeys(group);
        if (!initialMembers.equals(fault.affectedChunkKeys())) {
            return FaultAckValidator.Code.MEMBERSHIP_CHANGED;
        }
        for (long key : initialMembers) {
            if (ShiftRegistry.waiting(group.dimension, key)) {
                return FaultAckValidator.Code.STILL_GATED;
            }
        }
        ScheduledTickAudit.Report preAudit =
                ScheduledTickAudit.inspect(level, fault.affectedChunkKeys());
        if (preAudit == null || preAudit.status() == chunkgroups.f06.AuditStatus.UNKNOWN
                || preAudit.affectedChunks() != fault.affectedChunkKeys().size()) {
            return FaultAckValidator.Code.INSPECTION_INCOMPLETE;
        }
        if (preAudit.status() == chunkgroups.f06.AuditStatus.HAS_PENDING) {
            return FaultAckValidator.Code.IN_FLIGHT_SCHEDULED_TICKS;
        }

        int startTick = server.getTickCount();
        GroupMode prevState = group.state;
        long prevDueTick = group.dueTick;
        GroupMode prevDueState = group.dueState;
        long prevPendingShift = group.runtime.pendingShift;

        // 先按既有批次结清 pendingShift，避免 onGroupRemoved 提前删掉已提交进度导致重复偏移
        GroupTicker.ShiftOutcome shift = ticker.settleScheduledShiftChecked(level, group);
        if (shift == GroupTicker.ShiftOutcome.INCOMPLETE || shift == GroupTicker.ShiftOutcome.FAILED) {
            return FaultAckValidator.Code.INSPECTION_INCOMPLETE;
        }

        group.state = GroupMode.UNLOADED;
        group.dueTick = -1;
        group.dueState = null;
        ticker.onGroupRemoved(group);
        ticker.releaseAll(level, group);

        Set<Long> members = GroupReloadValidator.memberKeys(group);
        ScheduledTickAudit.Report report =
                ScheduledTickAudit.inspect(level, fault.affectedChunkKeys());
        FaultAckValidator.Request provisional = request(
                group, fault, members, report, permission, true, startTick, server.getTickCount());
        FaultAckValidator.Code pre = FaultAckValidator.validate(provisional);
        if (pre != FaultAckValidator.Code.OK) {
            restoreGroupFields(group, prevState, prevDueTick, prevDueState, prevPendingShift);
            return pre;
        }

        chunkgroups.core.SaveResult saved = store.saveWithResult();
        if (saved != chunkgroups.core.SaveResult.OK) {
            restoreGroupFields(group, prevState, prevDueTick, prevDueState, prevPendingShift);
            return FaultAckValidator.Code.AUDIT_WRITE_FAILED;
        }

        boolean written = auditWriter.write(actor, fault, report, pre);
        if (!written) {
            restoreGroupFields(group, prevState, prevDueTick, prevDueState, prevPendingShift);
            store.saveWithResult();
            return FaultAckValidator.Code.AUDIT_WRITE_FAILED;
        }

        Set<Long> recheckMembers = GroupReloadValidator.memberKeys(group);
        ScheduledTickAudit.Report recheckReport =
                ScheduledTickAudit.inspect(level, fault.affectedChunkKeys());
        FaultAckValidator.Request recheck = request(
                group, fault, recheckMembers, recheckReport, permission, true, startTick, server.getTickCount());
        FaultAckValidator.Code result = FaultAckValidator.validate(recheck);
        if (result != FaultAckValidator.Code.OK) {
            restoreGroupFields(group, prevState, prevDueTick, prevDueState, prevPendingShift);
            store.saveWithResult();
            return result;
        }
        faults.acknowledge(id);
        return FaultAckValidator.Code.OK;
    }

    private static void restoreGroupFields(ChunkGroup group, GroupMode state,
                                           long dueTick, GroupMode dueState, long pendingShift) {
        group.state = state;
        group.dueTick = dueTick;
        group.dueState = dueState;
        group.runtime.pendingShift = pendingShift;
    }

    private FaultAckValidator.Request request(ChunkGroup group, FaultRecord fault, Set<Long> members,
                                             ScheduledTickAudit.Report report, boolean permission,
                                             boolean auditWritten, int startTick, int currentTick) {
        boolean stillGated = false;
        for (long key : members) {
            if (chunkgroups.Groups.isGated(group.dimension, key)) {
                stillGated = true;
                break;
            }
        }
        boolean snapshotPresent = ticker.hasSnapshotEntry(group);
        return new FaultAckValidator.Request(
                fault, identities.idOf(group), chunkgroups.core.GroupKey.of(group),
                group.state, group.runtime.pendingShift, members,
                GateService.ownedChunks(group), stillGated, snapshotPresent,
                permission, auditWritten, startTick, currentTick, report);
    }
}
