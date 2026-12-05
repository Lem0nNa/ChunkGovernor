package chunkgroups.execution.minecraft;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.LongPredicate;

/** 记录引擎已确认的 RUN 票。引擎异常由执行器转换为失败结果。 */
final class RunTicketLedger {
    private final Set<Long> running = new LinkedHashSet<>();
    private final Set<Long> pending = new LinkedHashSet<>();
    private final Set<Long> runningView = Collections.unmodifiableSet(running);

    Set<Long> running() {
        return runningView;
    }

    boolean needsRun(long key) {
        return !running.contains(key) || pending.contains(key);
    }

    void run(long key, LongPredicate add) {
        if (add.test(key)) {
            running.add(key);
            pending.remove(key);
        }
    }

    void release(long key, LongPredicate remove) {
        if (remove.test(key)) {
            running.remove(key);
            pending.remove(key);
        } else {
            pending.add(key);
        }
    }

    void retryReleases(LongPredicate remove) {
        var releases = pending.iterator();
        while (releases.hasNext()) {
            long key = releases.next();
            if (remove.test(key)) {
                running.remove(key);
                releases.remove();
            }
        }
    }
}
