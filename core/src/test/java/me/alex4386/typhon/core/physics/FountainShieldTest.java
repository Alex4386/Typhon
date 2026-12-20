package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A fountain's cloud shields its clots (Wilson &amp; Head 1981, sec. V.E.5), and its height is that of its jet (their sec.
 * IV.C, fountain height u²/2g, checked against the eruptions they read it off).
 */
class FountainShieldTest {
    static final double G = Magma.GRAVITY;

    @Test
    void theObscuringDepthIsTheirsByHand() {
        // eq. 66: Λ_c = 5 d g^½ ρ D^2.5 / (6 √2 M); 1 mm clots of 1500 kg/m³, D = 500 m, 1e6 kg/s
        double byHand = 5 * 1e-3 * Math.sqrt(9.81) * 1500 * Math.pow(500, 2.5) / (6 * Math.sqrt(2) * 1e6);
        assertEquals(15.476, byHand, 1e-3);
        assertEquals(byHand, FountainShield.obscuringDepthM(1e6, 0, 1e-3, 1500, 500), 1e-9 * byHand);
        // eq. 67 without the misprinted 6.9: Λ_f = 5π d g^½ ρ D^1.5 / (12 √2 (M/L)), for a fissure far longer than its range
        double perLength = 5 * Math.PI * 1e-3 * Math.sqrt(9.81) * 1500 * Math.pow(500, 1.5) / (12 * Math.sqrt(2) * 1e3);
        double lengthM = 1e7;
        assertEquals(perLength, FountainShield.obscuringDepthM(1e3 * lengthM, lengthM, 1e-3, 1500, 500), 1e-4 * perLength);
        assertEquals(500, FountainShield.rangeM(Math.sqrt(500 * 9.81)), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, FountainShield.obscuringDepthM(0, 0, 1e-3, 1500, 500));
    }

    @Test
    void theShieldedShareRisesWithTheRateAndFallsWithTheClotSize() {
        double range = 600, last = -1;
        for (double m : new double[] {1e4, 1e5, 1e6, 1e7, 1e8}) {
            double core = FountainShield.coreShare(FountainShield.obscuringDepthM(m, 0, 1e-3, 1500, range), range, 0);
            assertTrue(core >= last, "rises with M: " + core + " at " + m);
            last = core;
        }
        assertTrue(last > 0.9, "a dense fountain hides nearly all of itself: " + last);
        last = -1;
        for (double perLength : new double[] {1e2, 1e3, 1e4, 1e5}) {
            double core = FountainShield.coreShare(FountainShield.obscuringDepthM(perLength * 500, 500, 1e-3, 1500, range), range, 500);
            assertTrue(core >= last, "rises with M/L: " + core + " at " + perLength);
            last = core;
        }
        assertTrue(last > 0.5, "a dense curtain hides most of itself: " + last);
        last = 2;
        for (double d : new double[] {1e-4, 1e-3, 1e-2, 1e-1}) {
            double core = FountainShield.coreShare(FountainShield.obscuringDepthM(1e6, 0, d, 1500, range), range, 0);
            assertTrue(core <= last, "falls with d: " + core + " at " + d);
            last = core;
        }
        assertEquals(0, last, "a cloud of decimetre clots at 1e6 kg/s is thin");
        // W&H's optically thick cloud, Λ under a tenth of the range, keeps most of its clots hot
        assertTrue(FountainShield.coreShare(0.1 * range, range, 0) > 0.6);
        assertTrue(FountainShield.coreShare(0.1 * range, range, 1e4) > 0.7);
        assertEquals(0, FountainShield.coreShare(0.5 * range, range, 0));
    }

