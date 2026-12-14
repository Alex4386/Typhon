package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround.Source;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.job.WorkerPool;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import me.alex4386.typhon.core.world.WorldRuntime;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The products engine: its phases and their shares, the apply queue's bound, the off-thread runner. */
class ProductsEngineTest {
    /** A raster of fallen mass of one source: merging two sums them. */
    static final class Raster implements ApplyQueue.Result {
        final String source;
        final double[] kg;
        int next;
        static double applied;

        Raster(String source, double[] kg) {
            this.source = source;
            this.kg = kg;
        }

        @Override
        public Object source() {
            return source;
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            double[] other = ((Raster) later).kg;
            for (int i = 0; i < kg.length; i++) kg[i] += other[i];
            return this;
        }

        @Override
        public boolean apply(StepBudget budget) {
            do {
                applied += kg[next++];
                budget.work(1);
            } while (next < kg.length && !budget.spent());
            return next == kg.length;
        }
    }

    @Test
    void theApplyQueueStaysBoundedByMergingAndLosesNoMass() {
        ApplyQueue q = new ApplyQueue();
        Raster.applied = 0;
        double offered = 0;
        String[] sources = {"vent-a", "vent-b", "vent-c"};
        // a long eruption whose solvers return faster than the apply share works them off
        for (int tick = 0; tick < 20_000; tick++) {
            for (String s : sources) {
                double[] kg = new double[64];
                for (int i = 0; i < kg.length; i++) kg[i] = (tick % 13) + i * 0.5;
                for (double v : kg) offered += v;
                q.offer(new Raster(s, kg));
            }
            q.drain(StepBudget.ofUnits(40));
            assertTrue(q.size() <= sources.length + 1, "tick " + tick + ": " + q.size() + " held");
        }
        q.drain(StepBudget.unlimited());
        assertTrue(q.isEmpty());
        assertTrue(q.merged > 0, "it had to merge");
        assertTrue(q.peak <= sources.length + 1);
        assertEquals(offered, Raster.applied, offered * 1e-12, "merged, not dropped");
    }

    @Test
    void solversRunOnWorkersAndTheWorldNeverWaits() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ApplyQueue q = new ApplyQueue();
        try (WorkerPool pool = new WorkerPool("test-solver", 1)) {
            Solvers solvers = new Solvers(pool);
            double[] input = {1, 2, 3};
            assertTrue(solvers.submit("vent", Jobs.supply(input::clone), snapshot -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new Raster("vent", snapshot);
            }));
            assertFalse(solvers.submit("vent", Jobs.supply(input::clone), s -> new Raster("vent", s)), "one in flight per source");
            for (int i = 0; i < 5; i++) {
                long t0 = System.nanoTime();
                solvers.step(new StepBudget(1_000_000), q);
                assertTrue(System.nanoTime() - t0 < 500_000_000L, "a step does not wait for the worker");
            }
            assertTrue(q.isEmpty() && solvers.busy("vent"), "still computing");
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (q.isEmpty() && System.nanoTime() < deadline) {
                solvers.step(StepBudget.unlimited(), q);
                Thread.onSpinWait();
            }
            assertEquals(1, q.size(), "the result came back");
            assertFalse(solvers.busy("vent"));
            Raster.applied = 0;
            q.drain(StepBudget.unlimited());
            assertEquals(6, Raster.applied);
        }
    }

    @Test
    void thePhasesShareTheEnginesBudgetAndTheApplyPhaseQueuesDepositBlocks() {
        TestWorld world = new TestWorld();
        world.ground(0, 0, 15, 15, 40, 64);
        double[] clock = {0};
        DepositLedger ledger = new DepositLedger(new WorldReads(world), null, new DepositLedger.Context() {
            public double clockS() {
                return clock[0];
            }

            public double ambientC(int x, int z) {
                return 15;
            }

            public double diffusivity() {
                return 1e-6;
            }

            public double coldRockK() {
                return 1;
            }
        });
        BlockWriter writer = new BlockWriter();
        ledger.writer = writer;
        writer.receipt(BlockWriter.DEPOSIT, ledger::receipt);
        ProductsEngine engine = new ProductsEngine(ledger, Runnable::run);
        long[] got = new long[3];
        for (int p = 0; p < 3; p++) {
            int phase = p;
            engine.phase(p, (t, b) -> {
                // each phase works until its part is spent
                while (!b.spent()) b.work(1);
                got[phase] = b.units();
            });
        }
        ledger.book(2, 2, 64, 1.5, 1, BlockKind.ASH, Source.TEPHRA, 60, 100, 0, false);
        writer.newTick(800);
        StepBudget budget = StepBudget.ofUnits(10_000);
        engine.step(0, budget);
        assertEquals(1000, got[ProductsEngine.COLUMN]);
        assertEquals(2500, got[ProductsEngine.BOMBS]);
        assertEquals(2500, got[ProductsEngine.TEPHRA]);
        assertEquals(1, writer.queuedThisTick(BlockWriter.DEPOSIT), "the apply phase queued the owed block");
        assertTrue(budget.units() >= 6000, "the parts are counted in the engine's budget");
        writer.flushAll(world);
        assertEquals(BlockKind.ASH, world.kind(2, 65, 2));
    }

    @Test
    void theEngineRunsAfterTheLavaAndBeforeTheHeatField() throws Exception {
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, me.alex4386.typhon.core.settings.WorldProfile.NONE);
        try (WorldRuntime runtime = WorldRuntime.open(new TestWorld(), "w", global, me.alex4386.typhon.core.store.StoreIo.inline((level, message) -> {}))) {
            List<String> order = new ArrayList<>();
            for (Engine e : runtime.engines.engines()) order.add(e.id());
            int products = order.indexOf("products");
            assertTrue(products > 0, order.toString());
            assertEquals("lava", order.get(products - 1));
            assertEquals("heat", order.get(products + 1));
        }
    }
}
