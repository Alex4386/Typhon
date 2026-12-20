package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Floods from under the ice (products P26e): the lumped Nye model against Ng &amp; Björnsson 2003 (read), and the lake
 * Shreve's potential holds.
 */
class JokulhlaupTest {
    /** Ng &amp; Björnsson 2003, Table 2: Grímsvötn. Heads are metres over the seal's bed (h_s 0). */
    static final double ICE_NB = 900, HI = 485, H0 = ICE_NB * HI / 1000, A0 = 115e6, GAMMA = 1.94, QIN = 20.9, PSI = 270, BED = 1050;

    /** Table 3: year, ice-shelf thickness (m), lake level at the start and end (m a.s.l.), volume (km³), peak (m³/s; mid of a range). */
    static final double[][] FLOODS = {
            {1945, 150, 1425, 1325, 2.5, 9e3}, {1954, 150, 1435, 1305, 3.0, 10e3}, {1960, 155, 1428, 1338, 2.0, 5.5e3},
            {1965, 175, 1432, 1317, 2.4, 6e3}, {1972, 195, 1436, 1330, 2.0, 5e3}, {1976, 210, 1439, 1350, 1.6, 3.5e3},
            {1982, 230, 1447, 1380, 1.15, 2e3}, {1983, 230, 1412, 1370, 0.6, 0.6e3}, {1986, 230, 1430, 1350, 1.1, 2e3},
            {1991, 230, 1452, 1370, 1.4, 2e3}};

    static Jokulhlaup.PowerLaw grimsvotn(double shelfM) {
        return new Jokulhlaup.PowerLaw(0, H0, A0, GAMMA, ICE_NB * shelfM / 1000);
    }

    static Jokulhlaup.Channel channel() {
        return Jokulhlaup.Channel.of(PSI, ICE_NB);
    }

    /** Runs a flood to its end in steps of an hour; returns the lake. */
    static Jokulhlaup.Lake run(Jokulhlaup.Lake lake, double inflow) {
        for (int i = 0; i < 24 * 365 && lake.flooding; i++) lake.step(3600, inflow);
        return lake;
    }

    @Test
    void theScalesOfTheGrimsvotnFitAreNgAndBjornssons() {
        // their Appendix: c1 = 4/3, c2 = A0 / (ρ_w g), c3 the melting; [Q] = ((c1 c2)^n c3^(n+1) / K0)^(4/(3n-1)), [N]^n = c3 [Q]^(1/4) / K0
        Jokulhlaup.Channel ch = channel();
        double c1 = 4.0 / 3, c2 = A0 / (Jokulhlaup.WATER * Jokulhlaup.G), c3 = ch.melting(), n = Jokulhlaup.GLEN_N;
        double q = Math.pow(Math.pow(c1 * c2, n) * Math.pow(c3, n + 1) / Jokulhlaup.K0, 4 / (3 * n - 1));
        double nPa = Math.pow(c3 * Math.pow(q, 0.25) / Jokulhlaup.K0, 1 / n);
        System.out.printf("Grímsvötn scales: [Q] %.3g m3/s (4.27e5), [N] %.3g bar (15.3), alpha %.3f (2.80), lambda %.3g (4.89e-5)%n",
                q, nPa / 1e5, Jokulhlaup.WATER * Jokulhlaup.G * H0 / nPa, QIN / q);
        assertEquals(4.27e5, q, 0.01 * 4.27e5);
        assertEquals(15.3e5, nPa, 0.01 * 15.3e5);
        assertEquals(2.80, Jokulhlaup.WATER * Jokulhlaup.G * H0 / nPa, 0.02);
        assertEquals(4.89e-5, QIN / q, 0.02 * 4.89e-5);
    }

    @Test
    void fromItsObservedPeakEachGrimsvotnFloodDrainsTheVolumeTheyFound() {
        // their section 4.1: on nullcline (i) at the observed peak, run on to the end (N2); the volume from the observed
        // start level (N1o) to there is within their stated 50 % of the observed
        Jokulhlaup.Channel ch = channel();
        for (double[] f : FLOODS) {
            Jokulhlaup.PowerLaw hyps = grimsvotn(f[1]);
            double qMax = f[5], nPeak = Math.pow(ch.melting() * Math.pow(qMax, 0.25) / ch.k0(), 1.0 / ch.n());
            Jokulhlaup.Lake lake = new Jokulhlaup.Lake(hyps, H0, ch, hyps.volumeM3(H0 - nPeak / (Jokulhlaup.WATER * Jokulhlaup.G)));
            lake.start(qMax);
            run(lake, QIN);
            assertFalse(lake.flooding, (int) f[0] + ": ended");
            double end = lake.headM() + BED;
            double volume = hyps.volumeM3(f[2] - BED) - lake.volumeM3;
            System.out.printf("%d from its peak: ends at %.0f m (%.0f), %.2f km3 (%.2f)%n", (int) f[0], end, f[3], volume / 1e9, f[4]);
            assertEquals(f[4] * 1e9, volume, 0.5 * f[4] * 1e9, (int) f[0] + ": volume");
            assertTrue(Math.abs(end - f[3]) < 50, (int) f[0] + ": end level " + end);
        }
    }

