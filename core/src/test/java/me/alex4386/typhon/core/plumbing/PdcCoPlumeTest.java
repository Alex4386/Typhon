package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.products.AshGround;
import me.alex4386.typhon.core.products.AshRaster;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.products.pdc.Pdc;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Co-PDC plumes (products plan P12c): what a column collapse's surge lofts rises as a plume over the cells it left from and
 * falls as tephra. The tephra takes exactly the lofted clasts, its books close, the vent's own column phase stays open, and
 * the deposits and the raster repeat bit for bit whatever the workers' speed.
 * Every case needs the shared run, which takes minutes, so the class is long.
 */
@Tag("long")
class PdcCoPlumeTest {
    static final double DT = PlumbingPdcTest.DT;
    /** Steps of collapse: 22.5 minutes, so that two phases close at their time and a third with the end. */
    static final int STEPS = 45;
    /** Steps after the collapse begins that the vent's own column phase begins: its phases close apart from the collapse's. */
    static final int COLUMN_LAG = 5;

    /** The density currents' run with a tephra linked to them. */
    static final class CoRun extends PlumbingPdcTest.Run implements Tephra.World {
        final AshGround ground = new AshGround(null);
        final Tephra tephra = new Tephra(ground, solvers, this);
        /** What the vent's own column put into the tephra (kg). */
        double columnKg;
        /** Plumes handed on while the vent's column phase was open, and of those, ones after which it was still open. */
        int handedWhileOpen, stillOpen;
        /** Plumes handed on in a step whose phase count rose by more than the plumes. */
        int extraPhases;

        CoRun(Executor workers) {
            super(workers);
            pdc.tephra(tephra);
        }

        @Override
        void step() {
            long plumes = tephra.coPdcPlumes;
            boolean open = tephra.phaseOpen(PlumbingRig.UID, "main");
            // the tephra phase steps as the engine's does, then the density currents', which hand their plumes on
            tephra.step(clock, StepBudget.unlimited());
            boolean openAfterTephra = tephra.phaseOpen(PlumbingRig.UID, "main");
            long phasesAfterTephra = tephra.phases;
            super.step();
            tephra.step(clock, StepBudget.unlimited());
            long handed = tephra.coPdcPlumes - plumes;
            if (handed > 0 && open && openAfterTephra) {
                handedWhileOpen++;
                if (tephra.phaseOpen(PlumbingRig.UID, "main")) stillOpen++;
                if (tephra.phases - phasesAfterTephra > handed) extraPhases++;
            }
        }

        /** The collapse feeds the density currents; from {@link #COLUMN_LAG} on, its buoyant margins feed the vent's column phase. */
        void collapse(VentOutput out) {
            ConduitConfig config = new ConduitConfig();
            ConduitState c = new ConduitState("main", 0, PlumbingRig.VENT_Y, 0, ConduitState.SOURCE, new PlumbingPdcTest.Still(), config);
            for (int i = 0; i < STEPS; i++) {
                clock += DT;
                pdc.step(PlumbingRig.UID, c, out, config, DT, PlumbingRig.SCALE);
                if (i >= COLUMN_LAG) {
                    double before = tephra.eruptedKg;
                    tephra.step(PlumbingRig.UID, c, out, out.column.umbrellaRadiusM((i - COLUMN_LAG + 1) * DT, config.umbrellaShape), DT, PlumbingRig.SCALE,
                            rig.settings);
                    columnKg += tephra.eruptedKg - before;
                }
                step();
            }
        }

        /** The clock runs on until every flow is booked and all the tephra has landed. */
        void settleAll(Runnable eachStep) {
            for (int i = 0; i < 100_000 && (pdc.busy() || tephra.busy()); i++) {
                clock += i < 400 ? DT : 86_400;
                eachStep.run();
                step();
            }
        }

        void assertTephraBooksClose() {
            Tephra t = tephra;
            assertEquals(t.eruptedKg, t.landedKg + t.intoWaterKg + t.loftedKg + t.airborneKg(), 1e-9 * t.eruptedKg,
                    "tephra: erupted = landed + into water + lofted + airborne");
            double raster = 0;
            for (int k = 0; k < TephraFall.CLASSES; k++) raster += ground.total(k);
            assertEquals(t.landedKg + t.intoWaterKg, raster, 1e-9 * t.eruptedKg, "the raster holds what landed");
        }

        @Override
        public double humidity(int x, int z) {
            return 0.5;
        }

        @Override
        public double rainMPerS(int x, int z) {
            return 0;
        }

