package chunkgroups.core;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * “同一玩家在 N tick 内只打印一次”的冷却表，带容量上限。
 *
 * <p>从 {@code Menu.allowPrint} 抽出来的原因：
 * <ul>
 *   <li>1.1.0 修的是“表只增不减”的内存泄漏（进过服的 UUID 永远留着），但那段逻辑挂在
 *       {@code CommandSourceStack} 上，单测很难构造——抽成静态方法后只用 UUID 就能测；</li>
 *   <li>裁剪规则有个容易写错的点：只能清“已经过了窗口”的记录，<b>冷却中的必须保留</b>，
 *       否则连点保护会被自己的清理逻辑破坏。</li>
 * </ul>
 */
public final class Cooldown {
    private Cooldown() {
    }

    /**
     * 记录一次打印并判断是否放行。
     *
     * @param last        上次打印时刻表（会就地修改）
     * @param id          玩家身份
     * @param now         当前 tick
     * @param windowTicks 冷却窗口（tick）
     * @param maxTracked  表容量上限；超过时清理已过期记录
     * @return true = 放行（已记录本次），false = 冷却中
     */
    public static boolean allow(Map<UUID, Long> last, UUID id, long now,
                                int windowTicks, int maxTracked) {
        Long prev = last.get(id);
        if (prev != null && now - prev < windowTicks) {
            return false;
        }
        last.put(id, now);
        if (last.size() > maxTracked) {
            trim(last, now, windowTicks);
        }
        return true;
    }

    /** 强制刷新时间戳（绕过冷却判断），并在超限时按正常冷却窗口裁剪过期项。 */
    public static void touch(Map<UUID, Long> last, UUID id, long now,
                             int windowTicks, int maxTracked) {
        last.put(id, now);
        if (last.size() > maxTracked) {
            trim(last, now, windowTicks);
        }
    }

    /** 只清“窗口已过”的条目；返回被清掉的数量（便于统计/日志）。 */
    static int trim(Map<UUID, Long> last, long now, int windowTicks) {
        int removed = 0;
        Iterator<Map.Entry<UUID, Long>> it = last.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> e = it.next();
            if (now - e.getValue() >= windowTicks) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }
}
