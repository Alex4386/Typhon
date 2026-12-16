package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** Steam where a dense current enters water and the littoral blast's critical rate (products plan P12d; Dufek et al. 2007). */
class LittoralTest {
    static final double P_ATM = 101_325;

    @Test
    void theSteamOfAKnownEntryIsEquationSix() {
        // 1000 kg of clasts at 600 °C, heat capacity 1100 J/kg/K, into water at 20 °C
        double kg = 1000, clastC = 600, cp = 1100, waterC = 20;
        double e = kg * cp * (clastC - waterC);
        double expected = 0.114 * e / (4186 * (100 - waterC) + 2.26e6);
        double steam = kg * Littoral.steamPerKg(cp, clastC, waterC);
        System.out.printf("steam of %.0f kg at %.0f C: %.3f kg (E %.4g J)%n", kg, clastC, steam, e);
        assertEquals(expected, steam, 1e-12 * expected, "m_v = v_e E / (c_w dT_v + L)");
        assertEquals(e, kg * Littoral.heatPerKg(cp, clastC, waterC), 1e-9 * e);
        // the slope of steam over the pumice's heat Dufek et al. measured: 4.44e-5 g/J (their Fig. 4), water near 20 °C
        assertEquals(4.44e-8, steam / e, 0.03 * 4.44e-8, "the measured slope");
        assertEquals(0, Littoral.steamPerKg(cp, 15, 20), "clasts no hotter than the water make none");
    }

    @Test
    void aThickerDenseLayerNeedsAHigherCriticalRate() {
        double rho = 1200, alpha = 0.5, rhoP = 2400, t = 900;
        double last = 0;
        for (double h : new double[] {0.1, 0.5, 1, 2, 5, 10, 50}) {
            double crit = Littoral.criticalRate(rho, alpha, rhoP, t, h, P_ATM);
            System.out.printf("H %5.1f m: P* %.3f, critical %.4g kg/m2/s%n", h, Littoral.overpressureRatio(rho, h, P_ATM), crit);
            assertTrue(crit > last, "thicker, higher: " + h + " m");
            last = crit;
        }
        assertEquals(0, Littoral.criticalRate(rho, alpha, rhoP, t, 0, P_ATM), "no flow, no weight to lift");
        // eq. 27 by hand at 2 m: P* from eq. 24, a from eqs. 25-26, the gas density in front
        double rhoG = DiluteLayer.gasDensity(t - 273.15, P_ATM);
        double x = 1 / (1 + alpha * rhoP / ((1 - alpha) * rhoG));
        double a = Math.sqrt(1.4 * me.alex4386.typhon.core.physics.Column.R_AIR * t / x) * (x + (1 - x) * rhoG / rhoP);
        double pStar = (rho * DenseLayer.G * 2 + P_ATM) / P_ATM;
        double byHand = rhoG * a * Math.sqrt(0.4 / 2.8 + 2.4 / 2.8 * pStar) * (pStar - 1);
        assertEquals(byHand, Littoral.criticalRate(rho, alpha, rhoP, t, 2, P_ATM), 1e-12 * byHand);
        System.out.printf("dusty gas: X %.3g, a %.1f m/s%n", x, a);
    }

    /**
     * A dense flow down a one-cell-wide channel into water: cells 0–9 land sloping down, 10–15 water. The flow enters at
     * the top at 20 m/s.
     */
    static DenseLayer.Result channel(double steamPerKg) {
        int nx = 16, nz = 1, n = nx * nz;
        double dx = 40;
        float[] ground = new float[n];
        boolean[] water = new boolean[n];
        for (int i = 0; i < nx; i++) {
            ground[i] = (float) (i < 10 ? 100 - 8 * i : 20);
            water[i] = i >= 10;
        }
        float[] pressure = new float[n];
        Arrays.fill(pressure, (float) P_ATM);
        // the part settled from the surge: the same steam per kg at 700 °C into water at 15 °C, per kelvin at its own temperature
        Littoral.Shore shore = new Littoral.Shore(steamPerKg, steamPerKg / (700 - 15), 15, 900, DiluteLayerTest.RHO, 0.5, DiluteLayerTest.RHO_P,
                pressure);
        DenseLayer.Input in = new DenseLayer.Input(nx, nz, dx, 0, 0, ground, water, 2e5, 300, 0, 0.5 * dx, 0.5 * dx, 20, DiluteLayerTest.RHO, 700,
                DiluteLayerTest.RHO_P, 0.6, DiluteLayerTest.T0, DenseLayer.VELOCITY_COEFF, 3600,
                DiluteLayerTest.surge(n, 0, 0, 0, DiluteLayerTest.K), shore);
        return DenseLayer.solve(in);
    }

    static double maxRatio(DenseLayer.Result r) {
        double m = 0;
        for (float v : r.steam().peakRatio()) m = Math.max(m, v);
        return m;
    }

    static int blasts(DenseLayer.Result r) {
        int b = 0;
        for (float s : r.steam().blastS()) if (!Float.isNaN(s)) b++;
        return b;
    }

    @Test
    void aBlastFiresOnlyPastTheCriticalRateAndNoneForClastsWithoutPores() {
        double s = Littoral.steamPerKg(1200, 700, 15);
        DenseLayer.Result base = channel(s);
        double ratio = maxRatio(base);
        System.out.printf("steam %.4f kg/kg: peak rate over critical %.3f, %d cells past it, under water %.4g kg%n", s, ratio, blasts(base),
                base.books().underWaterKg());
        assertTrue(base.books().underWaterKg() > 0 && ratio > 0, "the flow reached the water");
        for (int c = 0; c < 16; c++) {
            if (Float.isNaN(base.steam().blastS()[c])) continue;
            assertTrue(base.steam().blastKgPerM2S()[c] >= base.steam().blastCriticalKgPerM2S()[c], "past the critical rate where it fired");
            assertTrue(base.steam().blastThicknessM()[c] >= DenseLayer.INUNDATED_M);
        }
        // the rate is linear in the steam per kg and the critical rate does not depend on it: just under and just over
        DenseLayer.Result under = channel(s * 0.9 / ratio), over = channel(s * 1.1 / ratio);
        assertEquals(0.9, maxRatio(under), 1e-4);
        assertEquals(0, blasts(under), "no blast below the critical rate");
        assertTrue(blasts(over) > 0, "a blast past it");
        // the flow is the same whatever the steam: it does not act back
        assertEquals(base.books().underWaterKg(), over.books().underWaterKg());
        // clasts with no pores make no steam and no blast
        assertNull(channel(0).steam(), "no steam, nothing recorded");
    }
}
