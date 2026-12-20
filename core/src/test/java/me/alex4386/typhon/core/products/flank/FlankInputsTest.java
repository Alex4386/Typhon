package me.alex4386.typhon.core.products.flank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.Deformation;
import me.alex4386.typhon.core.plumbing.DeformationWriter;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * The world's inputs to the flank search and searching again on change (products plan P22c): rock, alteration (Reid,
 * Sisson &amp; Brien 2001), failed ground (Reid et al. 2010), water, uplift, and the marks that make a search run again.
 */
class FlankInputsTest {
    /** 10 m blocks, datum at Y 0. */
    static final GeoScale SCALE = new GeoScale(10, 10, 0, 1);
    /** An edifice 500 m high on a plain at Y 0: 40° down to 200 m, then 10° to the plain (a concave stratovolcano). */
    static final double TOP = 500, KNEE = 200, STEEP = Math.tan(Math.toRadians(40)), GENTLE = Math.tan(Math.toRadians(10));
    static final double KNEE_R = (TOP - KNEE) / STEEP;
    static final double RESIDUAL = 0.5;

    /** Ground height (m) at a horizontal distance (m) from the vent. */
    static double edifice(double r) {
        return r < KNEE_R ? TOP - r * STEEP : Math.max(0, KNEE - (r - KNEE_R) * GENTLE);
    }

    /** A test world: the edifice of tuff, with what the tests put in it. */
    static class World implements FlankStability.World, FlankInputs.Ground {
        final FlankInputs reader = new FlankInputs();
        BlockKind kind = BlockKind.TUFF;
        /** Alteration in a block box, at every depth. */
        int ax0, ax1, az0, az1;
        double altered;
        /** A flat water table (m); NaN for none. */
        double tableM = Double.NaN;
        /** A failed sheet: the lower surface of a sphere (m) under the columns within its reach. */
        double sheetX = Double.NaN, sheetZ, sheetY, sheetR;
        /** The ground's deformation, if any. */
        DeformationWriter written;
        final double[] wanted = new double[3];

        @Override
        public FlankStability.Volcano volcano(long uid) {
            return uid == 1 ? new FlankStability.Volcano(0, 0, SCALE) : null;
        }

        @Override
        public long[] volcanoes() {
            return new long[] {1};
        }

        @Override
        public double surfaceY(int x, int z) {
            return SCALE.yAtElevation(edifice(Math.hypot(x + 0.5, z + 0.5) * SCALE.metresPerBlock()));
        }

        @Override
        public double upliftNotWrittenM(int x, int z) {
            if (written == null) return 0;
            written.wanted(x, z, wanted);
            return wanted[2];
        }

        @Override
        public double waterTableM(int x, int z) {
            return tableM;
        }

        @Override
        public void inputs(long uid, int x, int z, double groundM, double reliefM, int from, int to, FlankStability.ColumnInputs out) {
            reader.column(this, x, z, groundM, reliefM, RESIDUAL, from, to, out);
        }

        @Override
        public BlockKind kind(int x, double elevationM, int z) {
            return kind;
        }

        @Override
        public double magmaShare(int x, double elevationM, int z) {
            return 0;
        }

        @Override
        public double alteration(int x, int z, double elevationM) {
            return x >= ax0 && x <= ax1 && z >= az0 && z <= az1 ? altered : 0;
        }

        @Override
        public void failed(int x, int z, java.util.function.DoubleConsumer elevationM) {
            if (Double.isNaN(sheetX)) return;
            double mpb = SCALE.metresPerBlock(), dx = (x + 0.5) * mpb - sheetX, dz = (z + 0.5) * mpb - sheetZ, h2 = sheetR * sheetR - dx * dx - dz * dz;
            if (!(h2 > 0)) return;
            double e = sheetY - Math.sqrt(h2), g = edifice(Math.hypot(x + 0.5, z + 0.5) * mpb);
            if (e < g - mpb) elevationM.accept(e);
        }

