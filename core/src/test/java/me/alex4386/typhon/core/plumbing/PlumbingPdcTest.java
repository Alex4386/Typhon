package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.pdc.Pdc;
import me.alex4386.typhon.core.terrain.Terrain;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The plumbing's column collapse runs over the ground through the density-current phases (products P11): deposits are
 * booked into the ledger near the vent, the books close, runs repeat whatever the workers, and a flow over closed chunks
 * is booked and its blocks owed until they load.
 */
class PlumbingPdcTest {
    static final double DT = 30;
    /** The flat ground around the vent: block columns the test world holds, and chunks the surface model observes. */
    static final int HALF = 256;

    static class Run implements Pdc.World, DepositLedger.Context {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(HALF);
        final Terrain terrain = rig.world.terrain;
        final TestWorld world = new TestWorld();
        final WorldReads reads = new WorldReads(world);
        final DepositLedger ledger = new DepositLedger(reads, null, this);
        final BlockWriter writer = new BlockWriter();
        final Solvers solvers;
        final ApplyQueue queue = new ApplyQueue();
        final Pdc pdc;
        final List<PlumbingEvent.PdcStarted> started = new ArrayList<>();
        double clock, heatJ;
        boolean waitForWorkers = true;

        Run(Executor workers) {
            world.ground(-HALF, -HALF, HALF - 1, HALF - 1, 60, PlumbingRig.VENT_Y);
            ledger.writer = writer;
            writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
            solvers = new Solvers(workers);
            pdc = new Pdc(solvers, ledger, this);
            rig.world.pdc(pdc);
        }

        void step() {
            terrain.step(clock, StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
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
            pdc.step(clock, StepBudget.unlimited());
            writer.newTick(1_000_000);
            ledger.drain(StepBudget.unlimited());
            writer.flushAll(world);
            rig.plumbing.drainEvents(e -> {
                if (e instanceof PlumbingEvent.PdcStarted s) started.add(s);
            });
        }

        void erupt(Style style, double intensityKgPerS, double hours, Runnable eachTick) {
            Plumbing p = rig.plumbing;
            p.mode(ControlMode.GUIDED);
            Plumbing.GuidedStart start = p.startGuided("main", 0, PlumbingRig.VENT_Y, 0, style, null, intensityKgPerS, hours * 3600,
                    Plumbing.defaultSupply());
            assertNotNull(start.conduit(), style + " is feasible here: " + start.solution());
            for (int i = 0; i < hours * 3600 / DT; i++) {
                rig.tick(DT);
                clock += DT;
                eachTick.run();
                step();
            }
        }

        /** The clock runs on until every phase is solved and every cell booked. */
        void settle(Runnable eachStep) {
            for (int i = 0; i < 10_000 && pdc.busy(); i++) {
                clock += DT;
                eachStep.run();
                step();
            }
        }

        void assertBooksClose() {
            Pdc p = pdc;
            assertTrue(p.collapsedKg > 0, "the column collapsed");
            double sum = p.bookedKg + p.underWaterKg + p.loftedKg + p.leftKg + p.unsettledKg + p.failedKg + p.roundedKg + p.inFlightKg();
            assertEquals(p.collapsedKg, sum, 1e-9 * p.collapsedKg,
                    "collapsed = booked + under water + lofted + left + unsettled + failed + rounded + in flight");
            assertTrue(Math.abs(p.roundedKg) < 1e-5 * p.collapsedKg, "rounding of the float fields: " + p.roundedKg);
        }

        // ---- the world the phases read ----

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public void require(int x0, int z0, int x1, int z1) {
            terrain.require(x0, z0, x1, z1);
        }

        @Override
        public TerrainView terrain() {
            return terrain.snapshot();
        }

        @Override
        public boolean onDisk(int x0, int z0, int x1, int z1) {
            return false;
        }

        @Override
        public double surfaceY(int x, int z) {
            return terrain.surfaceY(x, z);
        }

        @Override
        public boolean wet(int x, int z) {
            return false;
        }

        @Override
        public int floorY(int x, int z) {
            int f = reads.floorY(x, z, HostWorld.UNKNOWN);
            if (f != HostWorld.UNKNOWN && reads.state(x, z) == HostWorld.STATE_OPEN) return f;
            double y = terrain.knownY(x, z);
            return y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
        }

        @Override
        public double airC(int x, int z) {
            return 15;
        }

        @Override
        public void heat(int x, int z, double joules) {
            heatJ += joules;
        }

        @Override
        public double displayM() {
            return 0.1;
        }

        // ---- the ledger's context ----

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }
    }

    /** A Pelean collapse at 1e6 kg/s: its column stalls a few hundred metres up and falls back as dense currents (probed). */
    static void pelean(Run run, double hours) {
        run.erupt(Style.PELEAN, 1e6, hours, () -> {});
    }

    /** A column's ledger entry over the ground or the blocks the deposit raised since, or null. */
    static DepositGround.Column entry(Run run, int x, int z) {
        for (int y = PlumbingRig.VENT_Y; y < PlumbingRig.VENT_Y + 100; y++) {
            DepositGround.Column g = run.ledger.stored(x, y, z);
            if (g != null && g.topY == y) return g;
        }
        return null;
    }

