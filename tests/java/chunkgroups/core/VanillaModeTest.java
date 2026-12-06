package chunkgroups.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VanillaModeTest {
    @Test
    void throttleRoundsDownWithoutIncreasingGroupSpeed() {
        int[] expected = {0, 0, 0, 25, 50, 75, 75, 100, 100};
        int[] input = {0, 1, 24, 25, 74, 75, 99, 100, 500};
        for (int i = 0; i < input.length; i++) {
            assertEquals(expected[i], Teams.normalizeSpeedForMode(input[i], Teams.VanillaMode.THROTTLE));
        }
        assertEquals(0, Teams.normalizeSpeedForMode(0, Teams.VanillaMode.STRICT));
        assertEquals(100, Teams.normalizeSpeedForMode(25, Teams.VanillaMode.STRICT));
    }
}