        @Override
        public double tableM(int x, int z) {
            return tableM;
        }

        @Override
        public double temperatureC(int x, double elevationM, int z) {
            return 15;
        }
    }

    /** Reads the world as a snapshot does and searches it whole. */
    static FlankSearch.Result search(World world) {
        FlankSnapshot s = new FlankSnapshot(1, 0, 0, SCALE, world);
        while (!s.step(StepBudget.unlimited())) {}
        FlankColumns g = s.columns();
        g.cornersFromGround();
        double r = s.footprintBlocks * SCALE.metresPerBlock();
        return new FlankSearch().search(g, 0.5 * SCALE.metresPerBlock(), 0.5 * SCALE.metresPerBlock(), Math.PI * r * r, s.seeds());
    }

    // ---- one column ----

    /** A column of tuff, read in full: the Hoek–Brown slope strength at every level, the unit weight, no water. */
    static FlankStability.ColumnInputs column(World w, int x, int z, double groundM) {
        FlankStability.ColumnInputs in = new FlankStability.ColumnInputs();
        double[] layout = FlankInputs.layout(TOP, SCALE.metresPerBlock());
        in.reset((int) layout[0], layout[1]);
        w.reader.column(w, x, z, groundM, TOP, RESIDUAL, in);
        return in;
    }

    @Test
    void alterationTakesReidsClassesFromTheFreshValue() {
        World w = new World();
        double[] fresh = RockTable.slopeStrength(BlockKind.TUFF, TOP);
        FlankStability.ColumnInputs in = column(w, 0, 0, 300);
        assertEquals(fresh[0], in.cohesion[3], fresh[0] * 1e-6);
        assertEquals(Math.tan(fresh[1]), in.tanPhi[3], 1e-6);
        assertEquals(RockTable.density(BlockKind.TUFF) * 9.80665, in.unitWeight, 1e-6);
        assertTrue(Double.isNaN(in.piezometricM));
        w.ax0 = w.az0 = -5;
        w.ax1 = w.az1 = 5;
        w.altered = 1;
        FlankStability.ColumnInputs a = column(w, 0, 0, 300);
        assertEquals(0.6, a.cohesion[3] / in.cohesion[3], 1e-6, "300 over 500 kPa");
        assertEquals(Math.tan(Math.toRadians(28)) / Math.tan(Math.toRadians(40)), a.tanPhi[3] / in.tanPhi[3], 1e-6);
        assertEquals(21.0 / 24, a.unitWeight / in.unitWeight, 1e-9);
        // half way is Reid's lightly altered class: 35° and 400 kPa from 40° and 500 kPa
        w.altered = 0.5;
        double tan = Math.tan(Math.toRadians(40)) * (1 - 0.5 * (1 - FlankInputs.ALTERED_TAN_SHARE));
        assertEquals(35, Math.toDegrees(Math.atan(tan)), 0.6);
        assertEquals(400e3, 500e3 * (1 - 0.5 * (1 - FlankInputs.ALTERED_COHESION_SHARE)), 1e-6);
    }

    @Test
    void failedGroundTakesResidualStrengthInItsBandOnly() {
        World w = new World();
        // a sheet 105 m under a column whose ground is at 300 m
        w.sheetX = 5;
        w.sheetZ = 5;
        w.sheetR = 1000;
        w.sheetY = 300 - 105 + 1000;
        FlankStability.ColumnInputs in = column(w, 0, 0, 300);
        int k = (int) Math.floor(105 / in.levelM);
        assertEquals(0, in.cohesion[k]);
        assertEquals(RESIDUAL, in.tanPhi[k], 1e-6);
        assertTrue(in.cohesion[k - 1] > 0 && in.cohesion[k + 1] > 0, "only the band holding the failed cell");
        assertEquals(1, in.failedM.size());
    }

