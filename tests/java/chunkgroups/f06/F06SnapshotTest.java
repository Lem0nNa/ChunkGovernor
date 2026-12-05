package chunkgroups.f06;

import chunkgroups.TestBootstrap;
import chunkgroups.core.LevelInstanceId;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 快照与 GateTickState 的纯逻辑测试。
 *
 * <p>不启动服务端；只验证对象身份、slotBefore 固定、duty 只提交一次和删除后不复活。
 */
class F06SnapshotTest {
    static {
        TestBootstrap.ensure();
    }

    private static ChunkGroup group(String name) {
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = "minecraft:overworld";
        return group;
    }

    @Test
    @DisplayName("同一组重复 add 不覆盖 slotBefore，不同组按对象身份隔离")
    void entriesUseIdentityAndKeepSlotBefore() {
        DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                new LevelInstanceId(UUID.randomUUID()), Level.OVERWORLD, 10, 1);
        ChunkGroup a = group("a");
        ChunkGroup b = group("b");

        GateTickState first = snapshot.add(a, 7);
        GateTickState again = snapshot.add(a, 9);
        GateTickState other = snapshot.add(b, 3);

        assertEquals(first, again);
        assertEquals(7, again.slotBefore());
        assertEquals(3, other.slotBefore());
        assertEquals(2, snapshot.size());
    }

    @Test
    @DisplayName("duty 提交每 tick 最多一次，apply 幂等标记")
    void dutyCommitIsOncePerTick() {
        ChunkGroup group = group("a");
        GateTickState state = new GateTickState(group, 2);
        state.decide(new GroupPolicy.GateDecision(true, 3));

        assertTrue(state.beginDutyCommit());
        assertFalse(state.beginDutyCommit());
        assertTrue(state.dutyCommitted());
        assertTrue(state.gated());
        state.markApplied();
        assertTrue(state.applied());
    }

    @Test
    @DisplayName("删除旧组后旧条目不能从快照复活，新组生成新代条目")
    void removedGroupDoesNotResurrect() {
        DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                new LevelInstanceId(UUID.randomUUID()), Level.OVERWORLD, 10, 1);
        ChunkGroup old = group("a");
        snapshot.add(old, 1);
        assertNotNull(snapshot.entry(old));
        snapshot.remove(old);
        assertNull(snapshot.entry(old));

        ChunkGroup replacement = group("a");
        snapshot.add(replacement, 2);
        assertNotNull(snapshot.entry(replacement));
        assertEquals(1, snapshot.size());
    }

    @Test
    @DisplayName("confirmed 只是标记，不阻止调用方按 serverTick 再确认")
    void confirmedFlagIsNotAOneShotGuard() {
        DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                new LevelInstanceId(UUID.randomUUID()), Level.OVERWORLD, 10, 1);
        assertFalse(snapshot.confirmed());
        snapshot.markConfirmed();
        assertTrue(snapshot.confirmed());
        snapshot.markConfirmed();
        assertTrue(snapshot.confirmed());
        assertEquals(10, snapshot.serverTick());
        assertEquals(1, snapshot.generation());
    }
}
