package chunkgroups.execution.minecraft;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

import java.util.PriorityQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TurboServiceTest {
    @Test
    void rebasingAfterExtraRoundsKeepsRemainingDelayAndPriority() {
        var queue = new OffsetScheduledTickQueue<String>(new PriorityQueue<>(ScheduledTick.DRAIN_ORDER));
        queue.offer(new ScheduledTick<>("repeater", BlockPos.ZERO, 106, TickPriority.HIGH, 7));
        queue.rebase(-4);
        var next = queue.element();
        assertEquals(102, next.triggerTick());
        assertEquals(TickPriority.HIGH, next.priority());
        assertEquals(7, next.subTickOrder());
    }
}