    @Test
    void fromItsObservedStartLevelAFloodRunsAsTheModelGives() {
        // forward from the observed start level at the inflow: the start the model has no mechanism for (their section 3.1)
        Jokulhlaup.Channel ch = channel();
        for (double[] f : FLOODS) {
            Jokulhlaup.PowerLaw hyps = grimsvotn(f[1]);
            Jokulhlaup.Lake lake = new Jokulhlaup.Lake(hyps, H0, ch, hyps.volumeM3(f[2] - BED));
            double v0 = lake.volumeM3;
            lake.start(QIN);
            run(lake, QIN);
            double out = lake.drainedM3, in = lake.inM3;
            assertEquals(v0 + in - out, lake.volumeM3, 1e-9 * v0, "books");
            System.out.printf("%d from its start level: %.2f km3 (%.2f), peak %.0f m3/s (%.0f), ends at %.0f m (%.0f)%n", (int) f[0],
                    out / 1e9, f[4], lake.peakM3PerS, f[5], lake.headM() + BED, f[3]);
            if (f[0] == 1983) {
                // its start level lies above nullcline (i): closure wins at once, so its flood needs the start the model lacks
                assertTrue(out < 0.01 * f[4] * 1e9, "1983 does not flood from its start level");
                continue;
            }
            assertEquals(f[4] * 1e9, out, 0.5 * f[4] * 1e9, (int) f[0] + ": volume");
            assertTrue(lake.peakM3PerS > f[5] / 4 && lake.peakM3PerS < f[5] * 4, (int) f[0] + ": peak " + lake.peakM3PerS);
        }
    }

    @Test
    void aLakeFloodsWhenItsSealFloatsAndNotBefore() {
        Jokulhlaup.PowerLaw hyps = grimsvotn(230);
        Jokulhlaup.Lake lake = new Jokulhlaup.Lake(hyps, H0, channel(), hyps.volumeM3(H0 - 30));
        double v0 = lake.volumeM3;
        int steps = 0;
        while (!lake.flooding && steps < 100_000) {
            assertTrue(lake.effectivePa() > 0, "no flood below flotation");
            lake.step(3600, QIN);
            steps++;
        }
        assertTrue(lake.flooding);
        assertTrue(lake.effectivePa() <= 0, "it floods at flotation");
        assertEquals(1, lake.floods);
        run(lake, QIN);
        assertFalse(lake.flooding);
        assertTrue(lake.effectivePa() > 0, "sealed again below flotation");
        assertEquals(v0 + lake.inM3 - lake.drainedM3, lake.volumeM3, 1e-9 * v0, "books");
        System.out.printf("Grímsvötn 1991 shape from flotation at the inflow: %.2f km3, peak %.0f m3/s, %d days filling%n",
                lake.floodM3 / 1e9, lake.peakM3PerS, steps / 24);
        // two runs agree bit for bit
        Jokulhlaup.Lake again = new Jokulhlaup.Lake(hyps, H0, channel(), v0);
        for (int i = 0; i < steps; i++) again.step(3600, QIN);
        run(again, QIN);
        assertEquals(Double.doubleToLongBits(lake.volumeM3), Double.doubleToLongBits(again.volumeM3));
        assertEquals(Double.doubleToLongBits(lake.peakM3PerS), Double.doubleToLongBits(again.peakM3PerS));
    }

    @Test
    void floodsFromFlotationFollowTheClagueMathewsBand() {
        // Ng & Björnsson's Table 4 lakes (h_i, h_s, A0, Ψ, γ), each from flotation: peak against volume drained
        double[][] lakes = {{675, 375, 4.66e6, 530, 2.93}, {111, 30, 4.5e6, 390, 1.1}, {300, 170, 1.274e6, 360, 5.56},
                {300, 0, 22.5e6, 280, 1.79}, {220, 0, 16e6, 280, 1.79}};
        String[] names = {"Summit", "Flood", "Hazard", "Grænalón <1940", "Grænalón >1950"};
        for (int i = 0; i < lakes.length; i++) {
            double[] l = lakes[i];
            double h0 = ICE_NB * l[0] / 1000 - l[1];
            Jokulhlaup.PowerLaw hyps = new Jokulhlaup.PowerLaw(0, h0, l[2], l[4], 0);
            Jokulhlaup.Lake lake = new Jokulhlaup.Lake(hyps, h0, Jokulhlaup.Channel.of(l[3], ICE_NB), hyps.volumeM3(h0) * (1 + 1e-9));
            lake.step(1, 0);
            assertTrue(lake.flooding, names[i]);
            run(lake, 0);
            double v = lake.drainedM3 / 1e6, low = 46 * Math.pow(v, 0.66), high = 113 * Math.pow(v, 0.64);
            System.out.printf("%s: %.3g km3 drained (%s), peak %.0f m3/s; Clague-Mathews %.0f-%.0f%n", names[i], v / 1e3,
                    lake.emptied > 0 ? "emptied" : "sealed", lake.peakM3PerS, low, high);
            // Hazard's dam is thin (h_s 170 of 300 m), where their footnote says the lumped model is poor: printed only
            if (i == 2) continue;
            assertTrue(lake.peakM3PerS > low / 2 && lake.peakM3PerS < high * 2, names[i] + ": within a factor of 2 of the band");
        }
    }

