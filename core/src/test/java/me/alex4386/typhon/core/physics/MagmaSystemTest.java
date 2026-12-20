package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.plumbing.ElasticFeed;
import org.junit.jupiter.api.Test;

/** The per-conduit integrator on a bare elastic feed: what erupts follows from the magma, the pressure and the conduit. */
class MagmaSystemTest {
    static final double YEAR = ConduitConfig.YEAR_S;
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
        MagmaSystem s = new MagmaSystem(new ConduitConfig());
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
        // crystals stiffen by Costa et al. 2009: 4.8 times at 40 % (Einstein–Roscoe gave 15.6)
        double crystalRich = new Magma(50, 1200, 0, 0.4).viscosity(0);
        assertEquals(Magma.costaRelativeViscosity(0.4) * basalt.viscosity(0), crystalRich, 1e-4 * crystalRich, "crystals stiffen");
        assertEquals(4.81, crystalRich / basalt.viscosity(0), 0.01);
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
        MagmaSystem s = new MagmaSystem(new ConduitConfig());
        for (double t = 0; t < 30 * 86400; t += 3600) s.step(3600, f, VentEnvironment.DRY);
        assertTrue(s.erupting);
        assertEquals(Style.LAVA_DOME, s.classifier.style());
        assertEquals(0, s.classifier.tephraFraction(), 1e-6);
        assertTrue(s.classifier.meanViscosityPaS() > 1e6);
    }

    @Test
    void shallowWaterRaisesExplosivityAndDeepWaterSuppressesIt() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new ConduitConfig());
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
        ConduitInput in = new ConduitInput(5000, 2, 2700, new ConduitConfig());
        VentOutput dry = Conduit.solve(in, BASALT, 1e7, VentEnvironment.DRY);
        VentOutput wet = Conduit.solve(in, BASALT, 1e7, new VentEnvironment(0, 0.2 * dry.massRateKgPerS));
        assertEquals(0, dry.wetKgPerS);
        assertTrue(wet.wetKgPerS > 0, "the aquifer's water reaches the magma");
        assertTrue(wet.explosivity() > dry.explosivity());
    }

    @Test
    void theGasThatLeavesIsTheSumOfItsSpecies() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new ConduitConfig());
        VentOutput o = Conduit.solve(in, new Magma(50, 1200, 1, 0.2, 0.1, 0), 1e7, VentEnvironment.DRY);
        assertTrue(o.h2oKgPerS > 0 && o.co2KgPerS > 0 && o.so2KgPerS + o.h2sKgPerS > 0);
        assertEquals(o.gasKgPerS, o.h2oKgPerS + o.co2KgPerS + o.so2KgPerS + o.h2sKgPerS + o.hclKgPerS + o.hfKgPerS, 1e-9 * o.gasKgPerS);
        // no more of a species leaves than the magma carried
        assertTrue(o.h2oKgPerS <= o.massRateKgPerS * 0.01 * 1.0001);
        assertTrue(o.co2KgPerS <= o.massRateKgPerS * 0.002 * 1.0001);
    }

    /**
     * Cl and F leave by their fluid/melt partitions: a basalt with more F than Cl still gives less HF
     * than HCl (F stays in the melt), and neither halogen leaves more than the magma carried.
     */
    @Test
    void aBasaltGivesLessHfThanHcl() {
        ConduitInput in = new ConduitInput(5000, 2, 2700, new ConduitConfig());
        Magma.Metals x = Magma.Metals.BASALT;
        assertTrue(x.fWt() > x.clWt(), "MORB carries more F than Cl");
        VentOutput o = Conduit.solve(in, new Magma(50, 1200, 1, 0.2, 0.1, 0), 1e7, VentEnvironment.DRY);
        assertTrue(o.hfKgPerS > 0 && o.hclKgPerS > o.hfKgPerS, "HCl " + o.hclKgPerS + ", HF " + o.hfKgPerS);
        assertTrue(o.hclKgPerS / Conduit.HCL_PER_CL <= o.massRateKgPerS * x.clWt() / 100);
        assertTrue(o.hfKgPerS / Conduit.HF_PER_F <= o.massRateKgPerS * x.fWt() / 100);
        // the same magma without halogens gives none, and the rest of the gas is unchanged but for the hydrogen
        // of HCl and HF, which comes from the water: half an H2O for each
        VentOutput none = Conduit.solve(in, new Magma(50, 1200, 1, 0.2, 0.1, 0, x.withHalogens(0, 0)), 1e7, VentEnvironment.DRY);
        assertEquals(0, none.hclKgPerS + none.hfKgPerS);
        double hydrogen = o.hclKgPerS / Conduit.HCL_MOLAR_MASS + o.hfKgPerS / Conduit.HF_MOLAR_MASS;
        assertEquals(none.h2oKgPerS - hydrogen / 2 * Conduit.H2O_MOLAR_MASS, o.h2oKgPerS, 1e-12 * none.h2oKgPerS);
        assertEquals(none.co2KgPerS, o.co2KgPerS);
        // mass: the gas is the volatiles that left (water, Cl, F) less the oxygen of the water that gave its hydrogen
        double cl = o.hclKgPerS / Conduit.HCL_PER_CL, f = o.hfKgPerS / Conduit.HF_PER_F;
        assertEquals(none.gasKgPerS + cl + f - hydrogen / 2 * (Conduit.H2O_MOLAR_MASS - 2 * 1.008), o.gasKgPerS, 1e-6 * o.gasKgPerS);
        // a closed-system batch partition: gas holds x D C, melt (1 - x) C
        double gas = 0.01;
        assertEquals(gas * 10 / (gas * 10 + (1 - gas)), Magma.gasShare(gas, 10), 1e-15);
        assertTrue(Magma.gasShare(gas, Magma.F_FLUID_PARTITION) < gas, "F is poorer in the gas than in the melt");
        // the crystals hold no Cl: a crystal-rich magma puts more of it in the gas
        assertEquals(gas * 10 / (gas * 10 + (1 - gas - 0.4)), Magma.gasShare(gas, 10, 0.4), 1e-15);
        assertTrue(Magma.gasShare(gas, 10, 0.4) > Magma.gasShare(gas, 10));
    }

    @Test
    void anEruptionNeedsAnOpenConduitAndEndsByDrainingItsFeed() {
        ElasticFeed f = feed(BASALT, 2, 2e7);
        f.open = false;
        MagmaSystem s = new MagmaSystem(new ConduitConfig());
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
        MagmaSystem s = new MagmaSystem(new ConduitConfig());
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
    void theStepSizeDoesNotChangeTheEruption() {
        MagmaSystem coarse = erupt(feed(RHYOLITE, 25, 2e7), VentEnvironment.DRY, 86400, 50 * YEAR);
        MagmaSystem fine = erupt(feed(RHYOLITE, 25, 2e7), VentEnvironment.DRY, 60, 50 * YEAR);
        assertEquals(fine.classifier.massKg, coarse.classifier.massKg, 0.02 * fine.classifier.massKg);
        assertEquals(fine.eruptionElapsedS, coarse.eruptionElapsedS, 0.02 * fine.eruptionElapsedS + 60);
        assertEquals(fine.classifier.style(), coarse.classifier.style());
    }

    @Test
    void anImposedFluxEruptsExactlyThatAndNeverEndsByItself() {
        // a manual eruption's held flux: the integrator erupts it and applies no end criterion
        boolean[] valve = {true};
        me.alex4386.typhon.core.plumbing.ElasticFeed held = new me.alex4386.typhon.core.plumbing.ElasticFeed(BASALT, 1e9, 1e-10, 1e8) {
            @Override
            public double imposedFluxM3PerS() {
                return 3;
            }

            @Override
            public boolean open() {
                return valve[0];
            }
        };
        held.conduitLengthM = 5000;
        held.conduitRadiusM = 5;
        held.crustDensityKgPerM3 = 2700;
        held.overpressurePa = 1e7;
        MagmaSystem s = new MagmaSystem(new ConduitConfig());
        for (int i = 0; i < 1000; i++) {
            MagmaSystem.Step r = s.step(3600, held, VentEnvironment.DRY);
            assertFalse(r.ended());
            assertEquals(3, r.vent().drainM3PerS, 1e-6);
        }
        assertEquals(3 * 3600 * 1000.0, held.withdrawnM3, 1);
        assertEquals(1e7, held.overpressurePa, "the pressure is not the integrator's to change");
        valve[0] = false;
        assertTrue(s.step(3600, held, VentEnvironment.DRY).ended(), "it ends when the user closes it");
    }

    /**
     * Columns solved on a worker give the history solved in place: a sub-step whose column is missing is
     * dropped and taken again once it is there. Magmas no other test uses, so that the columns are not cached yet.
     */
    @Test
    void columnsSolvedOnAWorkerGiveTheSameHistory() throws Exception {
        java.util.concurrent.atomic.AtomicInteger handed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Executor worker = task -> {
                handed.incrementAndGet();
                pool.execute(task);
            };
            Magma dacite = new Magma(68.3, 905, 4.3, 0.01);
            compare(() -> feed(dacite, 19, 2.1e7), worker);
            int free = handed.get();
            assertTrue(free > 0, "columns were handed to the worker");
            // an imposed flux solves a second column per sub-step, at the imposed rates
            compare(() -> {
                ElasticFeed f = new ElasticFeed(new Magma(66.7, 915, 4.1, 0.01), 1e9, 1e-10, 1e8) {
                    @Override
                    public double imposedFluxM3PerS() {
                        return 2.3e3;
                    }
                };
                f.conduitLengthM = 5000;
                f.conduitRadiusM = 17;
                f.crustDensityKgPerM3 = 2700;
                f.overpressurePa = 1.6e7;
                f.open = true;
                return f;
            }, worker);
            assertTrue(handed.get() > free, "the imposed run's columns were handed to the worker");
        } finally {
            pool.shutdownNow();
        }
    }

    private static void compare(java.util.function.Supplier<ElasticFeed> make, java.util.concurrent.Executor worker) throws Exception {
        ElasticFeed deferredFeed = make.get(), inPlaceFeed = make.get();
        MagmaSystem deferred = new MagmaSystem(new ConduitConfig()), inPlace = new MagmaSystem(new ConduitConfig());
        Column.Deferred columns = new Column.Deferred(worker);
        for (int i = 0; i < 48; i++) {
            deferred.begin(1800, deferredFeed);
            MagmaSystem.Step a;
            int tries = 0;
            while ((a = deferred.advance(deferredFeed, VentEnvironment.DRY, null, columns)) == null) {
                assertTrue(++tries < 100_000, "the worker hands the columns back");
                while (columns.waiting()) Thread.sleep(1);
            }
            MagmaSystem.Step b = inPlace.step(1800, inPlaceFeed, VentEnvironment.DRY);
            assertEquals(b.started(), a.started());
            assertEquals(b.ended(), a.ended());
            assertEquals(b.eruptingS(), a.eruptingS());
            assertEquals(b.vent().massRateKgPerS, a.vent().massRateKgPerS);
            assertEquals(b.vent().ashKgPerS, a.vent().ashKgPerS);
            assertEquals(b.vent().pdcKgPerS, a.vent().pdcKgPerS);
            assertEquals(b.vent().plumeHeightM, a.vent().plumeHeightM);
            assertEquals(inPlaceFeed.overpressurePa, deferredFeed.overpressurePa);
            assertEquals(inPlaceFeed.withdrawnM3, deferredFeed.withdrawnM3);
        }
        assertTrue(inPlace.eruptedM3 > 0, "it erupted");
        assertEquals(inPlace.eruptedM3, deferred.eruptedM3);
        assertEquals(inPlace.classifier.style(), deferred.classifier.style());
    }
}
