package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.TephraFall;
import org.junit.jupiter.api.Test;

/** Visibility through ash and its fog level, and PM10 by grain size (products plan P9). */
class AshAirTest {
    @Test
    void visibilityIsTheWmoOpticalRangeOfTheGrainsExtinction() {
        // 1 mg/m³ of 10 µm glass at 2500 kg/m³: σ = 3·2·1e-6 / (2·2500·1e-5) = 1.2e-4 /m, MOR = ln 20 / σ ≈ 25 km
        double sigma = AshAir.extinctionPerM(1e-6, 1e-5, 2500);
        assertEquals(1.2e-4, sigma, 1e-12);
        assertEquals(Math.log(20) / 1.2e-4, AshAir.visibilityM(sigma), 1e-6);
        assertEquals(Double.POSITIVE_INFINITY, AshAir.visibilityM(0));
        assertEquals(2 * sigma, AshAir.extinctionPerM(1e-6, 5e-6, 2500), 1e-12, "finer grains of the same mass hide twice as much");
    }

    @Test
    void pm10IsTheFinePartOfEachClass() {
        assertEquals(0, AshAir.pm10Share(TephraFall.FINE_BIN), "63 µm grains are not PM10");
        int phi6 = 6 - TephraFall.PHI_MIN, phi7 = 7 - TephraFall.PHI_MIN, phi8 = 8 - TephraFall.PHI_MIN;
        assertEquals(0, AshAir.pm10Share(phi6), 1e-12, "φ 5.5 to 6.5 is coarser than 10 µm");
        assertEquals(7.5 - AshAir.PM10_PHI, AshAir.pm10Share(phi7), 1e-12, "the part of φ 6.5 to 7.5 past 10 µm");
        assertEquals(1, AshAir.pm10Share(phi8), 1e-12);
        assertEquals(0, AshAir.pm10Share(TephraFall.AGGREGATES), "aggregates are not breathed in as PM10");
    }

    @Test
    void theFogLevelNeverHidesMoreThanTheAsh() {
        double mpb = 10;
        int last = 0;
        for (double c = 1e-9; c < 1; c *= 1.5) {
            double v = AshAir.visibilityM(AshAir.extinctionPerM(c, 3e-5, 2400));
            int level = AshAir.fogLevel(v, mpb);
            assertTrue(level >= last, "denser ash never thins the fog");
            last = level;
            if (level > 0) assertTrue(AshAir.FOG_END_BLOCKS[level - 1] >= v / mpb, "the fog ends no nearer than the ash hides");
            if (level < AshAir.LEVELS) assertTrue(level == 0 || AshAir.FOG_END_BLOCKS[level] < v / mpb, "and at the nearest level that does");
        }
        assertEquals(AshAir.LEVELS, last, "dense enough ash reaches the thickest fog");
        assertEquals(0, AshAir.fogLevel(Double.POSITIVE_INFINITY, mpb));
    }
}
