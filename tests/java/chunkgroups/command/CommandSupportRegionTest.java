package chunkgroups.command;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CG-01 回归测试：面积/体积守卫与矩形遍历的 int 边界。
 *
 * <p>这组测试不构造 {@code CommandSourceStack}，只验证守卫背后的纯计算：
 * 只要"是否超限"的判断本身不会溢出，命令层就不可能把巨大区域误放行。
 */
class CommandSupportRegionTest {

    @Test
    @DisplayName("跨度：int 两端之间是 2^32，而不是负数")
    void spanAcrossFullIntRange() {
        assertEquals(4294967296L, CommandSupport.span(Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertEquals(2L, CommandSupport.span(10, 11));
        assertEquals(1L, CommandSupport.span(-7, -7));
    }

    @Test
    @DisplayName("面积：普通值正确，溢出时饱和而不是变成 0")
    void areaSaturates() {
        assertEquals(1L, CommandSupport.area(0, 0, 0, 0));
        assertEquals(4L, CommandSupport.area(0, 0, 1, 1));
        assertEquals(Long.MAX_VALUE,
                CommandSupport.area(Integer.MIN_VALUE, Integer.MIN_VALUE,
                        Integer.MAX_VALUE, Integer.MAX_VALUE),
                "两边都是 2^32 时乘积是 2^64，long 也装不下，必须饱和");
        assertEquals(4294967296L,
                CommandSupport.area(0, 0, 65535, 65535),
                "2^32 能装进 long，就必须返回真实值；旧 int 乘法会截断成 0，这条测试锁住差异");
    }

    @Test
    @DisplayName("体积：三维溢出同样饱和")
    void volumeSaturates() {
        assertEquals(8L, CommandSupport.volume(0, 0, 0, 1, 1, 1));
        assertEquals(Long.MAX_VALUE,
                CommandSupport.volume(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                        Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    @DisplayName("面积守卫：4096 放行，4097 拒绝，极大值也拒绝")
    void areaLimitIsExactAndSurvivesOverflow() {
        assertNull(CommandSupport.areaError(0, 0, 63, 63), "64×64=4096 正好在上限内");
        assertTrue(CommandSupport.areaError(0, 0, 4096, 0).contains("4097"),
                "4097 必须被拒绝，并且提示真实值");
        String overflow = CommandSupport.areaError(
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertTrue(overflow.contains("单次上限 4096"),
                "跨整个 int 范围也必须落在同一个上限提示上，实际：" + overflow);
        assertFalse(overflow.contains("9223372036854775807"),
                "饱和值不是精确面积，不能把它印成精确数字，实际：" + overflow);
    }

    @Test
    @DisplayName("体积守卫：1,000,000 放行，1,000,001 拒绝，三维溢出也拒绝")
    void volumeLimitIsExactAndSurvivesOverflow() {
        assertNull(CommandSupport.volumeError(0, 0, 0, 99, 99, 99), "100³=1,000,000 正好在上限内");
        assertTrue(CommandSupport.volumeError(0, 0, 0, 1000000, 0, 0).contains("1000001"),
                "1,000,001 必须被拒绝，并且提示真实值");
        String overflow = CommandSupport.volumeError(
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertTrue(overflow.contains("单次上限 1000000"),
                "三维溢出也必须落在同一个上限提示上，实际：" + overflow);
        assertFalse(overflow.contains("9223372036854775807"),
                "饱和值不是精确体积，不能把它印成精确数字，实际：" + overflow);
    }

    @Test
    @DisplayName("矩形遍历：贴住 Integer.MAX_VALUE 的右边界只走有限步，不回绕")
    void forEachChunkDoesNotWrapAtIntMax() {
        List<String> seen = new ArrayList<>();
        CommandSupport.forEachChunk(Integer.MAX_VALUE - 2, Integer.MAX_VALUE - 1,
                Integer.MAX_VALUE, Integer.MAX_VALUE,
                (x, z) -> seen.add(x + "," + z));

        assertEquals(6, seen.size(), "3×2 的矩形只能访问 6 格；int 回绕会让循环永不结束");
        assertTrue(seen.contains(Integer.MAX_VALUE + "," + Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE - 2 + "," + (Integer.MAX_VALUE - 1), seen.get(0),
                "遍历顺序必须保持 x 外层、z 内层，与旧实现一致");
    }

    @Test
    @DisplayName("矩形遍历：参数反向时按 min/max 归一，结果相同")
    void forEachChunkNormalizesReversedArguments() {
        List<String> seen = new ArrayList<>();
        CommandSupport.forEachChunk(Integer.MAX_VALUE, Integer.MAX_VALUE,
                Integer.MAX_VALUE - 2, Integer.MAX_VALUE - 1,
                (x, z) -> seen.add(x + "," + z));
        assertEquals(6, seen.size());
    }

    @Test
    @DisplayName("长方体遍历：三个轴都贴住 Integer.MAX_VALUE 时仍然有限")
    void forEachBlockDoesNotWrapAtIntMax() {
        List<String> seen = new ArrayList<>();
        CommandSupport.forEachBlock(Integer.MAX_VALUE - 2, Integer.MAX_VALUE - 1, Integer.MAX_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                (x, y, z) -> seen.add(x + "," + y + "," + z));

        assertEquals(6, seen.size(), "3×2×1 的长方体应访问 6 格；int 回绕会让循环永不结束");
        assertTrue(seen.contains(Integer.MAX_VALUE + "," + Integer.MAX_VALUE + "," + Integer.MAX_VALUE));
    }
}
