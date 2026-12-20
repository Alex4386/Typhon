package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A fountain through lava standing over its vent (Wilson, Parfitt &amp; Head 1995, {@link FountainPond}): their Tables 2
 * (pipe) and 3 (fissure, per metre) with their inputs, T 1400 K, water gas, ρ_l 2600 kg/m³, P_a 0.1 MPa. The surface
 * speed is the no-pond fountain height of the same table, u_a = √(2 g H₀).
 */
class FountainPondTest {
    static final double RT = 8.3145 * 1400 / 0.018;

    static double height(double massKgPerS, double gasWt, double noPondM, double pondM, double slotLengthM) {
        double ua = Math.sqrt(2 * Magma.GRAVITY * noPondM);
        double u = FountainPond.speedMPerS(ua, massKgPerS, gasWt / 100, RT, 2600, 1e5, pondM, slotLengthM);
        return u * u / (2 * Magma.GRAVITY);
    }

    static void table(double expectedM, double massKgPerS, double gasWt, double noPondM, double pondM, double slotLengthM) {
        double h = height(massKgPerS, gasWt, noPondM, pondM, slotLengthM);
        assertEquals(expectedM, h, 0.015 * expectedM, massKgPerS + " kg/s, " + gasWt + " wt%, " + pondM + " m pond");
    }

    @Test
    void aPipeMatchesTheirTable2() {
        table(263.3, 1e6, 0.3, 501.2, 5, 0);
        table(98.3, 1e6, 0.3, 501.2, 20, 0);
        table(133.3, 1e4, 0.3, 365.5, 1, 0);
        table(326.2, 1e8, 0.3, 696.6, 50, 0);
        table(591.0, 1e5, 0.5, 771.5, 0.5, 0);
    }

    /** Table 3 is per metre of fissure: a slot 1 m long carrying M/L. */
    @Test
    void aFissureMatchesTheirTable3() {
        table(409.4, 1e5, 0.3, 461.2, 2, 1);
        table(159.3, 1e4, 0.3, 363.7, 2, 1);
        table(14.5, 1e3, 0.3, 220.4, 2, 1);
        table(590.6, 1e6, 0.3, 600.0, 2, 1);
        table(341.9, 1e5, 0.3, 461.2, 5, 1);
        // a longer slot carrying L times as much is the same fissure
        assertEquals(height(1e5, 0.3, 461.2, 2, 1), height(2e7, 0.3, 461.2, 2, 200), 1e-9);
    }

    /**
     * Their worked case (pipe, 3e5 kg/s, 0.25 wt%, 330 m, a 20 m pond) gives 36 m and M_i 6.1e5 kg/s. Its middle step
     * (u = 73.6 m/s at the pond's base) does not follow from their eq. 5, which gives 56.6 m/s and so 41 m; the tables
     * follow eq. 5.
     */
    @Test
    void theirWorkedCase() {
        double ua = Math.sqrt(2 * Magma.GRAVITY * 330);
        double u = FountainPond.speedMPerS(ua, 3e5, 0.0025, RT, 2600, 1e5, 20, 0);
        double h = u * u / (2 * Magma.GRAVITY);
        assertTrue(h > 30 && h < 45, "a 330 m fountain falls to about 36 m: " + h);
        double mi = FountainPond.entrainedKgPerS(3e5, ua, u);
        assertTrue(mi > 5e5 && mi < 7e5, "it takes in about twice its own mass: " + mi);
    }

    /** Eq. 5 the other way: the speed at the pond's base taken up through it gives back the speed with no pond. */
    @Test
    void theSpeedAtThePondsBaseGivesBackTheSpeedWithNoPond() {
        double ua = 80, h = 10, n = 0.003, rp = 2200, pa = 1e5, g = Magma.GRAVITY, p = pa + rp * g * h;
        double uh = Math.sqrt(ua * ua + 2 * g * h - 2 * n * RT * Math.log(p / pa) - 2 * (1 - n) / 2600 * (p - pa));
        assertEquals(ua, FountainPond.surfaceSpeedMPerS(uh, n, RT, 2600, pa, h, rp), 1e-9 * ua);
        assertEquals(uh, FountainPond.surfaceSpeedMPerS(uh, n, RT, 2600, pa, 0, rp), "no pond");
        assertEquals(0, FountainPond.surfaceSpeedMPerS(1, 0, RT, 2600, pa, 50, rp), "a slow, gasless jet does not reach the top");
    }

    @Test
    void noPondNoChange() {
        assertEquals(80.0, FountainPond.speedMPerS(80, 3e5, 0.0025, RT, 2600, 1e5, 0, 0));
        assertEquals(0, FountainPond.entrainedKgPerS(3e5, 80, 80));
    }

    /** A Hawaiian conduit with lava over its vent jets slower, carries less up the column and books the pond lava it took in. */
    @Test
    void aConduitsFountainIsLowerUnderAPond() {
        ConduitInput in = new ConduitInput(3000, 10, 2900, new ConduitConfig());
        Magma basalt = new Magma(50, 1150, 0.6, 0);
        VentOutput dry = Conduit.solve(in, basalt, 1e5, VentEnvironment.DRY);
        VentOutput pond = Conduit.solve(in, basalt, 1e5, VentEnvironment.DRY.withPond(5, null));
        assertTrue(dry.fountainKgPerS > 0, "a fountain");
        assertEquals(0, dry.pondKgPerS);
        assertTrue(pond.fountainHeightM < dry.fountainHeightM, pond.fountainHeightM + " m against " + dry.fountainHeightM);
        assertTrue(pond.pondKgPerS > 0);
        assertEquals(dry.massRateKgPerS, pond.massRateKgPerS, 1e-9 * dry.massRateKgPerS, "the conduit's flow is the same");
        assertTrue(pond.columnKgPerS <= dry.columnKgPerS, "a slower jet carries less up");
    }
}
