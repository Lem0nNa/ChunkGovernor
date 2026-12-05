package chunkgroups.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Cooldown} 回归测试（对应 1.1.0 的“静默型修复”第 3 处）。
 *
 * <p>背景：{@code /cg menu} 的按钮可连点，所以 {@code Menu.allowPrint} 有 4 tick 冷却表
 * {@code Map<UUID, Long>}。原实现的清理是
 * {@code LAST_PRINT.values().removeIf(t -> now - t >= 4)}——<b>条件写对了，但时机错了</b>：
 * 它只在 {@code size() > 128} 那一刻执行一次，之后如果玩家都停在 128 以内，就再也不清理；
 * 而进过服的 UUID 只增不减，于是“上限 128”实际拦不住，表会随开服时长线性增长。
 *
 * <p>更隐蔽的点：清理只能删“已经出了窗口”的条目。如果把冷却中的也删了，
 * 连点保护就形同虚设——两个 bug 都无声无息，只体现在内存曲线上。
 */
class CooldownTest {

    static {
        chunkgroups.TestBootstrap.ensure();
    }

    private static final int WINDOW = 4;
    private static final int MAX = 8;

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void forcedRefreshRetainsCoolingPlayersAndTrimsExpiredEntries() {
        Map<UUID, Long> table = new HashMap<>();
        table.put(id("expired"), 0L);
        Cooldown.touch(table, id("cooling"), 99, 20, 3);
        Cooldown.touch(table, id("forced"), 100, 20, 2);
        assertEquals(Map.of(id("cooling"), 99L, id("forced"), 100L), table);
        assertFalse(Cooldown.allow(table, id("forced"), 101, 20, 2));
    }

    @Test
    @DisplayName("窗口内第二次被拒，窗口外放行")
    void windowBlocks() {
        Map<UUID, Long> table = new HashMap<>();
        UUID player = id("alice");

        assertTrue(Cooldown.allow(table, player, 100, WINDOW, MAX));
        assertFalse(Cooldown.allow(table, player, 101, WINDOW, MAX));
        assertFalse(Cooldown.allow(table, player, 103, WINDOW, MAX));
        assertTrue(Cooldown.allow(table, player, 104, WINDOW, MAX), "满 4 tick 必须放行");
    }

    @Test
    @DisplayName("不同玩家互不影响")
    void playersAreIndependent() {
        Map<UUID, Long> table = new HashMap<>();
        assertTrue(Cooldown.allow(table, id("a"), 100, WINDOW, MAX));
        assertTrue(Cooldown.allow(table, id("b"), 100, WINDOW, MAX));
        assertFalse(Cooldown.allow(table, id("a"), 101, WINDOW, MAX));
    }

    @Test
    @DisplayName("超限时清理：过期条目删掉、冷却中的保留、表回落到上限内")
    void trimsStaleOnly() {
        Map<UUID, Long> table = new HashMap<>();
        long now = 10_000;

        // 12 个“早就过了窗口”的旧玩家（真实场景里是换号/退服再进的人）
        for (int i = 0; i < 12; i++) {
            table.put(id("stale-" + i), now - 100);
        }
        // 3 个正在冷却中的玩家：它们的记录一个都不许被清
        for (int i = 0; i < 3; i++) {
            table.put(id("fresh-" + i), now - 1);
        }
        assertEquals(15, table.size());

        assertTrue(Cooldown.allow(table, id("newcomer"), now, WINDOW, MAX));

        assertTrue(table.size() <= MAX + 1, "清理后必须回落到上限附近，实际 " + table.size());
        for (int i = 0; i < 3; i++) {
            assertTrue(table.containsKey(id("fresh-" + i)),
                    "冷却中的记录被清掉 = 连点保护失效");
        }
        for (int i = 0; i < 12; i++) {
            assertFalse(table.containsKey(id("stale-" + i)), "过期记录必须被清掉");
        }
        assertTrue(table.containsKey(id("newcomer")));
    }

    @Test
    @DisplayName("全部还在窗口内时，一条都不清理")
    void keepWhenStillCooling() {
        Map<UUID, Long> table = new HashMap<>();
        table.put(id("old"), 9_500L);
        assertEquals(0, Cooldown.trim(table, 10_000, 1_000), "还没出窗口就不能清");
        assertEquals(1, table.size());
    }
}
