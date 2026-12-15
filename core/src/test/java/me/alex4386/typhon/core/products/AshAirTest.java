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
    void massPerExtinctionFallsInTheRangeRetrievedOverMunich() {
        // Gasteiger et al. 2011: Eyjafjallajökull ash, 17 April 2010, η = M / α = 1.45 g/m² (0.87 to 2.32) at
        // r_eff 1.19 µm and 2600 kg/m³. Spheres of that size with Q 2: η = (4/3) ρ r_eff / Q = 2.06 g/m².
        double eta = 1e-6 / AshAir.extinctionPerM(1e-6, 2 * 1.19e-6, 2600) * 1e3; // g/m²
        assertEquals(4.0 / 3 * 2600 * 1.19e-6 / 2 * 1e3, eta, 1e-9);
        assertTrue(eta > 0.87 && eta < 2.32, "η " + eta);
        // their mean q_ext 2.48 and shape factor ξ³ 0.87 give their median back from eq. 11
        assertEquals(1.45, eta * 2 / 2.48 * 0.87, 0.03);
        // their peak extinction, 0.75 /km, held 1.1 mg/m³ (0.65 to 1.8); here it would take 1.55 mg/m³
        double peakKgPerM3 = 0.75e-3 / AshAir.extinctionPerM(1, 2 * 1.19e-6, 2600);
        assertTrue(peakKgPerM3 > 0.65e-6 && peakKgPerM3 < 1.8e-6, "peak " + peakKgPerM3);
    }

    @Test
    void pm10IsTheFinePartOfEachClassByAerodynamicDiameter() {
        // at unit density aerodynamic and geometric diameters agree: the cut is at φ 6.64
        int phi6 = 6 - TephraFall.PHI_MIN, phi7 = 7 - TephraFall.PHI_MIN, phi8 = 8 - TephraFall.PHI_MIN;
        assertEquals(0, AshAir.pm10Share(TephraFall.FINE_BIN, 1000), "63 µm grains are not PM10");
        assertEquals(0, AshAir.pm10Share(phi6, 1000), 1e-12, "φ 5.5 to 6.5 is coarser than 10 µm");
        assertEquals(7.5 - AshAir.PM10_PHI, AshAir.pm10Share(phi7, 1000), 1e-12, "the part of φ 6.5 to 7.5 past 10 µm");
        // glass of 2500 kg/m³: 10 µm aerodynamic is 10/√2.5 = 6.3 µm, φ 7.30; of φ 6.5 to 7.5 only the last 0.2 φ
        double cut = -Math.log(1e-2 / Math.sqrt(2.5)) / Math.log(2);
        assertEquals(7.5 - cut, AshAir.pm10Share(phi7, 2500), 1e-12);
        assertTrue(AshAir.pm10Share(phi7, 2500) < 0.25, "dense ash of φ 7 is mostly too heavy for PM10");
        assertEquals(1, AshAir.pm10Share(phi8, 2500), 1e-12);
        assertEquals(0, AshAir.pm10Share(TephraFall.AGGREGATES, 1000), "aggregates are not breathed in as PM10");
    }

    @Test
    void theInhalableShareFallsToHalfAt100MicronsAndNoneBeyond() {
        assertEquals(1, AshAir.inhalable(0), 1e-12);
        assertEquals(0.5 * (1 + Math.exp(-6)), AshAir.inhalable(100), 1e-12, "about half at 100 µm aerodynamic");
        assertEquals(0, AshAir.inhalable(101));
        int phi8 = 8 - TephraFall.PHI_MIN, phi0 = -TephraFall.PHI_MIN;
        // φ 8 glass is about 4 µm, 6 µm aerodynamic: 0.5 (1 + e^(−0.38)), about 0.84
        double fine = AshAir.inhalableShare(phi8, 2500);
        assertTrue(fine > 0.8 && fine < 0.9, "fine ash: " + fine);
        assertEquals(0, AshAir.inhalableShare(phi0, 2500), "1 mm grains are not breathed in");
        assertEquals(0, AshAir.inhalableShare(TephraFall.AGGREGATES, TephraFall.aggregateDensity(TephraFall.CRITICAL_LIQUID)), "nor are 0.5 mm aggregates");
        for (int k = 1; k < TephraFall.BINS; k++) assertTrue(AshAir.inhalableShare(k - 1, 2500) <= AshAir.inhalableShare(k, 2500), "finer is more inhalable");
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
