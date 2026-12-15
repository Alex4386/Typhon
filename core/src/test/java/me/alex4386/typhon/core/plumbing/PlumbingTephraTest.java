package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.atmos.Atmosphere;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.Weather;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.AshDeposits;
import me.alex4386.typhon.core.products.AshGround;
import me.alex4386.typhon.core.products.BombTargets;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import me.alex4386.typhon.core.products.AshRaster;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * The plumbing's column ash falls through the tephra phases onto the ash raster: books close, runs
 * repeat whatever the workers, the backlog stays bounded, and the deposit thins as Pyle 1989 found.
 */
class PlumbingTephraTest {
    static final double DT = 30;

    static class Run implements Tephra.World {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        final AshGround ground = new AshGround(null);
        final Solvers solvers;
        final ApplyQueue queue = new ApplyQueue();
        final Tephra tephra;
        double clock;

        Run(Executor workers, double windMPerS) {
            solvers = new Solvers(workers);
            tephra = new Tephra(ground, solvers, this);
            rig.settings.set(Settings.ATMOSPHERE_WIND_SPEED, windMPerS);
            rig.world.atmosphere(new Atmosphere(rig.surface, rig.settings, () -> Weather.CLEAR));
            rig.world.tephra(tephra);
        }

        /** Whether a step waits for its workers: ticks longer than the sums, as on a server whose workers keep up. */
        boolean waitForWorkers = true;

        void step() {
            tephra.step(clock, StepBudget.unlimited());
            solvers.step(StepBudget.unlimited(), queue);
            while (waitForWorkers && solvers.inFlight() > 0) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                solvers.step(StepBudget.unlimited(), queue);
            }
            queue.drain(StepBudget.unlimited());
            tephra.step(clock, StepBudget.unlimited());
            if (books != null) books.step();
        }

        Books books;

        /** Books what lands into a ledger over a flat world whose chunks {@code -n..n-1} are open. */
        Books book(int n) {
            books = new Books(this, n);
            tephra.landing(books.deposits::landed);
            return books;
        }

        void erupt(Style style, double hours, Runnable eachTick) {
            erupt(style, Double.NaN, hours, eachTick);
        }

        /** The column's top over the eruption, the highest seen (m above the vent). */
        double topM;