        @Override
        public boolean known(int x, int z) {
            return true;
        }

        @Override
        public boolean loaded(int x, int z) {
            return true;
        }
    }

    /** The partial collapse of {@link PlumbingPdcTest#partialCollapse}, its buoyant margins' ash going up the vent's column. */
    static VentOutput collapse() {
        VentOutput out = PlumbingPdcTest.partialCollapse();
        out.ashKgPerS = out.columnKgPerS * (1 - out.column.collapseShare());
        return out;
    }

    private static CoRun shared;

    /** One run of the collapse, settled, for the checks that only read it (the run takes minutes). */
    static synchronized CoRun shared() {
        if (shared != null) return shared;
        CoRun run = new CoRun(Runnable::run);
        run.collapse(collapse());
        run.assertBooksClose();
        run.assertTephraBooksClose();
        run.settleAll(() -> {});
        shared = run;
        return run;
    }

    @Test
    void aLoftingSurgeHandsExactlyItsLoftedClastsToTheTephra() {
        CoRun run = shared();
        run.assertBooksClose();
        run.assertTephraBooksClose();
        Pdc p = run.pdc;
        Tephra t = run.tephra;
        assertEquals(0, p.inFlightKg(), 1e-9 * p.collapsedKg, "all booked");
        assertEquals(0, t.airborneKg(), 1e-9 * t.eruptedKg, "all landed");
        assertTrue(p.loftedKg > 0, "the surge lofted");
        assertTrue(t.coPdcPlumes > 0, "plumes were handed on");
        assertEquals(p.loftedKg, t.coPdcKg, 1e-9 * p.loftedKg, "the tephra took the lofted clasts");
        assertEquals(p.loftedKg, t.eruptedKg - run.columnKg, 1e-9 * p.loftedKg, "the tephra's erupted grew by the lofted, past the column's own");
        // the plumes do not touch the vent's column phase
        assertTrue(run.handedWhileOpen > 0, "a plume came while the column's phase was open");
        assertEquals(run.handedWhileOpen, run.stillOpen, "the column's phase stayed open");
        assertEquals(0, run.extraPhases, "no phase closed with a plume but the plume's own");
        System.out.printf("collapsed %.4g kg: booked %.4g dense, %.4g from the surge, lofted %.4g in %d plumes; tephra erupted %.4g (%.4g from the column), "
                        + "landed %.4g, carried past the domain %.4g; %d phases%n", p.collapsedKg, p.bookedKg, p.surgeBookedKg, p.loftedKg, t.coPdcPlumes,
                t.eruptedKg, run.columnKg, t.landedKg, t.loftedKg, t.phases);
    }

    @Test
    void theCoPdcPlumesHeightIsNearWilsonEtAl1978sForItsHeatFlux() {
        Pdc p = shared().pdc;
        // the plume's height against Wilson et al. 1978's H = 8.2 Q^{1/4} (Q the heat flux, W): a reference band, verify
        Tephra.Lofted plume = p.lastPlume();
        assertNotNull(plume);
        Column.Result col = plume.column();
        assertNotNull(col, "the plume was solved");
        Column.Source s = col.source();
        double ta = col.air().temperatureK(0);
        double heat = s.solidsKgPerS() * s.solidHeatCapacity() + s.gasKgPerS() * Column.C_VAPOUR + s.waterKgPerS() * Column.C_WATER
                + s.airKgPerS() * Column.C_AIR;
        double q = heat * (s.temperatureK() - ta), reference = 8.2 * Math.pow(q, 0.25);
        double ratio = col.neutralM() / reference;
        System.out.printf("last plume: %.4g kg over %.0f s from %.0f m around (%.0f, %.0f), source "
                        + "%.4g kg/s solids, %.4g air, %.4g vapour, %.4g water at %.3g m/s, %.0f K; top %.0f m, H_b %.0f m, Q %.3g W, 8.2 Q^1/4 %.0f m, "
                        + "H_b / that %.2f%n",
                plume.massKg(), plume.endS() - plume.startS(), plume.footprintRadiusM(), plume.x(), plume.z(), s.solidsKgPerS(), s.airKgPerS(),
                s.gasKgPerS(), s.waterKgPerS(), s.speedMPerS(), s.temperatureK(), col.topM(), col.neutralM(), q, reference, ratio);
        assertTrue(col.buoyant(), "the lofted mixture rises as a plume");
        // stated band: within a factor of 2 either way (Wilson et al. 1978 not read: verify)
        assertTrue(ratio > 0.5 && ratio < 2, "H_b within a factor of 2 of 8.2 Q^{1/4}: " + ratio);
    }

