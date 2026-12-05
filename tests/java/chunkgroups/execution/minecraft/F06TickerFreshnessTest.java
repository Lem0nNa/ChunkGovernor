package chunkgroups.execution.minecraft;

import chunkgroups.TestBootstrap;
import chunkgroups.core.LevelInstanceId;
import chunkgroups.f06.DimensionTickSnapshot;
import chunkgroups.f06.TickReason;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 确认路径的新鲜度判定：同一 server tick 第二次确认必须变成 STALE_SNAPSHOT，
 * 不允许把同一个 gated 组的 pendingShift 再加一次。
 */
class F06TickerFreshnessTest {
    static {
        TestBootstrap.ensure();
    }

    @Test
    @DisplayName("快照缺失/等级实例变化/代变化/陈旧 tick 各有明确 reason")
    void classifiesAllStaleReasons() {
        LevelInstanceId current = new LevelInstanceId(UUID.randomUUID());
        DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                current, Level.OVERWORLD, 10, 4);

        assertEquals(TickReason.NO_SNAPSHOT,
                GroupTicker.freshness(null, current, 4, 10));
        assertEquals(TickReason.STALE_LEVEL,
                GroupTicker.freshness(snapshot, new LevelInstanceId(UUID.randomUUID()), 4, 10));
        assertEquals(TickReason.STALE_GENERATION,
                GroupTicker.freshness(snapshot, current, 5, 10));
        assertEquals(TickReason.STALE_SNAPSHOT,
                GroupTicker.freshness(snapshot, current, 4, 11));
        assertEquals(TickReason.NONE,
                GroupTicker.freshness(snapshot, current, 4, 10));
    }

    @Test
    @DisplayName("已确认的同一快照再次确认只能是 STALE_SNAPSHOT")
    void confirmedSnapshotCannotDoubleCount() {
        LevelInstanceId current = new LevelInstanceId(UUID.randomUUID());
        DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                current, Level.OVERWORLD, 10, 4);

        snapshot.markConfirmed();
        assertEquals(TickReason.STALE_SNAPSHOT,
                GroupTicker.freshness(snapshot, current, 4, 10));
    }
}
