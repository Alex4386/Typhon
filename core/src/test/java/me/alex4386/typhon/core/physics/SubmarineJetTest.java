package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import me.alex4386.typhon.core.field.Iapws97;

/**
 * Head &amp; Wilson 2003, Table 5(a) and 5(b), from their own inputs. Their ρ_m and u_v are given to the kg/m³ and the m/s, and
 * the rock's specific heat as "~1200" J/kg/K, to two figures. Each row is checked against the band the model spans over those
 * inputs ± half their last digit (and the seawater's 1026 kg/m³ to the kg/m³), widened by half the last digit of the value checked: the tolerance their rounding leaves,
 * nothing more. Their h_f is u² / 2g of their u before rounding, so it is widened by what the printed u's half digit makes of
 * it too.
 *
 * <p>One value is not checked so: T_e at 50 m in (a). Their 5 °C is not what their eq. 20 gives with their inputs; by hand,
 * 1.52 MJ of heat per kg of jet into the 122 kg of sea it took in warms that sea by about 3 K, and so does the model. It is
 * checked as that hand sum instead.
 */
class SubmarineJetTest {
    /** Head &amp; Wilson's seawater, gravity, magma temperature and melt density (sections 2.3 and 2.5). */
    static final double SEA = 1026, G = 9.8, T = 1528, MELT = 2700, ROCK_CP = 1200, SEA_K = 273.15, AIR_PA = 101325;

    /** dv (m), ρm (kg/m³), uv (m/s), then ρ (kg/m³), u (m/s), h_f (m), T_e (°C). */
    static final double[][] VERY_RICH = {
            {50, 21, 450, 1031, 41, 84, 5},
            {250, 92, 340, 1049, 64, 206, 13},
            {500, 181, 275, 1072, 71, 260, 26},
            {750, 269, 230, 1094, 72, 265, 39},
            {1000, 355, 193, 1116, 69, 242, 52},
            {1250, 440, 161, 1137, 63, 201, 63},
            {1500, 522, 128, 1158, 54, 151, 76},
            {1750, 601, 94, 1179, 43, 94, 87},
            {2000, 680, 54, 1199, 26, 33, 98}};
    static final double[][] MODERATE = {
            {50, 80, 177, 1046, 31.0, 49.0, 11},
            {100, 149, 147, 1063, 34.7, 61.4, 21},
            {200, 288, 108, 1098, 34.9, 62.1, 41},
            {300, 427, 78, 1133, 30.4, 47.0, 61},
            {400, 565, 50, 1167, 22.1, 24.9, 82}};

    /**
     * The exsolved H2O and CO2 (mass shares) at which their gas fills 75 % of the volume: eqs. 1–4 with the solubilities of
     * eqs. 7 and 8, solved for the pressure as they do.
     */
    static double[] exsolved(double h2oWt, double co2Wt) {
        double lo = 1e5, hi = 1e8;
        for (int i = 0; i < 200; i++) {
            double p = 0.5 * (lo + hi);
            double[] n = at(p, h2oWt, co2Wt);
            double gas = (n[0] / 18.02 + n[1] / 44.00) * 8314 * T / p, melt = (1 - n[0] - n[1]) / MELT;
            if (gas > 3 * melt) lo = p;
            else hi = p;
        }
        return at(0.5 * (lo + hi), h2oWt, co2Wt);
    }

    private static double[] at(double p, double h2oWt, double co2Wt) {
        return new double[] {Math.max(0, h2oWt / 100 - 6.8e-8 * Math.pow(p, 0.7)), Math.max(0, co2Wt / 100 - (5.9e-12 * p + 5e-6))};
    }

    @Test
    void theirFragmentationLevelIsReproduced() {
        // "Pf = 21.557 MPa, at which pressure nc = 5.3867 wt% CO2 and ns = 0.9752 wt% H2O"
        double[] n = exsolved(1.9, 5.4);
        assertEquals(0.009752, n[0], 0.000005);
        assertEquals(0.053867, n[1], 0.000005);
    }

    @Test
    void tableFiveAIsReproduced() {
        check(VERY_RICH, exsolved(1.9, 5.4), 1, 1);
    }

    @Test
    void tableFiveBIsReproduced() {
        check(MODERATE, exsolved(0.54, 1.4), 0.1, 0.1);
    }

