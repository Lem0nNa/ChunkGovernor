package chunkgroups.f06;

import chunkgroups.TestBootstrap;
import chunkgroups.core.GroupRef;
import chunkgroups.core.LevelInstanceId;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F06 维度时间轴、sequence 与事件契约的纯逻辑测试。
 *
 * <p>用 {@code Unsafe} 假 level 只验证 axis 状态机；不伪造 tickTime，不启动服务端。
 */
class F06TimeAxisTest {
    static {
        TestBootstrap.ensure();
    }

    @Test
    @DisplayName("首个真实推进 sequence=1，committed 与 published 分离")
    void sequenceStartsAtOneAndPublishedIsSeparate() throws Exception {
        ServerLevel level = fakeLevel(Level.OVERWORLD);
        DimensionTimeAxis axis = new DimensionTimeAxis();

        SequenceReservation first = axis.prepareNext(level, 100L, 5);
        assertEquals(1L, first.nextSequence());
        assertEquals(0L, first.previousCommittedSequence());
        axis.commit(first);
        axis.updatePublished(first);

        assertEquals(1L, axis.lastCommittedSequence(level));
        assertEquals(1L, axis.lastPublishedSequence(level));
        assertEquals(100L, axis.lastPublishedGameTime(level));

        SequenceReservation second = axis.prepareNext(level, 101L, 5);
        axis.commit(second);
        assertEquals(2L, axis.lastCommittedSequence(level));
        assertEquals(1L, axis.lastPublishedSequence(level),
                "P 未发布前不能把 committed 冒充 published");
    }

    @Test
    @DisplayName("同一 level 对象稳定 UUID，不同对象即使同维度也不同 UUID")
    void levelInstanceIdIsObjectIdentity() throws Exception {
        ServerLevel first = fakeLevel(Level.OVERWORLD);
        ServerLevel second = fakeLevel(Level.OVERWORLD);
        DimensionTimeAxis axis = new DimensionTimeAxis();

        LevelInstanceId firstId = axis.entry(first).levelInstanceId();
        assertEquals(firstId, axis.entry(first).levelInstanceId());
        assertNotEquals(firstId, axis.entry(second).levelInstanceId());
    }

    @Test
    @DisplayName("陈旧 reservation 不能再 commit，防止覆盖已推进的 sequence")
    void staleReservationIsRejected() throws Exception {
        ServerLevel level = fakeLevel(Level.OVERWORLD);
        DimensionTimeAxis axis = new DimensionTimeAxis();
        SequenceReservation first = axis.prepareNext(level, 10L, 1);
        SequenceReservation stale = axis.prepareNext(level, 11L, 1);
        axis.commit(first);

        assertThrows(IllegalStateException.class, () -> axis.commit(stale));
    }

    @Test
    @DisplayName("sequence 溢出只抛 ArithmeticException，由调用方锁存 FATAL")
    void overflowThrowsAndCanLatchFatal() throws Exception {
        ServerLevel level = fakeLevel(Level.OVERWORLD);
        DimensionTimeAxis axis = new DimensionTimeAxis();
        DimensionTimeAxis.StreamEntry entry = axis.entry(level);
        setLong(entry, "lastCommittedSequence", Long.MAX_VALUE);

        assertThrows(ArithmeticException.class, () -> axis.prepareNext(level, 1L, 1));
        assertEquals(DimensionStreamState.ACTIVE, entry.state());
        assertTrue(axis.markFatal(level));
        assertEquals(DimensionStreamState.FATAL, entry.state());
        assertFalse(axis.markFatal(level), "FATAL 必须锁存");
    }

    @Test
    @DisplayName("FATAL 只发布一次，卸载转为 UNLOADED 后不再确认")
    void fatalIsPublishedOnceAndUnloadIsTerminal() throws Exception {
        ServerLevel level = fakeLevel(Level.OVERWORLD);
        DimensionTimeAxis axis = new DimensionTimeAxis();
        axis.prepareNext(level, 1L, 1);

        assertTrue(axis.markFatal(level));
        assertTrue(axis.beginFatalPublish(level));
        assertFalse(axis.beginFatalPublish(level), "同一实例 fatal 只能发一次");
        assertTrue(axis.markUnloaded(level));
        assertEquals(DimensionStreamState.UNLOADED, axis.state(level));
        assertFalse(axis.markUnloaded(level));
        assertThrows(IllegalStateException.class, () -> axis.prepareNext(level, 2L, 2));
    }

    @Test
    @DisplayName("事件列表不可变、按 UUID 排序，gated 与 faulted 不允许相交")
    void eventListsAreImmutableSortedAndDisjoint() {
        GroupRef late = new GroupRef(new UUID(2L, 2L), "late");
        GroupRef early = new GroupRef(new UUID(1L, 1L), "early");
        GroupRef faulted = new GroupRef(new UUID(3L, 3L), "faulted");

        DimensionTickConfirmed event = new DimensionTickConfirmed(
                Level.OVERWORLD,
                new LevelInstanceId(new UUID(4L, 4L)),
                10L, 7L, 5,
                List.of(late, early), List.of(faulted),
                AccountingStatus.CONFIRMED, TickReason.NONE);

        assertEquals(List.of(early, late), event.gatedGroups());
        assertEquals(List.of(faulted), event.faultedGroups());
        assertThrows(UnsupportedOperationException.class,
                () -> event.gatedGroups().add(early));
        assertThrows(IllegalArgumentException.class, () -> new DimensionTickConfirmed(
                Level.OVERWORLD, new LevelInstanceId(new UUID(4L, 4L)),
                10L, 7L, 5, List.of(early), List.of(early),
                AccountingStatus.CONFIRMED, TickReason.NONE));
    }

    @Test
    @DisplayName("监听器异常被隔离，后续监听器仍收到同一事件")
    void listenerFailureDoesNotStopDispatch() {
        DimensionTickBus.clearListeners();
        AtomicInteger received = new AtomicInteger();
        try {
            DimensionTickBus.subscribeConfirmed(event -> {
                throw new IllegalStateException("boom");
            });
            DimensionTickBus.subscribeConfirmed(event -> received.incrementAndGet());

            DimensionTickBus.publish(new DimensionTickConfirmed(
                    Level.OVERWORLD, new LevelInstanceId(new UUID(5L, 5L)),
                    1L, 1L, 1, List.of(), List.of(),
                    AccountingStatus.NO_SNAPSHOT, TickReason.NO_SNAPSHOT));

            assertEquals(1, received.get(), "后一个监听器不能被前一个异常打断");
        } finally {
            DimensionTickBus.clearListeners();
        }
    }

    @Test
    @DisplayName("Runtime 事件只携带运行期 UUID 与 tick，不携带 Server")
    void runtimeEventsHaveStableShape() {
        UUID runtimeId = UUID.randomUUID();
        F06RuntimeStarted started = new F06RuntimeStarted(runtimeId, 10);
        F06RuntimeStopped stopped = new F06RuntimeStopped(runtimeId, 11, "server_stopping");
        assertEquals(runtimeId, started.runtimeInstanceId());
        assertEquals(10, started.serverTick());
        assertEquals(runtimeId, stopped.runtimeInstanceId());
        assertEquals("server_stopping", stopped.reason());
    }

    private static ServerLevel fakeLevel(Object dimension) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        ServerLevel fake = (ServerLevel) unsafeClass.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, ServerLevel.class);
        Field dimensionField = Level.class.getDeclaredField("dimension");
        dimensionField.setAccessible(true);
        dimensionField.set(fake, dimension);
        return fake;
    }

    private static void setLong(Object target, String field, long value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.setLong(target, value);
    }
}
