package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.DoubleUnaryOperator;

import org.junit.jupiter.api.Test;

/** The ground load of a density current (products plan P13a): the dense layer's uniform load and the surge's profile. */
class ImpactTest {
    /** Kelfoun et al. 2017's Merapi values (Table 1): ρg 0.64, ρp 2400, dp 0.25 mm. */
    static final double RHO_G = 0.64, RHO_P = 2400, DP = DiluteLayer.FITTED_DIAMETER_M;

    /**
     * ∫ g dy over 0..z of a surge's profile, taken apart from the class: midpoints up to y0, then in ln y up to H/2 and in
     * r = ((H − y) / (H/2))^¼ from H/2 to H, where the Rouse factor's (H − y)^Pn is smooth in r. Composite Simpson, each
     * piece cut at z.
     */
    static double integrate(Impact.Surge s, DoubleUnaryOperator g, double z) {
        double h = s.thicknessM, y0 = s.y0, mid = h / 2, top = Math.min(z, h);
        int n = 200_000;
        double sum = 0, low = Math.min(top, y0);
        for (int i = 0; i < n; i++) sum += g.applyAsDouble((i + 0.5) * low / n) * low / n;
        if (top > y0) sum += simpson(Math.log(y0), Math.log(Math.min(top, mid)), n, v -> {
            double y = Math.exp(v);
            return g.applyAsDouble(y) * y;
        });
        // y = H − (H/2) r⁴, dy = −2 H r³ dr: r from 1 (y = H/2) down to r(top)
        if (top > mid) sum += simpson(Math.sqrt(Math.sqrt((h - top) / mid)), 1, n, r -> {
            double y = h - mid * r * r * r * r;
            return y < h ? g.applyAsDouble(y) * 2 * h * r * r * r : 0;
        });
        return sum;
    }

    static double integrate(Impact.Surge s, DoubleUnaryOperator g) {
        return integrate(s, g, s.thicknessM);
    }

    static double simpson(double a, double b, int n, DoubleUnaryOperator f) {
        double step = (b - a) / n, sum = 0;
        for (int i = 0; i <= n; i++) sum += (i == 0 || i == n ? 1 : i % 2 == 1 ? 4 : 2) * f.applyAsDouble(a + i * step);
        return sum * step / 3;
    }

    static Impact.Surge surge(double rhoS, double speed, double hs, double cd) {
        return Impact.surge(rhoS, speed, hs, DiluteLayer.settlingSpeed(RHO_P, rhoS, DP, cd), RHO_G, RHO_P);
    }

    /**
     * The profile's means against the solver's depth averages. Rewritten for the owner's decision on the C0 cap (products
     * P13a's question): the mean speed is |v| (u* set for it); the mean density is ρs unless C0 reached the lamina's 0.7,
     * where it holds less (the slow case, whose C0 was 11.6 before the cap).
     */
    @Test
    void theProfilesMeansAreTheSolversDepthAverages() {
        double[][] cases = {
                // ρs, |v|, hs, Cd
                {5, 20, 100, 25}, {3, 25, 50, 32}, {8, 40, 200, 32}, {1.5, 5, 2, 32}, {20, 60, 30, 25}, {5, 0.5, 80, 32}};
        int capped = 0;
        for (double[] c : cases) {
            Impact.Surge s = surge(c[0], c[1], c[2], c[3]);
            double rho = integrate(s, s::densityKgPerM3) / s.thicknessM, u = integrate(s, s::speedMPerS) / s.thicknessM;
            double ash = integrate(s, s::ashKgPerM3) / s.thicknessM;
            System.out.printf("rho_s %.2f, |v| %.1f, hs %.0f: u* %.3f m/s, Pn %.4f, C0 %.4g; mean rho %.6f (held %.6f), mean U %.6f; at the ground "
                            + "%.2f kg/m3 at %.2f m/s, %.4g Pa; at 1.5 m %.2f kg/m3 at %.2f m/s, %.4g Pa%n", c[0], c[1], c[2], s.shearSpeed, s.rouse, s.c0,
                    rho, s.heldDensity, u, s.densityKgPerM3(0), s.speedMPerS(0), s.pressurePa(0), s.densityKgPerM3(1.5), s.speedMPerS(1.5),
                    s.pressurePa(1.5));
            assertEquals(c[1], u, 1e-6 * c[1], "the mean speed over hs is |v|");
            assertTrue(s.c0 <= Impact.LAMINA_CONCENTRATION, "C0 never above the lamina's");
            assertEquals(s.heldDensity, rho, 1e-6 * c[0], "the mean density is what the profile holds");
            assertEquals((s.heldDensity - RHO_G) * RHO_P / (RHO_P - RHO_G), ash, 1e-6 * c[0], "the particles' mean is that less its gas");
            if (s.c0 < Impact.LAMINA_CONCENTRATION) assertEquals(c[0], rho, 1e-6 * c[0], "below the cap the mean density over hs is rho_s");
            else {
                capped++;
                assertTrue(rho < c[0], "at the cap it holds less than rho_s");
            }
            // the loads against the same quadrature
            for (double z : new double[] {0.005, 0.5, 2, 0.37 * c[2], 0.99 * c[2], 2 * c[2]}) {
                double force = integrate(s, s::pressurePa, z), moment = integrate(s, y -> s.pressurePa(y) * y, z);
                assertEquals(force, s.forceNPerM(z), 1e-6 * s.forceNPerM(c[2]) + 1e-9, "force to " + z + " m");
                assertEquals(moment, s.momentNmPerM(z), 1e-6 * s.momentNmPerM(c[2]) + 1e-9, "moment to " + z + " m");
            }
        }
        assertTrue(capped > 0, "the slow surge reaches the cap");
    }

