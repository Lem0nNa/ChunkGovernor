package chunkgroups.execution.minecraft;

import chunkgroups.logic.DutyMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DutyPhasePlannerTest {
    @Test
    void equalHalfSpeedGroupsDoNotOverlap() {
        double[] load = new double[DutyMath.DUTY];
        for (int tick = 0; tick < load.length; tick++) {
            load[tick] = tick % 2 == 0 ? 20_000_000 : 0;
        }
        assertEquals(1, DutyPhasePlanner.choosePhase(load, 10, 0, 20_000_000));
    }

    @Test
    void quarterSpeedUsesTheLeastExpensiveSlot() {
        double[] load = new double[DutyMath.DUTY];
        for (int tick = 0; tick < load.length; tick++) {
            load[tick] = switch (tick % 4) {
                case 0 -> 35_000_000;
                case 1 -> 25_000_000;
                case 2 -> 15_000_000;
                default -> 10_000_000;
            };
        }
        int phase = DutyPhasePlanner.choosePhase(load, 5, 0, 25_000_000);
        assertEquals(1, phase);
        assertTrue(DutyMath.gates(phase, 5));
        assertEquals(phase, DutyPhasePlanner.choosePhase(load, 5, phase, 25_000_000));
    }
}