    /** A worker that runs what it is given only when told. */
    static final class Stalled implements Executor {
        final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            synchronized (queued) {
                queued.add(command);
            }
        }

        void release() {
            List<Runnable> now;
            synchronized (queued) {
                now = new ArrayList<>(queued);
                queued.clear();
            }
            now.forEach(Runnable::run);
        }
    }

    @Test
    void theDepositsAndTheRasterAreTheSameWithASlowAndAFastWorker() {
        CoRun fast = new CoRun(Runnable::run);
        Stalled stalled = new Stalled();
        CoRun slow = new CoRun(stalled);
        slow.waitForWorkers = false;
        int[] tick = {0};
        Runnable every3 = () -> {
            if (++tick[0] % 3 == 0) stalled.release();
        };
        VentOutput out = collapse();
        fast.collapse(out);
        // the slow run's workers come back every third step, so its plumes reach the tephra later
        ConduitConfig config = new ConduitConfig();
        ConduitState c = new ConduitState("main", 0, PlumbingRig.VENT_Y, 0, ConduitState.SOURCE, new PlumbingPdcTest.Still(), config);
        for (int i = 0; i < STEPS; i++) {
            slow.clock += DT;
            slow.pdc.step(PlumbingRig.UID, c, out, config, DT, PlumbingRig.SCALE);
            if (i >= COLUMN_LAG) {
                double before = slow.tephra.eruptedKg;
                slow.tephra.step(PlumbingRig.UID, c, out, out.column.umbrellaRadiusM((i - COLUMN_LAG + 1) * DT, config.umbrellaShape), DT, PlumbingRig.SCALE,
                        slow.rig.settings);
                slow.columnKg += slow.tephra.eruptedKg - before;
            }
            every3.run();
            slow.step();
        }
        fast.settleAll(() -> {});
        slow.settleAll(stalled::release);
        assertTrue(fast.pdc.loftedKg > 0 && fast.tephra.coPdcPlumes > 0, "plumes were handed on");
        assertEquals(fast.pdc.phases, slow.pdc.phases);
        assertEquals(fast.pdc.phasesMerged, slow.pdc.phasesMerged);
        assertEquals(fast.pdc.bookedKg, slow.pdc.bookedKg);
        assertEquals(fast.pdc.surgeBookedKg, slow.pdc.surgeBookedKg);
        assertEquals(fast.pdc.loftedKg, slow.pdc.loftedKg);
        assertEquals(fast.tephra.coPdcKg, slow.tephra.coPdcKg);
        assertEquals(fast.tephra.eruptedKg, slow.tephra.eruptedKg);
        assertEquals(fast.tephra.landedKg, slow.tephra.landedKg);
        assertEquals(fast.tephra.loftedKg, slow.tephra.loftedKg);
        assertEquals(fast.tephra.phasesMerged, slow.tephra.phasesMerged);
        assertEquals(fast.tephra.layersMerged, slow.tephra.layersMerged);
        List<String> a = PlumbingPdcTest.layers(fast), b = PlumbingPdcTest.layers(slow);
        assertTrue(!a.isEmpty());
        assertEquals(a, b, "the same deposits in the ledger, bit for bit");
        for (int k = 0; k < AshGround.CHANNELS; k++) assertEquals(fast.ground.total(k), slow.ground.total(k), "channel " + k);
        int tiles = 0;
        for (int tx = -90; tx <= 90; tx++) {
            for (int tz = -90; tz <= 90; tz++) {
                AshRaster.Tile ta = fast.ground.tile(tx, tz), tb = slow.ground.tile(tx, tz);
                assertEquals(ta == null, tb == null, "tile " + tx + "," + tz);
                if (ta == null) continue;
                tiles++;
                assertArrayEquals(ta.coarse, tb.coarse, "tile " + tx + "," + tz);
                assertArrayEquals(ta.cells, tb.cells, "tile " + tx + "," + tz);
            }
        }
        assertTrue(tiles > 0, "tiles landed");
        System.out.printf("fast and slow: %d tiles, %d plumes, %.4g kg lofted; tephra phases %d and %d, merged %d%n", tiles, fast.tephra.coPdcPlumes,
                fast.pdc.loftedKg, fast.tephra.phases, slow.tephra.phases, fast.tephra.phasesMerged);
    }
}