    @Test
    void theDenseLayerLoadsUniformlyUpToItsThickness() {
        double rho = 1600, u = 15, h = 3, p = 0.5 * rho * u * u;
        Impact.Profile d = Impact.dense(rho, u, h);
        for (double y : new double[] {0, 0.5, 1.7, 2.999}) assertEquals(p, d.pressurePa(y), 1e-9 * p, "uniform at " + y);
        assertEquals(0, d.pressurePa(3.2), "nothing above h");
        assertEquals(p, d.loadPa(0, 2), 1e-9 * p, "a face within the layer");
        assertEquals(p * 1 / 2, d.loadPa(2, 4), 1e-9 * p, "a face half in it");
        assertEquals(p * h, d.forceNPerM(10), 1e-9 * p, "the force of the whole layer");
        assertEquals(rho, d.ashKgPerM3(1), 1e-12, "the bulk at a breathing height within it");
    }

    @Test
    void theMomentOfAUniformLoadIsPzSquaredOverTwo() {
        double rho = 1200, u = 10, p = 0.5 * rho * u * u;
        Impact.Profile d = Impact.dense(rho, u, 50);
        for (double z : new double[] {0.1, 1, 7.5, 30}) assertEquals(p * z * z / 2, d.momentNmPerM(z), 1e-9 * p * z * z, "M(" + z + ")");
        Impact.Profile thin = Impact.dense(rho, u, 2);
        assertEquals(p * 2 * 2 / 2, thin.momentNmPerM(8), 1e-9 * p, "a layer thinner than the object loads only its lower part");
    }

    @Test
    void merapiKaliadem() {
        // Kelfoun et al. 2017 (read): the depth average gave about 1 kPa at Kaliadem on 5 November 2010, against 15 kPa from
        // the damage (Jenkins et al. 2013, cited there; not read, verify). The 5 November fit: Cd 25; the surge
        // "about 100 m thick", its density about 5 kg/m³ (Jenkins et al. 2013 as cited); |v| from ½ ρs v² = 1 kPa
        double rhoS = 5, hs = 100, v = Math.sqrt(2 * 1000 / rhoS);
        Impact.Surge s = surge(rhoS, v, hs, 25);
        double ground = s.pressurePa(0), person = s.loadPa(0, 2), wall = s.loadPa(0, 10), peak = 0, peakY = 0;
        for (double y = 0; y < hs; y += 0.05) {
            if (s.pressurePa(y) > peak) {
                peak = s.pressurePa(y);
                peakY = y;
            }
        }
        System.out.printf("Kaliadem: depth average %.0f Pa (|v| %.1f m/s); Pn %.4f, C0 %.4g; ground %.0f Pa, mean over 0-2 m %.0f Pa, over 0-10 m %.0f Pa, "
                + "peak %.0f Pa at %.1f m; against 15 kPa from damage (verify): ground/15 kPa %.3f%n", 0.5 * rhoS * v * v, v, s.rouse, s.c0, ground, person,
                wall, peak, peakY, ground / 15_000);
        assertEquals(1000, 0.5 * rhoS * v * v, 1e-9, "the depth average is Kelfoun et al. 2017's 1 kPa");
        assertTrue(ground > 0 && peak >= ground, "a load at the ground");
    }

    @Test
    void pompeiiUnderOneKilopascalOverTheLowestTenMetres() {
        // Dellino et al. 2021 (read): EU4 at Pompeii; integrated over the first 10 m the dynamic pressure is under 1 kPa.
        // Their inputs: juvenile clasts 0.40 mm, 2200 kg/m³, Cd 1.73 (Table 2); mean concentration 0.001; gas 5.8 % magmatic
        // at 0.2 kg/m³ and 94.1 % air at 1.2 kg/m³; H = Hdep / Csf = 0.23 m / 0.001 (Csf taken as the printed mean). The
        // velocity "a few tens m/s" (Fig. 2a, not printed): 30 m/s taken for the mean (flag).
        double rhoG = 0.058 * 0.2 + 0.941 * 1.2, rhoP = 2200, c = 0.001, rhoS = rhoG + c * (rhoP - rhoG), hs = 0.23 / c;
        double w = DiluteLayer.settlingSpeed(rhoP, rhoS, 0.40e-3, 1.73);
        double asserted = Double.NaN;
        for (double v : new double[] {20, 30, 40}) {
            Impact.Surge s = Impact.surge(rhoS, v, hs, w, rhoG, rhoP);
            double ten = s.loadPa(0, 10);
            System.out.printf("Pompeii at |v| %.0f m/s: rho_s %.3f, hs %.0f m, w_t %.3f m/s, u* %.3f m/s, Pn %.3f (Dellino et al. 2021: 2.5 at the "
                    + "onset of sedimentation), C0 %.4g, held rho %.3f; ground %.0f Pa, C(2 m) %.2e, mean over 0-10 m %.0f Pa (under 1000)%n", v, rhoS,
                    hs, w, s.shearSpeed, s.rouse, s.c0, s.heldDensity, s.pressurePa(0), s.concentration(2), ten);
            if (v == 30) asserted = ten;
        }
        assertTrue(asserted < 1000, "under 1 kPa over the lowest 10 m at 30 m/s: " + asserted);
    }
}
