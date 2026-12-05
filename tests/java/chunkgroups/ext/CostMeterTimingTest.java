package chunkgroups.ext;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CG-02 回归测试：{@link CostMeter} 的采样时间戳必须和空闲衰减使用同一个时间基准。
 *
 * <p>旧实现里 {@code beginTick()} 先 {@code settle()}（用自增前的 tickNo 写 lastSeen），
 * 再 {@code tickNo++}，最后 {@code decayIdle()} 用自增后的 tickNo 比较。结果每个
 * {@code DECAY_EVERY} 周期的第 5 个采样 tick，刚采过的活跃区块也会被当成空闲衰减。
 *
 * <p>每个测试都使用独立的新 CostMeter，不依赖静态 {@code INSTANCE}，也不调用
 * {@code reset()} 清 tickNo（现有 reset 并不重置 tickNo）。
 */
class CostMeterTimingTest {

    private static final String DIM = "minecraft:overworld";
    private static final long ACTIVE = 0L;
    private static final long IDLE = 1L;
    private static final long WITNESS = 2L;
    private static final long LATE = 3L;

    /** (1-ALPHA)^DECAY_EVERY = 0.85^5；测试锁定既有衰减规则。 */
    private static final double DECAY_PER_CYCLE = Math.pow(0.85, 5);

    /** decayCounter 没有公开访问器；反射只用于验证"非采样不推进"这一条白盒不变量。 */
    private static int decayCounter(CostMeter meter) throws ReflectiveOperationException {
        Field field = CostMeter.class.getDeclaredField("decayCounter");
        field.setAccessible(true);
        return field.getInt(meter);
    }

    @Test
    @DisplayName("持续活跃区块：跨两个采样窗口也不出现周期性下降")
    void activeChunkDoesNotDecayAcrossSamplingWindows() {
        CostMeter meter = new CostMeter();
        int samples = 0;

        for (int tick = 0; tick < 200; tick++) {
            meter.beginTick();
            boolean sampling = meter.samplingThisTick();
            if (sampling) {
                meter.addRandom(DIM, ACTIVE, 1_000);
                samples++;
            }
            meter.endTick();

            if (sampling) {
                assertEquals(1.0, meter.chunkSources(DIM, ACTIVE).totalUs(), 1e-9,
                        "第 " + (tick + 1) + " tick 的活跃区块被错误衰减");
            }
        }

        assertTrue(samples >= 70, "至少覆盖两个采样窗口，实际采样次数 " + samples);
        assertEquals(1.0, meter.chunkSources(DIM, ACTIVE).totalUs(), 1e-9);
    }

    @Test
    @DisplayName("真正空闲区块：仍按 DECAY_FACTOR 衰减，最终可被淘汰")
    void trulyIdleChunkStillDecays() {
        CostMeter meter = new CostMeter();
        meter.beginTick();
        meter.addRandom(DIM, IDLE, 1_000);
        meter.endTick();

        assertEquals(1.0, meter.chunkSources(DIM, IDLE).totalUs(), 1e-9);
        assertTrue(meter.hasSample(DIM, IDLE));

        // 第 5 个采样 tick 触发第一次空闲衰减。
        for (int tick = 2; tick <= 5; tick++) {
            meter.beginTick();
            meter.endTick();
        }
        assertEquals(DECAY_PER_CYCLE, meter.chunkSources(DIM, IDLE).totalUs(), 1e-9,
                "真正空闲的区块必须按 (1-α)^5 衰减");

        for (int tick = 6; tick <= 300; tick++) {
            meter.beginTick();
            meter.endTick();
        }
        assertFalse(meter.hasSample(DIM, IDLE), "多次衰减后过小的 EWMA 应被淘汰");
        assertEquals(0.0, meter.chunkSources(DIM, IDLE).totalUs(), 1e-12);
    }

