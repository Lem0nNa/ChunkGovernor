package chunkgroups.f06;

import chunkgroups.TestBootstrap;
import chunkgroups.core.FaultRecord;
import chunkgroups.core.GroupKey;
import chunkgroups.core.GroupRuntimeId;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 严格 ACK 验收闸门的纯逻辑用例；不启动服务端，不写审计。
 */
class F06AckTest {
    static {
        TestBootstrap.ensure();
    }

    private static GroupRuntimeId id() {
        return new GroupRuntimeId(UUID.randomUUID());
    }

    private static GroupKey key(String name) {
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = "minecraft:overworld";
        return GroupKey.of(group);
    }

    private static FaultRecord fault(GroupRuntimeId id, GroupKey key, Set<Long> members) {
        return new FaultRecord(id, key, 3L, 100L, 10, "PENDING_SHIFT_OVERFLOW", members);
    }

    private static ScheduledTickAudit.Report emptyReport(int affected) {
        return new ScheduledTickAudit.Report(
                AuditStatus.COMPLETE_EMPTY, affected, affected, 0, 0, affected);
    }

    private static FaultAckValidator.Request request(
            FaultRecord fault, GroupRuntimeId currentId, GroupKey currentKey,
            GroupMode state, long pending, Set<Long> members,
            ScheduledTickAudit.Report report) {
        return new FaultAckValidator.Request(
                fault, currentId, currentKey, state, pending, members, Set.of(),
                false, false, true, true, 10, 10, report);
    }

