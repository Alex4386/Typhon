package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** What {@link Conduit#solve} exports beyond the rates is what it used: the mixed bomb speed, the fountain, the clast size and the gas. */
class VentOutputExportsTest {
    private static final ConduitConfig C = new ConduitConfig();
    private static final ConduitInput IN = new ConduitInput(5000, 2, 2700, C);

    @Test
    void anExplosiveVentExportsWhatItsColumnUsed() {
        Magma m = new Magma(70, 900, 5, 0.1);
        VentOutput o = Conduit.solve(IN, m, 1e7, VentEnvironment.DRY);
        assertTrue(o.massRateKgPerS > 0 && o.ashKgPerS > 0, "explosive: " + o.ashKgPerS);
        assertTrue(o.jetSpeedMPerS > 0);
        assertEquals(o.fountainHeightM, o.jetSpeedMPerS * o.jetSpeedMPerS / (2 * Magma.GRAVITY), 1e-9 * o.fountainHeightM);
        double jetBombs = o.bombKgPerS - o.burstKgPerS;
        assertEquals(o.bombSpeedMPerS, (jetBombs * o.jetSpeedMPerS + o.burstKgPerS * o.burstSpeedMPerS) / o.bombKgPerS,
                1e-9 * o.bombSpeedMPerS);
        assertEquals(Math.max(o.grainMedianM, o.carriedSizeM), o.bombDiameterM, 1e-15);
        assertTrue(o.carriedSizeM > 0 && o.carriedSizeM <= C.bombSizeM);
        assertEquals(C.clastSigmaPhi, o.grainSigmaPhi);
        assertTrue(o.grainMedianM > 0 && o.grainMedianM < C.fluidClastMedianM, "brittle silicic melt breaks finer than clots");
        assertEquals(C.fragmentationPorosity, o.porosity);
        assertTrue(o.fragmentationDepthM > 0 && o.fragmentationDepthM < IN.lengthM());
        assertEquals(m.temperatureK(), o.exitTemperatureK);
        assertTrue(o.exitGasFraction > 0 && o.exitGasFraction < m.waterWt() / 100);
        assertTrue(o.residualWaterWt > 0 && o.residualWaterWt < m.waterWt());
        // the water the melt keeps is what the viscosity at fragmentation was computed with
        assertEquals(m.viscosity(o.residualWaterWt), o.exitViscosityPaS, 1e-9 * o.exitViscosityPaS);
    }

    @Test
    void anEffusiveVentHasNoFragmentationLevel() {
        // basalt too dry to foam to the fragmentation porosity: it pours out
        Magma m = new Magma(50, 1200, 0.05, 0.05);
        VentOutput o = Conduit.solve(IN, m, 1e7, VentEnvironment.DRY);
        assertTrue(o.lavaKgPerS > 0);
        assertEquals(0, o.ashKgPerS);
        assertEquals(0, o.jetSpeedMPerS);
        assertEquals(0, o.fragmentationDepthM);
        assertEquals(0, o.carriedSizeM);
        assertEquals(C.fluidClastMedianM, o.grainMedianM);
        assertTrue(o.porosity >= 0 && o.porosity < C.fragmentationPorosity);
        assertEquals(m.viscosity(o.residualWaterWt), o.exitViscosityPaS, 1e-9 * o.exitViscosityPaS);
        if (o.burstKgPerS > 0) assertEquals(o.burstSpeedMPerS, o.bombSpeedMPerS, 1e-9 * o.bombSpeedMPerS);
    }

    @Test
    void theExportsAreDeterministicAndRideAlongAdd() {
        Magma m = new Magma(70, 900, 5, 0.1);
        VentOutput a = Conduit.solve(IN, m, 1e7, VentEnvironment.DRY), b = Conduit.solve(IN, m, 1e7, VentEnvironment.DRY);
        assertEquals(Double.doubleToLongBits(a.jetSpeedMPerS), Double.doubleToLongBits(b.jetSpeedMPerS));
        assertEquals(Double.doubleToLongBits(a.grainMedianM), Double.doubleToLongBits(b.grainMedianM));
        assertEquals(Double.doubleToLongBits(a.residualWaterWt), Double.doubleToLongBits(b.residualWaterWt));
        VentOutput sum = new VentOutput().add(a, 0.5).add(Conduit.solve(IN, new Magma(50, 1200, 0.05, 0.05), 1e7, VentEnvironment.DRY), 0.5);
        assertEquals(a.jetSpeedMPerS, sum.jetSpeedMPerS);
        assertEquals(a.porosity, sum.porosity);
        assertEquals(a.fragmentationDepthM, sum.fragmentationDepthM);
        // scaling the rates leaves sizes, speeds and fractions
        VentOutput scaled = Conduit.solve(IN, m, 1e7, VentEnvironment.DRY).scaleRates(0.1);
        assertEquals(a.grainMedianM, scaled.grainMedianM);
        assertEquals(a.exitGasFraction, scaled.exitGasFraction);
    }
}
