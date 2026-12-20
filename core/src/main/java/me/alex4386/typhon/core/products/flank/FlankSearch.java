package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Arrays;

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
        /** Wall time of the search (ns). */
        public long nanos;

        Result(FlankColumns g) {
            nx = g.nx;
            ny = g.ny;
            cell = g.cell;
            x0 = g.x0;
            y0 = g.y0;
            minF = new float[nx * ny];
            volumeM3 = new float[nx * ny];
            Arrays.fill(minF, Float.NaN);
            Arrays.fill(volumeM3, Float.NaN);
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
    }

    private final Bishop3D bishop = new Bishop3D();
    private final TrialSurface s = new TrialSurface();
    private final double[] centre = new double[2];
    private double[] rho = new double[0];

    // the level being searched
    private FlankColumns g;
    private int level;
    private double aMin, aMax, dr, band, z0, centreX, centreY;
    private int nz;
    private double[] levelF, levelV;
    private long[] levelNode;
    private int[] improved;
    private int pass;
    private final LongOpenHashSet visited = new LongOpenHashSet();
    private Critical[] levelBest = new Critical[SECTORS];
    private Result out;

    /**
     * Searches the ground.
     *
     * @param fine the ground on its finest columns, corners set
     * @param centreX the volcano's centre (m), for the flanks
     * @param maxAreaM2 horizontal area of the largest mass searched: the edifice's footprint
     */
    public Result search(FlankColumns fine, double centreX, double centreY, double maxAreaM2) {
        long t0 = System.nanoTime();
        out = new Result(fine);
        this.centreX = centreX;
        this.centreY = centreY;
        java.util.ArrayList<Critical>[] perFlank = newLists();
        FlankColumns g = fine;
        for (int l = 0; ; l++) {
            double c2 = g.cell * g.cell, lo = MIN_COLUMNS * c2, hi = Math.min(LEVEL_SPAN * lo, maxAreaM2);
            if (!(lo < hi) || g.nx < 3 || g.ny < 3) break;
            searchLevel(g, l, lo, hi);
            fold(fine, g, l);
            for (int k = 0; k < SECTORS; k++) if (levelBest[k] != null) perFlank[k].add(levelBest[k]);
            out.levels++;
            if (LEVEL_SPAN * lo >= maxAreaM2) break;
            g = g.coarsen();
        }
        for (int k = 0; k < SECTORS; k++) {
            perFlank[k].sort((a, b) -> Double.compare(a.f(), b.f()));
            int keep = Math.min(PER_FLANK, perFlank[k].size());
            out.flanks[k] = perFlank[k].subList(0, keep).toArray(new Critical[0]);
        }
        out.nanos = System.nanoTime() - t0;
        Result r = out;
        out = null;
        this.g = null;
        return r;
    }

    @SuppressWarnings("unchecked")
    private static java.util.ArrayList<Critical>[] newLists() {
        java.util.ArrayList<Critical>[] l = new java.util.ArrayList[SECTORS];
        for (int k = 0; k < SECTORS; k++) l[k] = new java.util.ArrayList<>();
        return l;
    }

    private void searchLevel(FlankColumns g, int l, double lo, double hi) {
        this.g = g;
        level = l;
        aMin = lo;
        aMax = hi;
        dr = g.cell * RADIUS_STEP;
        band = HEIGHT_FACTOR * Math.sqrt(hi / Math.PI);
        int n = g.nx * g.ny;
        double low = Double.POSITIVE_INFINITY;
        for (double h : g.ground) if (h < low) low = h;
        if (!(low < Double.POSITIVE_INFINITY)) return;
        z0 = low;
        nz = (int) Math.ceil((g.maxGround + band - z0) / g.cell) + 1;
        levelF = new double[n];
        levelV = new double[n];
        levelNode = new long[n];
        improved = new int[n];
        Arrays.fill(levelF, Double.POSITIVE_INFINITY);
        Arrays.fill(levelBest, null);
        visited.clear();
        int step = COARSE * FINEST;
        while (step > FINEST && (g.nx / step < MIN_COARSE_NODES || g.ny / step < MIN_COARSE_NODES)) step >>= 1;
        pass = 1;
        for (int iz = 0; iz < nz; iz += step) {
            for (int iy = 0; iy < g.ny; iy += step) {
                for (int ix = 0; ix < g.nx; ix += step) {
                    long key = key(ix, iy, iz);
                    visited.add(key);
                    node(ix, iy, iz, key);
                }
            }
        }
        LongArrayList seeds = seeds();
        while (step > FINEST && !seeds.isEmpty()) {
            int half = step / 2;
            pass++;
            for (int k = 0; k < seeds.size(); k++) {
                long seed = seeds.getLong(k);
                int sx = keyX(seed), sy = keyY(seed), sz = keyZ(seed);
                for (int dz = -half; dz <= half; dz += half) {
                    for (int dy = -half; dy <= half; dy += half) {
                        for (int dx = -half; dx <= half; dx += half) {
                            int ix = sx + dx, iy = sy + dy, iz = sz + dz;
                            if (ix < 0 || iy < 0 || iz < 0 || ix >= g.nx || iy >= g.ny || iz >= nz) continue;
                            long key = key(ix, iy, iz);
                            if (!visited.add(key)) continue;
                            node(ix, iy, iz, key);
                        }
                    }
                }
            }
            seeds = seeds();
            step = half;
            }
    }

    /** The nodes that set a column's minimum in this pass, in order (sec. 3.2.2's seeds). */
    private LongArrayList seeds() {
        LongArrayList seeds = new LongArrayList();
        for (int c = 0; c < improved.length; c++) if (improved[c] == pass) seeds.add(levelNode[c]);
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

    /** The spheres of one lattice node: the first radius at the smallest size, then growing to the largest. */
    private void node(int ix, int iy, int iz, long key) {
        FlankColumns g = this.g;
        double ground = g.ground[ix + iy * g.nx];
        double cx = g.x0 + (ix + 0.5) * g.cell, cy = g.y0 + (iy + 0.5) * g.cell, cz = z0 + iz * g.cell;
        if (!(cz > ground) || cz > ground + band) return;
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
        for (int k = 0, n = bishop.massColumns(m); k < n; k++) {
            int c = bishop.massCell(m, k);
            double old = levelF[c];
            if (!(f < old)) continue;
            if (!(f >= old * (1 - FOS_TOL))) improved[c] = pass;
            levelF[c] = f;
            levelV[c] = s.volume;
            levelNode[c] = key;
        }
        bishop.massCentre(s, m, centre);
        double az = Math.atan2(centre[1] - centreY, centre[0] - centreX);
        int sector = Math.floorMod((int) Math.floor((az + Math.PI / SECTORS) / (2 * Math.PI / SECTORS)), SECTORS);
        Critical best = levelBest[sector];
        boolean globalBest = out.global == null || f < out.global.f();
        if (best != null && !(f < best.f()) && !globalBest) return;
        Critical c = new Critical(s.cx, s.cy, s.cz, s.radius, f, s.fOrdinary, s.volume, bishop.massArea(m), s.weight, s.slipDirection,
                s.columns, g.cell, centre[0], centre[1], sector);
        if (best == null || f < best.f()) levelBest[sector] = c;
        if (globalBest) out.global = c;
    }

    /** Takes a level's minima into the input grid's columns where lower. */
    private void fold(FlankColumns fine, FlankColumns g, int l) {
        if (levelF == null) return;
        for (int j = 0; j < fine.ny; j++) {
            int lj = j >> l;
            if (lj >= g.ny) continue;
            for (int i = 0; i < fine.nx; i++) {
                int li = i >> l;
                if (li >= g.nx) continue;
                double f = levelF[li + lj * g.nx];
                int c = i + j * fine.nx;
                if (f < Double.POSITIVE_INFINITY && !(f >= out.minF[c])) {
                    out.minF[c] = (float) f;
                    out.volumeM3[c] = (float) levelV[li + lj * g.nx];
                }
            }
        }
        levelF = null;
    }
}
