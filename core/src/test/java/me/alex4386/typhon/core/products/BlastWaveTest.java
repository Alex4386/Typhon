package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The blast wave (products plan P17d): Swisdak 1994's fits of Kingery &amp; Bulmash against his own tables. */
class BlastWaveTest {
    /** Swisdak 1994 Table 3 (metric): Z, arrival (ms/kg^1/3), incident (kPa), reflected (kPa), duration (ms/kg^1/3), impulse (kPa ms/kg^1/3). */
    static final double[][] TABLE_3 = {
            {0.5, 0.143, 4888, 39422, 0.281, 166.2},
            {1.0, 0.467, 1354, 8152, 1.720, 236.3},
            {2.0, 1.693, 283.7, 1058, 2.053, 134.6},
            {5.0, 8.242, 43.23, 100.9, 3.793, 59.31},
            {10.0, 21.66, 14.89, 31.54, 4.779, 31.04},
            {20.0, 49.93, 6.102, 12.44, 5.940, 15.89},
            {40.0, 107.8, 2.375, 4.775, 7.162, 7.885}};

    @Test
    void theFitsGiveSwisdaksTable() {
        for (double[] row : TABLE_3) {
            double z = row[0];
            assertEquals(row[1], BlastWave.arrivalS(z, 1) * 1e3, 0.01 * row[1], "arrival at Z " + z);
            assertEquals(row[2], BlastWave.incidentPa(z) / 1e3, 0.01 * row[2], "incident at Z " + z);
            assertEquals(row[3], BlastWave.reflectedPa(z) / 1e3, 0.01 * row[3], "reflected at Z " + z);
            assertEquals(row[4], BlastWave.durationS(z, 1) * 1e3, 0.01 * row[4], "duration at Z " + z);
            assertEquals(row[5], BlastWave.impulsePaS(z, 1), 0.01 * row[5], "impulse at Z " + z);
        }
        // Table 3's far rows: incident pressure and impulse only
        assertEquals(0.654, BlastWave.incidentPa(100) / 1e3, 0.01 * 0.654);
        assertEquals(2.980, BlastWave.impulsePaS(100, 1), 0.01 * 2.980);
        assertEquals(0.338, BlastWave.incidentPa(160) / 1e3, 0.01 * 0.338);
    }

    @Test
    void overpressureFallsWithRangeAndEndsAtTheFitsEnd() {
        double last = Double.POSITIVE_INFINITY, lastR = Double.POSITIVE_INFINITY;
        for (double z = 0.2; z <= BlastWave.Z_MAX; z *= 1.01) {
            double p = BlastWave.incidentPa(z), r = BlastWave.reflectedPa(z);
            assertTrue(p > 0 && p < last, "incident falls at Z " + z);
            assertTrue(r < lastR && r >= 2 * p * 0.99, "reflected falls and is about twice the side-on or more at Z " + z);
            last = p;
            lastR = r;
        }
        assertEquals(0, BlastWave.incidentPa(BlastWave.Z_MAX * 1.001));
        assertNull(BlastWave.at(BlastWave.reachM(1000) * 1.001, 1000), "nothing past Z 198.5");
        // past Z 40 the reflection is Glasstone's weak-shock law, joined to the fit within 1 %
        assertEquals(BlastWave.reflectedPa(BlastWave.Z_FIT_END), BlastWave.reflectedPa(BlastWave.incidentPa(BlastWave.Z_FIT_END), BlastWave.SEA_LEVEL_PA),
                0.01 * BlastWave.reflectedPa(BlastWave.Z_FIT_END));
    }

    @Test
    void timesAndImpulsesScaleWithTheCubeRoot() {
        double w = 1000, k = 8;
        for (double r : new double[] {20, 80, 300, 1500}) {
            BlastWave.Wave small = BlastWave.at(r, w), big = BlastWave.at(r * Math.cbrt(k), w * k);
            assertEquals(small.incidentPa(), big.incidentPa(), 1e-9 * small.incidentPa());
            assertEquals(2 * small.arrivalS(), big.arrivalS(), 1e-9 * big.arrivalS());
            assertEquals(2 * small.impulsePaS(), big.impulsePaS(), 1e-9 * big.impulsePaS());
            if (small.durationS() == small.durationS()) assertEquals(2 * small.durationS(), big.durationS(), 1e-9 * big.durationS());
        }
        // past the arrival fit the front runs at the speed of sound
        double w1 = 1, a = BlastWave.arrivalS(100, w1) - BlastWave.arrivalS(60, w1);
        assertEquals(40 / BlastWave.SOUND_M_PER_S, a, 1e-12);
    }

    @Test
    void behindTheFrontAreGlasstonesRankineHugoniotValues() {
        double p0 = BlastWave.SEA_LEVEL_PA, p = 10 * BlastHarm.PSI;
        // weak shocks reflect at twice the side-on, strong ones toward eight times
        assertEquals(2, BlastWave.reflectedPa(1, p0) / 1, 1e-4);
        assertEquals(8, BlastWave.reflectedPa(1e12, p0) / 1e12, 1e-3);
        // q = 5p²/2(7P0 + p) and Pr = 2p + (γ + 1) q (eq. 3.56.1)
        double q = BlastWave.dynamicPa(p, p0);
        assertEquals(2 * p + 2.4 * q, BlastWave.reflectedPa(p, p0), 1e-9 * p);
        // Glasstone Table 3.07: 10 psi gives 2.2 psi of dynamic pressure and 294 mph of wind; 50 psi gives 41 psi and 934 mph
        double mph = 0.44704;
        assertEquals(2.2, q / BlastHarm.PSI, 0.05);
        assertEquals(294 * mph, BlastWave.windMPerS(p, p0, BlastWave.SOUND_M_PER_S), 0.01 * 294 * mph);
        assertEquals(41, BlastWave.dynamicPa(50 * BlastHarm.PSI, p0) / BlastHarm.PSI, 0.5);
        assertEquals(934 * mph, BlastWave.windMPerS(50 * BlastHarm.PSI, p0, BlastWave.SOUND_M_PER_S), 0.01 * 934 * mph);
    }

    @Test
    void aBuriedBlastPutsSondersShareIntoTheAir() {
        double e = 1e12, cube = Math.cbrt(e);
        assertEquals(1, BlastWave.airShare(0, e));
        assertEquals(0.01, BlastWave.airShare(4e-3 * cube, e), 1e-12);
        double shallow = BlastWave.airShare(2.75e-3 * cube, e);
        assertTrue(shallow > 0.055 && shallow < 0.075, "5.5-7.5 % at 2.75e-3: " + shallow);
        assertEquals(1, BlastWave.airShare(1e-3 * cube, e));
        assertEquals(0, BlastWave.airShare(ExplosionCrater.CONTAINED * cube, e));
    }

    @Test
    void aGasExpandingGivesItsWork() {
        double m = 2, r = 461.5, t = 1100, from = 7e6, to = 1e5;
        double iso = BlastWave.expansionJ(m, r, t, 1, from, to);
        assertEquals(m * r * t * Math.log(from / to), iso, 1e-9 * iso);
        double adiabatic = BlastWave.expansionJ(m, r, t, 1.33, from, to);
        assertEquals(m * r * t / 0.33 * (1 - Math.pow(to / from, 0.33 / 1.33)), adiabatic, 1e-9 * adiabatic);
        assertTrue(adiabatic < iso);
        assertEquals(0, BlastWave.expansionJ(m, r, t, 1.33, to, from));
    }
}