    private static void check(double[][] table, double[] n, double uDigit, double hDigit) {
        for (double[] row : table) {
            double dv = row[0], pressure = AIR_PA + SEA * G * dv;
            double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
            double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            // the corners of ρm ± 0.5, uv ± 0.5, c_r ± 50 and ρw ± 0.5
            for (int corner = 0; corner < 16; corner++) {
                double dr = (corner & 1) == 0 ? -0.5 : 0.5, du = (corner & 2) == 0 ? -0.5 : 0.5, cr = ROCK_CP + ((corner & 4) == 0 ? -50 : 50);
                double sea = SEA + ((corner & 8) == 0 ? -0.5 : 0.5);
                SubmarineJet.Mixed m = SubmarineJet.mix(row[1] + dr, row[2] + du, T, n[0], n[1], 0, MELT, cr, pressure, sea, SEA_K);
                double[] v = {m.densityKgPerM3(), m.speedMPerS(), m.speedMPerS() * m.speedMPerS() / (2 * G), m.temperatureK() - 273.15};
                for (int k = 0; k < 4; k++) {
                    lo[k] = Math.min(lo[k], v[k]);
                    hi[k] = Math.max(hi[k], v[k]);
                }
                double boiling = Iapws97.saturationTemperatureK(Math.min(pressure, Iapws97.MAX_PRESSURE_PA));
                assertTrue(m.temperatureK() < boiling - 50, dv + " m: the mix stays far below boiling, " + m.temperatureK());
            }
            // their h_f is u² / 2g of their u before it was rounded: it may sit anywhere over the printed u ± half its digit
            double u = row[4], spread = ((u + uDigit / 2) * (u + uDigit / 2) - u * u) / (2 * G);
            double[] digit = {1, uDigit, hDigit + 2 * spread, 1};
            String[] name = {"density", "speed", "rise", "temperature"};
            for (int k = 0; k < 4; k++) {
                if (k == 3 && table == VERY_RICH && dv == 50) continue; // their 5 °C: see the class comment and the test below
                double want = row[3 + k];
                assertTrue(want >= lo[k] - digit[k] / 2 && want <= hi[k] + digit[k] / 2,
                        dv + " m " + name[k] + ": theirs " + want + ", the model " + lo[k] + " to " + hi[k]);
            }
        }
    }

    /**
     * Eq. 20 at 50 m in (a) by hand: per kg of jet the rock gives c_r (T − T_e), the CO2 c_c (T − T_e), the steam about 5.87 MJ
     * (IF97 at 1528 K and 0.6 MPa, down to liquid at 276 K); the sea taken in is ρ_w (5/2 / ρ_m − n_r / β_m − n_s / ρ_w) and warms
     * at 4.21 kJ/kg/K (IF97 near 0 °C). Their 5 °C would need 1.7 times that heat.
     */
    @Test
    void theFiftyMetreTemperatureIsEquationTwenty() {
        double[] n = exsolved(1.9, 5.4);
        double nr = 1 - n[0] - n[1], pressure = AIR_PA + SEA * G * 50;
        double sea = SEA * (2.5 / 21 - nr / MELT - n[0] / SEA);
        double rise = 3; // K, the first guess; the heat is nearly the same for any rise of a few kelvin
        for (int i = 0; i < 3; i++) {
            double heat = (nr * ROCK_CP + n[1] * SubmarineJet.CO2_HEAT_CAPACITY) * (T - SEA_K - rise) + n[0] * 5.87e6;
            rise = heat / (sea * 4210);
        }
        SubmarineJet.Mixed m = SubmarineJet.mix(21, 450, T, n[0], n[1], 0, MELT, ROCK_CP, pressure, SEA, SEA_K);
        assertEquals(rise, m.temperatureK() - SEA_K, 0.05 * rise, "by hand " + rise + " K over the sea; theirs 5 K");
    }

    @Test
    void aJetFromFiftyMetresPassesTheSurfaceOnlyWhenVolatileRich() {
        double pressure = AIR_PA + SEA * G * 50;
        double[] a = exsolved(1.9, 5.4), b = exsolved(0.54, 1.4);
        SubmarineJet.Mixed rich = SubmarineJet.mix(21, 450, T, a[0], a[1], 0, MELT, ROCK_CP, pressure, SEA, SEA_K);
        SubmarineJet.Mixed moderate = SubmarineJet.mix(80, 177, T, b[0], b[1], 0, MELT, ROCK_CP, pressure, SEA, SEA_K);
        assertTrue(rich.riseM() > 50 && rich.surfaceSpeedMPerS(50) > 0, "overshoots by about 34 m: " + rich.riseM());
        assertTrue(moderate.riseM() < 50 && moderate.surfaceSpeedMPerS(50) == 0, "fails by about 1 m: " + moderate.riseM());
        assertEquals(2 * moderate.riseM(), moderate.runoutM(), 1e-12);
    }

    @Test
    void theMixedShareIsTheDepthOverSixWidths() {
        assertEquals(0, SubmarineJet.mixedShare(4, 0));
        assertEquals(0.5, SubmarineJet.mixedShare(4, 12), 1e-15);
        assertEquals(1, SubmarineJet.mixedShare(4, 24));
        assertEquals(1, SubmarineJet.mixedShare(4, 500));
    }
}
