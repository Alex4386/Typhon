package me.alex4386.typhon.core.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class GeoScaleTest {
    final GeoScale scale = new GeoScale(10, 40, 63, 1);

    @Test
    void elevationChangesScaleAtTheDatum() {
        assertEquals(0, scale.elevationM(63));
        assertEquals(10, scale.elevationM(64));
        assertEquals(1000, scale.elevationM(163));
        assertEquals(-40, scale.elevationM(62));
        assertEquals(-4680, scale.elevationM(-54));
        assertEquals(5, scale.elevationM(63.5));
        assertEquals(-20, scale.elevationM(62.5));
    }

    @Test
    void elevationRoundTrips() {
        for (double y = -200; y <= 400; y += 12.5) assertEquals(y, scale.yAtElevation(scale.elevationM(y)), 1e-9);
        for (double m = -6000; m <= 3000; m += 250) assertEquals(m, scale.elevationM(scale.yAtElevation(m)), 1e-9);
        assertEquals(63, scale.yAtElevation(0));
    }

    @Test
    void depthAcrossTheDatum() {
        assertEquals(0, scale.depthM(100, 100));
        assertEquals(200, scale.depthM(100, 80), "above the datum: surface scale");
        assertEquals(370 + 400, scale.depthM(100, 53), "370 m down to the datum, then 10 blocks of 40 m");
        assertEquals(400, scale.depthM(50, 40), "a sea-floor surface: underground scale all the way");
        assertEquals(-100, scale.depthM(100, 110), "above the surface is a negative depth");
        assertEquals(5000, new GeoScale(10, 5000.0 / 117, 63, 1).depthM(63, -54), 1e-9);
    }

    @Test
    void lengthsAndVolumes() {
        assertEquals(10, scale.metresPerBlock());
        assertEquals(2.5, scale.metresToBlocks(25));
        assertEquals(25, scale.blocksToMetres(2.5));
        assertEquals(1000, scale.cubicMetresPerBlock());
        assertEquals(100, scale.columnAreaM2());
        assertEquals(3, scale.cubicMetresToBlocks(3000));
        assertEquals(3000, scale.blocksToCubicMetres(3));
        assertEquals(42, scale.blocksToMetres(scale.metresToBlocks(42)), 1e-12);
    }

    @Test
    void volumeScaleMakesTheSameEruptionFewerBlocks() {
        GeoScale doubled = new GeoScale(10, 40, 63, 2);
        assertEquals(2000, doubled.cubicMetresPerBlock());
        assertEquals(200, doubled.columnAreaM2());
        assertEquals(1.5, doubled.cubicMetresToBlocks(3000));
        assertEquals(10, doubled.metresPerBlock(), "lengths are not touched");
        // One metre of lava in a column, over a block of height, is one block of volume.
        assertEquals(doubled.cubicMetresPerBlock(), doubled.columnAreaM2() * doubled.metresPerBlock());
    }

    @Test
    void factorsMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new GeoScale(0, 40, 63, 1));
        assertThrows(IllegalArgumentException.class, () -> new GeoScale(10, -1, 63, 1));
        assertThrows(IllegalArgumentException.class, () -> new GeoScale(10, 40, 63, 0));
        assertThrows(IllegalArgumentException.class, () -> new GeoScale(Double.NaN, 40, 63, 1));
        assertThrows(IllegalArgumentException.class, () -> new GeoScale(10, Double.POSITIVE_INFINITY, 63, 1));
    }
}
