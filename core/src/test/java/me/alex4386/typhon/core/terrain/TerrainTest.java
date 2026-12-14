package me.alex4386.typhon.core.terrain;

import me.alex4386.typhon.core.StateHash;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainTest {
    /** Heights the tests set: floor Y per column. */
    static final class Ground {
        final Map<Long, Integer> floors = new HashMap<>();
        IntBinaryOperator shape;

        Ground(IntBinaryOperator shape) {
            this.shape = shape;
        }

        int floor(int x, int z) {
            Integer f = floors.get(Keys.column(x, z));
            return f != null ? f : shape.applyAsInt(x, z);
        }
    }

    static Terrain terrain(Ground ground) {
        Terrain t = new Terrain(new SurfaceModel(null));
        t.sources(ground::floor, (x, z) -> HostWorld.UNKNOWN, (x, z) -> 0);
        return t;
    }

    /** Runs the engine until nothing is waiting; returns the steps taken. */
    static int settle(Terrain t, java.util.function.Supplier<StepBudget> budgets) {
        int steps = 0;
        while (!t.settled()) {
            t.step(0, budgets.get());
            assertTrue(++steps < 1_000_000, "the terrain never settles");
        }
        return steps;
    }

    static int settle(Terrain t) {
        return settle(t, StepBudget::unlimited);
    }

    /** Sets a floor, as the world reads would tell it. */
    static void set(Terrain t, Ground g, int x, int z, int floorY) {
        g.floors.put(Keys.column(x, z), floorY);
        t.floor(x, z, floorY);
    }

    // ---- analytic shapes ----

    @Test
    void slopeAspectAndDirectionsOfAPlane() {
        // y = 2x + 3z: Horn's differences are exact on a plane
        Terrain t = terrain(new Ground((x, z) -> 2 * x + 3 * z + 500));
        t.require(0, 0, 63, 63);
        settle(t);
        for (int z = 1; z < 63; z += 7) {
            for (int x = 1; x < 63; x += 5) {
                assertEquals(Math.sqrt(13), t.slope(x, z), 1e-6);
                assertEquals(TerrainMath.wrap(Math.atan2(-3, -2)), TerrainMath.wrap(t.aspect(x, z)), 1e-6);
                // the steepest drop to a neighbour: the diagonal towards −x, −z (5/√2 against 3 and 2)
                assertEquals(TerrainMath.direction(-1, -1), t.d8(x, z));
                // D-infinity takes the gradient itself where it falls inside a facet
                assertEquals(TerrainMath.wrap(Math.atan2(-3, -2)), t.dinf(x, z), 1e-6);
            }
        }
        double[] g = new double[2];
        assertTrue(t.gradient(30, 30, 8, g));
        assertEquals(2, g[0], 1e-9);
        assertEquals(3, g[1], 1e-9);
        double s = Math.sqrt(13);
        assertEquals(s / Math.sqrt(1 + s * s), t.sinSlope(30, 30, 8), 1e-9);
    }

    @Test
    void onAConeEverythingPointsOutward() {
        int c = 96;
        Terrain t = terrain(new Ground((x, z) -> (int) Math.round(300 - 2 * Math.hypot(x - c, z - c))));
        t.require(64, 64, 127, 127);
        settle(t);
        for (int z = 66; z < 126; z += 3) {
            for (int x = 66; x < 126; x += 3) {
                double r = Math.hypot(x - c, z - c);
                if (r < 6) continue;
                double out = Math.atan2(z - c, x - c);
                int d = t.d8(x, z);
                assertTrue(d >= 0, "no receiver at " + x + ", " + z);
                assertTrue(angleBetween(TerrainMath.angle(d), out) < Math.PI / 2, "D8 at " + x + ", " + z);
                assertTrue(angleBetween(t.dinf(x, z), out) < Math.PI / 4, "D-infinity at " + x + ", " + z);
                assertTrue(angleBetween(t.aspect(x, z), out) < 0.2, "aspect at " + x + ", " + z);
                assertEquals(2, t.slope(x, z), 0.3, "slope at " + x + ", " + z);
                assertFalse(t.depression(x, z));
            }
        }
        // the steepest descent from the summit, eight blocks out: what the forecast pours lava down
        double sin = t.sinDescent(c, c, 8);
        assertEquals(2 / Math.sqrt(5), sin, 0.02);
    }

    private static double angleBetween(double a, double b) {
        double d = Math.abs(TerrainMath.wrap(a) - TerrainMath.wrap(b));
        return Math.min(d, 2 * Math.PI - d);
    }

    @Test
    void accumulationOfAValleyIsItsUpslopeArea() {
        // a V valley along x = 32 falling towards z = 0, where it leaves the tile
        Terrain t = terrain(new Ground((x, z) -> 2 * Math.abs(x - 32) + z + 100));
        t.require(0, 0, 63, 63);
        settle(t);
        for (int z = 0; z < 64; z++) {
            int upslope = 0;
            for (int zz = 0; zz < 64; zz++) for (int xx = 0; xx < 64; xx++) if (zz - Math.abs(xx - 32) >= z) upslope++;
            if (z == 0) upslope = 64 * 64; // the mouth: the edge row drains along itself into it
            assertEquals(upslope, t.area(32, z), "area at z " + z);
        }
        assertEquals(TerrainTile.OUTLET, t.d8(32, 0));
        long mouth = Keys.column(32, 0);
        for (int z = 0; z < 64; z += 9) for (int x = 0; x < 64; x += 9) assertEquals(mouth, t.basin(x, z));
    }

    @Test
    void aPitIsFilledToItsLowestRimAndSpillsThere() {
        int cx = 32, cz = 32;
        Ground g = new Ground((x, z) -> {
            double r = Math.hypot(x - cx, z - cz);
            if (r < 6) return 90;
            if (r < 8.5) return x - cx >= 5 && z == cz ? 105 : 110; // a notch on the +x side
            return 100 - (int) (r / 8);
        });
        Terrain t = terrain(g);
        t.require(0, 0, 63, 63);
        settle(t);
        assertTrue(t.depression(cx, cz));
        assertEquals(106, t.filledY(cx, cz)); // the notch's floor is 105: its top 106
        assertEquals(106, t.filledY(cx + 3, cz - 2));
        long spill = t.spill(cx, cz);
        assertEquals(cz, Keys.columnZ(spill));
        assertEquals(106, t.heldY(Keys.columnX(spill), cz));
        assertTrue(Keys.columnX(spill) > cx + 4);
        assertEquals(TerrainView.NONE, t.spill(2, 2));
        // the pit drains with the ground past the notch
        assertEquals(t.basin(Keys.columnX(spill), cz), t.basin(cx, cz));
    }

    // ---- incremental against full ----

    /** Rough ground with pits, flats and ridges, from the shared hash. */
    static int rough(int x, int z) {
        double base = 120 + 12 * Math.sin(x / 23.0) * Math.cos(z / 17.0) - 0.05 * x;
        double bumps = 6 * StateHash.unit(42, x >> 2, z >> 2, 1) + 2 * StateHash.unit(42, x, z, 2);
        return (int) Math.floor(base + bumps) / 2 * 2; // even heights: plenty of flats
    }

    @Test
    void anIncrementalUpdateEqualsAFullRecompute() {
        Ground g = new Ground(TerrainTest::rough);
        Terrain live = terrain(g);
        // tiles added one at a time, each a round of its own
        live.require(0, 0, 63, 63);
        settle(live);
        live.require(64, 0, 127, 63);
        settle(live);
        live.require(0, 64, 191, 127);
        settle(live);
        assertSameAsReference(live, g);

        // changes: a dam across a valley, a cut through a ridge, a pit, single columns up and down
        for (int x = 40; x < 90; x++) set(live, g, x, 60, 160);
        settle(live);
        assertSameAsReference(live, g);
        for (int z = 0; z < 128; z++) set(live, g, 100, z, 60);
        for (int i = 0; i < 40; i++) set(live, g, 20 + i, 90, g.floor(20 + i, 90) - 30);
        set(live, g, 150, 100, 40);
        set(live, g, 63, 63, 400);
        set(live, g, 64, 64, 10);
        settle(live);
        assertSameAsReference(live, g);
        // and the dam taken away again
        for (int x = 40; x < 90; x++) g.floors.remove(Keys.column(x, 60));
        for (int x = 40; x < 90; x++) live.floor(x, 60, g.floor(x, 60));
        settle(live);
        assertSameAsReference(live, g);

        // built at once from the final ground: bit for bit the same tiles
        Terrain fresh = terrain(g);
        fresh.require(0, 0, 127, 63);
        fresh.require(0, 64, 191, 127);
        settle(fresh);
        assertEquals(fresh.tiles.keySet(), live.tiles.keySet());
        for (Map.Entry<Long, TerrainTile> e : fresh.tiles.entrySet()) assertSameTile(e.getValue(), live.tiles.get(e.getKey()));
    }

    @Test
    void aSmallBudgetGivesTheSameModelAndNeverOverruns() {
        Ground g = new Ground(TerrainTest::rough);
        Terrain whole = terrain(g), pieces = terrain(g), again = terrain(g);
        for (Terrain t : new Terrain[] {whole, pieces, again}) t.require(0, 0, 127, 127);
        settle(whole);
        long[] most = new long[1];
        StepBudget[] last = new StepBudget[1];
        int steps = settle(pieces, () -> {
            if (last[0] != null) most[0] = Math.max(most[0], last[0].units());
            return last[0] = StepBudget.ofUnits(500);
        });
        int stepsAgain = settle(again, () -> StepBudget.ofUnits(500));
        assertEquals(steps, stepsAgain, "a budget of units comes out the same on every run");
        assertTrue(steps > 100, "the work was split: " + steps);
        // a unit budget is spent by the call that crosses it: at most a generator call and a cell over
        assertTrue(most[0] <= 500 + Terrain.GENERATOR_UNITS + 3, "a step took " + most[0] + " units");
        for (Map.Entry<Long, TerrainTile> e : whole.tiles.entrySet()) {
            assertSameTile(e.getValue(), pieces.tiles.get(e.getKey()));
            assertSameTile(e.getValue(), again.tiles.get(e.getKey()));
        }
        // a change worked in over many small steps equals one worked in at once
        for (int x = 10; x < 120; x++) {
            set(whole, g, x, 70, 170);
            pieces.floor(x, 70, 170);
        }
        settle(whole);
        settle(pieces, () -> StepBudget.ofUnits(200));
        for (Map.Entry<Long, TerrainTile> e : whole.tiles.entrySet()) assertSameTile(e.getValue(), pieces.tiles.get(e.getKey()));
    }

    @Test
    void aSnapshotDoesNotChangeWithTheModel() {
        Ground g = new Ground(TerrainTest::rough);
        Terrain t = terrain(g);
        t.require(0, 0, 63, 63);
        settle(t);
        TerrainView before = t.snapshot();
        double filled = before.filledY(30, 30);
        int area = before.area(30, 0);
        long basin = before.basin(30, 30);
        for (int x = 0; x < 64; x++) set(t, g, x, 20, 300);
        // half way through the round the snapshot and the live model still agree
        t.step(0, StepBudget.ofUnits(300));
        assertFalse(t.settled());
        assertEquals(filled, t.filledY(30, 30));
        settle(t);
        assertEquals(filled, before.filledY(30, 30));
        assertEquals(area, before.area(30, 0));
        assertEquals(basin, before.basin(30, 30));
        assertEquals(301, t.heldY(5, 20));
        assertNotEquals(301, before.heldY(5, 20));
    }

    @Test
    void theGeneratorStandsInWhereNobodyObserved() {
        SurfaceModel surface = new SurfaceModel(null);
        Terrain t = new Terrain(surface);
        surface.listen(t);
        t.sources((x, z) -> HostWorld.UNKNOWN, (x, z) -> 70 + (x >> 2), (x, z) -> 63);
        t.require(0, 0, 63, 63);
        settle(t);
        assertEquals(TerrainTile.GENERATOR, t.source(10, 10));
        // interpolated between cell centres at 4k + 2: column 10 is the centre of cell 2
        assertEquals(70 + 2 + 1, t.heldY(10, 10));
        assertEquals((73 + 74) / 2.0, t.heldY(12, 10), 1e-6);
        assertTrue(t.generatorCalls > 0);
        long calls = t.generatorCalls;
        // an observation replaces it: the cell's own columns are worked out again
        surface.observe(10, 10, 90, false);
        settle(t);
        assertEquals(TerrainTile.OBSERVED, t.source(10, 10));
        assertEquals(91, t.heldY(10, 10));
        assertEquals(calls, t.generatorCalls, "a generator height is asked once");
        // a floor read exactly wins over both
        t.floor(10, 10, 95);
        settle(t);
        assertEquals(TerrainTile.EXACT, t.source(10, 10));
        assertEquals(96, t.heldY(10, 10));
        surface.observe(10, 10, 80, false);
        settle(t);
        assertEquals(96, t.heldY(10, 10), "an exact floor stays until the column is seen again");
        // without the generator: the surface model's estimate, which slopes do not trust
        Terrain blind = new Terrain(new SurfaceModel(null));
        assertTrue(Double.isNaN(blind.knownY(5, 5)));
        assertTrue(Double.isNaN(blind.sinDescent(5, 5, 8)));
    }

    // ---- the reference: the same definitions computed in full, globally ----

    static void assertSameAsReference(Terrain t, Ground g) {
        Map<Long, TerrainTile> tiles = t.tiles;
        List<Long> cells = new ArrayList<>();
        for (TerrainTile tile : tiles.values())
            for (int i = 0; i < TerrainTile.CELLS; i++)
                cells.add(Keys.column(tile.tx << TerrainTile.SHIFT | i & 63, tile.tz << TerrainTile.SHIFT | i >> TerrainTile.SHIFT));
        cells.sort(Comparator.naturalOrder());
        Map<Long, Float> y = new HashMap<>();
        for (long k : cells) y.put(k, (float) g.floor(Keys.columnX(k), Keys.columnZ(k)) + 1);
        // minimax fill from the edge (Dijkstra)
        Map<Long, Float> f = new HashMap<>();
        java.util.PriorityQueue<long[]> q = new java.util.PriorityQueue<>(Comparator.comparingDouble((long[] a) -> Float.intBitsToFloat((int) a[1])));
        for (long k : cells) {
            if (edge(y, k)) {
                f.put(k, y.get(k));
                q.add(new long[] {k, Float.floatToIntBits(y.get(k))});
            }
        }
        while (!q.isEmpty()) {
            long[] top = q.poll();
            float v = Float.intBitsToFloat((int) top[1]);
            if (f.get(top[0]) != v) continue;
            for (int d = 0; d < 8; d++) {
                long n = Keys.column(Keys.columnX(top[0]) + TerrainMath.DX[d], Keys.columnZ(top[0]) + TerrainMath.DZ[d]);
                if (!y.containsKey(n)) continue;
                float c = Math.max(y.get(n), v);
                Float old = f.get(n);
                if (old == null || c < old) {
                    f.put(n, c);
                    q.add(new long[] {n, Float.floatToIntBits(c)});
                }
            }
        }
        // flats: steps to a way out, breadth first over the same filled height
        Map<Long, Integer> flat = new HashMap<>();
        java.util.ArrayDeque<Long> bfs = new java.util.ArrayDeque<>();
        for (long k : cells) {
            boolean out = edge(y, k);
            for (int d = 0; d < 8 && !out; d++) {
                Float n = f.get(Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d]));
                out = n != null && n < f.get(k);
            }
            if (out) {
                flat.put(k, 0);
                bfs.add(k);
            }
        }
        while (!bfs.isEmpty()) {
            long k = bfs.poll();
            for (int d = 0; d < 8; d++) {
                long n = Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d]);
                if (!f.containsKey(n) || flat.containsKey(n) || !f.get(n).equals(f.get(k))) continue;
                flat.put(n, flat.get(k) + 1);
                bfs.add(n);
            }
        }
        // receivers, then area from the top down and basins from the outlets up
        Map<Long, Integer> d8 = new HashMap<>();
        float[] fn = new float[8];
        int[] flatN = new int[8];
        boolean[] held = new boolean[8];
        for (long k : cells) {
            for (int d = 0; d < 8; d++) {
                long n = Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d]);
                held[d] = f.containsKey(n);
                if (held[d]) {
                    fn[d] = f.get(n);
                    flatN[d] = flat.get(n);
                }
            }
            d8.put(k, (int) TerrainMath.d8(f.get(k), flat.get(k), fn, flatN, held));
        }
        List<Long> down = new ArrayList<>(cells);
        down.sort(Comparator.comparing((Long k) -> f.get(k)).thenComparing(k -> flat.get(k)).reversed());
        Map<Long, Integer> area = new HashMap<>();
        for (long k : down) area.merge(k, 1, Integer::sum);
        for (long k : down) {
            int d = d8.get(k);
            if (d >= 0) area.merge(Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d]), area.get(k), Integer::sum);
        }
        Map<Long, Long> basin = new HashMap<>();
        for (int i = down.size() - 1; i >= 0; i--) {
            long k = down.get(i);
            int d = d8.get(k);
            basin.put(k, d < 0 ? k : basin.get(Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d])));
        }
        for (long k : cells) {
            int x = Keys.columnX(k), z = Keys.columnZ(k);
            String at = " at " + x + ", " + z;
            assertEquals(y.get(k), (float) t.heldY(x, z), "height" + at);
            assertEquals(f.get(k), (float) t.filledY(x, z), "filled" + at);
            assertEquals(flat.get(k), t.tile(x, z).flat(TerrainTile.index(x, z)), "flat" + at);
            assertEquals(d8.get(k), t.d8(x, z), "D8" + at);
            assertEquals(area.get(k), t.area(x, z), "area" + at);
            assertEquals(basin.get(k), t.basin(x, z), "basin" + at);
        }
    }

    private static boolean edge(Map<Long, Float> y, long k) {
        for (int d = 0; d < 8; d++)
            if (!y.containsKey(Keys.column(Keys.columnX(k) + TerrainMath.DX[d], Keys.columnZ(k) + TerrainMath.DZ[d]))) return true;
        return false;
    }

    static void assertSameTile(TerrainTile a, TerrainTile b) {
        String at = " in tile " + a.tx + ", " + a.tz;
        assertTrue(Arrays.equals(a.y, b.y), "heights" + at);
        assertTrue(Arrays.equals(a.source, b.source), "sources" + at);
        assertTrue(Arrays.equals(a.filled, b.filled), "filled" + at);
        assertTrue(Arrays.equals(a.flat, b.flat), "flats" + at);
        assertTrue(Arrays.equals(a.d8, b.d8), "D8" + at);
        assertTrue(Arrays.equals(a.dinf, b.dinf), "D-infinity" + at);
        assertTrue(Arrays.equals(a.slope, b.slope), "slopes" + at);
        assertTrue(Arrays.equals(a.aspect, b.aspect), "aspects" + at);
        assertTrue(Arrays.equals(a.area, b.area), "areas" + at);
        assertTrue(Arrays.equals(a.basin, b.basin), "basins" + at);
    }
}
