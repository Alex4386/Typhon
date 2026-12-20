package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The flank stability of a world's volcanoes (products plan P22b, P22c): for each volcano, the lowest factor of safety
 * of every column of its ground, the critical surface and the least stable surfaces of each flank, found by
 * {@link FlankSearch} off the world's thread.
 *
 * <p>A search goes through the products' {@link Solvers}: its inputs are read on the world's thread in budgeted pieces
 * ({@link FlankSnapshot}), it runs on a worker, and its result is swapped in through the apply queue. One search per
 * volcano is in flight; a request while one runs, or while one is already waiting, is merged into the waiting one and
 * served once the running search is done.
 *
 * <p>Searching again on change (P22c), with no timer. The world tells of what changed at a block column or over an
 * area: the surface, the rock under it (alteration, a failed stress cell), its water, the ground's deformation. A mark
 * inside a volcano's grid marks that grid column; the marked columns are read again ({@link FlankSnapshot}, in budgeted
 * pieces) once no search of the volcano is in flight, and only those that changed by what the search can see go into
 * an {@link FlankSearch#update}, which runs only the lattice nodes whose masses covered them. A quiet world marks
 * nothing and runs no search. A whole search is asked for again where the footprint may have grown or appeared:
 * <ul>
 * <li>the surface changed in the grid's outer {@link FlankSnapshot#BUFFER} columns;</li>
 * <li>the surface or the rock changed within {@link FlankSnapshot#MAX_REACH_BLOCKS} of the vent of a volcano never
 * searched;</li>
 * <li>the surface changed at the vent (its 3 × 3 columns) of a volcano whose last search found no footprint: an
 * edifice grows from its vent.</li>
 * </ul>
 * These rules bound what is looked at; they are choices, flagged.
 *
 * <p>What it gives (P22e): each column's lowest F for the inspect tool ({@link #lowestAt}), each flank's least stable
 * surface for the forecast ({@link #flanks}), and a {@link FlankFailure} when a volcano's critical surface falls below
 * F = 1. A failure is told once: the volcano tells another only after its critical F has come back to 1 or above (a
 * choice, flagged; P23 takes the failed mass off, which is what brings it back). Nothing here writes blocks, and no
 * command can force a failure (D16).
 *
 * <p>Quake loading is not applied. The pseudo-static k_eq of Bishop's equations needs a peak ground acceleration, and
 * no ground-motion model has been chosen and read (owner question 4 of P22, pending review); until then a quake leaves
 * F as it is.
 *
 * <p>Used on the world's thread only.
 */
public final class FlankStability {
    /** What the search reads of the world. */
    public interface World {
        /** A volcano by uid, or null where it is gone. */
        Volcano volcano(long uid);

        /** The volcanoes of the world, by uid: those never searched are searched once the ground near them changes. */
        default long[] volcanoes() {
            return new long[0];
        }

        /** Top of the ground at a column (blocks, the floor block's Y + 1); NaN where not known. */
        double surfaceY(int x, int z);

        /** Uplift of a column's ground the deformation has not written to blocks yet (m). */
        default double upliftNotWrittenM(int x, int z) {
            return 0;
        }

        /** Elevation of the water table at a column (m); NaN for none. */
        default double waterTableM(int x, int z) {
            return Double.NaN;
        }

        /**
         * What the ground of a column is made of and holds, levels {@code fromLevel} to {@code toLevel} (exclusive) of
         * its depth profile, into {@code out} ({@link FlankInputs#column}). Pieces of a column come in order.
         *
         * @param groundM elevation of the column's ground (m)
         * @param reliefM relief of the edifice (m): the slope height H of the Hoek–Brown slope strength
         */
        void inputs(long uid, int x, int z, double groundM, double reliefM, int fromLevel, int toLevel, ColumnInputs out);
    }

    /** A volcano as the search sees it: its vent and its scale. */
    public record Volcano(int ventX, int ventZ, GeoScale scale) {}

    /** One column's inputs: a depth profile of {@link #levels} levels of {@link #levelM} each ({@link FlankColumns}). */
    public static final class ColumnInputs {
        public int levels;
        public double levelM;
        /** Per level: c (Pa), tan φ, extra pore pressure (Pa); whether failed ground lies in its band. */
        public float[] cohesion = new float[0], tanPhi = cohesion, extraPore = cohesion;
        public boolean[] weak = new boolean[0];
        /** Unit weight (N/m³), piezometric surface (m, NaN for none) and the water table it came from (m). */
        public double unitWeight, piezometricM, tableM;
        /** Elevations (m) of the failed stress cells under the column, for the search's seeds. */
        public final DoubleArrayList failedM = new DoubleArrayList();

        void reset(int levels, double levelM) {
            this.levels = levels;
            this.levelM = levelM;
            if (cohesion.length < levels) {
                cohesion = new float[levels];
                tanPhi = new float[levels];
                extraPore = new float[levels];
                weak = new boolean[levels];
            }
            java.util.Arrays.fill(cohesion, 0);
            java.util.Arrays.fill(tanPhi, 0);
            java.util.Arrays.fill(extraPore, 0);
            java.util.Arrays.fill(weak, false);
            unitWeight = 0;
            piezometricM = tableM = Double.NaN;
            failedM.clear();
        }

        /** One strength at every level from {@code from} to {@code to} (exclusive). */
        public void uniform(int from, int to, double cohesionPa, double tanPhi) {
            for (int k = from; k < to; k++) {
                cohesion[k] = (float) cohesionPa;
                this.tanPhi[k] = (float) tanPhi;
            }
        }
    }

    /** A volcano's last search as applied: where its grid lies in blocks and what the search found. */
    public static final class Map {
        public final long uid;
        /** The vent the search was centred on (blocks). */
        public final int ventX, ventZ;
        /** The grid's lower corner (blocks), the width of its columns (blocks) and their number on a side. */
        public final int originX, originZ, cellBlocks, n;
        public final GeoScale scale;
        /** Footprint radius (blocks) and relief (m) the search covered. */
        public final int footprintBlocks;
        public final double reliefM;
        /** What the search found; null where the volcano has no footprint to search. */
        public final FlankSearch.Result result;

        Map(FlankSnapshot s, FlankSearch.Result result) {
            uid = s.uid;
            ventX = s.ventX;
            ventZ = s.ventZ;
            originX = s.originX;
            originZ = s.originZ;
            cellBlocks = s.cellBlocks;
            n = s.n;
            scale = s.scale;
            footprintBlocks = s.footprintBlocks;
            reliefM = s.reliefM;
            this.result = result;
        }

        /** The same grid with a newer result. */
        Map(Map m, FlankSearch.Result result) {
            uid = m.uid;
            ventX = m.ventX;
            ventZ = m.ventZ;
            originX = m.originX;
            originZ = m.originZ;
            cellBlocks = m.cellBlocks;
            n = m.n;
            scale = m.scale;
            footprintBlocks = m.footprintBlocks;
            reliefM = m.reliefM;
            this.result = result;
        }

        /** The lowest F at a block column; NaN outside the grid or where no surface was valid. */
        public double minF(int x, int z) {
            int c = cell(x, z);
            return c < 0 || result == null ? Double.NaN : result.minF[c];
        }

        /** Volume (m³) of the surface that gave a block column its lowest F; NaN outside the grid or where none. */
        public double volumeM3(int x, int z) {
            int c = cell(x, z);
            return c < 0 || result == null ? Double.NaN : result.volumeM3[c];
        }

        /** The grid cell holding a block column, or −1 outside the grid. */
        int cell(int x, int z) {
            if (n == 0) return -1;
            int i = Math.floorDiv(x - originX, cellBlocks), j = Math.floorDiv(z - originZ, cellBlocks);
            if (i < 0 || j < 0 || i >= n || j >= n) return -1;
            return i + j * n;
        }

        boolean sameGrid(Map o) {
            return o != null && o.originX == originX && o.originZ == originZ && o.cellBlocks == cellBlocks && o.n == n;
        }
    }

    /** The source a volcano's search runs and is applied under. */
    private record Source(FlankStability owner, long uid) {}

    /** A search again where columns changed: the map it starts from and the columns read again. */
    private record Partial(Map map, FlankSnapshot read) {}

    private final class Applied implements ApplyQueue.Result {
        final Map map;
        /** For a search again: the state it was built on; null for a whole search. */
        final FlankSearch.State base;

        Applied(Map map, FlankSearch.State base) {
            this.map = map;
            this.base = base;
        }

        @Override
        public Object source() {
            return new Source(FlankStability.this, map.uid);
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            if (base == null && later instanceof Applied a && a.base != null) {
                // a search again built on the search before this whole one: keep this one, and search whole again for
                // what the later one had read
                stale++;
                request(map.uid);
                return this;
            }
            return later; // the later search read the later ground
        }

        @Override
        public boolean apply(StepBudget budget) {
            budget.work(1);
            Map was = maps.get(map.uid);
            if (base != null && (was == null || was.result == null || was.result.state != base)) {
                // built on a search that is no longer the volcano's: search it whole
                stale++;
                request(map.uid);
                return true;
            }
            maps.put(map.uid, map);
            failure(map);
            if (base == null) {
                Marks m = marks.get(map.uid);
                if (m != null) m.regrid(was, map);
            }
            applied++;
            return true;
        }
    }

    /** The grid columns marked for reading again, by what for. */
    private static final class Marks {
        Map grid;
        byte[] what;
        final IntArrayList cells = new IntArrayList();

        Marks(Map grid) {
            this.grid = grid;
            what = new byte[grid.n * grid.n];
        }

        void mark(int c, byte why) {
            byte w = what[c];
            if (w == 0) cells.add(c);
            if (w == 0 || why == FlankSnapshot.ALL) what[c] = why;
        }

        /** The marks on a new grid: each marked column by its middle block. */
        void regrid(Map was, Map now) {
            if (now.n == 0) {
                cells.clear();
                grid = now;
                what = new byte[0];
                return;
            }
            if (now.sameGrid(grid)) {
                grid = now;
                return;
            }
            Map old = grid;
            byte[] oldWhat = what;
            int[] oldCells = cells.toIntArray();
            grid = now;
            what = new byte[now.n * now.n];
            cells.clear();
            for (int c : oldCells) {
                int x = old.originX + (c % old.n) * old.cellBlocks + old.cellBlocks / 2, z = old.originZ + (c / old.n) * old.cellBlocks + old.cellBlocks / 2;
                int to = now.cell(x, z);
                if (to >= 0) mark(to, oldWhat[c]);
            }
        }
    }

    private final Solvers solvers;
    private final World world;
    private final LongLinkedOpenHashSet waiting = new LongLinkedOpenHashSet();
    private final Long2ObjectOpenHashMap<Map> maps = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<Marks> marks = new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<FlankSnapshot> rereads = new Long2ObjectLinkedOpenHashMap<>();
    /** Volcanoes whose failure was told and whose critical F has not come back to 1 since. */
    private final LongOpenHashSet failing = new LongOpenHashSet();
    private Consumer<FlankFailure> events = e -> {};
    /**
     * Requests made, merged into one waiting or running, searches started (whole or again), searches again started,
     * results applied, requests of volcanoes gone, columns read again with no change to search, results dropped as
     * built on an older search, failures told.
     */
    public long requests, merged, started, partials, applied, gone, quiet, stale, failures;

    public FlankStability(Solvers solvers, World world) {
        this.solvers = solvers;
        this.world = world;
    }

    /** Asks for a whole search of a volcano's flanks; merged with one waiting or running. */
    public void request(long uid) {
        requests++;
        if (!waiting.add(uid) || solvers.busy(new Source(this, uid))) merged++;
    }

    /** Whether a search of the volcano waits or runs, or its columns are being read again. */
    public boolean busy(long uid) {
        return waiting.contains(uid) || solvers.busy(new Source(this, uid)) || rereads.containsKey(uid);
    }

    /** The volcano's last search as applied, or null. */
    public Map map(long uid) {
        return maps.get(uid);
    }

    /** Forgets a volcano (deleted). */
    public void forget(long uid) {
        waiting.remove(uid);
        maps.remove(uid);
        marks.remove(uid);
        rereads.remove(uid);
        failing.remove(uid);
    }

    /** Where the failures go (P23 and the hosts' announcements); on the world's thread, as a result is applied. */
    public void events(Consumer<FlankFailure> events) {
        this.events = events;
    }

    // ---- what it gives ----

    /** Compass names of the flanks by {@link FlankSearch}'s sector: octants of azimuth from east (+x) towards south (+z). */
    private static final String[] FLANKS = {"east", "south-east", "south", "south-west", "west", "north-west", "north", "north-east"};

    /** The name of a flank by its sector, as "north flank". */
    public static String flankName(int sector) {
        return FLANKS[Math.floorMod(sector, FLANKS.length)] + " flank";
    }

    /**
     * The search whose grid holds a block column and gives it the lowest F there, or null where none does. The inspect
     * tool reads {@link Map#minF} and {@link Map#volumeM3} of it.
     */
    public Map lowestAt(int x, int z) {
        Map best = null;
        double low = Double.POSITIVE_INFINITY;
        for (Map m : maps.values()) {
            double f = m.minF(x, z);
            if (f < low) {
                low = f;
                best = m;
            }
        }
        return best;
    }

    /** Each flank's least stable surface of a volcano's last search, least stable first; empty where none was applied. */
    public List<Forecast.Flank> flanks(long uid) {
        Map m = maps.get(uid);
        if (m == null || m.result == null) return List.of();
        List<Forecast.Flank> out = new ArrayList<>();
        for (int q = 0; q < FlankSearch.SECTORS; q++) {
            FlankSearch.Critical[] list = m.result.flanks[q];
            if (list == null || list.length == 0) continue;
            FlankSearch.Critical c = list[0];
            out.add(new Forecast.Flank(flankName(q), c.f(), c.volumeM3(), c.areaM2()));
        }
        out.sort((a, b) -> Double.compare(a.factorOfSafety(), b.factorOfSafety()));
        return out;
    }

    /** Tells a failure where the volcano's critical surface fell below 1 and none is outstanding. */
    private void failure(Map m) {
        FlankSearch.Critical c = m.result == null ? null : m.result.global;
        if (c == null || !(c.f() < 1)) {
            failing.remove(m.uid);
            return;
        }
        if (!failing.add(m.uid)) return;
        failures++;
        double mpb = m.scale.metresPerBlock();
        events.accept(new FlankFailure(m.uid, c.cx(), c.cy(), c.cz(), c.radius(), c.f(), c.slipDirection(), c.volumeM3(), c.areaM2(),
                c.weightN(), c.columns(), c.cellM(), (int) Math.floor(c.massX() / mpb), (int) Math.floor(c.massY() / mpb), flankName(c.sector())));
    }

    // ---- what changed ----

    /** The surface over a block area changed (inclusive bounds). */
    public void surfaceChanged(int x0, int z0, int x1, int z1) {
        mark(x0, z0, x1, z1, FlankSnapshot.ALL, true);
    }

    /** The rock under a block area changed (inclusive bounds): it was altered, or a stress cell in it failed. */
    public void groundChanged(int x0, int z0, int x1, int z1) {
        mark(x0, z0, x1, z1, FlankSnapshot.ALL, false);
    }

    /** The ground's deformation over a block area changed (inclusive bounds). */
    public void deformed(int x0, int z0, int x1, int z1) {
        mark(x0, z0, x1, z1, FlankSnapshot.ALL, false);
    }

    /** The water table under a block area may have moved (inclusive bounds). */
    public void waterChanged(int x0, int z0, int x1, int z1) {
        mark(x0, z0, x1, z1, FlankSnapshot.WATER, false);
    }

    private void mark(int x0, int z0, int x1, int z1, byte why, boolean surface) {
        if (why == FlankSnapshot.ALL) {
            // volcanoes never searched: the first change of the ground near the vent searches them
            for (long uid : world.volcanoes()) {
                if (maps.containsKey(uid) || waiting.contains(uid) || solvers.busy(new Source(this, uid))) continue;
                Volcano v = world.volcano(uid);
                if (v == null) continue;
                int r = FlankSnapshot.MAX_REACH_BLOCKS;
                if (x1 >= v.ventX() - r && x0 <= v.ventX() + r && z1 >= v.ventZ() - r && z0 <= v.ventZ() + r) request(uid);
            }
        }
        for (Map m : maps.values()) {
            if (m.n == 0 || m.result == null) {
                // no footprint yet: a change at the vent may start one
                if (surface && x1 >= m.ventX - 1 && x0 <= m.ventX + 1 && z1 >= m.ventZ - 1 && z0 <= m.ventZ + 1) request(m.uid);
                continue;
            }
            int ex = m.originX + m.n * m.cellBlocks - 1, ez = m.originZ + m.n * m.cellBlocks - 1;
            if (x1 < m.originX || x0 > ex || z1 < m.originZ || z0 > ez) continue;
            int i0 = Math.max(0, Math.floorDiv(x0 - m.originX, m.cellBlocks)), i1 = Math.min(m.n - 1, Math.floorDiv(x1 - m.originX, m.cellBlocks));
            int j0 = Math.max(0, Math.floorDiv(z0 - m.originZ, m.cellBlocks)), j1 = Math.min(m.n - 1, Math.floorDiv(z1 - m.originZ, m.cellBlocks));
            int b = FlankSnapshot.BUFFER;
            if (surface && (i0 < b || j0 < b || i1 >= m.n - b || j1 >= m.n - b)) {
                // the edge of the footprint moved: the grid may have to grow
                request(m.uid);
                continue;
            }
            Marks k = marks.get(m.uid);
            if (k == null) marks.put(m.uid, k = new Marks(m));
            Map g = k.grid;
            if (!g.sameGrid(m)) continue; // marks wait on a grid that is being replaced
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    int c = i + j * m.n;
                    // a column is read at its middle block: a change elsewhere in it does not change what is read
                    int mx = m.originX + i * m.cellBlocks + m.cellBlocks / 2, mz = m.originZ + j * m.cellBlocks + m.cellBlocks / 2;
                    if (mx < x0 || mx > x1 || mz < z0 || mz > z1) continue;
                    k.mark(c, why);
                }
            }
        }
    }

    // ---- stepping ----

    /**
     * Starts the waiting searches whose volcano has none in flight (their snapshots then go on in the solvers' steps),
     * reads again the marked columns of volcanoes with nothing in flight, and starts a search again where they changed.
     */
    public void step(StepBudget budget) {
        if (!waiting.isEmpty()) {
            long[] uids = waiting.toLongArray();
            for (long uid : uids) {
                if (budget.spent()) return;
                Source source = new Source(this, uid);
                if (solvers.busy(source) || rereads.containsKey(uid)) continue;
                Volcano v = world.volcano(uid);
                waiting.remove(uid);
                budget.work(1);
                if (v == null) {
                    gone++;
                    continue;
                }
                FlankSnapshot snapshot = new FlankSnapshot(uid, v.ventX(), v.ventZ(), v.scale(), world);
                solvers.submit(source, snapshot, FlankStability.this::compute);
                started++;
            }
        }
        if (!marks.isEmpty()) {
            for (Long2ObjectLinkedOpenHashMap.Entry<Marks> e : marks.long2ObjectEntrySet()) {
                long uid = e.getLongKey();
                Marks k = e.getValue();
                if (k.cells.isEmpty() || rereads.containsKey(uid) || waiting.contains(uid) || solvers.busy(new Source(this, uid))) continue;
                Map m = maps.get(uid);
                if (m == null || m.result == null || !m.sameGrid(k.grid)) continue;
                int[] cells = k.cells.toIntArray();
                java.util.Arrays.sort(cells);
                byte[] what = new byte[cells.length];
                for (int q = 0; q < cells.length; q++) {
                    what[q] = k.what[cells[q]];
                    k.what[cells[q]] = 0;
                }
                k.cells.clear();
                rereads.put(uid, new FlankSnapshot(m, m.result.state.fine, cells, what, world));
            }
        }
        while (!rereads.isEmpty() && !budget.spent()) {
            long uid = rereads.firstLongKey();
            FlankSnapshot read = rereads.get(uid);
            if (!read.step(budget)) return;
            rereads.removeFirst();
            Map m = maps.get(uid);
            if (read.changed.isEmpty() || m == null || m.result == null) {
                quiet++;
                continue;
            }
            solvers.submit(new Source(this, uid), Jobs.done(new Partial(m, read)), this::computeAgain);
            started++;
            partials++;
        }
    }

    /** The search, on a worker: reads only the snapshot. */
    private ApplyQueue.Result compute(FlankSnapshot s) {
        FlankColumns g = s.columns();
        FlankSearch.Result result = null;
        if (g != null) {
            g.cornersFromGround();
            double mpb = s.scale.metresPerBlock(), r = s.footprintBlocks * mpb;
            result = new FlankSearch().search(g, (s.ventX + 0.5) * mpb, (s.ventZ + 0.5) * mpb, Math.PI * r * r, s.seeds());
        }
        return new Applied(new Map(s, result), null);
    }

    /** The search again, on a worker: the map's search state, its ground patched by the read on the world's thread. */
    private ApplyQueue.Result computeAgain(Partial p) {
        FlankSearch.State state = p.map().result.state;
        FlankSearch.Result result = new FlankSearch().update(state, p.read().changed.toIntArray(), p.read().seeds());
        return new Applied(new Map(p.map(), result), state);
    }
}
