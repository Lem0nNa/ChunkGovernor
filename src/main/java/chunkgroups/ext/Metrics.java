package chunkgroups.ext;

/** 运行时计数：出问题（mixin 目标变化、计时异常）时能一眼看出来。 */
public final class Metrics {
    public static long randomTickCalls;
    public static long randomTickSkips;
    public static long randomTickExtra;
    /** 真正计入成本（维度/归属都拿到）的方块实体 tick 次数。 */
    public static long blockEntityTicks;
    /** 方块实体 ticker 的 tick() 被调到的次数（不管计量开关），用来判断钩子有没有挂上。 */
    public static long beCalls;
    /** beCalls 里因为计量开关（realEnabled/sampling/meterBe）被跳过、连位置都没取的次数。 */
    public static long beMeterOff;
    /** 钩子生效但归属查不到（区块不在任何组里）的次数。 */
    public static long beNoOwner;
    /** Level.tickBlockEntities 最近一次看到的 ticker 列表长度（≈ 已注册的方块实体 ticker 数）。 */
    public static long beListSize;
    /** 最近一次看到的最大 ticker 列表长度（避免只是某个瞬间为空）。 */
    public static long beListSizeMax;
    /** 计划刻计时钩子包住 consumer 的次数（判断 @ModifyVariable 有没有挂上）。 */
    public static long schedWrapped;
    /** 计划刻计时钩子被实际调到的次数（每条执行掉的计划刻一次）。 */
    public static long schedCalls;
    /** 计划刻计时里真正计入成本（有归属、在采样窗内）的次数。 */
    public static long schedMetered;
    public static long timingErrors;
    public static long lastTimingErrorTick = -1;

    private Metrics() {
    }

    public static void error(long tickNo) {
        timingErrors++;
        lastTimingErrorTick = tickNo;
    }

    public static String summary() {
        return "rtCalls=" + randomTickCalls + " rtSkips=" + randomTickSkips
                + " rtExtra=" + randomTickExtra + " beTicks=" + blockEntityTicks
                + " beCalls=" + beCalls + " beOff=" + beMeterOff + " beNoOwner=" + beNoOwner
                + " beList=" + beListSize + "/" + beListSizeMax
                + " schedWrap=" + schedWrapped
                + " schedCalls=" + schedCalls + " schedMetered=" + schedMetered
                + " timingErrors=" + timingErrors;
    }

    public static void reset() {
        randomTickCalls = 0;
        randomTickSkips = 0;
        randomTickExtra = 0;
        blockEntityTicks = 0;
        beCalls = 0;
        beMeterOff = 0;
        beNoOwner = 0;
        beListSize = 0;
        beListSizeMax = 0;
        schedWrapped = 0;
        schedCalls = 0;
        schedMetered = 0;
        timingErrors = 0;
        lastTimingErrorTick = -1;
    }
}
