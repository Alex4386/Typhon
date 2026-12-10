package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.plumbing.ElasticFeed;
import org.junit.jupiter.api.Test;

/** The per-conduit integrator on a bare elastic feed: what erupts follows from the magma, the pressure and the conduit. */
class MagmaSystemTest {
    static final double YEAR = MagmaSystemConfig.YEAR_S;
    static final Magma BASALT = new Magma(50, 1200, 0.5, 0.05), RHYOLITE = new Magma(72, 850, 5, 0);

    /** A body 5 km down with an open conduit, at an overpressure. */
    static ElasticFeed feed(Magma magma, double radiusM, double overpressurePa) {
        ElasticFeed f = new ElasticFeed(magma, 1e10, 3.5e-10, 2700 * 9.81 * 5000);
        f.conduitLengthM = 5000;
        f.conduitRadiusM = radiusM;
        f.crustDensityKgPerM3 = 2700;
        f.overpressurePa = overpressurePa;
        f.ruptureLimitPa = 3e7;
        f.open = true;
        return f;
    }

    /** Steps until the eruption has ended; fails if it does not within {@code maxS}. */
    static MagmaSystem erupt(ElasticFeed f, VentEnvironment env, double stepS, double maxS) {
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        boolean started = false;
        for (double t = 0; t < maxS; t += stepS) {
            MagmaSystem.Step r = s.step(stepS, f, env);
            started |= r.started();
            if (r.ended()) return s;
        }
        return fail("no eruption started and ended; started=" + started + " overpressure=" + f.overpressurePa);
    }

    @Test
    void viscosityAndDensityFollowTheMagma() {
        Magma basalt = new Magma(50, 1200, 0, 0), rhyolite = new Magma(75, 800, 0, 0);
        assertTrue(basalt.viscosity(0) > 10 && basalt.viscosity(0) < 1e3, "dry basalt ~1e2 Pa s");
        assertTrue(rhyolite.viscosity(0) > 1e9, "dry rhyolite is many orders stiffer");
        assertTrue(rhyolite.viscosity(4) < rhyolite.viscosity(0) / 100, "water thins the melt");
        assertTrue(new Magma(50, 1100, 0, 0).viscosity(0) > basalt.viscosity(0), "cooler is stiffer");
        assertTrue(new Magma(50, 1200, 0, 0.4).viscosity(0) > 10 * basalt.viscosity(0), "crystals stiffen");
        assertTrue(basalt.density() > rhyolite.density());
    }

    @Test
    void basaltEruptsEffusivelyAndRhyoliteExplosively() {
        MagmaSystem basalt = erupt(feed(BASALT, 2, 2e7), VentEnvironment.DRY, 600, 50 * YEAR);
        MagmaSystem silicic = erupt(feed(RHYOLITE, 25, 2e7), VentEnvironment.DRY, 600, 50 * YEAR);
        assertEquals(Style.HAWAIIAN, basalt.classifier.style());
        assertTrue(basalt.classifier.tephraFraction() < 0.5, "mostly lava");
        assertTrue(basalt.classifier.peakPlumeHeightM < silicic.classifier.peakPlumeHeightM);
        assertEquals(Style.PLINIAN, silicic.classifier.style());
        assertTrue(silicic.classifier.tephraFraction() > 0.9);
        assertTrue(silicic.classifier.peakPlumeHeightM > 15_000);
        assertTrue(silicic.classifier.meanViscosityPaS() > 1e5);
        assertTrue(basalt.classifier.massKg / basalt.eruptionElapsedS < silicic.classifier.massKg / silicic.eruptionElapsedS,
                "effusion is gentle: " + basalt.classifier.massKg / basalt.eruptionElapsedS + " kg/s against " + silicic.classifier.massKg / silicic.eruptionElapsedS);
    }

