package me.alex4386.typhon.core.products.flank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;

/** The flank searches of a world (products plan P22b): the snapshot in budgeted pieces, one search per volcano, merged requests. */
class FlankStabilityTest {
    /** 10 m blocks, datum at Y 0. */
    static final GeoScale SCALE = new GeoScale(10, 10, 0, 1);
    /** A cone 300 m high (30 blocks) at 30° on flat ground at Y 10, its vent at the origin: base radius 52 blocks. */
    static final double HEIGHT_BLOCKS = 30, BASE_Y = 10, TAN = Math.tan(Math.toRadians(30));

    static final class Cone implements FlankStability.World {
        int columnsRead;

        @Override
        public FlankStability.Volcano volcano(long uid) {
            return uid == 1 ? new FlankStability.Volcano(0, 0, SCALE) : null;
        }

        @Override
        public double surfaceY(int x, int z) {
            columnsRead++;
            return BASE_Y + Math.max(0, HEIGHT_BLOCKS - Math.hypot(x + 0.5, z + 0.5) * TAN);
        }

        @Override
        public void inputs(long uid, int x, int z, double groundM, double reliefM, FlankStability.ColumnInputs out) {
            out.cohesionPa = 433e3; // λ 0.125 over 300 m: c = 0.125 γ H tan φ
            out.tanPhi = TAN;
            out.unitWeight = 20e3;
        }
    }

    /** Runs what is handed to it only when asked. */
    static final class Held implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        void runAll() {
            while (!tasks.isEmpty()) tasks.poll().run();
        }
    }

    /** Steps the world's side of the search, under a budget of units per tick, until nothing is left to do or to run. */
    static int tick(FlankStability fs, Solvers solvers, ApplyQueue applies, long units, long[] mostUnits) {
        StepBudget b = StepBudget.ofUnits(units);
        fs.step(b);
        solvers.step(b, applies);
        applies.drain(b);
        mostUnits[0] = Math.max(mostUnits[0], b.units());
        return solvers.inFlight();
    }

    @Test
    void aSearchIsCopiedInPiecesRunOffTheTickAndApplied() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        ApplyQueue applies = new ApplyQueue();
        Cone world = new Cone();
        FlankStability fs = new FlankStability(solvers, world);
        fs.request(1);
        assertTrue(fs.busy(1));
        long[] most = {0};
        int ticks = 0;
        while (workers.tasks.isEmpty() && ticks < 100_000) {
            tick(fs, solvers, applies, 200, most);
            ticks++;
        }
        assertFalse(workers.tasks.isEmpty(), "the snapshot finished and the search was handed to a worker");
        assertTrue(ticks > 10, "the snapshot took " + ticks + " ticks of pieces");
        assertTrue(most[0] <= 202, "a tick's units " + most[0]);
        assertEquals(null, fs.map(1), "nothing applied while the worker has not run");
        workers.runAll();
        tick(fs, solvers, applies, 200, most);
        FlankStability.Map map = fs.map(1);
        assertNotNull(map);
        // the base is where the ground has come within a tenth of the drop of the plain: 27 of the 30 blocks down
        assertEquals(27 / TAN, map.footprintBlocks, 2, "footprint");
        assertEquals(300, map.reliefM, 10, "relief");
        assertNotNull(map.result);
        assertNotNull(map.result.global);
        double f = map.result.global.f();
        System.out.printf("cone 300 m: F %.3f on %d columns of %d blocks, footprint %d blocks, search %.2f s%n", f, map.n, map.cellBlocks,
                map.footprintBlocks, map.result.nanos / 1e9);
        // λ 0.125 at 30°: Baker & Leshchinsky's 2.329 on a 1000 m cone; the same λ and slope give the same F at any height
        assertEquals(2.329, f, 2.329 * 0.05);
        double onFlank = map.minF(30, 0);
        assertTrue(onFlank >= f && onFlank < 10, "a flank column's F " + onFlank);
        assertFalse(fs.busy(1));
    }

    @Test
    void aRequestDuringASearchIsMergedAndThenServed() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        ApplyQueue applies = new ApplyQueue();
        FlankStability fs = new FlankStability(solvers, new Cone());
        long[] most = {0};
        fs.request(1);
        fs.request(1);
        assertEquals(1, fs.merged, "two requests before a start are one");
        while (workers.tasks.isEmpty()) tick(fs, solvers, applies, 10_000, most);
        assertEquals(1, fs.started);
        fs.request(1);
        fs.request(1);
        assertEquals(3, fs.merged, "requests while it runs wait as one");
        for (int t = 0; t < 10; t++) tick(fs, solvers, applies, 10_000, most);
        assertEquals(1, fs.started, "no second search while the first runs");
        workers.runAll();
        while (fs.applied < 1) tick(fs, solvers, applies, 10_000, most);
        while (workers.tasks.isEmpty()) tick(fs, solvers, applies, 10_000, most);
        assertEquals(2, fs.started, "the merged request is served");
        workers.runAll();
        while (solvers.inFlight() > 0 || !applies.isEmpty()) tick(fs, solvers, applies, 10_000, most);
        assertEquals(2, fs.applied);
        assertEquals(0, solvers.failures);
        assertFalse(fs.busy(1));
    }

    @Test
    void aVolcanoGoneIsNotSearched() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        FlankStability fs = new FlankStability(solvers, new Cone());
        fs.request(7);
        fs.step(StepBudget.unlimited());
        assertEquals(1, fs.gone);
        assertEquals(0, fs.started);
        assertEquals(0, solvers.inFlight());
    }
}
