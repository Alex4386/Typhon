package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.field.Iapws97;
import org.junit.jupiter.api.Test;

/** Magma–water mixing by Wohletz's method, on IAPWS-IF97 water. */
class MagmaWaterTest {
    static final double CW = 4186, CM = 0.25 * CW, AIR = 101_325;

    /** IF97 region 1, the release's Table 5: h, u, s, v, cp to 9 digits. */
    @Test
    void region1MatchesTheReleasesVerificationTable() {
        check(true, 3e6, 300, 0.100215168e-2, 0.115331273e3, 0.112324818e3, 0.392294792, 0.417301218e1);
        check(true, 80e6, 300, 0.971180894e-3, 0.184142828e3, 0.106448356e3, 0.368563852, 0.401008987e1);
        check(true, 3e6, 500, 0.120241800e-2, 0.975542239e3, 0.971934985e3, 0.258041912e1, 0.465580682e1);
    }

    /** IF97 region 2, the release's Table 15. */
    @Test
    void region2MatchesTheReleasesVerificationTable() {
        check(false, 3.5e3, 300, 0.394913866e2, 0.254991145e4, 0.241169160e4, 0.852238967e1, 0.191300162e1);
        check(false, 3.5e3, 700, 0.923015898e2, 0.333568375e4, 0.301262819e4, 0.101749996e2, 0.208141274e1);
        check(false, 30e6, 700, 0.542946619e-2, 0.263149474e4, 0.246861076e4, 0.517540298e1, 0.103505092e2);
    }

    /** IF97 region 4, the release's Tables 35 and 36. */
    @Test
    void region4MatchesTheReleasesVerificationTables() {
        assertEquals(0.353658941e-2, Iapws97.saturationPressurePa(300) / 1e6, 1e-8 * 0.353658941e-2);
        assertEquals(0.263889776e1, Iapws97.saturationPressurePa(500) / 1e6, 1e-8 * 0.263889776e1);
        assertEquals(0.123443146e2, Iapws97.saturationPressurePa(600) / 1e6, 1e-8 * 0.123443146e2);
        assertEquals(0.372755919e3, Iapws97.saturationTemperatureK(0.1e6), 1e-6);
        assertEquals(0.453035632e3, Iapws97.saturationTemperatureK(1e6), 1e-6);
        assertEquals(0.584149488e3, Iapws97.saturationTemperatureK(10e6), 1e-6);
    }

    /**
     * A peak asked for has those of the pressures a few quanta either side solved on a thread of their own; each is the peak
     * a search on the spot gives, to the bit.
     */
    @Test
    void thePeaksOfTheNextPressuresAreSolvedAheadAndAreThoseSolvedWhenAsked() throws InterruptedException {
        // a magma temperature no other test asks for, so that nothing is cached for it yet
        MagmaWater.Conditions at = new MagmaWater.Conditions(1377, CM, 290, 1.3e6, AIR).quantised();
        MagmaWater.peak(at);
        double step = Math.log(at.pressurePa()) * 100;
        for (int d = -MagmaWater.AHEAD; d <= MagmaWater.AHEAD; d++) {
            if (d == 0) continue;
            MagmaWater.Conditions n = new MagmaWater.Conditions(1377, CM, 290, Math.exp((step + d) / 100), AIR).quantised();
            MagmaWater.Peak ahead = null;
            for (long end = System.nanoTime() + 30_000_000_000L; ahead == null && System.nanoTime() < end; ) {
                ahead = MagmaWater.cached(n);
                if (ahead == null) Thread.sleep(5);
            }
            assertNotNull(ahead, "the peak " + d + " quanta away is solved ahead");
            assertEquals(MagmaWater.search(n), ahead, "and is the one a search gives");
        }
    }

    private static void check(boolean liquid, double p, double t, double v, double hKj, double uKj, double sKj, double cpKj) {
        double[] o = new double[5];
        if (liquid) Iapws97.region1(p, t, o);
        else Iapws97.region2(p, t, o);
        String at = (liquid ? "region 1 " : "region 2 ") + p + " Pa " + t + " K";
        assertEquals(v, o[Iapws97.V], 1e-8 * v, "v " + at);
        assertEquals(hKj * 1e3, o[Iapws97.H], 1e-8 * hKj * 1e3, "h " + at);
        assertEquals(uKj * 1e3, o[Iapws97.U], 1e-8 * uKj * 1e3, "u " + at);
        assertEquals(sKj * 1e3, o[Iapws97.S], 1e-8 * sKj * 1e3, "s " + at);
        assertEquals(cpKj * 1e3, o[Iapws97.CP], 1e-8 * cpKj * 1e3, "cp " + at);
    }

    /** Wet sand of Wohletz 2002's Fig. 1b: 20 % water by mass, grains with the magma's heat capacity, both at 298 K. */
    static MagmaWater.Conditions sand(double magmaK, double pressurePa) {
        return new MagmaWater.Conditions(magmaK, CM, 298, pressurePa, AIR, 0.8 / 0.2, CM);
    }

    /** Wohletz 2002 eq. 8: Te = (Rs Cs Ts + Cm Tm) / (Rs Cs + Cm), Cs = xw Cw + (1 − xw) Cs' (eq. 7), no phase change. */
    static double eq8(double rs, double magmaK) {
        double cs = 0.2 * CW + 0.8 * CM;
        return (rs * cs * 298 + CM * magmaK) / (rs * cs + CM);
    }

