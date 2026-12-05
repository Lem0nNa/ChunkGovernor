package chunkgroups.f06;

/** 普通维度事件的原因；FATAL/卸载使用各自原因枚举。 */
public enum TickReason {
    NONE,
    NO_SNAPSHOT,
    STALE_SNAPSHOT,
    STALE_LEVEL,
    STALE_GENERATION,
    OVERFLOW,
    OTHER_RUNTIME
}