    @Test
    void boilingGroundAddsItsSaturationPressureOverTheHydrostatic() {
        World hot = new World() {
            @Override
            public double temperatureC(int x, double elevationM, int z) {
                return 250;
            }
        };
        hot.tableM = 290;
        FlankStability.ColumnInputs in = column(hot, 0, 0, 300);
        assertEquals(290, in.piezometricM, 1e-9);
        // 250 °C boils down to about 400 m of water: the levels above that carry an extra pressure, the deep ones none
        assertTrue(in.extraPore[0] > 0, "the top level boils: " + in.extraPore[0]);
        assertEquals(0, in.extraPore[in.levels - 1], "deep water is under its boiling point");
        World lake = new World();
        lake.tableM = 320;
        assertEquals(300, column(lake, 0, 0, 300).piezometricM, 1e-9, "a lake's water stands on the ground, not in it");
    }

    // ---- the search on the world's inputs ----

    /** Reid et al. (2001): weak rock high on steep slopes promotes collapse there; on the gentle lower flank it does little. */
    @Test
    void alterationHighOnTheSteepFlankLowersFThereAndLowOnTheGentleOneBarely() {
        World w = new World();
        FlankSearch.Result base = search(w);
        // 400 m by 400 m, through the edifice: the upper east flank, then the same on the gentle lower west flank
        w.altered = 1;
        w.ax0 = 0;
        w.ax1 = 40;
        w.az0 = -20;
        w.az1 = 20;
        FlankSearch.Result upper = search(w);
        w.ax0 = -95;
        w.ax1 = -55;
        FlankSearch.Result lower = search(w);
        double f0 = base.global.f(), fu = upper.global.f(), fl = lower.global.f();
        System.out.printf("alteration: intact F %.3f, upper east flank %.3f (sector %d), lower west flank %.3f%n", f0, fu, upper.global.sector(), fl);
        assertTrue(fu < 0.85 * f0, "altered rock high on the steep flank lowers F by more than 15 %: " + fu + " against " + f0);
        assertEquals(0, upper.global.sector(), "the critical surface moves to the altered east flank");
        assertTrue(f0 - fl < 0.25 * (f0 - fu), "the same alteration low on the gentle flank changes F much less: " + fl);
    }

    @Test
    void aRaisedWaterTableLowersF() {
        World w = new World();
        w.tableM = 50;
        FlankSearch.Result low = search(w);
        w.tableM = 350;
        FlankSearch.Result high = search(w);
        System.out.printf("water table: at 50 m F %.3f, at 350 m F %.3f%n", low.global.f(), high.global.f());
        assertTrue(high.global.f() < low.global.f() * 0.97, "a table 300 m higher lowers F");
    }

    /** Reid et al. (2010): failed, sheared ground at residual strength under a flank; the search is seeded on its sphere. */
    @Test
    void aSheetOfFailedCellsGivesASeededCriticalSurfaceThroughIt() {
        World w = new World();
        FlankSearch.Result intact = search(w);
        // a bowl under the east flank: the sphere's lower half crosses the steep flank 100 to 400 m from the vent
        w.sheetX = 250;
        w.sheetZ = 0;
        w.sheetR = 350;
        w.sheetY = 300 + 230;
        FlankSearch.Result weak = search(w);
        FlankSearch.Critical c = weak.global;
        System.out.printf("failed sheet: intact F %.3f, with it %.3f; critical sphere (%.0f, %.0f, %.0f) r %.0f, seeds searched %d%n",
                intact.global.f(), c.f(), c.cx(), c.cy(), c.cz(), c.radius(), weak.seeded);
        assertTrue(weak.seeded > 0, "the fitted sphere seeds the lattice");
        assertTrue(c.f() < 0.8 * intact.global.f(), "F through the failed sheet is lower than through intact ground");
        assertEquals(0, c.sector(), "on the east flank");
        // the critical surface runs through the sheet: under its mass's centre it lies within a level of the sheet
        double mx = c.massX(), mz = c.massY(), h2 = c.radius() * c.radius() - (mx - c.cx()) * (mx - c.cx()) - (mz - c.cy()) * (mz - c.cy());
        double sh2 = w.sheetR * w.sheetR - (mx - w.sheetX) * (mx - w.sheetX) - (mz - w.sheetZ) * (mz - w.sheetZ);
        assertTrue(h2 > 0 && sh2 > 0);
        double depthGap = Math.abs((c.cz() - Math.sqrt(h2)) - (w.sheetY - Math.sqrt(sh2)));
        double levelM = FlankInputs.layout(TOP, SCALE.metresPerBlock())[1];
        assertTrue(depthGap < 2 * levelM, "the critical surface lies " + depthGap + " m from the sheet");
    }

