package chunkgroups.execution.minecraft;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 计划刻提交记录。不是持久化账本：只解决同一进程内的重复提交与完成确认。
 *
 * <p>跨卸载/崩溃不保证 exactly-once；重载由 Mixin/持久化层另行标记
 * RECOVERY_UNCERTAIN。
 */
public final class OfferRegistry {

    public enum State {
        PENDING,
        INSERTED,
        EXECUTED,
        PARKED,
        CANCELLED,
        FAILED,
        UNCERTAIN,
        RECOVERY_UNCERTAIN
    }

    private static final int TOMBSTONE_LIMIT = 4096;

    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final Map<Long, State> states = new HashMap<>();
    private final Deque<Long> completed = new ArrayDeque<>();

    public long create() {
        long id = SEQUENCE.incrementAndGet();
        states.put(id, State.PENDING);
        return id;
    }

    public State state(long id) {
        return states.get(id);
    }

    public void inserted(long id) {
        transitions(id, State.INSERTED);
    }

    public void executed(long id) {
        transitions(id, State.EXECUTED);
        remember(id);
    }

    public void parked(long id) {
        transitions(id, State.PARKED);
        remember(id);
    }

    public void cancelled(long id) {
        transitions(id, State.CANCELLED);
        remember(id);
    }

    public void failed(long id) {
        transitions(id, State.FAILED);
        remember(id);
    }

    public void uncertain(long id) {
        transitions(id, State.UNCERTAIN);
    }

    public boolean isCompleted(long id) {
        State state = states.get(id);
        return state == State.EXECUTED || state == State.CANCELLED || state == State.PARKED;
    }

    public void clear() {
        states.clear();
        completed.clear();
    }

    public int size() {
        return states.size();
    }

    private void transitions(long id, State next) {
        State current = states.get(id);
        if (current == null) {
            return;
        }
        if (current == State.EXECUTED || current == State.CANCELLED || current == State.PARKED) {
            return;
        }
        states.put(id, next);
    }

    private void remember(long id) {
        completed.addLast(id);
        while (completed.size() > TOMBSTONE_LIMIT) {
            Long old = completed.removeFirst();
            if (old != null && states.get(old) != State.UNCERTAIN) {
                states.remove(old);
            }
        }
    }
}
