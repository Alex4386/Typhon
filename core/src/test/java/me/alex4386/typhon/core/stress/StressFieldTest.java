package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StressFieldTest {
    @Test
    void theCrustWeighsTheSameOnEveryAxis() {
        CrustColumn crust = new CrustColumn(new double[] {100, -400}, new BlockKind[] {BlockKind.TUFF, BlockKind.GRANITE});
        StressField f = new StressField(crust, 3e9, 0.25, 10);
        StressTensor s = f.at(0, -1000, 0);
        double p = 2000 * 9.81 * 500 + 2650 * 9.81 * 600;
        assertEquals(-p, s.uu, 1e-6 * p);
        assertEquals(-p, s.ee, 1e-6 * p);
        assertEquals(-p, s.nn, 1e-6 * p);
        assertEquals(0, s.en + s.eu + s.nu, 1e-9);
        assertEquals(0, f.at(0, 150, 0).uu, 1e-9, "above the ground");
    }

    /** σ_H along the azimuth (from +x towards +z) is more compressive by the differential. */
    @Test
    void theRegionalStressLiesAlongItsAzimuth() {
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        double azimuth = Math.toRadians(30);
        f.regional(azimuth, 1e6, 0.5);
        StressTensor s = f.at(0, -500, 0);
        double[] values = new double[3], vectors = new double[9];
        s.principal(values, vectors);
        assertEquals(1e6, values[1] - values[0], 1e-3);
        // the most compressive axis, as x and z in blocks: (east, −north)
        assertEquals(1, Math.abs(vectors[0] * Math.cos(azimuth) - vectors[1] * Math.sin(azimuth)), 1e-9);
    }

    /**
     * Under ground standing 1 km above the patch's mean surface, the rock over a point weighs the same
     * just above and just below the reference surface: what of the regional term the ground holds does
     * not drop there, with a water table inside the high ground.
     */
    @Test
    void theHeldRegionalStressIsContinuousAcrossTheReferenceSurface() {
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        f.surface(0, 0, 2, 1, new double[] {1000, 0});
        double reference = 500, table = reference + 300;
        f.pore((x, elevation, z) -> PorePressure.pressurePa(elevation, table, 20));
        double above = heldRegional(f, 8, reference + 1, 8), below = heldRegional(f, 8, reference - 100, 8);
        assertEquals(20e6, above, 1e-3 * 20e6);
        assertEquals(20e6, below, 1e-3 * 20e6, "100 m under the reference surface, 1.1 km of rock above");
    }

    /** The part of σ_ee + σ_nn the regional term adds at a point, with sliding friction 0.6. */
    private static double heldRegional(StressField f, double x, double elevationM, double z) {
        f.regional(0, 0, 0.6);
        StressTensor without = f.at(x, elevationM, z);
        f.regional(0, 20e6, 0.6);
        StressTensor with = f.at(x, elevationM, z);
        return -((with.ee + with.nn) - (without.ee + without.nn));
    }

    @Test
    void porePressureIsHydrostaticAndBoilsAtTheSaturationPressure() {
        assertEquals(0, PorePressure.pressurePa(10, 5, 20), 0, "above the table");
        assertEquals(1000 * 9.81 * 100, PorePressure.pressurePa(-95, 5, 20), 1e-6);
        // 100 m under the table water boils at about 180 °C; at 250 °C the liquid is at the saturation pressure
        double boiling = PorePressure.pressurePa(-95, 5, 250);
        assertEquals(WaterSaturation.saturationPressurePa(250) - WaterSaturation.atmosphericPressurePa(5), boiling, 1e-6);
        assertTrue(boiling > 1000 * 9.81 * 100);
        assertEquals(0, PorePressure.pressurePa(-95, Double.NaN, 250), 0, "no water");
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        f.pore((x, elevation, z) -> PorePressure.pressurePa(elevation, -10, 20));
        StressField.Sample s = new StressField.Sample();
        f.at(0, -110, 0, s);
        assertEquals(1000 * 9.81 * 100, s.porePa, 1e-6);
    }

    /** IAPWS-IF97 table 35 check values of Eq. 30, and the inverse of Eq. 31. */
    @Test
    void saturationPressureIsIf97() {
        assertEquals(0.353658941e-2 * 1e6, WaterSaturation.saturationPressurePa(300 - 273.15), 1e-3);
        assertEquals(0.263889776e1 * 1e6, WaterSaturation.saturationPressurePa(500 - 273.15), 1);
        assertEquals(0.123443146e2 * 1e6, WaterSaturation.saturationPressurePa(600 - 273.15), 5);
        for (double c : new double[] {20, 100, 180, 300, 370})
            assertEquals(c, WaterSaturation.saturationTemperatureC(WaterSaturation.saturationPressurePa(c)), 1e-6);
    }

    @Test
    void identicalFieldsGiveIdenticalStress() {
        StressTensor a = sample(), b = sample();
        assertEquals(a.ee, b.ee, 0);
        assertEquals(a.nu, b.nu, 0);
        assertEquals(a.eu, b.eu, 0);
    }

    static StressTensor sample() {
        StressField f = StressBenchmark.site();
        return f.at(37, -1234, -51);
    }
}
