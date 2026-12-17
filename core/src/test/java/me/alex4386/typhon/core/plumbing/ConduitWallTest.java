package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The walls of a conduit cool back while it rests: a restart after a long repose loses heat as a fresh wall does. */
class ConduitWallTest {
    private static final double DAY = 86400, YEAR = 365.25 * DAY;

    private static final class Fixed implements MagmaFeed {
        final Magma magma = Plumbing.defaultSupply();

        @Override public Magma magma() { return magma; }
        @Override public double overpressurePa() { return 1e7; }
        @Override public void overpressurePa(double pa) {}
        @Override public double capacityM3PerPa() { return 1; }
        @Override public double inflowM3PerS() { return 0; }
        @Override public double conduitLengthM() { return 3000; }
        @Override public double conduitRadiusM() { return 1; }
        @Override public double meanCrustDensityKgPerM3() { return 2700; }
        @Override public boolean open() { return true; }
        @Override public void withdraw(double m3, VentOutput out) {}
    }

    private static ConduitState conduit() {
        ConduitState c = new ConduitState("v", 0, 63, 0, ConduitState.SOURCE, new Fixed(), new ConduitConfig());
        c.lengthM = 3000;
        c.radiusM = 1;
        c.wallC = 200;
        return c;
    }

    @Test
    void aRestartAfterYearsOfReposeLosesHeatAsAFreshWall() {
        ConduitState c = conduit();
        c.heated(30 * DAY, 0, false);
        double hot = c.wallLossWPerM2();
        c.rested(50 * YEAR);
        c.heated(600, 0, false);
        double restart = c.wallLossWPerM2(), fresh = c.wallLossWPerM2(600), held = c.wallLossWPerM2(30 * DAY + 600);
        assertEquals(fresh, restart, 0.01 * fresh, "50 years of rest after 30 days of flow leave the walls nearly cold");
        assertTrue(restart > 3 * held, "the restart loses more than walls that stayed hot: " + restart + " W/m² against " + held);
        assertTrue(restart > hot, "and more than at the end of the earlier flow");
    }

    @Test
    void aRestartWithNoRestLosesHeatAsTheFlowGoingOn() {
        ConduitState c = conduit();
        c.heated(30 * DAY, 0, false);
        c.rested(0);
        c.heated(600, 0, false);
        assertEquals(c.wallLossWPerM2(30 * DAY + 600), c.wallLossWPerM2(), 1e-9 * c.wallLossWPerM2());
    }

    @Test
    void aShortRestLeavesTheWallsWarm() {
        ConduitState c = conduit();
        c.heated(30 * DAY, 0, false);
        c.rested(DAY);
        c.heated(DAY, 0, false);
        double restart = c.wallLossWPerM2();
        assertTrue(restart < c.wallLossWPerM2(DAY), "a day's rest after a month's flow keeps part of the heat");
        assertTrue(restart > c.wallLossWPerM2(31 * DAY), "but the wall has cooled some");
    }

    @Test
    void theConduitsAgeOnlyGrowsWhenItsWallHistoryIsLumped() {
        // flow 1000 s, rest 10 000 s, flow 50 s, stop: the walls' lumped history drops time, the age does not
        ConduitState c = conduit();
        double last = c.ageS();
        double[][] steps = {{1000, 0}, {0, 10_000}, {50, 0}, {0, 100}};
        for (double[] step : steps) {
            c.aged(step[0] + step[1]);
            if (step[0] > 0) c.heated(step[0], 0, false);
            else c.rested(step[1]);
            assertTrue(c.ageS() >= last, "the age goes back: " + c.ageS() + " after " + last);
            last = c.ageS();
        }
        assertEquals(1000 + 10_000 + 50 + 100, c.ageS(), 1e-9);
    }

    @Test
    void aFissureWallCoolsBackToo() {
        ConduitState c = conduit();
        c.segments.add(new Segment(2, 0.5, 40, 300, 1));
        Segment s = c.segments.get(0);
        c.heated(30 * DAY, 0, false);
        c.rested(50 * YEAR);
        c.heated(600, 0, false);
        double fresh = c.planeWallLossWPerM2(s, 600);
        assertEquals(fresh, c.planeWallLossWPerM2(s), 0.01 * fresh);
        // the plane wall's exact superposition, k ΔT / √(π κ) (1/√t − 1/√(t + rest) + 1/√(t + rest + flow))
        double exact = fresh * (1 - Math.sqrt(600 / (600 + 50 * YEAR)) + Math.sqrt(600 / (600 + 50 * YEAR + 30 * DAY)));
        assertEquals(exact, c.planeWallLossWPerM2(s), 1e-9 * exact);
    }
}