    @Test
    void aPathDeepUnderTheEnvelopeIsShielded() {
        double range = 400, u = Math.sqrt(range * G);
        // the jet's own speed straight up reaches the top; slower clots stay under it by (u² − v²)/2g
        assertEquals(0, FountainShield.depthUnderEnvelopeM(u, Math.PI / 2, range), 1e-9);
        assertEquals((u * u - 30 * 30) / (2 * G), FountainShield.depthUnderEnvelopeM(30, Math.PI / 2, range), 1e-9);
        // at 45° and the jet's speed the path touches the envelope at its landing
        assertEquals(0, FountainShield.depthUnderEnvelopeM(u, Math.PI / 4, range), 1e-6);
        // tilted: the least gap along the path, against a search over it
        double v = 30, a = Math.PI / 3, own = v * v / G, least = Double.POSITIVE_INFINITY;
        for (double x = 0; x <= 2 * own * Math.sin(a) * Math.cos(a); x += 1e-3) {
            double path = x * Math.tan(a) - x * x / (2 * own * Math.cos(a) * Math.cos(a)), envelope = range / 2 - x * x / (2 * range);
            least = Math.min(least, envelope - path);
        }
        assertEquals(least, FountainShield.depthUnderEnvelopeM(v, a, range), 1e-6);
    }

    /**
     * A clot sees the outside through the layers of clots over it: the share e^{−F z / Λ} at a depth z (eqs. 59–60), taken
     * by time over its flight. Checked against a fine sum over a vertical throw, and in its limits: nothing shields where Λ
     * is infinite, a thinner cloud hides less, a path deep in the cloud sees less than one that reaches its envelope.
     */
    @Test
    void aClotSeesTheOutsideForTheShareOfItsFlightThatTheLayersOverItLeave() {
        double range = 100, u = Math.sqrt(range * G), lambda = 40;
        assertEquals(1, FountainShield.exposedShare(20, Math.PI / 3, range, Double.POSITIVE_INFINITY));
        // straight up at 25 m/s: z = D/2 − (v t − g t²/2), over the 2v/g it flies, summed finely
        double v = 25, flight = 2 * v / G, sum = 0;
        int n = 200_000;
        for (int i = 0; i < n; i++) {
            double t = (i + 0.5) / n * flight, z = Math.max(0, range / 2 - (v * t - G * t * t / 2));
            sum += Math.exp(-FountainShield.LAYERS * z / lambda);
        }
        assertEquals(sum / n, FountainShield.exposedShare(v, Math.PI / 2, range, lambda), 0.01 * sum / n);
        // denser clouds hide more, and the share tends to 1 as the cloud thins
        double last = 0;
        for (double l : new double[] {5, 20, 80, 320, 1e7}) {
            double e = FountainShield.exposedShare(v, Math.PI / 3, range, l);
            assertTrue(e > last && e <= 1, "rises with Λ: " + e + " at " + l);
            last = e;
        }
        assertEquals(1, last, 1e-3);
        // a slow clot stays deep near the vent; one at the jet's speed and 45° reaches the envelope where it lands
        assertTrue(FountainShield.exposedShare(10, Math.PI / 3, range, lambda) < FountainShield.exposedShare(u, Math.PI / 4, range, lambda));
    }

    /**
     * Fountain heights against the eruptions Wilson &amp; Head read their fig. 7 against: the rate and the water released
     * they deduced give the height observed. Basalt of about 300 Pa s as in their fig. 7. Tolerance: a factor 1.3 for a
     * single Kīlauea Iki phase; a factor 1.6 at the ends of the Heimaey and Askja ranges, whose fissures are taken per
     * metre of length (a pipe of the slot's half width carrying M/L through a slot of twice that width; the conduit
     * solver has no slot).
     */
    @Test
    void fountainsRiseAsWilsonAndHeadsEruptions() {
        // Kīlauea Iki 1959, a central vent: phase, rate (kg/s), released water (wt%), fountain (m)
        double[][] kilauea = {{1, 3.3e5, 0.24, 370}, {7, 6.5e5, 0.25, 430}, {12, 1.2e6, 0.19, 300}, {16, 1e6, 0.27, 440}};
        for (double[] k : kilauea) {
            VentOutput o = solveFor(k[1], k[2], false);
            assertEquals(k[1], o.massRateKgPerS, 1e-3 * k[1]);
            double ratio = o.fountainHeightM / k[3];
            assertTrue(ratio > 1 / 1.3 && ratio < 1.3, "Kīlauea Iki phase " + (int) k[0] + ": " + o.fountainHeightM + " m, observed " + k[3]);
        }
        // Heimaey 1973: about 600 kg/s per metre, 0.11–0.18 wt%, 50–100 m; Askja 1961: 9e3 kg/s per metre, 0.26–0.40 wt%, 300–500 m
        double[][] fissures = {{600, 0.11, 0.18, 50, 100}, {9e3, 0.26, 0.40, 300, 500}};
        for (double[] k : fissures) {
            double low = solveFor(k[0], k[1], true).fountainHeightM, high = solveFor(k[0], k[2], true).fountainHeightM;
            assertTrue(low > k[3] / 1.6 && low < k[3] * 1.6, k[0] + " kg/s/m at " + k[1] + " wt%: " + low + " m, observed from " + k[3]);
            assertTrue(high > k[4] / 1.6 && high < k[4] * 1.6, k[0] + " kg/s/m at " + k[2] + " wt%: " + high + " m, observed up to " + k[4]);
        }
    }

