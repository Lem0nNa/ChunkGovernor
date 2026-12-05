package chunkgroups.core;

import chunkgroups.GroupMod;

/**
 * 运行期计数器与“只警告一次”的日志出口。
 *
 * <p>原实现把这些散落在 {@code Groups} 里；拆出来后 mixin / 服务类统一写这里，
 * 字段含义与 {@code /cg diag} 的输出顺序保持不变。
 */
public final class Diag {
    /** 保留字段：当前没有“拒绝计划刻”的路径，恒为 0（/cg diag 仍输出）。 */
    public static long scheduleRejects;
    /** 加速模式额外跑的 tick 遍数。 */
    public static long turboPasses;
    public static long turboSnapshots;
    /** tick 末尾把 holder 钉回 31 的次数。 */
    public static long settleFixes;
    public static long turboTicks;
    /** 守护检查次数（每 checkInterval 一次）。 */
    public static long headTicks;
    public static long tailTicks;
    public static long guardChecks;
    /** 守护累计超支次数。 */
    public static long guardOver;
    /** 守护实际降级次数。 */
    public static long guardMitigations;
    /** 因"已封顶 + 工作量扩张"被 fail-closed 拒绝的准入次数（D-16 的观测点）。 */
    public static long guardCappedUpgrades;
    /** 快速跳闸检查次数 / 紧急降级次数。 */
    public static long emergencyChecks;
    public static long emergencyMitigations;
    /** 写入不可用被拒绝的次数 / 原子替换回退为普通替换的次数。 */
    public static long disabledSaves;
    public static long atomicFallbacks;
    /** 时间轴嫁接：结账次数 / 累计后移 tick / 累计挪动的计划刻条目数。 */
    public static long shiftRuns;
    public static long shiftTicks;
    public static long shiftEntries;

    private static boolean warned;

    private Diag() {
    }

    /** 与旧行为一致：整个进程只打印第一条告警。 */
    public static void warnOnce(String message) {
        if (!warned) {
            warned = true;
            GroupMod.LOG.warn(message);
        }
    }
}
