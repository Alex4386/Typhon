package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The lowest factor of safety of every column of a volcano's ground, by a coarse-to-fine search of spherical trial
 * surfaces as Scoops3D does it (Reid, Christian, Brien &amp; Henderson 2015, USGS TM 14-A1, sec. 3.2 and 5.3, read).
 * Products plan P22b. Pure: it reads a {@link FlankColumns} and gives a {@link Result}; no world, no randomness, and the
 * same input gives the same result. Runs on a worker; one instance per search, not thread-safe.
 *
 * <p>Sizes. A trial mass needs about 200 active columns for F within 1 % and volume within 2 % (sec. 5.3.4), and a
 * search over sizes of more than one or two orders of magnitude costs too much (sec. 5.3.2). So the sizes are split
 * into levels, each on columns twice as wide as the one before ({@link FlankColumns#coarsen}): level ℓ takes the masses
 * of horizontal area {@code [200, 800) c_ℓ²}, c_ℓ its column width, so every mass solved has 200 to about 800 columns.
 * The smallest size is 200 columns of the input grid; the largest is {@code maxAreaM2}, the edifice's footprint.
 *
 * <p>Each level is searched on its own lattice of sphere centres: nodes above the middles of its columns and one column
 * width apart vertically, from the ground under a node up to {@link #HEIGHT_FACTOR} times the level's largest mass
 * radius above it (Scoops3D puts the top of the lattice at about twice the relief above the highest ground to start
 * with, sec. 5.3.5; here the relief of the level's masses, flagged). At a node (sec. 3.2.1):
 * <ul>
 * <li>the first radius is the one whose sphere's lower half passes under the middles of the level's smallest number
 * of columns, worked out directly (Scoops3D finds it within a tolerance);</li>
 * <li>the radius then grows by {@link #RADIUS_STEP} column widths until the largest mass reaches the level's largest
 * size or the grid's edge;</li>
 * <li>each radius's sphere is split into its separate masses, and up to {@link #MAX_MASSES} of them, largest first, are
 * solved when inside the level's size range and not cut by the grid's edge (sec. 5.3.3);</li>
 * <li>a mass's F, if Bishop's iteration converged, is the column's new minimum where lower (sec. 3.2).</li>
 * </ul>
 * Coarse to fine (sec. 3.2.2): the first lattice takes every {@link #COARSE} × {@link #FINEST}th node (halved until
 * each side has {@link #MIN_COARSE_NODES}); the nodes whose surfaces set the minimum of a column are seeds, and the
 * nodes half as far apart around each seed are searched next, until no new node lowers any column's F by more than
 * {@link #FOS_TOL}, or the spacing is {@link #FINEST}.
 *
 * <p>Seeds from the world (P22c): a sphere fitted to failed ground ({@link Seed}) puts the lattice node nearest its
 * centre into each level's first pass, at that pass's spacing, so the search looks there and refines around it.
 *
 * <p>Searching again (P22c). A search keeps its {@link State}: per level the lowest F of each column and the node that
 * gave it, and per node it ran the box of the columns its masses covered and its lowest surface per flank. Where the
 * inputs of some columns changed ({@link #update}), a level runs again only the nodes whose box holds a changed column
 * (their masses are the only ones whose F can have moved), after taking back the minima those nodes had set; it then
 * refines around them as a full search would. A column whose minimum rose is given back the surfaces of the other nodes
 * that covered it (their F did not change), so the map is what the same nodes would give on the new ground.
 *
 * <p>The result keeps, per column of the input grid, the lowest F of all levels and the volume of that surface; the
 * global critical surface; and per compass flank (the azimuth of the mass's centre from the volcano's) the lowest
 * surface of each level, the lowest {@link #PER_FLANK} of them.
 */
public final class FlankSearch {
    /** Columns a trial mass needs for F within 1 % and volume within 2 % (Scoops3D sec. 5.3.4). */
    public static final int MIN_COLUMNS = 200;
    /** Factor of the horizontal area between a level's smallest and largest mass: columns twice as wide each level. */
    public static final int LEVEL_SPAN = 4;
    /** The coarse lattice's spacing in spacings of the finest (Scoops3D's default multres, sec. 3.2.2). */
    public static final int COARSE = 8;
    /** The fewest coarse nodes on a side: a coarse spacing is halved until a side has this many (a choice, flagged). */
    public static final int MIN_COARSE_NODES = 8;
    /** A change of F smaller than this share stops the refinement (Scoops3D's fostol, 0.01 % in its example run). */
    public static final double FOS_TOL = 1e-4;
    /** Separate masses of one sphere solved (Scoops3D keeps up to ten, sec. 3.2.1). */
    public static final int MAX_MASSES = 10;
    /** The radius step, in column widths (Scoops3D's dr; its intermediate search of fig. 5.9 steps one column width). */
    public static final double RADIUS_STEP = 1;
    /**
     * The finest lattice spacing, in columns, horizontal and vertical (Scoops3D's nsrchres; 4 with a vertical spacing of
     * 4 columns is the sparse start it suggests where runtime matters, sec. 5.3.6): a cost bound, flagged. On the dry
     * cones 2 changed F by under 0.6 % at about four times the cost.
     */
    public static final int FINEST = 4;
    /**
     * The lattice reaches this many of the level's largest mass radii above the ground under each node (a choice after
     * Scoops3D's starting suggestion of twice the relief above the top, sec. 5.3.5, flagged): 3 instead moved the dry
     * cones' F by under 0.4 %.
     */
    public static final double HEIGHT_FACTOR = 2;
    /** Compass flanks: octants of azimuth from +x (east) towards +y (south, the world's +z). */
    public static final int SECTORS = 8;
    /** Surfaces kept per flank. */
    public static final int PER_FLANK = 3;

    /** One trial surface the search kept: the sphere, its result, the size of its columns and its mass's centre (m). */
    public record Critical(double cx, double cy, double cz, double radius, double f, double fOrdinary, double volumeM3, double areaM2,
                           double weightN, double slipDirection, int columns, double cellM, double massX, double massY, int sector) {}

    /** A sphere the search should look at (m): fitted to failed ground, P22c. */
    public record Seed(double cx, double cy, double cz, double radius) {}

    /** What a search found. Columns are those of the input grid. */
    public static final class Result {
        public final int nx, ny;
        public final double cell, x0, y0;
        /** Lowest F of every surface containing the column; NaN where no valid surface did. */
        public final float[] minF;
        /** Volume (m³) of the surface that gave the column its lowest F (Scoops3D's critical size). */
        public final float[] volumeM3;
        /** The lowest-F surface of the whole search, or null. */
        public Critical global;
        /** Per flank ({@link #SECTORS}), the lowest surfaces, lowest F first; empty where none. */
        public final Critical[][] flanks = new Critical[SECTORS][];
        /** Levels searched, lattice nodes searched, spheres split, masses solved, masses whose iteration did not converge,
         *  spheres with more masses than were solved. */
        public int levels;
        public long nodes, spheres, masses, notConverged, tooManyMasses;
        /** Seed nodes searched (P22c), and whether this result came from searching again where the ground changed. */
        public int seeded;
        public boolean partial;
        /** Wall time of the search (ns). */
        public long nanos;
        /** What the next {@link #update} works from. */
        final State state;

        Result(FlankColumns g, State state) {
            nx = g.nx;
            ny = g.ny;
            cell = g.cell;
            x0 = g.x0;
            y0 = g.y0;
            minF = new float[nx * ny];
            volumeM3 = new float[nx * ny];
            Arrays.fill(minF, Float.NaN);
            Arrays.fill(volumeM3, Float.NaN);
            this.state = state;
        }

        /** The lowest F at a point (m), NaN outside the grid or where none. */
        public double minFAt(double x, double y) {
            int i = (int) Math.floor((x - x0) / cell), j = (int) Math.floor((y - y0) / cell);
            if (i < 0 || j < 0 || i >= nx || j >= ny) return Double.NaN;
            return minF[i + j * nx];
        }

        /** Whether two results are the same, bit for bit (tests). */
        public boolean sameAs(Result o) {
            return o != null && nx == o.nx && ny == o.ny && Arrays.equals(minF, o.minF) && Arrays.equals(volumeM3, o.volumeM3)
                    && java.util.Objects.equals(global, o.global) && Arrays.deepEquals(flanks, o.flanks) && nodes == o.nodes
                    && masses == o.masses;
        }

        /** Whether the maps and surfaces are the same, bit for bit, whatever was searched to get them (tests). */
        public boolean sameMapsAs(Result o) {
            return o != null && nx == o.nx && ny == o.ny && Arrays.equals(minF, o.minF) && Arrays.equals(volumeM3, o.volumeM3)
                    && java.util.Objects.equals(global, o.global) && Arrays.deepEquals(flanks, o.flanks);
        }
    }

    /**
     * What a search keeps to search again where the ground changes: the ground it searched, and per level the minima,
     * the nodes that set them and what each node covered. Handed from one search to the next; one search uses it at a
     * time.
     */
    public static final class State {
        /** The ground on its finest columns: {@link #update} works on it as patched by the caller. */
        public final FlankColumns fine;
        final double centreX, centreY, maxAreaM2;
        final ArrayList<Level> levels = new ArrayList<>();

        State(FlankColumns fine, double centreX, double centreY, double maxAreaM2) {
            this.fine = fine;
            this.centreX = centreX;
            this.centreY = centreY;
            this.maxAreaM2 = maxAreaM2;
        }
    }

    /** One level of sizes: its ground, its lattice and what its nodes found. */
    static final class Level {
        FlankColumns g;
        final int index;
        final double aMin, aMax, band;
        /** The lattice's lowest height (m) and its nodes on a side vertically; NaN and 0 where the level has no ground. */
        double z0 = Double.NaN;
        int nz;
        /** The first pass's spacing. */
        int coarse;
        final double[] f, v;
        final long[] node;
        final LongOpenHashSet visited = new LongOpenHashSet();
        final Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
        final Critical[] best = new Critical[SECTORS];

        Level(FlankColumns g, int index, double aMin, double aMax) {
            this.g = g;
            this.index = index;
            this.aMin = aMin;
            this.aMax = aMax;
            band = HEIGHT_FACTOR * Math.sqrt(aMax / Math.PI);
            int n = g.nx * g.ny;
            f = new double[n];
            v = new double[n];
            node = new long[n];
            Arrays.fill(f, Double.POSITIVE_INFINITY);
        }
    }

    /** A node that ran its spheres: the spacing it was searched at, the box of the columns its masses covered, its lowest surface per flank. */
    static final class Node {
        final int step;
        int i0, j0, i1, j1;
        Critical[] best;

        Node(int step) {
            this.step = step;
            clear();
        }

        void clear() {
            i0 = j0 = Integer.MAX_VALUE;
            i1 = j1 = -1;
            best = null;
        }

        boolean covers(int[] sum, int w, int ci0, int cj0, int ci1, int cj1) {
            int a0 = Math.max(i0, ci0), b0 = Math.max(j0, cj0), a1 = Math.min(i1, ci1), b1 = Math.min(j1, cj1);
            if (a1 < a0 || b1 < b0) return false;
            return sum[(a1 + 1) + (b1 + 1) * w] - sum[a0 + (b1 + 1) * w] - sum[(a1 + 1) + b0 * w] + sum[a0 + b0 * w] > 0;
        }
    }

    private final Bishop3D bishop = new Bishop3D();
    private final TrialSurface s = new TrialSurface();
    private final double[] centre = new double[2];
    private double[] rho = new double[0];

    // the level being searched
    private Level lv;
    private FlankColumns g;
    private double aMin, aMax, dr, band, z0;
    private int nz;
    private int[] improved;
    private int pass;
    private Node current;
    private Result out;
    private State state;

    /**
     * Searches the ground.
     *
     * @param fine the ground on its finest columns, corners set
     * @param centreX the volcano's centre (m), for the flanks
     * @param maxAreaM2 horizontal area of the largest mass searched: the edifice's footprint
     */
    public Result search(FlankColumns fine, double centreX, double centreY, double maxAreaM2) {
        return search(fine, centreX, centreY, maxAreaM2, List.of());
    }

    /** Searches the ground, looking also at the nodes nearest the seeds' centres. */
    public Result search(FlankColumns fine, double centreX, double centreY, double maxAreaM2, List<Seed> seeds) {
        long t0 = System.nanoTime();
        state = new State(fine, centreX, centreY, maxAreaM2);
        out = new Result(fine, state);
        FlankColumns g = fine;
        for (int l = 0; ; l++) {
            double c2 = g.cell * g.cell, lo = MIN_COLUMNS * c2, hi = Math.min(LEVEL_SPAN * lo, maxAreaM2);
            if (!(lo < hi) || g.nx < 3 || g.ny < 3) break;
            Level level = new Level(g, l, lo, hi);
            state.levels.add(level);
            enter(level);
            if (!Double.isNaN(z0)) {
                int step = COARSE * FINEST;
                while (step > FINEST && (g.nx / step < MIN_COARSE_NODES || g.ny / step < MIN_COARSE_NODES)) step >>= 1;
                level.coarse = step;
                pass = 1;
                for (int iz = 0; iz < nz; iz += step) {
                    for (int iy = 0; iy < g.ny; iy += step) {
                        for (int ix = 0; ix < g.nx; ix += step) visit(ix, iy, iz, step);
                    }
                }
                seed(seeds);
                refine();
            }
            out.levels++;
            if (LEVEL_SPAN * lo >= maxAreaM2) break;
            g = g.coarsen();
        }
        return finish(t0);
    }

    /**
     * Searches again where the ground changed: {@code state.fine} has been patched at the {@code changed} cells (indices
     * of the finest grid). Only the nodes whose masses covered a changed column run again, then the refinement around
     * them, then the seeds; the result is a new one, the state is updated in place.
     */
    public Result update(State st, int[] changed, List<Seed> seeds) {
        long t0 = System.nanoTime();
        state = st;
        out = new Result(st.fine, st);
        out.partial = true;
        st.fine.cornersFromGround();
        FlankColumns g = st.fine;
        for (Level level : st.levels) {
            if (level.index > 0) g = g.coarsen();
            level.g = g;
            enter(level);
            out.levels++;
            if (Double.isNaN(z0)) continue;
            int nx = g.nx, ny = g.ny, w = nx + 1, l = level.index;
            // the changed columns of this level, and their sums for the boxes
            boolean[] mask = new boolean[nx * ny];
            int ci0 = Integer.MAX_VALUE, cj0 = Integer.MAX_VALUE, ci1 = -1, cj1 = -1;
            for (int c : changed) {
                int i = (c % st.fine.nx) >> l, j = (c / st.fine.nx) >> l;
                if (i >= nx || j >= ny) continue;
                mask[i + j * nx] = true;
                ci0 = Math.min(ci0, i);
                cj0 = Math.min(cj0, j);
                ci1 = Math.max(ci1, i);
                cj1 = Math.max(cj1, j);
            }
            long[] keys = level.nodes.keySet().toLongArray();
            Arrays.sort(keys);
            LongOpenHashSet rerun = new LongOpenHashSet();
            double[] old = new double[nx * ny];
            Arrays.fill(old, Double.NaN);
            pass = 1;
            if (ci1 >= 0) {
                int[] sum = sums(mask, nx, ny);
                LongArrayList hits = new LongArrayList();
                for (long k : keys) {
                    if (!level.nodes.get(k).covers(sum, w, ci0, cj0, ci1, cj1)) continue;
                    hits.add(k);
                    rerun.add(k);
                }
                // the minima the hit nodes set are taken back: their masses are searched again
                for (int c = 0; c < nx * ny; c++) {
                    if (level.f[c] < Double.POSITIVE_INFINITY && rerun.contains(level.node[c])) {
                        old[c] = level.f[c];
                        level.f[c] = Double.POSITIVE_INFINITY;
                    }
                }
                for (int k = 0; k < hits.size(); k++) {
                    long key = hits.getLong(k);
                    Node node = level.nodes.get(key);
                    node.clear();
                    run(key, node);
                }
            }
            seed(seeds);
            refine();
            // a column whose minimum rose gets back what the other nodes that covered it give
            boolean[] rose = new boolean[nx * ny];
            boolean anyRose = false;
            int ri0 = Integer.MAX_VALUE, rj0 = Integer.MAX_VALUE, ri1 = -1, rj1 = -1;
            for (int c = 0; c < nx * ny; c++) {
                if (Double.isNaN(old[c]) || level.f[c] <= old[c]) continue;
                rose[c] = true;
                anyRose = true;
                ri0 = Math.min(ri0, c % nx);
                rj0 = Math.min(rj0, c / nx);
                ri1 = Math.max(ri1, c % nx);
                rj1 = Math.max(rj1, c / nx);
            }
            if (anyRose) {
                int[] sum = sums(rose, nx, ny);
                pass++;
                for (long k : keys) {
                    if (rerun.contains(k)) continue;
                    Node node = level.nodes.get(k);
                    if (!node.covers(sum, w, ri0, rj0, ri1, rj1)) continue;
                    node.clear();
                    run(k, node);
                }
            }
        }
        return finish(t0);
    }

    /** Prefix sums of a mask, {@code (nx+1)·(ny+1)}. */
    private static int[] sums(boolean[] mask, int nx, int ny) {
        int w = nx + 1;
        int[] sum = new int[w * (ny + 1)];
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                sum[(i + 1) + (j + 1) * w] = sum[i + (j + 1) * w] + sum[(i + 1) + j * w] - sum[i + j * w] + (mask[i + j * nx] ? 1 : 0);
            }
        }
        return sum;
    }

    /** Makes a level the current one; its lattice's height range is set from its ground the first time. */
    private void enter(Level level) {
        lv = level;
        g = level.g;
        aMin = level.aMin;
        aMax = level.aMax;
        dr = g.cell * RADIUS_STEP;
        band = level.band;
        improved = new int[g.nx * g.ny];
        double low = Double.POSITIVE_INFINITY;
        for (double h : g.ground) if (h < low) low = h;
        if (Double.isNaN(level.z0)) {
            if (low < Double.POSITIVE_INFINITY) level.z0 = low;
        }
        z0 = level.z0;
        if (!Double.isNaN(z0)) level.nz = Math.max(level.nz, (int) Math.ceil((g.maxGround + band - z0) / g.cell) + 1);
        nz = level.nz;
    }

    /** Puts the node nearest each seed's centre into the current level's search, at its first pass's spacing. */
    private void seed(List<Seed> seeds) {
        for (Seed sd : seeds) {
            int ix = (int) Math.floor((sd.cx() - g.x0) / g.cell), iy = (int) Math.floor((sd.cy() - g.y0) / g.cell);
            int iz = (int) Math.round((sd.cz() - z0) / g.cell);
            if (ix < 0 || iy < 0 || iz < 0 || ix >= g.nx || iy >= g.ny || iz >= nz) continue;
            if (lv.visited.contains(key(ix, iy, iz))) continue;
            out.seeded++;
            visit(ix, iy, iz, lv.coarse);
        }
    }

    /** Halves the spacing around the nodes that set a column's minimum, until none does or the spacing is the finest (sec. 3.2.2). */
    private void refine() {
        LongArrayList seeds = seeds();
        while (!seeds.isEmpty()) {
            pass++;
            for (int k = 0; k < seeds.size(); k++) {
                long seed = seeds.getLong(k);
                Node from = lv.nodes.get(seed);
                if (from == null || from.step <= FINEST) continue;
                int half = from.step / 2, sx = keyX(seed), sy = keyY(seed), sz = keyZ(seed);
                for (int dz = -half; dz <= half; dz += half) {
                    for (int dy = -half; dy <= half; dy += half) {
                        for (int dx = -half; dx <= half; dx += half) {
                            int ix = sx + dx, iy = sy + dy, iz = sz + dz;
                            if (ix < 0 || iy < 0 || iz < 0 || ix >= g.nx || iy >= g.ny || iz >= nz) continue;
                            visit(ix, iy, iz, half);
                        }
                    }
                }
            }
            seeds = seeds();
        }
    }

    /** The nodes that set a column's minimum in this pass, in order (sec. 3.2.2's seeds). */
    private LongArrayList seeds() {
        LongArrayList seeds = new LongArrayList();
        for (int c = 0; c < improved.length; c++) if (improved[c] == pass) seeds.add(lv.node[c]);
        long[] a = seeds.toLongArray();
        Arrays.sort(a);
        seeds.clear();
        for (int k = 0; k < a.length; k++) if (k == 0 || a[k] != a[k - 1]) seeds.add(a[k]);
        return seeds;
    }

    private static long key(int ix, int iy, int iz) {
        return ((long) iz << 42) | ((long) iy << 21) | ix;
    }

    private static int keyX(long k) {
        return (int) (k & 0x1FFFFF);
    }

    private static int keyY(long k) {
        return (int) ((k >>> 21) & 0x1FFFFF);
    }

    private static int keyZ(long k) {
        return (int) (k >>> 42);
    }

    /** Searches a node not visited before, at a spacing. */
    private void visit(int ix, int iy, int iz, int step) {
        long key = key(ix, iy, iz);
        if (!lv.visited.add(key)) return;
        double ground = g.ground[ix + iy * g.nx], cz = z0 + iz * g.cell;
        if (!(cz > ground) || cz > ground + band) return;
        Node node = new Node(step);
        lv.nodes.put(key, node);
        run(key, node);
    }

    /** The spheres of one lattice node: the first radius at the smallest size, then growing to the largest. */
    private void run(long key, Node node) {
        FlankColumns g = this.g;
        int ix = keyX(key), iy = keyY(key), iz = keyZ(key);
        double cx = g.x0 + (ix + 0.5) * g.cell, cy = g.y0 + (iy + 0.5) * g.cell, cz = z0 + iz * g.cell;
        current = node;
        out.nodes++;
        // the first radius: the one whose lower half passes under the middles of the level's smallest number of columns
        double limit = cz - z0 + Math.hypot(g.nx, g.ny) * g.cell;
        double first = startRadius(ix, iy, cx, cy, cz);
        if (!(first <= limit)) return;
        for (double r = first; r <= limit; r += dr) {
            s.sphere(cx, cy, cz, r);
            int count = bishop.split(g, s);
            out.spheres++;
            if (count == 0) continue;
            if (count > MAX_MASSES) out.tooManyMasses++;
            for (int m = 0, solved = 0; m < count && solved < MAX_MASSES; m++) {
                double am = bishop.massArea(m);
                if (am < aMin) break; // ranked by area: the rest are smaller
                solved++;
                if (am >= aMax || bishop.massCut(m)) continue;
                record(m, key);
            }
            if (bishop.massArea(0) >= aMax || bishop.massCut(0)) return;
        }
    }

    /**
     * The smallest radius whose sphere's lower half passes under the middles of {@code ceil(aMin / c²)} columns: a
     * column's middle at horizontal distance d with ground g is under it once r² &gt; d² + (cz − g)² (g below the centre)
     * or r &gt; d (g above it). The k-th smallest of these over the columns that can count; NaN where too few can.
     */
    private double startRadius(int ix, int iy, double cx, double cy, double cz) {
        FlankColumns g = this.g;
        double cell = g.cell;
        int k = (int) Math.ceil(aMin / (cell * cell) - 1e-9);
        // an upper bound: the k-th smallest is no more than the largest of any k columns', here those nearest the node
        int side = (int) Math.ceil(Math.sqrt(k)) + 2, h = side / 2;
        double bound = 0;
        int counted = 0;
        for (int j = Math.max(0, iy - h); j <= Math.min(g.ny - 1, iy + h); j++) {
            for (int i = Math.max(0, ix - h); i <= Math.min(g.nx - 1, ix + h); i++) {
                double q = rho2(g, i, j, cx, cy, cz);
                if (Double.isNaN(q)) continue;
                counted++;
                if (q > bound) bound = q;
            }
        }
        if (counted < k) {
            double dz = cz - z0, d = (h + 1) * cell * Math.sqrt(2);
            bound = Math.max(bound, d * d + dz * dz);
        }
        double reach = Math.sqrt(bound), above = cz - g.maxGround;
        if (above > 0) reach = Math.sqrt(Math.max(0, bound - above * above));
        int i0 = Math.max(0, (int) Math.floor((cx - reach - g.x0) / cell)), i1 = Math.min(g.nx - 1, (int) Math.floor((cx + reach - g.x0) / cell));
        int j0 = Math.max(0, (int) Math.floor((cy - reach - g.y0) / cell)), j1 = Math.min(g.ny - 1, (int) Math.floor((cy + reach - g.y0) / cell));
        int n = 0;
        if (rho.length < (i1 - i0 + 1) * (j1 - j0 + 1)) rho = new double[Math.max((i1 - i0 + 1) * (j1 - j0 + 1), rho.length * 3 / 2)];
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                double q = rho2(g, i, j, cx, cy, cz);
                if (q <= bound) rho[n++] = q;
            }
        }
        if (n < k) return Double.NaN;
        Arrays.sort(rho, 0, n);
        return Math.sqrt(rho[k - 1]) * (1 + 1e-9);
    }

    /** Squared radius at which the sphere's lower half first passes under a column's middle; NaN where its height is not known. */
    private static double rho2(FlankColumns g, int i, int j, double cx, double cy, double cz) {
        double ground = g.ground[i + j * g.nx];
        if (Double.isNaN(ground)) return Double.NaN;
        double dx = g.x0 + (i + 0.5) * g.cell - cx, dy = g.y0 + (j + 0.5) * g.cell - cy, d2 = dx * dx + dy * dy;
        return ground < cz ? d2 + (cz - ground) * (cz - ground) : d2;
    }

    /** Solves a mass of the last split and keeps it where it is lowest. */
    private void record(int m, long key) {
        bishop.solveMass(s, m);
        out.masses++;
        if (!s.converged || !(s.f >= 0)) {
            out.notConverged++;
            return;
        }
        double f = s.f;
        Node node = current;
        int nx = g.nx;
        for (int k = 0, n = bishop.massColumns(m); k < n; k++) {
            int c = bishop.massCell(m, k), i = c % nx, j = c / nx;
            if (i < node.i0) node.i0 = i;
            if (i > node.i1) node.i1 = i;
            if (j < node.j0) node.j0 = j;
            if (j > node.j1) node.j1 = j;
            double old = lv.f[c];
            if (!(f < old)) continue;
            if (!(f >= old * (1 - FOS_TOL))) improved[c] = pass;
            lv.f[c] = f;
            lv.v[c] = s.volume;
            lv.node[c] = key;
        }
        bishop.massCentre(s, m, centre);
        double az = Math.atan2(centre[1] - state.centreY, centre[0] - state.centreX);
        int sector = Math.floorMod((int) Math.floor((az + Math.PI / SECTORS) / (2 * Math.PI / SECTORS)), SECTORS);
        if (node.best == null) node.best = new Critical[SECTORS];
        Critical best = node.best[sector];
        if (best != null && !(f < best.f())) return;
        node.best[sector] = new Critical(s.cx, s.cy, s.cz, s.radius, f, s.fOrdinary, s.volume, bishop.massArea(m), s.weight, s.slipDirection,
                s.columns, g.cell, centre[0], centre[1], sector);
    }

    /** The result from the levels as they stand: the lowest per column, per flank and overall. */
    private Result finish(long t0) {
        Result r = out;
        FlankColumns fine = state.fine;
        java.util.ArrayList<Critical>[] perFlank = newLists();
        for (Level level : state.levels) {
            // the level's lowest per flank: over its nodes in order, the first strictly lowest
            Arrays.fill(level.best, null);
            long[] keys = level.nodes.keySet().toLongArray();
            Arrays.sort(keys);
            for (long k : keys) {
                Critical[] b = level.nodes.get(k).best;
                if (b == null) continue;
                for (int q = 0; q < SECTORS; q++) if (b[q] != null && (level.best[q] == null || b[q].f() < level.best[q].f())) level.best[q] = b[q];
            }
            for (int q = 0; q < SECTORS; q++) {
                Critical c = level.best[q];
                if (c == null) continue;
                perFlank[q].add(c);
                if (r.global == null || c.f() < r.global.f()) r.global = c;
            }
            fold(fine, level);
        }
        for (int k = 0; k < SECTORS; k++) {
            perFlank[k].sort((a, b) -> Double.compare(a.f(), b.f()));
            int keep = Math.min(PER_FLANK, perFlank[k].size());
            r.flanks[k] = perFlank[k].subList(0, keep).toArray(new Critical[0]);
        }
        r.nanos = System.nanoTime() - t0;
        out = null;
        state = null;
        lv = null;
        g = null;
        current = null;
        improved = null;
        return r;
    }

    @SuppressWarnings("unchecked")
    private static java.util.ArrayList<Critical>[] newLists() {
        java.util.ArrayList<Critical>[] l = new java.util.ArrayList[SECTORS];
        for (int k = 0; k < SECTORS; k++) l[k] = new java.util.ArrayList<>();
        return l;
    }

    /** Takes a level's minima into the input grid's columns where lower. */
    private void fold(FlankColumns fine, Level level) {
        FlankColumns g = level.g;
        int l = level.index;
        for (int j = 0; j < fine.ny; j++) {
            int lj = j >> l;
            if (lj >= g.ny) continue;
            for (int i = 0; i < fine.nx; i++) {
                int li = i >> l;
                if (li >= g.nx) continue;
                double f = level.f[li + lj * g.nx];
                int c = i + j * fine.nx;
                if (f < Double.POSITIVE_INFINITY && !(f >= out.minF[c])) {
                    out.minF[c] = (float) f;
                    out.volumeM3[c] = (float) level.v[li + lj * g.nx];
                }
            }
        }
    }
}