    @Test
    void theConduitNamesTheHotShareByTheShield() {
        // a fountain of fine clots hides its core, which lands hot though such clots alone freeze through in flight;
        // one of 5 cm clots is too thin to hide anything (Λ far beyond its range)
        ConduitConfig coarse = new ConduitConfig(), fine = new ConduitConfig();
        fine.fluidClastMedianM = 1e-3;
        fine.bombSizeM = 1e-3;
        Magma m = new Magma(50, 1150, 0.6, 0);
        VentOutput a = Conduit.solve(new ConduitInput(3000, 10, 2900, coarse), m, 1e5, VentEnvironment.DRY);
        VentOutput b = Conduit.solve(new ConduitInput(3000, 10, 2900, fine), m, 1e5, VentEnvironment.DRY);
        assertTrue(a.fountainKgPerS > 0 && b.fountainKgPerS > 0);
        assertTrue(b.fountainHotShare > b.fallHotShare, "shielded: " + b.fountainHotShare + " > " + b.fallHotShare);
        assertEquals(a.fallHotShare, a.fountainHotShare, 1e-12, "thin: no core");
        // what is thrown is all in the bombs; lava is the effused alone
        for (VentOutput o : new VentOutput[] {a, b}) {
            assertEquals(0, o.lavaKgPerS);
            assertEquals(o.fountainKgPerS + o.columnFallKgPerS + o.burstKgPerS, o.bombKgPerS, 1e-9 * o.bombKgPerS);
            assertEquals(o.fountainKgPerS * o.fountainHotShare + o.columnFallKgPerS * o.fallHotShare, o.hotFallKgPerS(), 1e-9 * o.bombKgPerS);
        }
    }

    /** A basalt vent of about 300 Pa s erupting {@code rate} (kg/s, or kg/s per metre of fissure) with {@code releasedWt} of water released. */
    static VentOutput solveFor(double rate, double releasedWt, boolean perLength) {
        ConduitConfig c = new ConduitConfig();
        double lo = 0, hi = 3;
        VentOutput o = null;
        for (int i = 0; i < 40; i++) {
            double water = 0.5 * (lo + hi);
            o = atRate(c, new Magma(50, 1150, water, 0), rate, perLength);
            if (o.exitGasFraction * 100 < releasedWt) lo = water;
            else hi = water;
        }
        return o;
    }

    /** The conduit's radius found for the rate at a small overpressure: the magma's buoyancy drives it, near W&amp;H's lithostatic case. */
    static VentOutput atRate(ConduitConfig c, Magma m, double rate, boolean perLength) {
        double lo = 0.05, hi = 100;
        VentOutput o = null;
        for (int i = 0; i < 60; i++) {
            double r = Math.sqrt(lo * hi);
            o = Conduit.solve(new ConduitInput(3000, r, 2900, c), m, 1e5, VentEnvironment.DRY);
            double got = perLength ? o.magmaDensityKgPerM3 * o.ascentSpeedMPerS * 2 * r : o.massRateKgPerS;
            if (got < rate) lo = r;
            else hi = r;
        }
        return o;
    }
}