    @Test
    @DisplayName("活跃与空闲混合：互不影响")
    void activeAndIdleChunksAreIndependent() {
        CostMeter meter = new CostMeter();
        meter.beginTick();
        meter.addRandom(DIM, ACTIVE, 1_000);
        meter.addRandom(DIM, IDLE, 1_000);
        meter.endTick();

        for (int tick = 2; tick <= 300; tick++) {
            meter.beginTick();
            boolean sampling = meter.samplingThisTick();
            if (sampling) {
                meter.addRandom(DIM, ACTIVE, 1_000);
            }
            meter.endTick();

            if (sampling) {
                assertEquals(1.0, meter.chunkSources(DIM, ACTIVE).totalUs(), 1e-9,
                        "持续采样的 A 区块不能下降");
            }
            if (tick == 5) {
                assertTrue(meter.chunkSources(DIM, IDLE).totalUs() < 0.5,
                        "只采样一次的 B 区块必须开始衰减");
            }
        }

        assertEquals(1.0, meter.chunkSources(DIM, ACTIVE).totalUs(), 1e-9);
        assertFalse(meter.hasSample(DIM, IDLE), "空闲 B 区块最终应被淘汰");
    }

    @Test
    @DisplayName("速度上下文改变时可显式失效旧的区块样本")
    void invalidateDropsHistoricalSpeedContext() {
        CostMeter meter = new CostMeter();
        meter.beginTick();
        meter.addRandom(DIM, ACTIVE, 1_000);
        meter.endTick();
        assertTrue(meter.hasSample(DIM, ACTIVE));

        meter.invalidate(DIM, ACTIVE);

        assertFalse(meter.hasSample(DIM, ACTIVE));
        assertEquals(0.0, meter.chunkSources(DIM, ACTIVE).totalUs(), 1e-12);
    }

    @Test
    @DisplayName("迟到计划刻：下一次 beginTick 结算时不能立刻衰减")
    void lateScheduledDataIsNotDecayedAtNextBeginTick() {
        CostMeter meter = new CostMeter();

        meter.beginTick();                 // tick 1
        meter.addScheduled(DIM, WITNESS, 1_000);
        meter.endTick();
        for (int tick = 2; tick <= 4; tick++) {
            meter.beginTick();
            meter.endTick();
        }

        // tick 4 的 endTick 之后才到达；下一次 beginTick（tick 5）的 settle 才能看到它。
        meter.addScheduled(DIM, LATE, 1_000);
        meter.beginTick();                 // tick 5，decayCounter 达到 5

        assertEquals(DECAY_PER_CYCLE, meter.chunkSources(DIM, WITNESS).totalUs(), 1e-9,
                "对照区块必须正常衰减，证明 tick 5 确实执行了 decayIdle");
        assertEquals(1.0, meter.chunkSources(DIM, LATE).totalUs(), 1e-9,
                "迟到数据属于上一结算 tick，不能在 settle 后立刻被当成空闲");
    }

    @Test
    @DisplayName("非采样窗口：不推进衰减，重新采样后继续衰减")
    void decayOnlyAdvancesOnSamplingTicks() throws Exception {
        CostMeter meter = new CostMeter();
        meter.beginTick();                 // tick 1，采样
        meter.addRandom(DIM, IDLE, 1_000);
        meter.endTick();

        for (int tick = 2; tick <= 19; tick++) {
            meter.beginTick();
            meter.endTick();
        }
        assertEquals(4, decayCounter(meter), "19 个采样 tick 应经历 3 次衰减，余 4");
        assertEquals(DECAY_PER_CYCLE * DECAY_PER_CYCLE * DECAY_PER_CYCLE,
                meter.chunkSources(DIM, IDLE).totalUs(), 1e-9,
                "第一个采样窗口内应完成 3 次衰减");

        // tick 20..79 是非采样窗口；只有 60 个真实 tick，不能推进 decayCounter。
        for (int tick = 20; tick <= 79; tick++) {
            meter.beginTick();
            assertFalse(meter.samplingThisTick());
        }
        assertEquals(4, decayCounter(meter), "非采样 tick 不能推进 decayCounter");
        assertEquals(DECAY_PER_CYCLE * DECAY_PER_CYCLE * DECAY_PER_CYCLE,
                meter.chunkSources(DIM, IDLE).totalUs(), 1e-12,
                "非采样 tick 不能执行空闲衰减");

        meter.beginTick();                 // tick 80，重新进入采样窗口
        assertTrue(meter.samplingThisTick());
        assertEquals(0, decayCounter(meter), "第 5 个采样 tick 应触发一次衰减并清零");
        assertEquals(DECAY_PER_CYCLE * DECAY_PER_CYCLE * DECAY_PER_CYCLE * DECAY_PER_CYCLE,
                meter.chunkSources(DIM, IDLE).totalUs(), 1e-9,
                "重新进入采样窗口后衰减应继续推进");
    }
}