    /** The PDC layers the ledger lists over a square around the vent: per column, thickness, kind, temperature and time of each. */
    static List<String> layers(Run run) {
        List<String> out = new ArrayList<>();
        for (int x = -HALF; x < HALF; x++) {
            for (int z = -HALF; z < HALF; z++) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null) continue;
                StringBuilder b = new StringBuilder(x + "," + z + ":" + g.owed + ":" + Float.floatToIntBits(g.residualM));
                for (int l = 0; l < g.layers(); l++) {
                    b.append('|').append(g.source(l)).append(' ').append(g.kind(l)).append(' ').append(Float.floatToIntBits(g.thicknessM(l))).append(' ')
                            .append(Float.floatToIntBits(g.depositedC(l))).append(' ').append(Double.doubleToLongBits(g.depositedAtS(l)));
                }
                out.add(b.toString());
            }
        }
        return out;
    }

    @Test
    void aCollapsingColumnBooksDensityCurrentDepositsNearTheVent() {
        Run run = new Run(Runnable::run);
        pelean(run, 0.5);
        run.assertBooksClose();
        run.settle(() -> {});
        run.assertBooksClose();
        Pdc p = run.pdc;
        assertEquals(0, p.inFlightKg(), 1e-9 * p.collapsedKg, "all booked");
        assertTrue(p.bookedKg > 0.5 * p.collapsedKg, "most of it rests on the ground: " + p.bookedKg + " of " + p.collapsedKg);
        assertTrue(p.started > 0 && run.started.size() == p.started, "the flows were told: " + run.started.size());
        assertEquals("main", run.started.get(0).vent());
        assertTrue(run.heatJ > 0 && run.heatJ == p.heatJ, "the deposit's heat went to the ground");
        // the ledger holds the deposit, listed as PDC, around the vent
        double nearM = 0, columns = 0;
        for (int x = -40; x < 40; x++) {
            for (int z = -40; z < 40; z++) {
                DepositGround.Column g = entry(run, x, z);
                if (g == null || g.layers() == 0) continue;
                for (int l = 0; l < g.layers(); l++) assertEquals(DepositGround.Source.PDC, g.source(l));
                nearM += g.totalM();
                columns++;
            }
        }
        assertTrue(columns > 0 && nearM > 0, "PDC deposit within 400 m of the vent: " + columns + " columns, " + nearM + " m");
        System.out.printf("collapsed %.4g kg in %d phases (%d merged), booked %.4g, left %.4g, unsettled %.4g, rounded %.3g; %d cells, %d flows started, "
                + "first runout %.0f m; %.3g J; %d blocks owed, %d written%n", p.collapsedKg, p.phases, p.phasesMerged, p.bookedKg, p.leftKg, p.unsettledKg,
                p.roundedKg, p.cellsBooked, p.started, run.started.get(0).runoutM(), p.heatJ, run.ledger.owedBlocks(), run.ledger.blocksWritten);
    }

    /** A worker that sleeps before it runs what it is given: results come back later than the tick that asked. */
    static final class Slow implements Executor {
        @Override
        public void execute(Runnable command) {
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
                command.run();
            });
            t.setDaemon(true);
            t.start();
        }
    }

    @Test
    void theLedgerIsTheSameWithASlowAndAFastWorker() {
        Run fast = new Run(Runnable::run), slow = new Run(new Slow());
        pelean(fast, 0.25);
        pelean(slow, 0.25);
        fast.settle(() -> {});
        slow.settle(() -> {});
        assertEquals(fast.pdc.phases, slow.pdc.phases);
        assertEquals(fast.pdc.phasesMerged, slow.pdc.phasesMerged);
        assertEquals(fast.pdc.collapsedKg, slow.pdc.collapsedKg);
        assertEquals(fast.pdc.bookedKg, slow.pdc.bookedKg);
        assertEquals(fast.pdc.leftKg, slow.pdc.leftKg);
        assertEquals(fast.pdc.unsettledKg, slow.pdc.unsettledKg);
        assertEquals(fast.pdc.cellsBooked, slow.pdc.cellsBooked);
        List<String> a = layers(fast), b = layers(slow);
        assertTrue(!a.isEmpty());
        assertEquals(a, b, "the same layers, bit for bit");
    }

    @Test
    void aFlowOverClosedChunksIsBookedAndItsBlocksWrittenWhenTheyLoad() {
        Run run = new Run(Runnable::run);
        int chunks = HALF >> 4;
        for (int cx = -chunks; cx < chunks; cx++) for (int cz = -chunks; cz < chunks; cz++) run.world.unloadChunk(cx, cz);
        pelean(run, 0.5);
        run.settle(() -> {});
        run.assertBooksClose();
        assertTrue(run.pdc.bookedKg > 0, "booked with its chunks closed");
        long owed = run.ledger.owedBlocks();
        assertTrue(owed > 0, "its blocks are owed");
        assertEquals(0, run.ledger.blocksWritten, "none written while closed");
        for (int cx = -chunks; cx < chunks; cx++) {
            for (int cz = -chunks; cz < chunks; cz++) {
                run.world.loadChunk(cx, cz);
                run.ledger.columnLoaded(cx, cz);
            }
        }
        for (int i = 0; i < 20 && run.ledger.owedBlocks() > 0; i++) run.step();
        assertEquals(0, run.ledger.owedBlocks(), "written on load");
        assertEquals(owed, run.ledger.blocksWritten);
        System.out.printf("%d blocks owed while closed, written on load%n", owed);
    }
}
