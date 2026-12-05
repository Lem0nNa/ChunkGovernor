package chunkgroups.logic;

/** 可从世界状态重建的瞬时字段，禁止写入组配置或撤销快照。 */
public final class GroupRuntimeState {
    /** 整组 RUN 票已应用（全组 31）。 */
    public boolean active;
    public int dutyCounter;
    public int dutyPhase;
    /** Smoothed nanoseconds measured on an open duty tick. */
    public double dutyTickNanos;
    /** 门控欠下的局部时间 tick 数；正常停机时与每容器结算进度一起持久化。 */
    public long pendingShift;
    /** PAUSED 的“持有”：区块仍在 31，但 100% 门控（结构上不会出现 32）。 */
    public boolean holding;
    /** 上次被守卫降级的原因（玩家面板显示）；空 = 没被降过。 */
    public String lastGuardReason;
    public long lastGuardTick = -1;
    public long lastDeniedTick = -10_000;
    /** 登录救援：在此之前强制当作“有人在附近”（tick 时间）。 */
    public long forceNearUntil = -1;
}
