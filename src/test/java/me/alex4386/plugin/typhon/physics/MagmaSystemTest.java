package me.alex4386.plugin.typhon.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import me.alex4386.plugin.typhon.physics.EruptionClassifier.Style;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptCauseType;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import org.junit.jupiter.api.Test;

class MagmaSystemTest {
    static final double YEAR = MagmaSystemConfig.YEAR_S;

    static MagmaSystemConfig basaltic() {
        return new MagmaSystemConfig(); // the defaults: hot, dry, fluid basalt through a narrow conduit
    }

    static MagmaSystemConfig silicic() {
        MagmaSystemConfig c = new MagmaSystemConfig();
        c.supply = new Magma(72, 850, 5, 0);
        c.conduitRadiusM = 25;
        return c;
    }

    /** Steps until the first eruption has ended; fails if none starts and ends within {@code maxS}. */
    static MagmaSystem firstEruption(MagmaSystemConfig c, VentEnvironment env, long seed, double maxS) {
        MagmaSystem s = new MagmaSystem(c, new Random(seed));
        for (double t = 0; t < maxS; t += 600) {
            if (s.step(600, env).ended()) return s;
        }
        return fail("no eruption started and ended; erupting=" + s.erupting + " overpressure=" + s.overpressurePa);
    }

    /** Physical seconds from onset until half of {@code totalKg} has erupted. */
    static double timeToEruptHalf(MagmaSystemConfig c, double totalKg) {
        MagmaSystem s = new MagmaSystem(c, new Random(1));
        while (!s.erupting || s.classifier.massKg < 0.5 * totalKg) s.step(600, VentEnvironment.DRY);
        return s.eruptionElapsedS;
    }

