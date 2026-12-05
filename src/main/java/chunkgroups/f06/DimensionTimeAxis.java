package chunkgroups.f06;

import chunkgroups.core.LevelInstanceId;
import chunkgroups.core.WeakIdentityRegistry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 每个 {@code ServerLevel} 实例的维度时间轴。
 *
 * <p>level 身份使用弱引用表，条目本身不持有 {@code ServerLevel}；sequence 只随
 * 真实 setGameTime 推进，不因 Groups.reload、startAll、reset 重置。FATAL 是锁存状态，
 * 只有新对象才能建立新的 ACTIVE 流。
 *
 * <p>线程约定：服务端主线程。{@link SequenceReservation} 和 commit/updatePublished
 * 是普通字段赋值，不宣称多字段原子事务。
 */
public final class DimensionTimeAxis {
    private final WeakIdentityRegistry<ServerLevel, StreamEntry> entries = new WeakIdentityRegistry<>();
    private final Map<LevelInstanceId, StreamEntry> byId = new HashMap<>();

    /** 取或创建该 level 实例的轴；首次进入 Runtime 时才生成 LevelInstanceId。 */
    public StreamEntry entry(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        StreamEntry entry = entries.get(level);
        if (entry != null) {
            return entry;
        }
        StreamEntry created = new StreamEntry(
                new LevelInstanceId(UUID.randomUUID()), level.dimension());
        StreamEntry raced = entries.getOrCreate(level, () -> created);
        byId.putIfAbsent(raced.levelInstanceId(), raced);
        return raced;
    }

    public StreamEntry existing(ServerLevel level) {
        return level == null ? null : entries.get(level);
    }

    public DimensionStreamState state(ServerLevel level) {
        StreamEntry entry = existing(level);
        return entry == null ? DimensionStreamState.ACTIVE : entry.state();
    }

    /**
     * 预分配下一个 sequence；不写 committed/published。
     *
     * @throws ArithmeticException sequence 溢出
     * @throws IllegalStateException 流不处于 ACTIVE
     */
    public SequenceReservation prepareNext(ServerLevel level, long confirmedGameTime, int serverTick) {
        StreamEntry entry = entry(level);
        if (entry.state() != DimensionStreamState.ACTIVE) {
            throw new IllegalStateException("stream is not ACTIVE: " + entry.state());
        }
        long next = Math.addExact(entry.lastCommittedSequence(), 1L);
        return new SequenceReservation(entry.levelInstanceId(), entry.dimension(),
                entry.lastCommittedSequence(), entry.lastPublishedSequence(),
                next, confirmedGameTime, serverTick);
    }

    /** axis 提交：只更新 committed；P 提交和事件发布由调用方按顺序完成。 */
    public void commit(SequenceReservation reservation) {
        StreamEntry entry = requireEntry(reservation);
        if (entry.state() != DimensionStreamState.ACTIVE) {
            throw new IllegalStateException("stream is not ACTIVE: " + entry.state());
        }
        if (entry.lastCommittedSequence() != reservation.previousCommittedSequence()) {
            throw new IllegalStateException("stale sequence reservation");
        }
        entry.lastCommittedSequence(reservation.nextSequence());
    }

    /** 事件成功发布后推进 published；fatal 只能读取这个值。 */
    public void updatePublished(SequenceReservation reservation) {
        StreamEntry entry = requireEntry(reservation);
        if (entry.lastCommittedSequence() != reservation.nextSequence()) {
            throw new IllegalStateException("published before committed");
        }
        entry.lastPublishedSequence(reservation.nextSequence());
        entry.lastPublishedGameTime(reservation.confirmedGameTime());
    }

    /** 先写 FATAL 再发布 fatal；已 FATAL 或 UNLOADED 返回 false。 */
    public boolean markFatal(ServerLevel level) {
        StreamEntry entry = entry(level);
        if (entry.state() != DimensionStreamState.ACTIVE) {
            return false;
        }
        entry.state(DimensionStreamState.FATAL);
        entry.fatalPublished(false);
        return true;
    }

    /** 同一实例只允许发布一次 fatal；返回 true 表示调用方取得发布权。 */
    public boolean beginFatalPublish(ServerLevel level) {
        StreamEntry entry = entry(level);
        if (entry.state() != DimensionStreamState.FATAL || entry.fatalPublished()) {
            return false;
        }
        entry.fatalPublished(true);
        return true;
    }

    /** 卸载：ACTIVE/FATAL 都转 UNLOADED；已 UNLOADED 返回 false，避免重复卸载事件。 */
    public boolean markUnloaded(ServerLevel level) {
        StreamEntry entry = existing(level);
        if (entry == null || entry.state() == DimensionStreamState.UNLOADED) {
            return false;
        }
        entry.state(DimensionStreamState.UNLOADED);
        byId.remove(entry.levelInstanceId());
        return true;
    }

    public long lastCommittedSequence(ServerLevel level) {
        return entry(level).lastCommittedSequence();
    }

    public long lastPublishedSequence(ServerLevel level) {
        return entry(level).lastPublishedSequence();
    }

    public long lastPublishedGameTime(ServerLevel level) {
        return entry(level).lastPublishedGameTime();
    }

    /** 服务器停止/测试隔离时清空；不应用于 reload/startAll。 */
    public void clear() {
        entries.clear();
        byId.clear();
    }

    private StreamEntry requireEntry(SequenceReservation reservation) {
        StreamEntry entry = byId.get(reservation.levelInstanceId());
        if (entry == null) {
            throw new IllegalStateException("reservation has no stream entry");
        }
        if (!entry.dimension().equals(reservation.dimension())) {
            throw new IllegalStateException("reservation dimension changed");
        }
        return entry;
    }

    /**
     * 一条 level 流的持久诊断字段；不包含 ServerLevel 强引用。
     */
    public static final class StreamEntry {
        private final LevelInstanceId levelInstanceId;
        private final ResourceKey<Level> dimension;
        private DimensionStreamState state = DimensionStreamState.ACTIVE;
        private long lastCommittedSequence;
        private long lastPublishedSequence;
        private long lastPublishedGameTime = -1L;
        private boolean fatalPublished;

        private StreamEntry(LevelInstanceId levelInstanceId, ResourceKey<Level> dimension) {
            this.levelInstanceId = levelInstanceId;
            this.dimension = dimension;
        }

        public LevelInstanceId levelInstanceId() {
            return levelInstanceId;
        }

        public ResourceKey<Level> dimension() {
            return dimension;
        }

        public DimensionStreamState state() {
            return state;
        }

        public long lastCommittedSequence() {
            return lastCommittedSequence;
        }

        public long lastPublishedSequence() {
            return lastPublishedSequence;
        }

        public long lastPublishedGameTime() {
            return lastPublishedGameTime;
        }

        public boolean fatalPublished() {
            return fatalPublished;
        }

        private void state(DimensionStreamState state) {
            this.state = state;
        }

        private void lastCommittedSequence(long value) {
            this.lastCommittedSequence = value;
        }

        private void lastPublishedSequence(long value) {
            this.lastPublishedSequence = value;
        }

        private void lastPublishedGameTime(long value) {
            this.lastPublishedGameTime = value;
        }

        private void fatalPublished(boolean value) {
            this.fatalPublished = value;
        }
    }
}
