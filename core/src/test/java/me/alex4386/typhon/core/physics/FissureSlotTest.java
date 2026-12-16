package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A fissure is solved as its slots (Wilson &amp; Head 1981: "it is the width rather than the length of an elongate
 * fissure which controls the magma rise velocity"), not as the pipe of equal conductance: each slot rises, loses gas
 * and fountains by its own flow.
 */
class FissureSlotTest {
    /** The segments a fissure of that length is laid out as (about 40 m each, an odd count), opening as an ellipse. */
    static Fissure ellipse(double lengthM) {
        int count = 2 * (int) Math.floor(lengthM / 80) + 1;
        double[] l = new double[count], w = new double[count], f = new double[count];
        for (int i = 0; i < count; i++) {
            double x = (-lengthM / 2 + (i + 0.5) * lengthM / count) / (lengthM / 2);
            l[i] = lengthM / count;
            w[i] = Math.sqrt(1 - x * x);
            f[i] = 1;
        }
        return new Fissure(l, w, f);
    }

    /** A basalt of about 300 Pa s through a fissure of that length, at the rate (kg/s) and the released water (wt%). */
    static VentOutput solveFor(Fissure fissure, double rate, double releasedWt) {
        ConduitConfig c = new ConduitConfig();
        double lo = 0, hi = 3;
        VentOutput o = null;
        for (int i = 0; i < 40; i++) {
            double water = 0.5 * (lo + hi);
            o = atRate(c, fissure, new Magma(50, 1150, water, 0), rate);
            if (o.exitGasFraction * 100 < releasedWt) lo = water;
            else hi = water;
        }
        return o;
    }

    /** The conductance (the pipe's radius) found for the rate at a small overpressure, as {@link FountainShieldTest} does. */
    static VentOutput atRate(ConduitConfig c, Fissure fissure, Magma m, double rate) {
        double lo = 0.05, hi = 100;
        VentOutput o = null;
        for (int i = 0; i < 60; i++) {
            double r = Math.sqrt(lo * hi);
            o = Conduit.solve(new ConduitInput(3000, r, 2900, c, fissure), m, 1e5, VentEnvironment.DRY);
            if (o.massRateKgPerS < rate) lo = r;
            else hi = r;
        }
        return o;
    }

    @Test
    void heimaeyAndAskjaFountainAsObservedOnTheirSlots() {
        // Wilson & Head 1981 sec. IV.C.3: Heimaey 1973, ≥ 3e5 kg/s on about 500 m of fissure, 0.11–0.18 wt% released,
        // fountains 50–100 m; Askja 1961, 0.8–1.0e4 kg/s per metre, 0.26–0.40 wt%, 300–500 m (here on 500 m of fissure).
        // Tolerance as FountainShieldTest's per metre: a factor 1.6 at the ends of the observed ranges.
        Fissure heimaey = ellipse(500);
        double[][] cases = {{3e5, 0.11, 0.18, 50, 100}, {4.5e6, 0.26, 0.40, 300, 500}};
        for (double[] k : cases) {
            VentOutput low = solveFor(heimaey, k[0], k[1]), high = solveFor(heimaey, k[0], k[2]);
            System.out.printf("%.0f kg/s on 500 m: %.0f m at %.2f wt%%, %.0f m at %.2f wt%% (middle slot %.0f m, end slot %.0f m)%n", k[0],
                    low.fountainHeightM, k[1], high.fountainHeightM, k[2], high.slotFountainHeightM(heimaey.size() / 2), high.slotFountainHeightM(0));
            assertEquals(k[0], low.massRateKgPerS, 1e-3 * k[0]);
            assertTrue(low.fountainHeightM > k[3] / 1.6 && low.fountainHeightM < k[3] * 1.6, k[0] + " kg/s at " + k[1] + " wt%: " + low.fountainHeightM);
            assertTrue(high.fountainHeightM > k[4] / 1.6 && high.fountainHeightM < k[4] * 1.6, k[0] + " kg/s at " + k[2] + " wt%: " + high.fountainHeightM);
        }
    }

    @Test
    void aFissureIsSlowerThanThePipeOfItsConductance() {
        // the same magma, pressure and laminar conductance: the slots' wide cross-section rises slower, so less of its speed
        // is carried into the jet. (The flows differ: a wide pipe is held back by turbulent friction, the slots much less.)
        ConduitConfig c = new ConduitConfig();
        Magma m = new Magma(50, 1150, 0.5, 0);
        Fissure fissure = ellipse(2000);
        for (double r : new double[] {1, 3, 8}) {
            VentOutput pipe = Conduit.solve(new ConduitInput(3000, r, 2900, c), m, 2e6, VentEnvironment.DRY);
            VentOutput slots = Conduit.solve(new ConduitInput(3000, r, 2900, c, fissure), m, 2e6, VentEnvironment.DRY);
            System.out.printf("r %.0f m: pipe %.3g kg/s rising %.2f m/s jet %.1f m/s; slots %.3g kg/s rising %.3f m/s jet %.1f m/s%n", r,
                    pipe.massRateKgPerS, pipe.ascentSpeedMPerS, pipe.jetSpeedMPerS, slots.massRateKgPerS, slots.ascentSpeedMPerS, slots.jetSpeedMPerS);
            assertTrue(slots.ascentSpeedMPerS < pipe.ascentSpeedMPerS, "the slots rise slower: " + slots.ascentSpeedMPerS);
            assertTrue(slots.jetSpeedMPerS < pipe.jetSpeedMPerS, "and jet slower: " + slots.jetSpeedMPerS + " against " + pipe.jetSpeedMPerS);
        }
    }

    @Test
    void eachSlotFountainsByItsOwnFlowAndTheirSharesAddUp() {
        ConduitConfig c = new ConduitConfig();
        Magma m = new Magma(50, 1150, 0.5, 0);
        Fissure fissure = ellipse(600);
        int n = fissure.size(), mid = n / 2;
        VentOutput o = Conduit.solve(new ConduitInput(3000, 3, 2900, c, fissure), m, 2e6, VentEnvironment.DRY);
        assertEquals(n, o.slotJetSpeedMPerS.length);
        double share = 0;
        for (double s : o.slotThrownShare) share += s;
        assertEquals(1, share, 1e-12);
        // the elliptical opening is widest in the middle: it carries the most, and its fountain is the highest
        for (int i = 0; i < n; i++) {
            assertTrue(o.slotThrownShare[mid] >= o.slotThrownShare[i], "the middle throws the most");
            assertTrue(o.slotFountainHeightM(mid) >= o.slotFountainHeightM(i), "the middle fountains highest: slot " + i);
            assertEquals(o.slotThrownShare[i], o.slotThrownShare[n - 1 - i], 1e-12, "symmetric");
        }
        assertTrue(o.slotFountainHeightM(0) < o.slotFountainHeightM(mid), "the narrow ends lower: " + o.slotFountainHeightM(0)
                + " against " + o.slotFountainHeightM(mid));
        // the mixed height is between the slots'
        assertTrue(o.fountainHeightM <= o.slotFountainHeightM(mid) && o.fountainHeightM >= o.slotFountainHeightM(0));
        // one slot is its own fountain
        VentOutput one = Conduit.solve(new ConduitInput(3000, 3, 2900, c, new Fissure(new double[] {600}, new double[] {1}, new double[] {1})), m, 2e6,
                VentEnvironment.DRY);
        assertEquals(1, one.slotThrownShare.length);
        assertEquals(one.jetSpeedMPerS, one.slotJetSpeedMPerS[0], 1e-12);
        // the conduit stays open while its widest slot does
        ConduitInput in = new ConduitInput(3000, 3, 2900, c, fissure);
        double widest = fissure.widthsAt(3)[mid] / 2;
        assertEquals(c.criticalGraetz * c.thermalDiffusivityM2PerS * 3000 / (widest * widest), in.freezingSpeedMPerS(), 1e-12);
    }

    @Test
    void theWidthsAreScaledToThePipesConductance() {
        Fissure f = ellipse(600);
        double[] w = f.widthsAt(2.5);
        double sum = 0;
        for (int i = 0; i < w.length; i++) sum += f.lengthsM()[i] * w[i] * w[i] * w[i] / 12;
        assertEquals(Math.PI * Math.pow(2.5, 4) / 8, sum, 1e-9 * sum);
        for (int i = 1; i < w.length; i++) assertEquals(f.widthsM()[i] / f.widthsM()[0], w[i] / w[0], 1e-12, "the shape is kept");
    }
}
