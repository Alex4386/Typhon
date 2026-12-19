package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Degassed lava falling back into the opening mixes into the top of the column (Greenland, Okamura &amp; Stokes 1988, USGS PP
 * 1463 ch. 5, eqs. 8-9): the mix fragments nearer the vent and the jet has less gas to drive it, so the fountain is lower.
 */
class DrainbackTest {
    static final ConduitInput HAWAIIAN = new ConduitInput(3000, 10, 2900, new ConduitConfig());
    static final Magma BASALT = new Magma(50, 1150, 0.6, 0);

    /** No drainback: the conduit is solved as before, to the bit. */
    @Test
    void noDrainbackNoChange() {
        VentOutput dry = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY);
        VentOutput none = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withDrainback(0, null));
        assertEquals(dry.jetSpeedMPerS, none.jetSpeedMPerS);
        assertEquals(dry.fragmentationDepthM, none.fragmentationDepthM);
        assertEquals(dry.fountainKgPerS, none.fountainKgPerS);
        assertEquals(dry.massRateKgPerS, none.massRateKgPerS);
        assertEquals(0, none.recycledKgPerS);
    }

    /**
     * As much degassed lava drains back as the vent erupts (their f = 1): the mix fragments nearer the vent but still below it
     * (their Pu'u 'O'o case: 520 m up to 210 m), the jet is slower, and the fountain throws the drained lava again.
     */
    @Test
    void drainbackMixedIntoTheColumnLowersTheFountain() {
        VentOutput dry = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY);
        double d = dry.massRateKgPerS;
        VentOutput mixed = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withDrainback(d, null));
        System.out.printf("f about 1: fragmentation %.0f m -> %.0f m, jet %.1f -> %.1f m/s, fountain %.0f -> %.0f m, erupted %.3g -> %.3g kg/s%n",
                dry.fragmentationDepthM, mixed.fragmentationDepthM, dry.jetSpeedMPerS, mixed.jetSpeedMPerS, dry.fountainHeightM,
                mixed.fountainHeightM, dry.massRateKgPerS, mixed.massRateKgPerS);
        assertTrue(dry.fragmentationDepthM > 0, "the vent fountains");
        assertTrue(mixed.fragmentationDepthM > 0 && mixed.fragmentationDepthM < dry.fragmentationDepthM,
                "fragments nearer the vent: " + mixed.fragmentationDepthM + " m against " + dry.fragmentationDepthM);
        assertTrue(mixed.jetSpeedMPerS < dry.jetSpeedMPerS, mixed.jetSpeedMPerS + " m/s against " + dry.jetSpeedMPerS);
        assertTrue(mixed.fountainHeightM < dry.fountainHeightM);
        assertEquals(d, mixed.recycledKgPerS, 1e-12 * d, "all the drained lava is thrown again");
        assertTrue(mixed.fountainKgPerS > mixed.bombKgPerS, "the fountain throws it, the books do not count it again");
        assertTrue(mixed.massRateKgPerS <= dry.massRateKgPerS, "the heavier column erupts no faster");
    }

    /**
     * The re-thrown lava was erupted once already: what the fountain is estimated to land hot, for the names and forecasts, is
     * of the bombs alone, so it never passes them and the share landing cold never goes below zero.
     */
    @Test
    void theRethrownLavaIsNotCountedAsNewHotFall() {
        VentOutput dry = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY);
        VentOutput mixed = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withDrainback(2 * dry.massRateKgPerS, null));
        assertTrue(mixed.recycledKgPerS > mixed.bombKgPerS, "more is thrown again than erupted");
        assertTrue(mixed.hotFallKgPerS() <= mixed.bombKgPerS * (1 + 1e-12), mixed.hotFallKgPerS() + " kg/s hot of " + mixed.bombKgPerS);
        assertTrue(mixed.explosivity() >= 0, "explosivity " + mixed.explosivity());
    }

    /** Greenland et al.'s drainback and Wilson, Parfitt &amp; Head's pond together lower the fountain more than either alone. */
    @Test
    void drainbackAndAPondTogetherLowerItMoreThanEither() {
        VentOutput dry = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY);
        double d = 0.3 * dry.massRateKgPerS;
        VentOutput pond = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withPond(2, null));
        VentOutput drained = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withDrainback(d, null));
        VentOutput both = Conduit.solve(HAWAIIAN, BASALT, 1e5, VentEnvironment.DRY.withPond(2, null).withDrainback(d, null));
        System.out.printf("fountain: none %.0f m, pond %.0f m, drainback %.0f m, both %.0f m%n", dry.fountainHeightM, pond.fountainHeightM,
                drained.fountainHeightM, both.fountainHeightM);
        assertTrue(both.fountainHeightM < pond.fountainHeightM && both.fountainHeightM < drained.fountainHeightM);
        assertTrue(both.pondKgPerS > 0);
    }

    /** A fissure's slots take the drainback that falls into their own openings. */
    @Test
    void aFissuresSlotsTakeTheirOwnDrainback() {
        Fissure f = new Fissure(new double[] {200, 200, 200}, new double[] {1, 1, 1}, new double[] {1, 1, 1});
        ConduitInput in = new ConduitInput(3000, 3, 2900, new ConduitConfig(), f);
        VentOutput dry = Conduit.solve(in, BASALT, 1e5, VentEnvironment.DRY);
        int n = f.size();
        double[] d = new double[n];
        d[n / 2] = dry.massRateKgPerS / n;
        VentOutput one = Conduit.solve(in, BASALT, 1e5, VentEnvironment.DRY.withDrainback(0, d));
        assertEquals(d[n / 2], one.recycledKgPerS, 1e-9 * d[n / 2]);
        assertTrue(one.slotJetSpeedMPerS[n / 2] < dry.slotJetSpeedMPerS[n / 2], "the middle slot jets slower");
        assertEquals(dry.slotJetSpeedMPerS[0], one.slotJetSpeedMPerS[0], "the others are as they were");
    }
}
