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
        public void inputs(long uid, int x, int z, double groundM, double reliefM, int from, int to, FlankStability.ColumnInputs out) {
            out.uniform(from, to, 433e3, TAN); // λ 0.125 over 300 m: c = 0.125 γ H tan φ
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

    /**
     * The cone of {@link Cone}, its rock altered through and its water table raised to the ground when {@link #weak}: Reid et
     * al. 2001's highly altered class taken from the fresh value as {@code FlankInputs} does (c × 0.6, tan φ × 0.634, unit
     * weight × 0.875), saturated to the surface.
     */
    static final class Weakened implements FlankStability.World {
        final Cone cone = new Cone();
        boolean weak;

        @Override
        public FlankStability.Volcano volcano(long uid) {
            return cone.volcano(uid);
        }

        @Override
        public double surfaceY(int x, int z) {
            return cone.surfaceY(x, z);
        }

        @Override
        public void inputs(long uid, int x, int z, double groundM, double reliefM, int from, int to, FlankStability.ColumnInputs out) {
            if (!weak) {
                cone.inputs(uid, x, z, groundM, reliefM, from, to, out);
                return;
            }
            out.uniform(from, to, 433e3 * 0.6, TAN * 0.634);
            out.unitWeight = 20e3 * 0.875;
            out.piezometricM = out.tableM = groundM;
        }
    }

    /** Steps until nothing waits, runs or is to be applied, running the workers' tasks as they come. */
    static void settle(FlankStability fs, Solvers solvers, ApplyQueue applies, Held workers) {
        long[] most = {0};
        for (int t = 0; t < 1_000_000; t++) {
            tick(fs, solvers, applies, 10_000, most);
            if (!workers.tasks.isEmpty()) workers.runAll();
            else if (solvers.inFlight() == 0 && applies.isEmpty() && !fs.busy(1)) return;
        }
        throw new AssertionError("the flank search did not settle");
    }

    /** Products P22e: a surface pushed below 1 by alteration and water is told once, as a failure; the flanks come least stable first. */
    @Test
    void alterationAndWaterBelowOneTellOneFailureAndTheFlanksComeLeastStableFirst() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        ApplyQueue applies = new ApplyQueue();
        Weakened world = new Weakened();
        FlankStability fs = new FlankStability(solvers, world);
        java.util.List<FlankFailure> told = new java.util.ArrayList<>();
        fs.events(told::add);
        fs.request(1);
        settle(fs, solvers, applies, workers);
        FlankStability.Map map = fs.map(1);
        double intact = map.result.global.f();
        assertTrue(intact > 1, "the intact cone stands: F " + intact);
        assertTrue(told.isEmpty());
        // each flank's least stable surface, least stable first, the first the critical surface
        java.util.List<me.alex4386.typhon.core.plumbing.Forecast.Flank> flanks = fs.flanks(1);
        assertEquals(FlankSearch.SECTORS, flanks.size(), "every flank of a cone has a surface");
        for (int k = 1; k < flanks.size(); k++) assertTrue(flanks.get(k - 1).factorOfSafety() <= flanks.get(k).factorOfSafety(), flanks.toString());
        assertEquals(intact, flanks.getFirst().factorOfSafety(), 0);
        assertTrue(flanks.getFirst().place().endsWith(" flank") && flanks.getFirst().volumeM3() > 0, flanks.getFirst().toString());
        // the inspect tool's lookup: the column's lowest F and its volume, from the search that covers it
        assertEquals(map.minF(30, 0), fs.lowestAt(30, 0).minF(30, 0), 0);
        assertTrue(fs.lowestAt(30, 0).volumeM3(30, 0) > 0);
        assertEquals(null, fs.lowestAt(100_000, 0), "no search covers a column far away");

        // altered through and saturated to the ground: searched again where the rock changed
        world.weak = true;
        int edge = map.originX + map.n * map.cellBlocks;
        fs.groundChanged(map.originX, map.originZ, edge, map.originZ + map.n * map.cellBlocks);
        settle(fs, solvers, applies, workers);
        double weak = fs.map(1).result.global.f();
        System.out.printf("cone 300 m: intact F %.3f, altered and saturated F %.3f, %d failure(s)%n", intact, weak, told.size());
        assertTrue(weak < 1, "altered and saturated, the cone fails: F " + weak);
        assertEquals(1, told.size(), "one failure told");
        FlankFailure f = told.getFirst();
        assertEquals(1, f.uid());
        assertEquals(weak, f.factorOfSafety(), 0);
        assertTrue(f.volumeM3() > 0 && f.columns() >= FlankSearch.MIN_COLUMNS && f.radius() > 0, f.toString());
        assertEquals(fs.flanks(1).getFirst().place(), f.flank());
        // the mass's centre lies on the cone, and the ground is as it was: the stage writes no blocks
        assertTrue(Math.hypot(f.blockX(), f.blockZ()) < 60, "the mass is on the cone: " + f.blockX() + " " + f.blockZ());
        assertEquals(BASE_Y + HEIGHT_BLOCKS - Math.hypot(30.5, 0.5) * TAN, world.surfaceY(30, 0), 1e-9);

        // searched again while it still fails: no second failure
        fs.waterChanged(map.originX, map.originZ, edge, map.originZ + map.n * map.cellBlocks);
        fs.groundChanged(map.originX, map.originZ, edge, map.originZ + map.n * map.cellBlocks);
        fs.request(1);
        settle(fs, solvers, applies, workers);
        assertTrue(fs.map(1).result.global.f() < 1);
        assertEquals(1, told.size(), "a failure is told once while it stands");
        assertEquals(1, fs.failures);

        // back above 1, then below again: told again
        world.weak = false;
        fs.request(1);
        settle(fs, solvers, applies, workers);
        assertTrue(fs.map(1).result.global.f() > 1);
        world.weak = true;
        fs.request(1);
        settle(fs, solvers, applies, workers);
        assertEquals(2, told.size(), "a new failure once the flank stood again");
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