    @Test
    void scaleRoundTripsAndFollowsWorldHeight() {
        VolcanoScale scale = VolcanoScale.forWorld(-64, 320);
        assertEquals(VolcanoScale.DEFAULT_REAL_HEIGHT_SPAN_M / 384, scale.metresPerBlock(), 1e-12);
        assertEquals(1234.5, scale.blocksToMetres(scale.metresToBlocks(1234.5)), 1e-9);
        assertEquals(98.7, scale.ticksToSeconds(scale.secondsToTicks(98.7)), 1e-9);
        assertEquals(5e6, scale.blocksToCubicMetres(scale.cubicMetresToBlocks(5e6)), 1e-3);
        assertEquals(384, scale.metresToBlocks(VolcanoScale.DEFAULT_REAL_HEIGHT_SPAN_M), 1e-9);
        // a taller world resolves the same mountain with smaller blocks
        assertTrue(VolcanoScale.forWorld(-64, 1024).metresPerBlock() < scale.metresPerBlock());
        // the volume knob moves independently of length
        assertEquals(2, scale.withCubicMetresPerBlock(50).cubicMetresToBlocks(100), 1e-12);
        assertEquals(100.0 / scale.metresPerBlock(), scale.withSecondsPerTick(1).speedToBlocksPerTick(100), 1e-9);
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
    void basalticRechargeEruptsEffusivelyWithALowPlume() {
        MagmaSystem basalt = firstEruption(basaltic(), VentEnvironment.DRY, 1, 20 * YEAR);
        MagmaSystem silicicSystem = firstEruption(silicic(), VentEnvironment.DRY, 1, 50 * YEAR);
        assertEquals(Style.HAWAIIAN, basalt.classifier.style());
        assertTrue(basalt.classifier.tephraFraction() < 0.5, "mostly lava");
        assertTrue(basalt.classifier.peakPlumeHeightM < EruptionClassifier.PLINIAN_COLUMN_HEIGHT_M);
        assertTrue(basalt.classifier.peakPlumeHeightM < silicicSystem.classifier.peakPlumeHeightM);
        double basaltHalf = timeToEruptHalf(basaltic(), basalt.classifier.massKg);
        double silicicHalf = timeToEruptHalf(silicic(), silicicSystem.classifier.massKg);
        assertTrue(basaltHalf > 3 * silicicHalf, "effusion is drawn out: " + basaltHalf + " s vs " + silicicHalf + " s");
        assertTrue(basalt.classifier.vei() < silicicSystem.classifier.vei());
    }

    @Test
    void silicicVolatileRichMagmaEruptsExplosivelyWithAHighPlume() {
        MagmaSystem s = firstEruption(silicic(), VentEnvironment.DRY, 1, 50 * YEAR);
        assertEquals(Style.PLINIAN, s.classifier.style());
        assertTrue(s.classifier.tephraFraction() > 0.9);
        assertTrue(s.classifier.peakPlumeHeightM > 15_000);
        assertTrue(s.classifier.vei() >= 4);
        assertTrue(s.classifier.meanViscosityPaS() > 1e5);
    }

    @Test
    void styleIsNeverAnInput() {
        // the same code path, only the magma's water differs: dry rhyolite cannot foam and oozes out
        MagmaSystemConfig dry = silicic();
        dry.supply = new Magma(72, 950, 0.1, 0);
        dry.supplyRateM3PerS = 1;
        MagmaSystem s = new MagmaSystem(dry, new Random(1));
        Style style = null;
        for (double t = 0; t < 20 * YEAR && style == null; t += 3600) {
            s.step(3600, VentEnvironment.DRY);
            if (s.erupting && s.eruptionElapsedS > 10 * 86400) style = s.classifier.style();
        }
        assertEquals(Style.LAVA_DOME, style);
        assertEquals(0, s.classifier.tephraFraction(), 1e-6);
        assertTrue(s.classifier.meanViscosityPaS() > 1e6);
    }

    @Test
    void shallowWaterRaisesExplosivityAndDeepWaterSuppressesIt() {
        MagmaSystemConfig c = basaltic();
        Magma m = new Magma(50, 1200, 0.5, 0.05);
        double dry = Conduit.solve(c, m, 1e7, VentEnvironment.DRY).explosivity();
        VentOutput shallow = Conduit.solve(c, m, 1e7, new VentEnvironment(8));
        VentOutput deep = Conduit.solve(c, m, 1e7, new VentEnvironment(500));
        assertTrue(shallow.explosivity() > dry + 0.3, "shallow " + shallow.explosivity() + " dry " + dry);
        assertTrue(shallow.wetKgPerS > 0.3 * shallow.massRateKgPerS);
        assertTrue(deep.explosivity() < 0.01, "deep water: quiet pillow lava");
        assertTrue(deep.explosivity() < dry);
        assertTrue(deep.plumeHeightM < shallow.plumeHeightM);

        MagmaSystem surtseyan = firstEruption(c, new VentEnvironment(8), 1, 20 * YEAR);
        assertEquals(EruptionClassifier.Cause.PHREATOMAGMATIC, surtseyan.classifier.cause());
        assertNotEquals(Style.HAWAIIAN, surtseyan.classifier.style());
    }

    @Test
    void eruptionStartsAtWallStrengthAndEndsByDrain() {
        MagmaSystem s = new MagmaSystem(basaltic(), new Random(7));
        double strength = s.wallStrengthPa, before = 0, onsetPressure = Double.NaN;
        boolean ended = false;
        for (double t = 0; t < 20 * YEAR && !ended; t += 600) {
            before = s.overpressurePa;
            MagmaSystem.Step step = s.step(600, VentEnvironment.DRY);
            if (Double.isNaN(onsetPressure)) {
                if (step.started()) {
                    // the wall fails inside the step, after the little recharge that was still missing
                    assertTrue(before >= 0.999 * strength, "started at " + before + " below strength " + strength);
                    onsetPressure = strength;
                } else {
                    assertFalse(s.erupting);
                    assertEquals(0, step.vent().massRateKgPerS);
                    assertTrue(s.overpressurePa > before, "recharge pressurises the chamber");
                }
            } else if (!step.ended()) {
                assertTrue(s.overpressurePa < before, "the eruption drains the chamber");
            }
            ended = step.ended();
        }
        assertTrue(ended);
        assertTrue(s.overpressurePa < 0.2 * onsetPressure, "ended drained, at " + s.overpressurePa);
        // what stopped it: the flow the remaining pressure can drive is too slow to keep the conduit molten
        assertTrue(Conduit.solve(s.config, s.magma, s.overpressurePa, VentEnvironment.DRY).ascentSpeedMPerS
                < s.config.freezingSpeedMPerS());
    }

    @Test
    void noSupplyNoEruption() {
        MagmaSystemConfig c = basaltic();
        c.supplyRateM3PerS = 0;
        MagmaSystem s = new MagmaSystem(c, new Random(3));
        for (int i = 0; i < 1000; i++) assertFalse(s.step(YEAR, VentEnvironment.DRY).started());
    }

    @Test
    void unrestGrowsTowardsFailure() {
        MagmaSystem s = new MagmaSystem(basaltic(), new Random(1));
        Unrest early = s.step(86400, VentEnvironment.DRY).unrest(), late = early;
        while (s.overpressurePa < 0.95 * s.wallStrengthPa) late = s.step(86400, VentEnvironment.DRY).unrest();
        assertTrue(late.quakesPerDay() > 5 * early.quakesPerDay());
        assertTrue(late.upliftM() > early.upliftM() && late.upliftM() > 0.001);
        assertEquals(0, late.tremorPowerW());
        MagmaSystem.Step step = s.step(86400, VentEnvironment.DRY);
        while (!step.started()) step = s.step(600, VentEnvironment.DRY);
        assertTrue(step.unrest().tremorPowerW() > 0);
        assertTrue(step.unrest().gasFluxKgPerS() > late.gasFluxKgPerS());
    }

    @Test
    void magmaEvolvesByCoolingAndIsResetByRecharge() {
        MagmaSystemConfig starved = basaltic();
        starved.supplyRateM3PerS = 0;
        starved.coolingTimeS = 2000 * YEAR;
        starved.crystalSettlingTimeS = 200 * YEAR;
        MagmaSystem cooling = new MagmaSystem(starved, new Random(1));
        MagmaSystemConfig fed = basaltic();
        fed.coolingTimeS = starved.coolingTimeS;
        fed.crystalSettlingTimeS = starved.crystalSettlingTimeS;
        fed.supplyRateM3PerS = 0.5;
        MagmaSystem recharged = new MagmaSystem(fed, new Random(1));
        double previous = cooling.magma.silicaWt();
        for (int i = 0; i < 500; i++) {
            cooling.step(YEAR, VentEnvironment.DRY);
            recharged.step(YEAR, VentEnvironment.DRY);
            assertTrue(cooling.magma.silicaWt() >= previous, "differentiation only goes one way without recharge");
            previous = cooling.magma.silicaWt();
        }
        assertTrue(cooling.magma.silicaWt() > 54, "fractional crystallisation: " + cooling.magma);
        assertTrue(cooling.magma.waterWt() > 2 * starved.supply.waterWt(), "water stays in the melt");
        assertTrue(cooling.magma.viscosity(cooling.magma.waterWt()) > 10 * starved.supply.viscosity(0.5));
        assertTrue(recharged.magma.silicaWt() < cooling.magma.silicaWt() - 2, "recharge keeps it mafic");
    }

    @Test
    void sameSeedSameHistory() {
        assertEquals(history(42), history(42));
        assertNotEquals(history(42), history(43), "wall strength differs between seeds");
    }

    static String history(long seed) {
        MagmaSystem s = new MagmaSystem(basaltic(), new Random(seed));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 20 * 365 * 4; i++) {
            MagmaSystem.Step step = s.step(21600, VentEnvironment.DRY);
            if (step.started() || step.ended()) {
                out.append(i).append(':').append(s.overpressurePa).append(':').append(s.classifier.massKg).append(' ');
            }
        }
        assertTrue(out.length() > 0);
        return out.toString();
    }

