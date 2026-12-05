package chunkgroups.f06;

import chunkgroups.core.FaultRecord;
import chunkgroups.core.GroupKey;
import chunkgroups.core.GroupRuntimeId;
import chunkgroups.logic.GroupMode;

import java.util.Objects;
import java.util.Set;

/**
 * ACK 的纯逻辑验收闸门。
 *
 * <p>世界侧流程（设 UNLOADED、清 snapshot/owner、settle、写审计）由调用方按固定顺序执行；
 * 本类只回答“当前证据是否足以删除 FaultRecord”。任何一项失败都保留 fault。
 */
public final class FaultAckValidator {

    public enum Code {
        OK,
        GROUP_NOT_FOUND,
        GROUP_IDENTITY_CHANGED,
        STILL_GATED,
        PENDING_SHIFT_NOT_ZERO,
        MEMBERSHIP_CHANGED,
        ACTIVE_OWNER_REMAINS,
        IN_FLIGHT_SCHEDULED_TICKS,
        INSPECTION_INCOMPLETE,
        PERMISSION_DENIED,
        AUDIT_WRITE_FAILED,
        STATE_CHANGED_DURING_ACK
    }

    public record Request(
            FaultRecord fault,
            GroupRuntimeId currentId,
            GroupKey currentKey,
            GroupMode state,
            long pendingShift,
            Set<Long> currentMembers,
            Set<Long> activeOwnerChunks,
            boolean stillGated,
            boolean snapshotPresent,
            boolean permission,
            boolean auditWriteSucceeded,
            int startServerTick,
            int currentServerTick,
            ScheduledTickAudit.Report auditReport) {

        public Request {
            Objects.requireNonNull(fault, "fault");
            Objects.requireNonNull(activeOwnerChunks, "activeOwnerChunks");
        }
    }

    private FaultAckValidator() {
    }

    public static Code validate(Request request) {
        Objects.requireNonNull(request, "request");
        FaultRecord fault = request.fault();

        if (request.currentId() == null) {
            return Code.GROUP_NOT_FOUND;
        }
        if (!fault.groupRuntimeId().equals(request.currentId())) {
            return Code.GROUP_IDENTITY_CHANGED;
        }
        if (request.currentKey() == null || !fault.groupKey().equals(request.currentKey())) {
            return Code.GROUP_IDENTITY_CHANGED;
        }
        if (request.state() != GroupMode.UNLOADED) {
            return Code.STILL_GATED;
        }
        if (request.stillGated() || request.snapshotPresent()) {
            return Code.STILL_GATED;
        }
        if (request.pendingShift() != 0L) {
            return Code.PENDING_SHIFT_NOT_ZERO;
        }
        if (request.currentMembers() == null
                || !request.currentMembers().equals(fault.affectedChunkKeys())) {
            return Code.MEMBERSHIP_CHANGED;
        }
        if (!request.activeOwnerChunks().isEmpty()) {
            return Code.ACTIVE_OWNER_REMAINS;
        }
        if (request.auditReport() == null
                || request.auditReport().status() == AuditStatus.UNKNOWN
                || request.auditReport().affectedChunks() != fault.affectedChunkKeys().size()) {
            return Code.INSPECTION_INCOMPLETE;
        }
        if (request.auditReport().status() == AuditStatus.HAS_PENDING) {
            return Code.IN_FLIGHT_SCHEDULED_TICKS;
        }
        if (!request.permission()) {
            return Code.PERMISSION_DENIED;
        }
        if (!request.auditWriteSucceeded()) {
            return Code.AUDIT_WRITE_FAILED;
        }
        if (request.startServerTick() != request.currentServerTick()) {
            return Code.STATE_CHANGED_DURING_ACK;
        }
        return Code.OK;
    }
}
