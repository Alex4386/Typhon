package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The tephra kernel: settling, sizes, densities, aggregation, and the Tephra2 reference case (Colima
 * 1913, the Tephra2 repository's example) against its field data.
 */
class TephraFallTest {
    @Test
    void settlingFollowsStokesForFineAshAndNewtonForLapilli() {
        double mu = TephraFall.airViscosity(288.15), rho = 1.225;
        assertEquals(1.789e-5, mu, 1e-8, "Sutherland at 15 °C (ICAO)");
        // 10 µm glass: Stokes, Re far below 5.76
        double d = 1e-5, v = TephraFall.settlingMPerS(d, 2500, rho, mu);
        assertEquals(2500 * 9.80665 * d * d / (18 * mu), v, 1e-12);
        // 1 cm pumice: Newton
        double big = TephraFall.settlingMPerS(0.01, 1000, rho, mu);
        assertEquals(Math.sqrt(3.1 * 1000 * 9.80665 * 0.01 / rho), big, 1e-9);
        // thinner air, faster fall
        assertTrue(TephraFall.settlingMPerS(0.001, 2500, 0.3, mu) > TephraFall.settlingMPerS(0.001, 2500, rho, mu));
    }

    /**
     * The three laws of Bonadonna et al. 1998 meet where each hands over: the velocity is continuous and
     * rises with size. Newton's law takes over at about 1 mm for 2500 kg/m³ at sea level and at 3 to 10 mm
     * at 40 km (their Fig. 2 and text: 800–1200 µm, 3–10 mm).
     */
    @Test
    void settlingIsContinuousAndHandsOverWhereBonadonna1998Put() {
        double mu = TephraFall.airViscosity(288.15);
        double previous = 0;
        for (double d = 1e-6; d < 0.1; d *= 1.01) {
            double v = TephraFall.settlingMPerS(d, 2500, 1.225, mu);
            assertTrue(v > previous, "rises with size at " + d);
            assertTrue(previous == 0 || v / previous < 1.03, "no jump at " + d + ": " + v / previous);
            previous = v;
        }
        assertEquals(1.0e-3, newtonFrom(2500, 1.225, mu), 0.2e-3, "sea level, 2500 kg/m³");
        double mu40 = TephraFall.airViscosity(250.35), rho40 = 0.004;
        for (double rho : new double[] {750, 2500}) {
            double d = newtonFrom(rho, rho40, mu40);
            assertTrue(d > 3e-3 && d < 10e-3, rho + " kg/m³ at 40 km: " + d);
        }
    }

    /** Smallest size (m) that falls by Newton's law. */
    static double newtonFrom(double density, double airDensity, double mu) {
        double lo = 1e-5, hi = 0.1;
        for (int i = 0; i < 100; i++) {
            double d = Math.sqrt(lo * hi);
            if (TephraFall.settlingMPerS(d, density, airDensity, mu) < Math.sqrt(3.1 * density * TephraFall.G * d / airDensity)) lo = d;
            else hi = d;
        }
        return hi;
    }

    @Test
    void sizesSumToOneAndFollowTheCut() {
        double[] s = TephraFall.sizes(1e-3, 2, Double.POSITIVE_INFINITY, 1);
        assertEquals(1, Arrays.stream(s).sum(), 1e-12);
        // median 1 mm is φ 0: the bin at φ 0 is the largest
        int max = 0;
        for (int b = 0; b < TephraFall.BINS; b++) if (s[b] > s[max]) max = b;
        assertEquals(0 - TephraFall.PHI_MIN, max);
        // keeping only the finest half moves the mass to finer bins
        double[] half = TephraFall.sizes(1e-3, 2, Double.POSITIVE_INFINITY, 0.5);
        assertEquals(1, Arrays.stream(half).sum(), 1e-12);
        assertEquals(0, half[0], 1e-12, "nothing coarser than the cut");
        double meanPhi = 0, meanHalf = 0;
        for (int b = 0; b < TephraFall.BINS; b++) {
            meanPhi += s[b] * TephraFall.phi(b);
            meanHalf += half[b] * TephraFall.phi(b);
        }
        assertTrue(meanHalf > meanPhi + 1, meanHalf + " vs " + meanPhi);
    }

    @Test
    void densityRunsFromPumiceToGlass() {
        double[] rho = TephraFall.densities(2400, 0.75, 0);
        assertEquals(600, rho[0], 1e-9);
        assertEquals(600, rho[-1 - TephraFall.PHI_MIN], 1e-9);
        assertEquals(2400, rho[7 - TephraFall.PHI_MIN], 1e-9);
        assertEquals(1500, rho[3 - TephraFall.PHI_MIN], 1e-9, "half way in φ");
    }

    @Test
    void aggregationCoefficientsFollowVanEaton2012() {
        int phi8 = 8 - TephraFall.PHI_MIN, phi4 = TephraFall.FINE_BIN, phi2 = 2 - TephraFall.PHI_MIN, phi0 = -TephraFall.PHI_MIN;
        for (double x : new double[] {0.15, 0.175, 0.25}) {
            for (int b = phi4; b < TephraFall.BINS; b++) assertEquals(1, TephraFall.aggregatedShare(b, x), 1e-12, "fine ash goes whole at " + x);
            assertEquals(0, TephraFall.aggregatedShare(-3 - TephraFall.PHI_MIN, x), "4–11 mm lapilli are never taken");
        }
        // Appendix G at 15–20 wt%, φ 2 bin (1.5 to 2.5): rows 0.35, 0.52, 0.89 averaged 1:2:1
        assertEquals((0.35 + 2 * 0.52 + 0.89) / 4, TephraFall.aggregatedShare(phi2, 0.175), 1e-12);
        assertEquals(1, TephraFall.aggregatedShare(phi8, 0.175), 1e-12);
        assertTrue(TephraFall.aggregatedShare(phi2, 0.125) < TephraFall.aggregatedShare(phi2, 0.225), "wetter aggregates take coarser grains");
        assertTrue(TephraFall.aggregatedShare(phi0, 0.125) == 0 && TephraFall.aggregatedShare(phi0, 0.175) > 0, "mm grains only above 15 wt%");
    }

    @Test
    void wetPlumesAggregateTheirFineAsh() {
        double[] s = TephraFall.sizes(2e-4, 2.5, Double.POSITIVE_INFINITY, 1);
        double[] dry = s.clone();
        assertEquals(0, TephraFall.aggregate(s, 1e6, 0));
        assertEquals(0, s[TephraFall.AGGREGATES]);
        // a release of the critical water's worth makes aggregates of exactly that much water
        double selected = 0;
        for (int b = 0; b < TephraFall.BINS; b++) selected += s[b] * TephraFall.aggregatedShare(b, TephraFall.CRITICAL_LIQUID);
        double need = TephraFall.CRITICAL_LIQUID / (1 - TephraFall.CRITICAL_LIQUID) * selected * 1e6;
        assertEquals(TephraFall.CRITICAL_LIQUID, TephraFall.aggregate(s, 1e6, need), 1e-12);
        assertEquals(selected, s[TephraFall.AGGREGATES], 1e-12);
        assertEquals(1, Arrays.stream(s).sum(), 1e-12);
        // half that water wets half as much ash to the same content
        double[] half = dry.clone();
        assertEquals(TephraFall.CRITICAL_LIQUID, TephraFall.aggregate(half, 1e6, need / 2), 1e-12);
        assertEquals(selected / 2, half[TephraFall.AGGREGATES], 1e-12);
        // more water: wetter aggregates that hold all of it, until they slurry
        double[] wet = dry.clone();
        double x = TephraFall.aggregate(wet, 1e6, 2 * need);
        assertTrue(x > TephraFall.CRITICAL_LIQUID && x < TephraFall.SLURRY_LIQUID, "liquid " + x);
        assertEquals(2 * need, x / (1 - x) * wet[TephraFall.AGGREGATES] * 1e6, 1e-3 * need);
        assertEquals(TephraFall.SLURRY_LIQUID, TephraFall.aggregate(dry.clone(), 1e6, 1e6));
    }

    @Test
    void redoubtTakesItsFineAsh() {
        // Redoubt 2009 event 5 (Van Eaton et al. 2015 Suppl. Table 3): GSD3 by whole-φ row (a row spans from its
        // size to twice it), and the share of each row left as single particles after aggregation (GSD4)
        double[] phi = {10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0, -1, -2, -3, -4, -5};
        double[] gsd3 = {2.24, 1.15, 1.93, 4.01, 7.67, 10.08, 11.54, 16.26, 11.20, 13.96, 10.82, 2.55, 3.06, 2.67, 0.83, 0.04};
        double[] left = {0, 0, 0, 0, 0, 0, 0, 4.14, 8.95, 11.42, 10.27, 2.55, 3.06, 2.67, 0.83, 0.04};
        // their aggregates held 17–29 wt% water; at 17.5 wt% the coefficients give, per row (its centre's bin
        // share averaged with its neighbours'), a taken share near theirs
        double fineThem = 0, fineUs = 0, fine = 0;
        for (int i = 0; i < phi.length; i++) {
            double centre = phi[i] - 0.5;
            int lo = (int) Math.floor(centre) - TephraFall.PHI_MIN, hi = lo + 1;
            double us = 0.5 * (share(lo, 0.175) + share(hi, 0.175));
            double them = gsd3[i] > 0 ? 1 - left[i] / gsd3[i] : 0;
            assertEquals(them, us, 0.25, "row φ " + phi[i] + ": " + us + " vs " + them);
            if (phi[i] >= 3) {
                fine += gsd3[i];
                fineThem += gsd3[i] - left[i];
                fineUs += gsd3[i] * us;
            }
        }
        assertTrue(fineUs / fine >= 0.9 && fineThem / fine >= 0.9, "fine ash (< 250 µm) taken: " + fineUs / fine + " vs " + fineThem / fine);
    }

    private static double share(int bin, double liquid) {
        return bin < 0 ? 0 : TephraFall.aggregatedShare(Math.min(bin, TephraFall.BINS - 1), liquid);
    }

    @Test
    void aggregatesAreWetAndLight() {
        assertEquals(1130, TephraFall.aggregateDryDensity(0.15), 1e-9);
        assertEquals(1130 / 0.85, TephraFall.aggregateDensity(0.15), 1e-9);
        // Redoubt's frozen aggregates: 1600 kg/m³ at 17–29 wt% water
        assertTrue(TephraFall.aggregateDensity(0.17) < 1600 && TephraFall.aggregateDensity(0.25) > 1600);
        assertEquals(TephraFall.aggregateDensity(TephraFall.CRITICAL_LIQUID), TephraFall.densities(2400, 0.7, 0)[TephraFall.AGGREGATES], 1e-9);
    }

    @Test
    void saturationFollowsBolton() {
        double q = TephraFall.saturationSpecificHumidity(293.15, 101_325);
        assertEquals(0.0145, q, 0.0005, "about 14.5 g/kg at 20 °C");
    }

    // ---- the Tephra2 reference case ----

    /** Tephra2's example run (inputs/tephra2.conf): the best fit of Colima 1913's fall. */
    static final double VENT_E = 645110, VENT_N = 2158088, VENT_Z = 3850, PLUME_Z = 24000, ALPHA = 1.04487, BETA = 1.46425, MASS = 1.43693e11,
            PHI_LO = -7, PHI_HI = 7, MEDIAN = 1.75841, SIGMA = 2.38074, EDDY = 0.04, DIFFUSION = 5138, THRESHOLD = 1419, LITHIC = 2700,
            PUMICE = 1024, GROUND_Z = 2500;
    static final int STEPS = 75;
    /** Its wind (inputs/wind1): height a.s.l. (m), speed (m/s), the azimuth it blows towards (°). */
    static final double[][] WIND = {{149, 3.00, 156.00}, {817, 2.90, 139.20}, {1538, 1.60, 90.00}, {3158, 8.00, 10.80}, {4403, 10.90, 10.10},
            {5841, 14.00, 30.00}, {7539, 19.50, 25.20}, {9624, 19.10, 27.40}, {10881, 20.20, 30.40}, {12348, 23.90, 30.60}, {14142, 24.60, 40.60},
            {16551, 18.40, 35.50}, {18622, 7.50, 62.10}, {20633, 2.30, 61.20}, {23749, 8.80, 42.70}, {26296, 16.50, 70.90}, {30822, 18.90, 89.10}};

    /** Tephra2's air: 1.293 e^{−z/8200} kg/m³, a fixed viscosity, the wind file interpolated linearly (speed and azimuth, as Tephra2 does). */
    static TephraFall.Air tephra2Air() {
        double ground = GROUND_Z - VENT_Z;
        int n = (int) Math.ceil((PLUME_Z + 1000 - GROUND_Z) / TephraFall.LEVEL_M) + 1;
        double[] rho = new double[n], mu = new double[n], wx = new double[n], wz = new double[n];
        for (int i = 0; i < n; i++) {
            double z = GROUND_Z + i * TephraFall.LEVEL_M;
            rho[i] = 1.293 * Math.exp(-z / 8200);
            mu[i] = 0.000018325;
            double[] w = wind(z);
            double to = Math.toRadians(w[1]);
            wx[i] = w[0] * Math.sin(to); // east
            wz[i] = -w[0] * Math.cos(to); // +z is south
        }
        return new TephraFall.Air(ground, rho, mu, wx, wz);
    }

    static double[] wind(double z) {
        if (z <= WIND[0][0]) return new double[] {WIND[0][1], WIND[0][2]};
        for (int i = 1; i < WIND.length; i++) {
            if (z <= WIND[i][0]) {
                double f = (z - WIND[i - 1][0]) / (WIND[i][0] - WIND[i - 1][0]);
                return new double[] {WIND[i - 1][1] + f * (WIND[i][1] - WIND[i - 1][1]), WIND[i - 1][2] + f * (WIND[i][2] - WIND[i - 1][2])};
            }
        }
        double[] last = WIND[WIND.length - 1];
        return new double[] {last[1], last[2]};
    }

    /**
     * Tephra2's release and spreading built from the kernel's pieces: 75 φ steps of a normal in φ, Tephra2's
     * density by size, 75 heights under a beta release profile, and its two diffusion laws with their
     * diffusion times (Tephra2's tephra2_calc.c, read).
     */
    static TephraFall.Puff[] tephra2Puffs() {
        TephraFall.Air air = tephra2Air();
        List<TephraFall.Puff> out = new ArrayList<>();
        double partWidth = (PHI_HI - PHI_LO) / STEPS, colWidth = (PLUME_Z - VENT_Z) / STEPS;
        double[] grain = new double[STEPS], col = new double[STEPS];
        double gsum = 0, csum = 0;
        for (int i = 0; i < STEPS; i++) {
            double y = PHI_LO + i * partWidth;
            grain[i] = Math.exp(-(y - MEDIAN) * (y - MEDIAN) / (2 * SIGMA * SIGMA));
            gsum += grain[i];
            double x = Math.min((i + 1.0) / STEPS, 1 - 0.001);
            col[i] = Math.pow(x, ALPHA - 1) * Math.pow(1 - x, BETA - 1);
            csum += col[i];
        }
        double[] drift = new double[2];
        for (int i = 0; i < STEPS; i++) {
            double y = PHI_LO + i * partWidth;
            double d = 1e-3 * Math.pow(2, -y);
            double rho = y >= 7 ? LITHIC : y <= -1 ? PUMICE : LITHIC - (LITHIC - PUMICE) * (y - 7) / (-1 - 7);
            TephraFall.Fall fall = new TephraFall.Fall(air, d, rho);
            for (int j = 0; j < STEPS; j++) {
                double h = (j + 1) * colWidth;
                double m = MASS * grain[i] / gsum * col[j] / csum;
                double t = fall.from(h, drift);
                double s2 = t >= THRESHOLD ? 0.8 * EDDY * Math.pow(t + Math.pow(0.2 * h * h, 0.4), 2.5)
                        : 2 * DIFFUSION * (t + 0.0032 * h * h / DIFFUSION);
                out.add(new TephraFall.Puff(0, m, drift[0], drift[1], s2, t));
            }
        }
        return out.toArray(new TephraFall.Puff[0]);
    }

    /** The field data: easting, northing, load (kg/m²). */
    static List<double[]> colima() throws IOException {
        List<double[]> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(TephraFallTest.class.getResourceAsStream("/tephra/colima1913.xyz"),
                StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] f = line.split("\\s+");
                rows.add(new double[] {Double.parseDouble(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[3])});
            }
        }
        return rows;
    }

    /**
     * The kernel only: the settling ({@link TephraFall.Fall}) and the Gaussian sum ({@link TephraFall#load}) under Tephra2's
     * own release, sizes and diffusion laws, built here. Typhon's umbrella release and power-law spreading are not in it.
     */
    @Test
    void theKernelWithTephra2sOwnReleaseAndDiffusionFitsColima1913() throws IOException {
        TephraFall.Puff[] puffs = tephra2Puffs();
        List<double[]> data = colima();
        assertEquals(59, data.size());
        double sq = 0, sumObs = 0;
        int n = 0, within2 = 0, near = 0;
        StringBuilder report = new StringBuilder();
        for (double[] p : data) {
            double model = TephraFall.load(puffs, p[0] - VENT_E, -(p[1] - VENT_N));
            sq += (model - p[2]) * (model - p[2]);
            sumObs += p[2];
            n++;
            if (p[2] >= 50) {
                near++;
                if (model >= p[2] / 2 && model <= p[2] * 2) within2++;
            }
            report.append(String.format("%.0f %.0f obs %.4g model %.4g%n", p[0], p[1], p[2], model));
        }
        double rmse = Math.sqrt(sq / n);
        System.out.println(report + "RMSE " + rmse + " mean obs " + sumObs / n + " proximal within 2x " + within2 + "/" + near);
        // Tephra2's inversion fits by RMSE, so the proximal loads carry it; the distal traces of a few kg/m² do not fit
        // there either (their scatter is the wind of one day standing for the whole eruption)
        assertTrue(within2 >= 0.85 * near, "proximal within a factor 2: " + within2 + " of " + near);
        assertTrue(rmse < 0.6 * sumObs / n, "RMSE " + rmse + " against a mean load of " + sumObs / n);
    }
}