    @Test
    void fittedSpheresComeFromConnectedFailedCells() {
        java.util.ArrayList<FlankInputs.Failed> cells = new java.util.ArrayList<>();
        // a bowl of radius 300 m centred 400 m up, sampled on 20 m columns
        for (int i = -6; i <= 6; i++) {
            for (int j = -6; j <= 6; j++) {
                double x = i * 20, y = j * 20, e = 400 - Math.sqrt(300 * 300 - x * x - y * y);
                cells.add(new FlankInputs.Failed(i, j, x, y, e));
            }
        }
        // and a separate pair far away: too few for a sphere
        cells.add(new FlankInputs.Failed(40, 40, 800, 800, 0));
        cells.add(new FlankInputs.Failed(41, 40, 820, 800, 0));
        List<FlankSearch.Seed> seeds = FlankInputs.seeds(cells, 20, 5000);
        assertEquals(1, seeds.size());
        FlankSearch.Seed s = seeds.get(0);
        assertEquals(0, s.cx(), 1e-6);
        assertEquals(0, s.cy(), 1e-6);
        assertEquals(400, s.cz(), 1e-6);
        assertEquals(300, s.radius(), 1e-6);
        // a flat sheet has no sphere
        cells.clear();
        for (int i = 0; i < 5; i++) for (int j = 0; j < 5; j++) cells.add(new FlankInputs.Failed(i, j, i * 20, j * 20, 100));
        assertTrue(FlankInputs.seeds(cells, 20, 5000).isEmpty());
    }

    /** Reid et al. (2000, through Reid et al. 2010): intrusion steepens a flank, and its F falls by a few per cent. */
    @Test
    void upliftFromAShallowBodyOnOneFlankLowersItsF() {
        World w = new World();
        FlankSearch.Result before = search(w);
        Deformation field = new Deformation(null);
        w.written = new DeformationWriter(field, null, (x, z) -> SCALE.metresPerBlock());
        // a body 200 m under the upper east flank swelling by 6e6 m³: about 35 m of uplift over it
        field.mogi(20, 0, 200, 6e6, 0.25, SCALE.metresPerBlock());
        double peak = w.upliftNotWrittenM(20, 0);
        FlankSearch.Result after = search(w);
        double fb = east(before), fa = east(after);
        System.out.printf("uplift %.1f m: east flank F %.3f to %.3f (%.1f %%)%n", peak, fb, fa, 100 * (fa / fb - 1));
        assertTrue(fa < fb, "the steepened flank is less stable");
        assertTrue(fa > 0.85 * fb, "by a few per cent");
    }

    private static double east(FlankSearch.Result r) {
        assertTrue(r.flanks[0].length > 0);
        return r.flanks[0][0].f();
    }

    // ---- searching again on change ----

    /** Runs what is handed to it only when asked. */
    static final class Held implements java.util.concurrent.Executor {
        final java.util.ArrayDeque<Runnable> tasks = new java.util.ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        void runAll() {
            while (!tasks.isEmpty()) tasks.poll().run();
        }
    }

    static void tick(FlankStability fs, Solvers solvers, ApplyQueue applies) {
        StepBudget b = StepBudget.ofUnits(5000);
        fs.step(b);
        solvers.step(b, applies);
        applies.drain(b);
    }

