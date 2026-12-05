package chunkgroups.execution.minecraft;

import net.minecraft.world.ticks.ScheduledTick;

import java.util.AbstractQueue;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;
import java.util.Queue;

/** The heap stores local deadlines. Vanilla callers always see world deadlines. */
public final class OffsetScheduledTickQueue<T> extends AbstractQueue<ScheduledTick<T>> {
    private final Queue<ScheduledTick<T>> heap;
    private final Deque<ScheduledTick<T>> parked = new ArrayDeque<>();
    private long offset;

    public OffsetScheduledTickQueue(Queue<ScheduledTick<T>> heap) {
        this.heap = heap;
    }

    /** 不参与执行、不参与偏移的保留条目。 */
    public void park(ScheduledTick<T> tick) {
        if (tick != null) {
            parked.addLast(tick);
        }
    }

    int parkedSize() {
        return parked.size();
    }

    /** 溢出时把 Active 条目整体移入 Parked，保持不执行、不丢失。 */
    int parkAllActive() {
        int moved = 0;
        ScheduledTick<T> tick;
        while ((tick = heap.poll()) != null) {
            parked.addLast(tick);
            moved++;
        }
        offset = 0;
        return moved;
    }

    public java.util.List<ScheduledTick<T>> parkedSnapshot() {
        return java.util.List.copyOf(parked);
    }

    public Iterator<ScheduledTick<T>> activeIterator() {
        return heap.stream().map(tick -> withDeadline(tick, offset)).iterator();
    }

    /** Move a bounded prefix while keeping the container's existing position/type reservations. */
    int restoreParked(long worldDeadline, int limit) {
        long localDeadline = Math.subtractExact(worldDeadline, offset);
        int restored = 0;
        while (restored < limit && !parked.isEmpty()) {
            ScheduledTick<T> tick = parked.element();
            ScheduledTick<T> active = new ScheduledTick<>(tick.type(), tick.pos(), localDeadline,
                    tick.priority(), tick.subTickOrder());
            if (!heap.offer(active)) {
                break;
            }
            parked.removeFirst();
            restored++;
        }
        return restored;
    }

    /** 当前已应用的累计偏移。 */
    long offset() {
        return offset;
    }

    /**
     * 绝对目标提交：target 是 wrapper 的累计偏移，不是增量。
     *
     * <p>先预检所有条目的 triggerTick+target 溢出，再单次写 offset；
     * target < offset 视为状态不一致，不静默回退。
     */
    boolean activeEmpty() {
        return heap.isEmpty();
    }

    void resetOffsetIfActiveEmpty() {
        if (heap.isEmpty()) {
            offset = 0;
        }
    }

    void shiftTo(long target) {
        if (target == offset) {
            return;
        }
        if (target < offset) {
            throw new IllegalStateException("offset target would move backwards: "
                    + offset + " -> " + target);
        }
        rebase(target);
    }

    void rebase(long target) {
        for (ScheduledTick<T> tick : heap) {
            if (tick != null) {
                long shifted = Math.addExact(tick.triggerTick(), target);
                if (shifted == Long.MIN_VALUE) {
                    throw new ArithmeticException("scheduled tick overflow");
                }
            }
        }
        offset = target;
    }

    /** 兼容旧调用：按增量推进，内部仍走绝对目标。 */
    void shift(long ticks) {
        shiftTo(Math.addExact(offset, ticks));
    }

    @Override
    public boolean offer(ScheduledTick<T> tick) {
        Objects.requireNonNull(tick);
        return heap.offer(withDeadline(tick, -offset));
    }

    @Override
    public ScheduledTick<T> peek() {
        return withDeadline(heap.peek(), offset);
    }

    @Override
    public ScheduledTick<T> poll() {
        return withDeadline(heap.poll(), offset);
    }

    @Override
    public Iterator<ScheduledTick<T>> iterator() {
        Iterator<ScheduledTick<T>> active = heap.iterator();
        Iterator<ScheduledTick<T>> parkedEntries = parked.iterator();
        return new Iterator<>() {
            private Iterator<ScheduledTick<T>> current = active;
            private Iterator<ScheduledTick<T>> lastReturned;
            private boolean onParked;

            @Override
            public boolean hasNext() {
                if (current.hasNext()) {
                    return true;
                }
                if (!onParked) {
                    onParked = true;
                    current = parkedEntries;
                    return current.hasNext();
                }
                return false;
            }

            @Override
            public ScheduledTick<T> next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                ScheduledTick<T> tick = current.next();
                lastReturned = current;
                return onParked ? tick : withDeadline(tick, offset);
            }

            @Override
            public void remove() {
                if (lastReturned == null) {
                    throw new IllegalStateException();
                }
                lastReturned.remove();
                lastReturned = null;
            }
        };
    }

    @Override
    public int size() {
        return heap.size() + parked.size();
    }

    @Override
    public void clear() {
        heap.clear();
        parked.clear();
        offset = 0;
    }

    private static <T> ScheduledTick<T> withDeadline(ScheduledTick<T> tick, long delta) {
        if (tick == null || delta == 0) {
            return tick;
        }
        return new ScheduledTick<>(tick.type(), tick.pos(),
                Math.addExact(tick.triggerTick(), delta), tick.priority(), tick.subTickOrder());
    }
}