        void erupt(Style style, double intensityKgPerS, double hours, Runnable eachTick) {
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, intensityKgPerS, hours * 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), style + " is feasible here: " + start.solution());
            for (int i = 0; i < hours * 3600 / DT; i++) {
                rig.tick(DT);
                clock += DT;
                for (ConduitState c : p.conduits()) if (c.lastOutput != null) topM = Math.max(topM, c.lastOutput.plumeHeightM);
                eachTick.run();
                step();
            }
        }

        /** Lets everything fall: the clock runs on until nothing is airborne. */
        void settle(Runnable eachStep) {
            for (int i = 0; i < 100_000 && tephra.busy(); i++) {
                clock += i < 200 ? DT : 86_400;
                eachStep.run();
                step();
            }
        }

        void assertBooksClose() {
            Tephra t = tephra;
            assertTrue(t.eruptedKg > 0, "ash erupted");
            assertEquals(t.eruptedKg, t.landedKg + t.intoWaterKg + t.loftedKg + t.airborneKg(), 1e-9 * t.eruptedKg,
                    "erupted = landed + into water + lofted + airborne");
            double raster = 0;
            for (int k = 0; k < TephraFall.CLASSES; k++) raster += ground.total(k);
            assertEquals(t.landedKg + t.intoWaterKg, raster, 1e-9 * t.eruptedKg, "the raster holds what landed");
        }

        @Override
        public double clockS() {
            return clock;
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
        public boolean wet(int x, int z) {
            return false;
        }

        @Override
        public boolean loaded(int x, int z) {
            return Math.abs(x) < 256 && Math.abs(z) < 256;
        }
    }

    /** The deposits of a run: a flat world at 10 m a block, a ledger, and the chunks around the vent open. */
    static class Books implements DepositLedger.Context {
        final Run run;
        final TestWorld world = new TestWorld();
        final WorldReads reads = new WorldReads(world);
        final DepositLedger ledger = new DepositLedger(reads, null, this);
        final BlockWriter writer = new BlockWriter();
        final AshDeposits deposits;

        Books(Run run, int n) {
            this.run = run;
            world.ground(-16 * n, -16 * n, 16 * n - 1, 16 * n - 1, 60, 64);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            deposits = new AshDeposits(run.ground, ledger, writer, new AshDeposits.World() {
                @Override
                public double clockS() {
                    return run.clock;
                }

                @Override
                public int floorY(int x, int z) {
                    int f = reads.floorY(x, z, HostWorld.UNKNOWN);
                    return reads.state(x, z) == HostWorld.STATE_OPEN ? f : AshDeposits.NO_FLOOR;
                }

                @Override
                public int knownFloorY(int x, int z) {
                    // as the hosts': a column that cannot be booked has no known floor (not NO_FLOOR, which is floorY's alone)
                    int f = floorY(x, z);
                    return f == AshDeposits.NO_FLOOR ? HostWorld.UNKNOWN : f;
                }

                @Override
                public int waterBlocks(int x, int z) {
                    return 0;
                }

                @Override
                public double metresPerBlock(int x, int z) {
                    return 10;
                }

                @Override
                public double rainMPerS(int x, int z) {
                    return 0;
                }

                @Override
                public double airC(int x, int z) {
                    return 15;
                }

                @Override
                public long roof(int x, int z) {
                    return BombTargets.NO_ROOF;
                }

                @Override
                public double displayM() {
                    return 0.1;
                }
            });
            writer.receipt(BlockWriter.ALTER, deposits::receipt);
            for (int cx = -n; cx < n; cx++) for (int cz = -n; cz < n; cz++) deposits.chunkLoaded(cx, cz);
        }

        void step() {
            writer.newTick(1_000_000);
            deposits.step(StepBudget.unlimited());
            ledger.drain(StepBudget.unlimited());
            writer.flushAll(world);
        }

        /** Landed = booked into the ledger + kept on roofs + falling from them + still in the raster to book. */
        void assertBooksClose() {
            Tephra t = run.tephra;
            double waiting = run.ground.total(AshGround.BOOK_MASS);
            assertEquals(t.landedKg + t.intoWaterKg, deposits.bookedKg + deposits.roofKg + deposits.fallingKg + waiting,
                    1e-9 * t.eruptedKg, "landed = booked + on roofs + falling + waiting in the raster");
            assertEquals(0, deposits.due(), "every open chunk is booked");
        }

        @Override
        public double clockS() {
            return run.clock;
        }

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }
    }

    @Test
    void whatLandsIsBookedIntoTheLedgerAndTheBooksStillClose() {
        double[] booked = new double[2];
        for (int i = 0; i < 2; i++) {
            Run run = new Run(Runnable::run, 20);
            Books books = run.book(4);
            run.erupt(Style.PLINIAN, 1, () -> {});
            run.settle(() -> {});
            run.assertBooksClose();
            books.assertBooksClose();
            assertTrue(books.deposits.bookedKg > 0, "the open chunks booked tephra");
            assertTrue(run.ground.total(AshGround.BOOK_MASS) > 0, "the closed ones wait");
            booked[i] = books.deposits.bookedKg;
            System.out.printf("booked %.4g kg in %d chunks; %.4g kg waits in the raster%n", books.deposits.bookedKg,
                    books.deposits.chunksBooked, run.ground.total(AshGround.BOOK_MASS));
        }
        assertEquals(booked[0], booked[1], "the same run books the same");
    }

    /**
     * A Hawaiian fountain's Pele's hair and tears (products plan P10) fall with its ash: what came down is what erupted
     * less what is airborne and what fell past the domain, the raster holds it apart, and the ledger tags it where it lies.
     */
    @Test
    void aFountainsPelesHairFallsWithItsAshAndIsTaggedInTheLedger() {
        Run run = new Run(Runnable::run, 15);
        Books books = run.book(4);
        run.erupt(Style.HAWAIIAN, 3e5, 0.5, () -> {});
        Tephra t = run.tephra;
        assertTrue(t.glassEruptedKg > 0 && t.glassEruptedKg < t.eruptedKg, "glass is a part of the ash: " + t.glassEruptedKg + " of " + t.eruptedKg);
        assertEquals(t.glassEruptedKg, t.glassLandedKg + t.glassIntoWaterKg + t.glassLoftedKg + t.glassAirborneKg(), 1e-9 * t.glassEruptedKg,
                "while it falls: erupted = landed + into water + lofted + airborne");
        run.settle(books::step);
        run.assertBooksClose();
        books.assertBooksClose();
        assertEquals(0, t.glassAirborneKg(), 1e-9 * t.glassEruptedKg, "all fell");
        assertEquals(t.glassEruptedKg - t.glassLoftedKg, t.glassLandedKg + t.glassIntoWaterKg, 1e-9 * t.glassEruptedKg,
                "deposited = erupted − lofted − airborne");
        assertTrue(t.glassLandedKg > 0, "some came down");
        assertEquals(t.glassLandedKg + t.glassIntoWaterKg, run.ground.total(AshGround.GLASS), 1e-9 * t.glassEruptedKg, "the raster holds it");
        assertTrue(run.ground.total(AshGround.HAIR) <= run.ground.total(AshGround.GLASS) * (1 + 1e-12));
        assertEquals(t.glassLandedKg, books.deposits.glassBookedKg + run.ground.total(AshGround.BOOK_GLASS), 1e-9 * t.glassEruptedKg,
                "landed = booked + waiting in the raster");
        assertTrue(books.deposits.glassBookedKg > 0, "the open chunks booked glass");
        double tagged = 0;
        for (int x = -64; x < 64; x++) {
            for (int z = -64; z < 64; z++) {
                int floor = books.reads.floorY(x, z, HostWorld.UNKNOWN);
                var e = floor == HostWorld.UNKNOWN ? null : books.ledger.stored(x, floor, z);
                if (e != null && e.topY == floor) tagged += e.glassKgPerM2 * 100; // 10 m blocks
            }
        }
        assertEquals(books.deposits.glassBookedKg, tagged, 1e-3 * books.deposits.glassBookedKg, "the ledger tags the glass where it lies");
        System.out.printf("glass: erupted %.4g kg of %.4g kg of ash, landed %.4g, lofted %.4g, booked %.4g%n", t.glassEruptedKg, t.eruptedKg,
                t.glassLandedKg, t.glassLoftedKg, books.deposits.glassBookedKg);
    }

    /** A worker that runs what it is given only when told: a backlog on purpose. */
    static final class Stalled implements Executor {
        final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void release() {
            List<Runnable> now = new ArrayList<>(queued);
            queued.clear();
            now.forEach(Runnable::run);
        }
    }

    @Test
    void aPlinianEruptionsAshIsAllAccountedFor() {
        Run run = new Run(Runnable::run, 20);
        run.erupt(Style.PLINIAN, 2, () -> {});
        run.assertBooksClose();
        run.settle(() -> {});
        run.assertBooksClose();
        Tephra t = run.tephra;
        assertEquals(0, t.airborneKg(), 1e-9 * t.eruptedKg, "all fell");
        assertTrue(t.landedKg > 0.5 * t.eruptedKg, "most fell inside the domain: " + t.landedKg + " of " + t.eruptedKg);
        System.out.printf("erupted %.3g kg, landed %.3g, lofted %.3g; %d phases, %d sums, %d layers merged%n", t.eruptedKg, t.landedKg, t.loftedKg,
                t.phases, t.sums, t.layersMerged);
    }

    @Test
    void theRasterIsTheSameWhateverTheWorkers() {
        Run direct = new Run(Runnable::run, 15);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Run pooled = new Run(pool, 15);
            direct.erupt(Style.PLINIAN, 1, () -> {});
            pooled.erupt(Style.PLINIAN, 1, () -> {});
            direct.settle(() -> {});
            pooled.settle(() -> {});
            System.out.printf("direct: %d phases, %d merged, %d layers merged; pooled: %d, %d, %d%n", direct.tephra.phases, direct.tephra.phasesMerged,
                    direct.tephra.layersMerged, pooled.tephra.phases, pooled.tephra.phasesMerged, pooled.tephra.layersMerged);
            assertEquals(direct.tephra.eruptedKg, pooled.tephra.eruptedKg);
            assertEquals(direct.tephra.landedKg, pooled.tephra.landedKg);
            assertEquals(direct.tephra.phasesMerged, pooled.tephra.phasesMerged);
            assertEquals(direct.tephra.layersMerged, pooled.tephra.layersMerged);
            for (int k = 0; k < AshGround.CHANNELS; k++) assertEquals(direct.ground.total(k), pooled.ground.total(k), "channel " + k);
            for (int tx = -20; tx <= 20; tx++) {
                for (int tz = -20; tz <= 20; tz++) {
                    AshRaster.Tile a = direct.ground.tile(tx, tz), b = pooled.ground.tile(tx, tz);
                    assertEquals(a == null, b == null, "tile " + tx + "," + tz);
                    if (a == null) continue;
                    assertArrayEquals(a.coarse, b.coarse, "tile " + tx + "," + tz);
                    assertArrayEquals(a.cells, b.cells, "tile " + tx + "," + tz);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theBacklogOfALongPlinianRunStaysBoundedAndKeepsItsMass() {
        Stalled stalled = new Stalled();
        Run run = new Run(stalled, 20);
        run.waitForWorkers = false;
        int[] tick = {0};
        // the workers come back once an hour of simulated time: the phases pile up behind them and merge
        run.erupt(Style.PLINIAN, 6, () -> {
            if (++tick[0] % 120 == 0) stalled.release();
        });
        Tephra t = run.tephra;
        assertTrue(t.phasesMerged > 0, "phases merged while they waited");
        assertTrue(t.peakWaiting <= Tephra.MAX_WAITING + 1, "waiting phases " + t.peakWaiting);
        assertTrue(t.peakPending <= TephraFall.CLASSES * (Tephra.MAX_PENDING + 1), "airborne layers " + t.peakPending);
        run.assertBooksClose();
        run.settle(stalled::release);
        run.assertBooksClose();
        assertEquals(0, t.airborneKg(), 1e-9 * t.eruptedKg);
    }

    /**
     * Pyle 1989: fall deposits thin exponentially with the square root of the isopach's area,
     * T = T0 exp(−k √A), over their medial range; higher columns thin more slowly. Checked on the raster's
     * isopachs from a tenth of the thickest cell to a thousandth.
     */
    @Test
    void theDepositThinsExponentiallyWithTheRootOfTheIsopachArea() {
        Run run = new Run(Runnable::run, 10);
        run.erupt(Style.PLINIAN, 2, () -> {});
        run.settle(() -> {});
        double[] fit = thinning(run);
        System.out.printf("Pyle fit: r² %.4f, half-distance %.0f m, %d isopachs%n", fit[0], fit[1], (int) fit[2]);
        assertTrue(fit[2] >= 6, "isopachs " + fit[2]);
        assertTrue(fit[0] > 0.95, "ln T linear in √A: r² " + fit[0]);
    }

    /**
     * Across a hundredfold in mass rate (columns of about 10 to 26 km) the thinning stays exponential. The
     * half-distances are printed, not checked: Pyle 1989's values for real deposits are not read (flagged).
     */
    @Test
    void theThinningIsExponentialFromSubPlinianToPlinianRates() {
        double[] rates = {3e6, 3e7, 3e8};
        for (double rate : rates) {
            Run run = new Run(Runnable::run, 10);
            run.erupt(Style.PLINIAN, rate, 1, () -> {});
            run.settle(() -> {});
            double[] fit = thinning(run);
            System.out.printf("rate %.0e kg/s: top %.1f km, r² %.4f, half-distance %.0f m%n", rate, run.topM / 1000, fit[0], fit[1]);
            assertTrue(fit[0] > 0.95, rate + " kg/s: r² " + fit[0]);
        }
    }

    /** {r², thickness half-distance b_t = ln 2 / (k √π) (m), isopachs} of the raster's cells. */
    static double[] thinning(Run run) {
        double mpb = PlumbingRig.SCALE.metresPerBlock(), cellArea = Math.pow(AshRaster.CELL * mpb, 2);
        List<Double> thick = new ArrayList<>();
        for (int tx = -200; tx <= 200; tx++) {
            for (int tz = -200; tz <= 200; tz++) {
                AshRaster.Tile t = run.ground.tile(tx, tz);
                if (t == null) continue;
                for (int c = 0; c < AshRaster.CELLS; c++) {
                    double v = t.cell(AshGround.VOLUME, c);
                    if (v > 0) thick.add(v / cellArea);
                }
            }
        }
        double[] th = thick.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double max = th[th.length - 1];
        List<double[]> pts = new ArrayList<>();
        for (double level = max / 10; level >= max / 1000; level /= Math.sqrt(2)) {
            final double l = level;
            long cells = Arrays.stream(th).filter(v -> v >= l).count();
            pts.add(new double[] {Math.sqrt(cells * cellArea), Math.log(level)});
        }
        double n = pts.size(), sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
        for (double[] p : pts) {
            sx += p[0];
            sy += p[1];
            sxx += p[0] * p[0];
            sxy += p[0] * p[1];
            syy += p[1] * p[1];
        }
        double cov = sxy - sx * sy / n, vx = sxx - sx * sx / n, vy = syy - sy * sy / n;
        double r2 = cov * cov / (vx * vy), k = -cov / vx;
        return new double[] {r2, Math.log(2) / (k * Math.sqrt(Math.PI)), n};
    }
}