    /** Ticks until nothing waits on the world's side, running the workers' searches as they come. */
    static void settle(FlankStability fs, Solvers solvers, ApplyQueue applies, Held workers) {
        for (int t = 0; t < 100_000; t++) {
            tick(fs, solvers, applies);
            workers.runAll();
            if (!fs.busy(1) && solvers.inFlight() == 0 && applies.isEmpty()) return;
        }
        throw new AssertionError("did not settle");
    }

    @Test
    void aQuietWorldSearchesNothingAndAChangeSearchesOnlyNearIt() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        ApplyQueue applies = new ApplyQueue();
        World w = new World();
        FlankStability fs = new FlankStability(solvers, w);
        // nothing asked, nothing changed: no search
        for (int t = 0; t < 1000; t++) tick(fs, solvers, applies);
        assertEquals(0, fs.started);
        // the ground near the vent changes: the volcano, never searched, is searched whole
        fs.surfaceChanged(0, 0, 3, 3);
        settle(fs, solvers, applies, workers);
        assertEquals(1, fs.started);
        FlankStability.Map whole = fs.map(1);
        assertNotNull(whole.result);
        assertFalse(whole.result.partial);
        // many quiet ticks: no search
        for (int t = 0; t < 1000; t++) tick(fs, solvers, applies);
        assertEquals(1, fs.started);
        // the water stepped but its table did not move: read again, nothing to search
        fs.waterChanged(-500, -500, 500, 500);
        settle(fs, solvers, applies, workers);
        assertEquals(1, fs.started);
        assertEquals(1, fs.quiet);
        // alteration in one corner of the footprint: only the nodes whose masses covered it run again
        w.altered = 1;
        w.ax0 = 70;
        w.ax1 = 90;
        w.az0 = 70;
        w.az1 = 90;
        fs.groundChanged(w.ax0, w.az0, w.ax1, w.az1);
        settle(fs, solvers, applies, workers);
        assertEquals(2, fs.started);
        assertEquals(1, fs.partials);
        FlankStability.Map again = fs.map(1);
        assertTrue(again.result.partial);
        System.out.printf("search again: %d of %d nodes, %.2f s against %.2f s; global F %.4f against %.4f%n", again.result.nodes,
                whole.result.nodes, again.result.nanos / 1e9, whole.result.nanos / 1e9, again.result.global.f(), whole.result.global.f());
        assertTrue(again.result.nodes * 4 < whole.result.nodes, "a corner's change runs a few of the nodes: " + again.result.nodes);
        // the map is what a whole search of the changed ground gives, away from the corner and in it
        FlankSearch.Result fresh = search(w);
        assertEquals(fresh.global.f(), again.result.global.f(), fresh.global.f() * 0.01);
        int differ = 0, valid = 0;
        for (int c = 0; c < fresh.minF.length; c++) {
            if (Float.isNaN(fresh.minF[c])) continue;
            valid++;
            if (Float.isNaN(again.result.minF[c]) || Math.abs(again.result.minF[c] - fresh.minF[c]) > 0.02 * fresh.minF[c]) differ++;
        }
        assertTrue(differ * 20 < valid, differ + " of " + valid + " columns differ from a whole search by more than 2 %");
    }

    @Test
    void aRisingWaterTableIsSearchedAgainAndLowersF() {
        Held workers = new Held();
        Solvers solvers = new Solvers(workers);
        ApplyQueue applies = new ApplyQueue();
        World w = new World();
        w.tableM = 50;
        FlankStability fs = new FlankStability(solvers, w);
        fs.request(1);
        settle(fs, solvers, applies, workers);
        double before = fs.map(1).result.global.f();
        w.tableM = 350;
        fs.waterChanged(-500, -500, 500, 500);
        settle(fs, solvers, applies, workers);
        assertEquals(1, fs.partials);
        double after = fs.map(1).result.global.f();
        System.out.printf("water searched again: F %.3f to %.3f%n", before, after);
        assertTrue(after < before * 0.97);
    }
}
