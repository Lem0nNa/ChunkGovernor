package chunkgroups.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * {@link DimIds} 回归测试（对应 1.1.0 的“静默型修复”第 1 处）。
 *
 * <p>背景：{@code level.dimension().identifier().toString()} 每次调用都新建 String。
 * 下游 {@code CostMeter} / {@code ExtRuntime} 用 {@code ==} 比维度 id 做缓存 key，
 * 于是缓存<b>永远不命中</b>——功能看起来正常（结果对），只是每 tick 白跑几千次分配。
 * 这种 bug 不会抛异常，只会在 profiler 里表现为“缓存没效果”，所以必须有测试钉住
 * “同一个 key 拿到的必须是同一个 String 实例（intern 过）”这条不变量。
 */
class DimIdsTest {

    static {
        chunkgroups.TestBootstrap.ensure();
    }

    @Test
    @DisplayName("同一 key 第二次取值：不重算、返回同一实例")
    void cachesByIdentity() {
        int[] calls = {0};
        // 每次都 new String(...)：模拟真实实现里“每次调用都新建字符串”的行为
        DimIds<Object> ids = new DimIds<>(key -> {
            calls[0]++;
            return new String("minecraft:overworld");
        });
        Object level = new Object();

        String first = ids.of(level);
        String second = ids.of(level);

        assertEquals(1, calls[0], "第二次必须命中缓存");
        assertSame(first, second, "同一维度必须返回同一个 String 实例");
    }

    @Test
    @DisplayName("不同 key 同一维度：仍要命中 intern，保证下游 == 成立")
    void internsAcrossKeys() {
        DimIds<Object> ids = new DimIds<>(key -> new String("minecraft:the_nether"));
        Object levelA = new Object();
        Object levelB = new Object();

        String a = ids.of(levelA);
        String b = ids.of(levelB);
        assertNotNull(a);
        assertEquals(a, b);
        assertSame(a, b, "intern 之后不同来源的同一维度 id 必须同实例");
        assertSame("minecraft:the_nether", a, "必须与常量池里的字面量同实例（== 才能命中）");
    }

    @Test
    @DisplayName("clear 后重新计算")
    void clearResets() {
        int[] calls = {0};
        DimIds<Object> ids = new DimIds<>(key -> {
            calls[0]++;
            return new String("minecraft:overworld");
        });
        Object level = new Object();
        ids.of(level);
        assertEquals(1, ids.size());

        ids.clear();
        assertEquals(0, ids.size());
        ids.of(level);
        assertEquals(2, calls[0], "clear 之后必须重新解析一次");
    }

    @Test
    @DisplayName("remove 移除单个维度键后重新计算")
    void removeSingleKey() {
        int[] calls = {0};
        DimIds<Object> ids = new DimIds<>(key -> {
            calls[0]++;
            return new String("minecraft:overworld");
        });
        Object level = new Object();
        ids.of(level);
        assertEquals(1, ids.size());

        ids.remove(null);
        assertEquals(1, ids.size());
        ids.remove(level);
        assertEquals(0, ids.size());

        ids.of(level);
        assertEquals(2, calls[0], "remove 之后应重新解析");
    }

    @Test
    @DisplayName("null 维度对象不抛异常")
    void nullKey() {
        DimIds<Object> ids = new DimIds<>(key -> new String("minecraft:overworld"));
        assertNull(ids.of(null));
        assertEquals(0, ids.size());
    }
}