    @Test
    void anyGeneratedMagmaEruptsAndStopsOnItsOwn() {
        for (double silica : new double[] {48, 55, 62, 68, 75}) {
            for (double water : new double[] {0.2, 2, 6}) {
                MagmaSystemConfig c = MagmaSystemConfig.forMagma(silica, water, 0.001);
                assertEquals(0, c.equilibriumCrystals(c.supply), 1e-9, "arrives at its liquidus");
                MagmaSystem s = new MagmaSystem(c, new Random(1));
                s.overpressurePa = s.wallStrengthPa; // a newborn volcano: the wall is about to fail
                assertTrue(s.step(72, VentEnvironment.DRY).started(), "starts at " + silica + "/" + water);
                boolean ended = false;
                for (double t = 0; t < YEAR && !ended; t += 72) ended = s.step(72, VentEnvironment.DRY).ended();
                assertTrue(ended, "ends at " + silica + "/" + water);
                assertNotNull(s.classifier.style());
            }
        }
    }

    /** Erupted mass (kg) and lowest overpressure (Pa) of a newborn volcano's first eruption, stepped by {@code dtS}. */
    static double[] firstEruptionBy(double dtS, double silica, double water) {
        MagmaSystemConfig c = MagmaSystemConfig.forMagma(silica, water, 0.01);
        c.wallStrengthVariation = 0;
        MagmaSystem s = new MagmaSystem(c, new Random(1));
        s.overpressurePa = s.wallStrengthPa;
        double lowest = s.overpressurePa;
        for (double t = 0; t < YEAR; t += dtS) {
            boolean ended = s.step(dtS, VentEnvironment.DRY).ended();
            lowest = Math.min(lowest, s.overpressurePa);
            if (ended) return new double[] {s.classifier.massKg, lowest};
        }
        return fail("no end at dt " + dtS);
    }

