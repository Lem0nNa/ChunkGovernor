package chunkgroups.command;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * CG-01 回归测试：{@link ChunkOps#area} 这个"预算/提示用的辅助面积"必须在 int 边界上饱和，
 * 而不是溢出成 0 或 4。
 *
 * <p><b>它测的不是 {@code areaOk} 守卫。</b>两者职责不同：
 * <ul>
 *   <li>{@code CommandSupport.areaOk} 是命令入口的实际守卫，用 long 计算并与 4096 比较；
 *       它的边界行为由 {@link CommandSupportRegionTest} 覆盖。</li>
 *   <li>{@code ChunkOps.area} 是守卫通过之后、用来算"本次要加多少格"的辅助值；
 *       它保持 int 返回值是为了不改调用方签名，但内部先按 long 算再饱和。</li>
 * </ul>
 *
 * <p>旧实现的 int 运算有两个典型坏值：
 * <ul>
 *   <li>{@code x1=0,x2=65535}：每边 65536，乘积 2^32，int 截断后正好是 <b>0</b>；</li>
 *   <li>{@code x1=Integer.MIN_VALUE,x2=Integer.MAX_VALUE}：{@code x2-x1} 先溢出成 -1，
 *       {@code abs} 后每边只有 2，乘积是 <b>4</b>。</li>
 * </ul>
 * 需要同时说明：{@code 65536²} 时旧 {@code areaOk} 的 long 乘法是 {@code 2^32}，
 * 仍然大于 4096，会被守卫拒绝；真正让旧守卫放行的是"两边都跨满 int 范围"时
 * {@code 2^32 × 2^32 = 2^64} 在**未饱和的 long** 上溢出成 0（F01 已把守卫改成饱和
 * long，今天同一输入会被拒绝）。因此本测试只锁定辅助值的饱和，
 * 不能拿来证明 {@code areaOk} 的行为——这正是旧注释混淆的地方。
 *
 * <p>修复后此方法在超出 {@code Integer.MAX_VALUE} 时返回 {@code Integer.MAX_VALUE}，
 * 保证预算、日志、提示都不会把"巨大区域"误读成"很小区域"。
 */
class ChunkOpsAreaTest {

    @Test
    @DisplayName("普通矩形：闭区间，两端都算")
    void countsBothEnds() {
        assertEquals(1, ChunkOps.area(0, 0, 0, 0));
        assertEquals(4, ChunkOps.area(0, 0, 1, 1));
        assertEquals(6, ChunkOps.area(-1, 0, 1, 1));
        // 参数顺序无关
        assertEquals(6, ChunkOps.area(1, 1, -1, 0));
    }

    @Test
    @DisplayName("65536 × 65536：int 乘积是 0，必须饱和为 Integer.MAX_VALUE")
    void saturatesAtIntMultiplicationOverflow() {
        assertEquals(Integer.MAX_VALUE, ChunkOps.area(0, 0, 65535, 65535),
                "2^32 在 int 上截断成 0，预算/提示会把巨大区域读成 0 区块");
    }

    @Test
    @DisplayName("跨越整个 int 范围：差值是 2^32，必须饱和而不是 4")
    void saturatesAcrossFullIntRange() {
        assertEquals(Integer.MAX_VALUE,
                ChunkOps.area(Integer.MIN_VALUE, Integer.MIN_VALUE,
                        Integer.MAX_VALUE, Integer.MAX_VALUE),
                "x2-x1 在 int 上溢出成 -1，abs 后面积退化成 4");
    }

    @Test
    @DisplayName("单边极宽、另一边极窄：乘积超出 int 也必须饱和")
    void saturatesOnOneWideSide() {
        // 2^32 × 1 = 2^32，int 截断为 0
        assertEquals(Integer.MAX_VALUE,
                ChunkOps.area(Integer.MIN_VALUE, 0, Integer.MAX_VALUE, 0));
    }
}