    @Test
    void styleIsNeverAnInput() {
        // the same code path, only the magma's water differs: dry rhyolite cannot foam and oozes out
        ElasticFeed f = feed(new Magma(72, 950, 0.1, 0), 25, 2e7);
        f.supplyM3PerS = 1;
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        for (double t = 0; t < 30 * 86400; t += 3600) s.step(3600, f, VentEnvironment.DRY);
        assertTrue(s.erupting);
        assertEquals(Style.LAVA_DOME, s.classifier.style());
        assertEquals(0, s.classifier.tephraFraction(), 1e-6);
        assertTrue(s.classifier.meanViscosityPaS() > 1e6);
    }

    @Test
    void shallowWaterRaisesExplosivityAndDeepWaterSuppressesIt() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new MagmaSystemConfig());
        Magma m = new Magma(50, 1200, 0.5, 0.05);
        double dry = Conduit.solve(in, m, 1e7, VentEnvironment.DRY).explosivity();
        VentOutput shallow = Conduit.solve(in, m, 1e7, new VentEnvironment(8));
        VentOutput deep = Conduit.solve(in, m, 1e7, new VentEnvironment(500));
        assertTrue(shallow.explosivity() > dry + 0.2, "shallow " + shallow.explosivity() + " dry " + dry);
        assertTrue(shallow.wetKgPerS > 0.3 * shallow.massRateKgPerS, "wet " + shallow.wetKgPerS + " of " + shallow.massRateKgPerS + " ratio " + shallow.waterMagmaRatio);
        assertTrue(deep.explosivity() < 0.01, "deep water: quiet pillow lava");
        assertTrue(deep.explosivity() < dry);
        assertTrue(deep.plumeHeightM < shallow.plumeHeightM);


        MagmaSystem surtseyan = erupt(feed(BASALT, 2, 2e7), new VentEnvironment(8), 600, 50 * YEAR);
        assertEquals(EruptionClassifier.Cause.PHREATOMAGMATIC, surtseyan.classifier.cause());
        assertNotEquals(Style.HAWAIIAN, surtseyan.classifier.style());
    }

    @Test
    void groundwaterFlowingIntoTheConduitMakesADryVentWet() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new MagmaSystemConfig());
        VentOutput dry = Conduit.solve(in, BASALT, 1e7, VentEnvironment.DRY);
        VentOutput wet = Conduit.solve(in, BASALT, 1e7, new VentEnvironment(0, 0.2 * dry.massRateKgPerS));
        assertEquals(0, dry.wetKgPerS);
        assertTrue(wet.wetKgPerS > 0, "the aquifer's water reaches the magma");
        assertTrue(wet.explosivity() > dry.explosivity());
    }

    @Test
    void theGasThatLeavesIsTheSumOfItsSpecies() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new MagmaSystemConfig());
        VentOutput o = Conduit.solve(in, new Magma(50, 1200, 1, 0.2, 0.1, 0), 1e7, VentEnvironment.DRY);
        assertTrue(o.h2oKgPerS > 0 && o.co2KgPerS > 0 && o.so2KgPerS + o.h2sKgPerS > 0);
        assertEquals(o.gasKgPerS, o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS, 1e-9 * o.gasKgPerS);
        // no more of a species leaves than the magma carried
        assertTrue(o.h2oKgPerS <= o.massRateKgPerS * 0.01 * 1.0001);
        assertTrue(o.co2KgPerS <= o.massRateKgPerS * 0.002 * 1.0001);
    }

    @Test
    void anEruptionNeedsAnOpenConduitAndEndsByDrainingItsFeed() {
        ElasticFeed f = feed(BASALT, 2, 2e7);
        f.open = false;
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        for (int i = 0; i < 100; i++) assertFalse(s.step(3600, f, VentEnvironment.DRY).started(), "pressure alone starts nothing");
        assertEquals(2e7, f.overpressurePa);
        f.open = true;
        assertTrue(s.step(3600, f, VentEnvironment.DRY).started());
        double before = f.overpressurePa;
        MagmaSystem.Step r = null;
        for (double t = 0; t < 50 * YEAR && (r == null || !r.ended()); t += 3600) r = s.step(3600, f, VentEnvironment.DRY);
        assertTrue(r.ended());
        assertTrue(f.overpressurePa < before, "the eruption drew the pressure down");
        // the volume that left is what the pressure drop released (no supply)
        assertTrue(f.withdrawnM3 > 0);
        assertEquals(f.withdrawnM3, s.eruptedM3, 1e-6 * s.eruptedM3);
    }

    @Test
    void whatEruptsIsWhatThePressureDropAndTheSupplyGave() {
        ElasticFeed f = feed(BASALT, 2, 2e7);
        f.supplyM3PerS = 0.5;
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        // with a constant capacity the books close exactly: erupted = supplied − V β ΔP
        ElasticFeed fixed = new ElasticFeed(BASALT, 1e10, 3.5e-10, 2700 * 9.81 * 5000) {
            @Override
            public double capacityM3PerPa() {
                return volumeM3 * compressibilityPerPa;
            }
        };
        fixed.conduitLengthM = 5000;
        fixed.conduitRadiusM = 5;
        fixed.crustDensityKgPerM3 = 2700;
        fixed.overpressurePa = 2e7;
        fixed.supplyM3PerS = 0.5;
        fixed.open = true;
        double erupting = 0;
        for (int i = 0; i < 2000; i++) erupting += s.step(3600, fixed, VentEnvironment.DRY).eruptingS();
        double expected = 0.5 * erupting - 1e10 * 3.5e-10 * (fixed.overpressurePa - 2e7);
        assertEquals(expected, fixed.withdrawnM3, 1e-6 * expected);
    }

    @Test
    void unrestGrowsTowardsFailure() {
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        ElasticFeed f = feed(BASALT, 2, 0);
        f.open = false;
        double last = 0;
        for (double p : new double[] {0, 1e7, 2e7, 2.9e7}) {
            f.overpressurePa = p;
            double quakes = s.step(60, f, VentEnvironment.DRY).unrest().quakesPerDay();
            assertTrue(quakes > last, "more quakes nearer the rupture limit");
            last = quakes;
        }
    }

    @Test
    void theStepSizeDoesNotChangeTheEruption() {
        MagmaSystem coarse = erupt(feed(RHYOLITE, 25, 2e7), VentEnvironment.DRY, 86400, 50 * YEAR);
        MagmaSystem fine = erupt(feed(RHYOLITE, 25, 2e7), VentEnvironment.DRY, 60, 50 * YEAR);
        assertEquals(fine.classifier.massKg, coarse.classifier.massKg, 0.02 * fine.classifier.massKg);
        assertEquals(fine.eruptionElapsedS, coarse.eruptionElapsedS, 0.02 * fine.eruptionElapsedS + 60);
        assertEquals(fine.classifier.style(), coarse.classifier.style());
    }

    @Test
    void anImposedFluxEruptsExactlyThatAndNeverEndsByItself() {
        me.alex4386.typhon.core.plumbing.MagmaBudget budget = new me.alex4386.typhon.core.plumbing.MagmaBudget();
        me.alex4386.typhon.core.plumbing.ManualFeed manual = new me.alex4386.typhon.core.plumbing.ManualFeed(BASALT, 5, 5000, 2700, budget);
        manual.fluxM3PerS = 3;
        manual.open = true;
        manual.solve(new MagmaSystemConfig(), VentEnvironment.DRY);
        assertTrue(manual.matched());
        MagmaSystem s = new MagmaSystem(new MagmaSystemConfig());
        for (int i = 0; i < 1000; i++) {
            MagmaSystem.Step r = s.step(3600, manual, VentEnvironment.DRY);
            assertFalse(r.ended());
            assertEquals(3, r.vent().drainM3PerS, 1e-6);
        }
        assertEquals(3 * 3600 * 1000.0, budget.get(me.alex4386.typhon.core.plumbing.MagmaBudget.MANUAL_IN, me.alex4386.typhon.core.plumbing.MagmaBudget.VOLUME), 1);
        assertEquals(0, budget.expected(me.alex4386.typhon.core.plumbing.MagmaBudget.VOLUME), 1e-3, "what a user creates erupts: nothing is held");
        manual.open = false;
        assertTrue(s.step(3600, manual, VentEnvironment.DRY).ended(), "it ends when the user closes it");
    }
}