    /**
     * Equilibrium temperature against Wohletz 2002 eq. 8, at the air's pressure. Where the water stays liquid it is eq. 8 (to
     * the half kelvin: IF97's heat capacity against 4186). Where it boils it is lower, by the latent heat eq. 8 leaves out.
     * Wohletz: Te exceeds water's critical temperature for Rs below about 1 with basalt (1473 K), 0.5 with rhyolite (1173 K).
     */
    @Test
    void theEquilibriumTemperatureIsWohletzsEquation8WithTheLatentHeat() {
        for (double tm : new double[] {1473, 1173}) {
            for (double rs : new double[] {20, 50}) {
                double te = MagmaWater.mix(0.2 * rs, sand(tm, AIR)).temperatureK();
                assertEquals(eq8(rs, tm), te, 0.5, "liquid at Rs " + rs);
            }
            for (double rs : new double[] {0.1, 0.5, 1, 2}) {
                MagmaWater.Mix m = MagmaWater.mix(0.2 * rs, sand(tm, AIR));
                assertTrue(m.steamShare() > 0 && m.temperatureK() < eq8(rs, tm), "boiled at Rs " + rs + ": " + m);
            }
        }
        assertEquals(1, crossing(1473), 0.3, "basalt");
        assertEquals(0.5, crossing(1173), 0.15, "rhyolite");
    }

    /** Rs where the equilibrium temperature falls through 647 K, by bisection on log Rs. */
    private static double crossing(double magmaK) {
        double lo = Math.log(0.01), hi = Math.log(100);
        for (int i = 0; i < 60; i++) {
            double mid = (lo + hi) / 2;
            if (MagmaWater.mix(0.2 * Math.exp(mid), sand(magmaK, AIR)).temperatureK() > 647) lo = mid;
            else hi = mid;
        }
        return Math.exp((lo + hi) / 2);
    }

    /**
     * No water, no work. With water the conversion rises to one peak and falls past it. Pure water peaks near Sheridan &amp;
     * Wohletz's 0.3 (Wohletz &amp; Sheridan 1983 Fig. 10, a schematic: between 0.1 and 1 here); wet sand converts less and
     * peaks near Rs = 1 (Wohletz 2002 Fig. 2: between 0.5 and 2 here).
     *
     * <p>From a confining pressure of about 1 MPa the peak is the only one. Below, the curve has a lower shoulder before it,
     * where the expanding steam just stays dry (5 % lower at 0.2 MPa); past the peak it falls all the same, to the
     * negligible work of the liquid's decompression where the water never boils.
     */
    @Test
    void theConversionHasOneInteriorPeak() {
        for (double tm : new double[] {1473, 1173}) {
            for (double p : new double[] {2e5, 2e6, 1e7}) {
                MagmaWater.Conditions water = new MagmaWater.Conditions(tm, CM, 298, p, AIR);
                assertEquals(0, MagmaWater.mix(0, water).conversion());
                MagmaWater.Peak peak = MagmaWater.peak(water);
                assertTrue(peak.ratio() > 0.1 && peak.ratio() < 1, "pure water's peak " + peak + " at " + tm + " K, " + p + " Pa");
                // up to the peak it rises (from 1 MPa), past it it falls
                double last = 0;
                for (double r = 1e-3; r < 3; r *= 1.05) {
                    double eta = MagmaWater.mix(r, water).conversion();
                    String at = r + " (" + eta + ") at " + tm + " K, " + p + " Pa, peak " + peak;
                    assertTrue(eta <= peak.conversion() + 1e-12, "the peak is the most: " + at);
                    // where it no longer boils, the liquid's own decompression is all that is left: under a thousandth of the peak
                    if (r / 1.05 > peak.ratio() && last > 1e-3 * peak.conversion()) assertTrue(eta < last, "falls past the peak: " + at);
                    else if (r < peak.ratio() && p >= 1e6) assertTrue(eta > last, "rises to the peak: " + at);
                    last = eta;
                }
                MagmaWater.Peak wet = MagmaWater.peak(sand(tm, p));
                double rs = wet.ratio() / 0.2;
                assertTrue(rs > 0.5 && rs < 2, "wet sand's peak at Rs " + rs);
                assertTrue(wet.conversion() < peak.conversion(), "wet sand converts less");
            }
        }
    }

    /** The more water, the more of it is left liquid after the expansion: none at a trace, all of it where it never boiled. */
    @Test
    void theCondensedShareRisesWithTheRatio() {
        MagmaWater.Conditions water = new MagmaWater.Conditions(1473, CM, 298, 2e6, AIR);
        double last = -1;
        for (double r = 1e-2; r < 30; r *= 1.3) {
            double c = MagmaWater.mix(r, water).condensedShare();
            assertTrue(c >= last, "at " + r);
            last = c;
        }
        assertEquals(0, MagmaWater.mix(0.01, water).condensedShare());
        assertEquals(1, last);
    }

    /** Above the region-3 boundary the pressure is held there; the equilibrium pressure says so. */
    @Test
    void thePressureIsHeldBelowRegion3() {
        MagmaWater.Mix m = MagmaWater.mix(0.3, new MagmaWater.Conditions(1473, CM, 298, 60e6, AIR));
        assertEquals(Iapws97.MAX_PRESSURE_PA, m.pressurePa(), 0.01 * Iapws97.MAX_PRESSURE_PA);
        assertTrue(m.pressurePa() <= Iapws97.MAX_PRESSURE_PA);
    }
}
