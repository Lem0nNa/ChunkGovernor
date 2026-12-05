package chunkgroups.f06;

/**
 * 单个 {@code ServerLevel} 实例的维度时间流状态。
 *
 * <p>ACTIVE 才允许消耗 sequence 和发布普通事件；FATAL 是锁存状态，不会因
 * reload/startAll/reset 回到 ACTIVE；UNLOADED 后旧实例不能再确认。
 */
public enum DimensionStreamState {
    ACTIVE,
    FATAL,
    UNLOADED
}
