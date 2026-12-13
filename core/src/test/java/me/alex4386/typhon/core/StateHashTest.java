package me.alex4386.typhon.core;

import me.alex4386.typhon.core.plumbing.SiteSurvey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The one deterministic hash: same key, same number; numbers in [0, 1) and spread evenly; streams and axes independent. */
class StateHashTest {
    @Test
    void theSameKeyGivesTheSameNumber() {
        assertEquals(StateHash.unit(7, 1, 2, 3, 4), StateHash.unit(7, 1, 2, 3, 4));
        assertEquals(Double.doubleToLongBits(StateHash.unit(0, 0, 0, 0, 0)), Double.doubleToLongBits(0.0));
    }

    @Test
    void aColumnIsY0AndSiteSurveyDrawsOnIt() {
        assertEquals(StateHash.unit(9, 3, 0, -8, 2), StateHash.unit(9, 3, -8, 2));
        assertEquals(StateHash.unit(9, 3, -8, 2), SiteSurvey.draw(9, 3, -8, 2));
    }

    @Test
    void eachPartOfTheKeyChangesTheNumber() {
        double base = StateHash.unit(1, 2, 3, 4, 5);
        assertNotEquals(base, StateHash.unit(2, 2, 3, 4, 5));
        assertNotEquals(base, StateHash.unit(1, 3, 3, 4, 5));
        assertNotEquals(base, StateHash.unit(1, 2, 4, 4, 5));
        assertNotEquals(base, StateHash.unit(1, 2, 3, 5, 5));
        assertNotEquals(base, StateHash.unit(1, 2, 3, 4, 6));
        // swapping the axes is a different block
        assertNotEquals(StateHash.unit(1, 2, 3, 4, 5), StateHash.unit(1, 4, 3, 2, 5));
        assertNotEquals(StateHash.unit(1, 2, 3, 4, 5), StateHash.unit(1, 3, 2, 4, 5));
    }

    @Test
    void numbersAreInTheUnitIntervalAndEven() {
        int bins = 16, n = 64_000;
        int[] count = new int[bins];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            double u = StateHash.unit(12345, i % 40, i / 1600, (i / 40) % 40, 7);
            assertTrue(u >= 0 && u < 1, "out of [0, 1): " + u);
            count[(int) (u * bins)]++;
            sum += u;
        }
        assertEquals(0.5, sum / n, 0.01);
        // chi-square over 16 bins, 15 degrees of freedom: 37.7 is the 0.1 % point
        double expected = (double) n / bins, chi = 0;
        for (int c : count) chi += (c - expected) * (c - expected) / expected;
        assertTrue(chi < 37.7, "uneven: chi-square " + chi);
    }
}
