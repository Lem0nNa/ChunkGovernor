package chunkgroups.f06;

import chunkgroups.GroupMod;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * F06 同步事件总线。
 *
 * <p>监听器按注册顺序发布；单个监听器抛 RuntimeException 只记录，不打断其余监听器，
 * 也不回滚已完成的 axis/P 提交。Error 不捕获，按 JVM 级异常处理。
 */
public final class DimensionTickBus {
    private static final List<Consumer<DimensionTickConfirmed>> CONFIRMED = new CopyOnWriteArrayList<>();
    private static final List<Consumer<DimensionStreamFatal>> FATAL = new CopyOnWriteArrayList<>();
    private static final List<Consumer<F06DimensionLevelUnloaded>> UNLOADED = new CopyOnWriteArrayList<>();
    private static final List<Consumer<F06RuntimeStarted>> RUNTIME_STARTED = new CopyOnWriteArrayList<>();
    private static final List<Consumer<F06RuntimeStopped>> RUNTIME_STOPPED = new CopyOnWriteArrayList<>();

    private DimensionTickBus() {
    }

    public static void subscribeConfirmed(Consumer<DimensionTickConfirmed> listener) {
        CONFIRMED.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void subscribeFatal(Consumer<DimensionStreamFatal> listener) {
        FATAL.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void subscribeUnloaded(Consumer<F06DimensionLevelUnloaded> listener) {
        UNLOADED.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void onRuntimeStarted(Consumer<F06RuntimeStarted> listener) {
        RUNTIME_STARTED.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void onRuntimeStopped(Consumer<F06RuntimeStopped> listener) {
        RUNTIME_STOPPED.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void publish(DimensionTickConfirmed event) {
        dispatch(CONFIRMED, event, "confirmed");
    }

    public static void publishFatal(DimensionStreamFatal event) {
        dispatch(FATAL, event, "fatal");
    }

    public static void publishUnloaded(F06DimensionLevelUnloaded event) {
        dispatch(UNLOADED, event, "unloaded");
    }

    public static void publishRuntimeStarted(F06RuntimeStarted event) {
        dispatch(RUNTIME_STARTED, event, "runtime-started");
    }

    public static void publishRuntimeStopped(F06RuntimeStopped event) {
        dispatch(RUNTIME_STOPPED, event, "runtime-stopped");
    }

    /** 测试隔离；生产不在 reload/startAll 中调用。 */
    public static void clearListeners() {
        CONFIRMED.clear();
        FATAL.clear();
        UNLOADED.clear();
        RUNTIME_STARTED.clear();
        RUNTIME_STOPPED.clear();
    }

    private static <T> void dispatch(List<Consumer<T>> listeners, T event, String channel) {
        for (Consumer<T> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException failure) {
                GroupMod.LOG.error("F06 {} listener failed", channel, failure);
            }
        }
    }
}