    @Test
    @DisplayName("全部十步证据通过才返回 OK")
    void acceptsOnlyCompleteEvidence() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L, 2L);
        FaultRecord fault = fault(runtimeId, key, members);
        FaultAckValidator.Request request = request(
                fault, runtimeId, key, GroupMode.UNLOADED, 0, members, emptyReport(2));

        assertEquals(FaultAckValidator.Code.OK, FaultAckValidator.validate(request));
    }

    @Test
    @DisplayName("组不存在/身份或 GroupKey 改变都拒绝")
    void rejectsMissingOrChangedIdentity() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L);
        FaultRecord fault = fault(runtimeId, key, members);

        assertEquals(FaultAckValidator.Code.GROUP_NOT_FOUND,
                FaultAckValidator.validate(request(fault, null, key, GroupMode.UNLOADED, 0,
                        members, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.GROUP_IDENTITY_CHANGED,
                FaultAckValidator.validate(request(fault, id(), key, GroupMode.UNLOADED, 0,
                        members, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.GROUP_IDENTITY_CHANGED,
                FaultAckValidator.validate(request(fault, runtimeId, key("other"),
                        GroupMode.UNLOADED, 0, members, emptyReport(1))));
    }

    @Test
    @DisplayName("仍 Gated、快照未移除、P 非 0 都拒绝")
    void rejectsGatedSnapshotAndPending() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L);
        FaultRecord fault = fault(runtimeId, key, members);

        assertEquals(FaultAckValidator.Code.STILL_GATED,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.NORMAL, 0, members, Set.of(),
                        false, false, true, true, 10, 10, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.STILL_GATED,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.UNLOADED, 0, members, Set.of(),
                        false, true, true, true, 10, 10, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.PENDING_SHIFT_NOT_ZERO,
                FaultAckValidator.validate(request(fault, runtimeId, key, GroupMode.UNLOADED,
                        1L, members, emptyReport(1))));
    }

    @Test
    @DisplayName("成员变化、仍有 owner、审计未知/在途都拒绝")
    void rejectsMembershipOwnersAndAudit() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L, 2L);
        FaultRecord fault = fault(runtimeId, key, members);

        assertEquals(FaultAckValidator.Code.MEMBERSHIP_CHANGED,
                FaultAckValidator.validate(request(fault, runtimeId, key, GroupMode.UNLOADED,
                        0, Set.of(1L), emptyReport(2))));
        assertEquals(FaultAckValidator.Code.ACTIVE_OWNER_REMAINS,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.UNLOADED, 0, members, Set.of(1L),
                        false, false, true, true, 10, 10, emptyReport(2))));
        assertEquals(FaultAckValidator.Code.INSPECTION_INCOMPLETE,
                FaultAckValidator.validate(request(fault, runtimeId, key, GroupMode.UNLOADED,
                        0, members, ScheduledTickAudit.Report.unknown(2))));
        assertEquals(FaultAckValidator.Code.IN_FLIGHT_SCHEDULED_TICKS,
                FaultAckValidator.validate(request(fault, runtimeId, key, GroupMode.UNLOADED,
                        0, members, new ScheduledTickAudit.Report(
                                AuditStatus.HAS_PENDING, 2, 2, 3, 0, 2))));
    }

    @Test
    @DisplayName("权限、审计写入、ACK 期间 tick 变化都拒绝")
    void rejectsPermissionAuditAndStateChange() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L);
        FaultRecord fault = fault(runtimeId, key, members);

        assertEquals(FaultAckValidator.Code.PERMISSION_DENIED,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.UNLOADED, 0, members, Set.of(),
                        false, false, false, true, 10, 10, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.AUDIT_WRITE_FAILED,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.UNLOADED, 0, members, Set.of(),
                        false, false, true, false, 10, 10, emptyReport(1))));
        assertEquals(FaultAckValidator.Code.STATE_CHANGED_DURING_ACK,
                FaultAckValidator.validate(new FaultAckValidator.Request(
                        fault, runtimeId, key, GroupMode.UNLOADED, 0, members, Set.of(),
                        false, false, true, true, 10, 11, emptyReport(1))));
    }

    @Test
    @DisplayName("审计报告覆盖的受影响区块数必须与 FaultRecord 完全一致")
    void rejectsPartialAuditCoverage() {
        GroupRuntimeId runtimeId = id();
        GroupKey key = key("spawn");
        Set<Long> members = Set.of(1L, 2L, 3L);
        FaultRecord fault = fault(runtimeId, key, members);

        assertEquals(FaultAckValidator.Code.INSPECTION_INCOMPLETE,
                FaultAckValidator.validate(request(fault, runtimeId, key, GroupMode.UNLOADED,
                        0, members, emptyReport(2))));
    }

    @Test
    @DisplayName("审计成功才返回 true，写失败必须返回 false")
    void checkedAuditWriterIsFailClosed() throws Exception {
        java.lang.reflect.Field jsonlField = chunkgroups.core.OpLog.class.getDeclaredField("jsonl");
        jsonlField.setAccessible(true);
        java.lang.reflect.Field textField = chunkgroups.core.OpLog.class.getDeclaredField("text");
        textField.setAccessible(true);
        Object oldJsonl = jsonlField.get(null);
        Object oldText = textField.get(null);
        java.nio.file.Path temp = java.nio.file.Files.createTempDirectory("f06-ack-audit");
        try {
            jsonlField.set(null, temp.resolve("chunkgroups-oplog.jsonl"));
            textField.set(null, temp.resolve("chunkgroups-audit.log"));
            assertTrue(chunkgroups.core.OpLog.recordChecked(
                    chunkgroups.core.OpLog.Cat.ADMIN, "tester", "spawn", "ack",
                    "seq=3", null, null, null));
            assertTrue(java.nio.file.Files.readString(temp.resolve("chunkgroups-oplog.jsonl"))
                    .contains("\"ack\""));

            jsonlField.set(null, temp.resolve("missing-dir").resolve("chunkgroups-oplog.jsonl"));
            assertFalse(chunkgroups.core.OpLog.recordChecked(
                    chunkgroups.core.OpLog.Cat.ADMIN, "tester", "spawn", "ack",
                    "fail", null, null, null));
        } finally {
            jsonlField.set(null, oldJsonl);
            textField.set(null, oldText);
        }
    }
}
