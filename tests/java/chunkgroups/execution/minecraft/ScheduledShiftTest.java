package chunkgroups.execution.minecraft;

import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.junit.jupiter.api.Test;

import java.util.PriorityQueue;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduledShiftTest {
    @Test
    void manualRestoreRebasesOnlyRequestedPrefixAtWorldDeadline() {
        var queue = new OffsetScheduledTickQueue<String>(new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        queue.shift(20);
        var first = new ScheduledTick<>("first", BlockPos.ZERO, Long.MAX_VALUE, TickPriority.HIGH, 17);
        var second = new ScheduledTick<>("second", new BlockPos(1, 0, 0), Long.MAX_VALUE, 18);
        queue.park(first);
        queue.park(second);
        assertEquals(1, queue.restoreParked(1000, 1));
        assertEquals(java.util.List.of(second), queue.parkedSnapshot());
        assertEquals(new ScheduledTick<>("first", BlockPos.ZERO, 1000, TickPriority.HIGH, 17), queue.poll());
        assertNull(queue.poll());
    }

    @Test
    void parkedSnapshotPreservesLongDeadlineAndStaysOutsideActiveIteration() {
        var queue = new OffsetScheduledTickQueue<String>(new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var parked = new ScheduledTick<>("parked", BlockPos.ZERO, Long.MAX_VALUE, TickPriority.HIGH, 49);
        var active = new ScheduledTick<>("active", new BlockPos(1, 0, 0), 12, 50);
        queue.park(parked);
        queue.add(active);

        var activeTicks = queue.activeIterator();
        assertEquals(active, activeTicks.next());
        assertTrue(!activeTicks.hasNext());
        var codec = PackedScheduledTicks.codec(com.mojang.serialization.Codec.STRING);
        var snapshot = queue.parkedSnapshot();
        var encoded = codec.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, snapshot).getOrThrow();
        var decoded = codec.parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(java.util.List.of(parked), decoded);

        var restored = new OffsetScheduledTickQueue<String>(new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        decoded.forEach(restored::park);
        assertNull(restored.poll());
        assertEquals(snapshot, restored.parkedSnapshot());
    }

    @Test
    void iteratorRemovesLastReturnedActiveEntryAfterAdvancingHasNext() {
        var queue = new OffsetScheduledTickQueue<String>(new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var active = new ScheduledTick<>("active", BlockPos.ZERO, 10, 1);
        var parked = new ScheduledTick<>("parked", new BlockPos(1, 0, 0), 20, 2);
        queue.add(active);
        queue.park(parked);
        var iterator = queue.iterator();
        assertEquals(active, iterator.next());
        assertTrue(iterator.hasNext());
        iterator.remove();
        assertNull(queue.peek());
        assertEquals(parked, iterator.next());
    }

    @Test
    void largeQueuePreservesDrainOrderAndTickIdentity() {
        Queue<ScheduledTick<String>> original = new PriorityQueue<>(ScheduledTick.DRAIN_ORDER);
        for (int i = 9000; i > 0; i--) {
            BlockPos position = new BlockPos(i & 15, (i >> 8) - 64, (i >> 4) & 15);
            TickPriority priority = i % 2 == 0 ? TickPriority.HIGH : TickPriority.NORMAL;
            original.add(new ScheduledTick<>("block", position, 100 + i % 16, priority, i));
        }

        Queue<ScheduledTick<String>> reference = new PriorityQueue<>(original);
        OffsetScheduledTickQueue<String> shifted = new OffsetScheduledTickQueue<>(original);
        for (int i = 0; i < 20; i++) {
            shifted.shift(9);
        }
        assertEquals(9000, original.size());
        assertEquals(9000, shifted.size());
        while (!reference.isEmpty()) {
            ScheduledTick<String> before = reference.remove();
            ScheduledTick<String> after = shifted.remove();
            assertEquals(before.triggerTick() + 180, after.triggerTick());
            assertEquals(before.priority(), after.priority());
            assertEquals(before.subTickOrder(), after.subTickOrder());
            assertEquals(before.type(), after.type());
            assertEquals(before.pos(), after.pos());
        }
    }

    @Test
    void additionsAndIteratorUseWorldDeadlinesAfterShift() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var original = new ScheduledTick<>("fluid", BlockPos.ZERO, 20, 1);
        var newer = new ScheduledTick<>("fluid", new BlockPos(1, 0, 0), 30, 2);
        queue.add(original);
        queue.shift(15);
        queue.add(newer);
        assertEquals(newer, queue.peek());
        var iterator = queue.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().equals(newer)) {
                iterator.remove();
            }
        }
        assertEquals(35, queue.peek().triggerTick());
        assertEquals(35, queue.remove().triggerTick());
        queue.clear();
        queue.add(newer);
        assertEquals(newer, queue.remove());
    }

    @Test
    void shiftToLogicalTargetIsIdempotentAndRejectsBackwards() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var tick = new ScheduledTick<>("block", BlockPos.ZERO, 5, 0);
        queue.add(tick);

        queue.shiftTo(10);
        assertEquals(10, queue.offset());
        assertEquals(15, queue.peek().triggerTick());
        queue.shiftTo(10);
        assertEquals(15, queue.peek().triggerTick());

        assertThrows(IllegalStateException.class, () -> queue.shiftTo(9));
        assertEquals(10, queue.offset());
        assertEquals(15, queue.peek().triggerTick());
    }

    @Test
    void shiftToEmptyQueueAdvancesOffset() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        queue.shiftTo(7);
        assertEquals(7, queue.offset());

        var later = new ScheduledTick<>("block", BlockPos.ZERO, 20, 0);
        queue.add(later);
        assertEquals(20, queue.peek().triggerTick());
    }

    @Test
    void parkedTicksDoNotBlockOrExecuteActiveTicks() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var parked = new ScheduledTick<>("block", BlockPos.ZERO, 630_720_000L, 0);
        var normal = new ScheduledTick<>("block", BlockPos.ZERO, 700_000_000L, 1);
        queue.park(parked);
        queue.add(normal);

        assertEquals(normal, queue.peek());
        assertEquals(normal, queue.poll());
        assertNull(queue.poll());
        assertEquals(1, queue.parkedSize());
        assertEquals(1, queue.size());
    }

    @Test
    void iteratorIncludesParkedTicksForPacking() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var parked = new ScheduledTick<>("block", BlockPos.ZERO, 630_720_000L, 0);
        var normal = new ScheduledTick<>("block", BlockPos.ZERO, 5L, 1);
        queue.park(parked);
        queue.add(normal);

        int count = 0;
        boolean sawParked = false;
        for (var tick : queue) {
            count++;
            sawParked |= tick == parked;
        }
        assertEquals(2, count);
        assertTrue(sawParked);
    }

    @Test
    void overflowParkMovesAllActiveTicks() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        queue.add(new ScheduledTick<>("block", BlockPos.ZERO, 5L, 0));
        queue.add(new ScheduledTick<>("block", BlockPos.ZERO, 6L, 1));

        assertEquals(2, queue.parkAllActive());
        assertNull(queue.peek());
        assertEquals(2, queue.parkedSize());
        assertEquals(2, queue.size());
    }

    @Test
    void shiftToOverflowDoesNotMutateOffset() {
        OffsetScheduledTickQueue<String> queue = new OffsetScheduledTickQueue<>(
                new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        var tick = new ScheduledTick<>("block", BlockPos.ZERO, Long.MAX_VALUE - 1, 0);
        queue.add(tick);

        assertThrows(ArithmeticException.class, () -> queue.shiftTo(10));
        assertEquals(0, queue.offset());
        assertEquals(Long.MAX_VALUE - 1, queue.peek().triggerTick());
    }
}
