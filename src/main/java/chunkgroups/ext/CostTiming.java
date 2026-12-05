package chunkgroups.ext;

/** 计时用的静态字段：避免每次 tick 分配对象。单线程（server thread）访问。 */
public final class CostTiming {
    public static long randomStart;

    private CostTiming() {
    }
}