    @Test
    void theStepSizeDoesNotChangeTheEruption() {
        for (double[] magma : new double[][] {{50, 2}, {55, 3}, {60, 4}, {65, 4}}) {
            double[] fine = firstEruptionBy(9, magma[0], magma[1]);
            for (double dtS : new double[] {72, 720, 7200, 86400}) {
                double[] coarse = firstEruptionBy(dtS, magma[0], magma[1]);
                String at = magma[0] + "/" + magma[1] + " at dt " + dtS;
                assertEquals(fine[0], coarse[0], 0.02 * fine[0], "erupted mass, " + at);
                assertEquals(fine[1], coarse[1], 0.05 * Math.abs(fine[1]), "lowest overpressure, " + at);
                // not the duration: the last trickle before the conduit freezes carries no mass but can take hours
            }
        }
    }

    @Test
    void alertLevelRisesWithPressureAndNeverFalls() {
        MagmaSystemConfig c = basaltic();
        MagmaSystem s = new MagmaSystem(c, new Random(1));
        int level = 0;
        for (MagmaSystem.Step step = s.step(86400, VentEnvironment.DRY); !step.started();
                step = s.step(86400, VentEnvironment.DRY)) {
            int now = step.unrest().alertLevel(c.backgroundQuakesPerDay);
            assertTrue(now >= level);
            level = now;
        }
        assertEquals(Unrest.ALERT_QUAKE_RATIOS.length, level);
        assertEquals(0, new Unrest(c.backgroundQuakesPerDay, 0, 0, 0).alertLevel(c.backgroundQuakesPerDay));
    }

    @Test
    void tallEdificeSendsTheMagmaToTheFlankAndDeepDrainFailsTheRoof() {
        MagmaSystem s = new MagmaSystem(basaltic(), new Random(1));
        s.overpressurePa = 2e7;
        assertTrue(s.reachesSummit(300));
        assertFalse(s.reachesSummit(3000));
        // the same drive as the conduit: buoyant magma climbs higher on the same overpressure
        MagmaSystem light = new MagmaSystem(MagmaSystemConfig.forMagma(75, 6, 0.01), new Random(1));
        light.overpressurePa = 2e7;
        assertTrue(light.magma.density() < light.config.crustDensityKgPerM3);
        assertTrue(light.reachesSummit(2e7 / (light.magma.density() * Magma.GRAVITY) + 100));

        assertFalse(s.roofFails(), "not while the chamber is full");
        s.erupting = true;
        s.overpressurePa = -1.01 * s.config.roofStrengthPa;
        assertTrue(s.roofFails());
    }

    @Test
    void styleNamesMatchThePluginEnums() {
        for (Style style : Style.values()) assertNotNull(VolcanoEruptStyle.valueOf(style.name()));
        for (EruptionClassifier.Cause cause : EruptionClassifier.Cause.values()) {
            assertNotNull(VolcanoEruptCauseType.valueOf(cause.name()));
        }
    }
}