    // ---- Shreve's potential ----

    /** A bed with a gaussian basin under an ice dome: φ = (1 − ρ_i/ρ_w) z_b + (ρ_i/ρ_w) s, s the ice's surface. */
    static Jokulhlaup.Basin dome(int n, double cellM, double depthM, double widthM, double slope, double iceRadiusM) {
        double[] bed = new double[n * n], ice = new double[n * n];
        double mid = n / 2.0;
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                double r = Math.hypot((i + 0.5 - mid) * cellM, (k + 0.5 - mid) * cellM);
                double zb = -depthM * Math.exp(-r * r / (widthM * widthM));
                double s = 500 - slope * r * r / (2 * iceRadiusM);
                bed[i + k * n] = zb;
                ice[i + k * n] = r < iceRadiusM ? Math.max(0, s - zb) * 917 : 0;
            }
        return Jokulhlaup.basin(n, n, cellM, bed, ice, null, n / 2 + n / 2 * n);
    }

    @Test
    void theClosedLowOfThePotentialHoldsTheLakeAndSpillsAtItsSeal() {
        int n = 128;
        double cell = 40, depth = 300, width = 1200, slope = 0.02, radius = 2400;
        Jokulhlaup.Basin b = dome(n, cell, depth, width, slope, radius);
        assertTrue(b.holds(), "the basin holds a lake");
        // φ(r) = −(1 − ρ_i/ρ_w) D e^{−r²/W²} + (ρ_i/ρ_w)(s0 − slope r² / (2 R)): its rim is where dφ/dr = 0
        double fr = 1 - 917.0 / 1000, fi = 917.0 / 1000, rim = 0;
        for (double r = 1; r < radius; r += 0.5)
            if (fr * depth * 2 * r / (width * width) * Math.exp(-r * r / (width * width)) - fi * slope * r / radius < 0) {
                rim = r;
                break;
            }
        double rimHead = -fr * depth * Math.exp(-rim * rim / (width * width)) + fi * (500 - slope * rim * rim / (2 * radius));
        int si = b.seal() % n, sk = b.seal() / n;
        double sealR = Math.hypot((si + 0.5 - n / 2.0) * cell, (sk + 0.5 - n / 2.0) * cell);
        System.out.printf("rim at %.0f m, head %.2f m; seal at %.0f m, head %.2f m; %d lake cells, %.3g m3 to flotation; Ψ %.0f Pa/m over %.0f m%n",
                rim, rimHead, sealR, b.sealHeadM(), b.lake().length, b.capacityM3(), b.psiPaPerM(), b.pathM());
        assertEquals(rim, sealR, 1.5 * cell, "the seal lies on the rim");
        assertEquals(rimHead, b.sealHeadM(), 0.05 * depth * fr, "the lake floats its seal at the rim's head");
        for (int c : b.lake()) {
            double r = Math.hypot((c % n + 0.5 - n / 2.0) * cell, (c / n + 0.5 - n / 2.0) * cell);
            assertTrue(r < rim + 1.5 * cell, "a lake cell inside the rim");
        }
        // the margin is the first bare bed down the way, at the ice's edge
        int mi = b.margin() % n, mk = b.margin() / n;
        double marginR = Math.hypot((mi + 0.5 - n / 2.0) * cell, (mk + 0.5 - n / 2.0) * cell);
        assertFalse(b.atEdge());
        assertEquals(radius, marginR, 1.5 * cell, "the margin at the ice's edge");
        assertTrue(b.psiPaPerM() > 0);
        assertEquals(b.capacityM3(), b.hypsometry().volumeM3(b.sealHeadM()), 0);
    }

    @Test
    void theIcesSurfaceSlopeOutweighsTheBedsAndDrainsAShallowBasin() {
        // Shreve: at the bed the surface slope weighs about eleven times the bed's; a steeper dome drains the same basin
        Jokulhlaup.Basin b = dome(128, 40, 300, 1200, 0.3, 2400);
        assertFalse(b.holds(), "no closed low");
        assertEquals(1, b.lake().length);
        assertEquals(0, b.capacityM3(), 0);
    }

    @Test
    void theCellsHypsometryInvertsItself() {
        Jokulhlaup.Cells c = new Jokulhlaup.Cells(new double[]{5, 1, 3, 3, 8}, 100);
        assertEquals(0, c.volumeM3(1), 0);
        assertEquals(100 * 2, c.volumeM3(3), 1e-9);
        assertEquals(100 * (4 + 2 + 2), c.volumeM3(5), 1e-9);
        for (double v : new double[]{1, 50, 200, 777, 1000, 5000, 1e5}) assertEquals(v, c.volumeM3(c.headM(v)), 1e-9 * Math.max(1, v));
        assertEquals(500, c.areaM2(10), 0);
    }
}
