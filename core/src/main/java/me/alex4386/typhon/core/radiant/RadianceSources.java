package me.alex4386.typhon.core.radiant;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * The hot surfaces of one world as one coarse, immutable set (P29): published by a volatile swap and
 * read by workers without a lock.
 *
 * <ul>
 *   <li><b>Elements</b>: the top of a molten lava column, the top of a hot deposit column, and the
 *       segments of an erupting vent's fountain: a pipe's a cylinder in slices one block high, a
 *       fissure's a curtain per segment along the strike (a thin box, P10d) in stacked pieces. Each with
 *       its centre in blocks, its net exitance E and its area. An element under {@link Radiance#Q_FLOOR}
 *       is left out.
 *   <li><b>Patches</b>: the {@link SurfaceModel} cells of 4 × 4 blocks, each with its summed power, its
 *       power-weighted centre and the largest E inside.
 *   <li>A two-level power grid over the patches: per chunk, and per 8 × 8 chunks, each with its total
 *       power and the box its patches cover. A receiver visits them nearest first ({@link RadiantField}).
 * </ul>
 *
 * Positions are blocks; lengths become real metres by the element's own {@link GeoScale}.
 */
public final class RadianceSources {
    static final byte CELL = 0, COLUMN = 1, SEGMENT = 2, CURTAIN = 3;
    /** Blocks per patch side as a shift (the surface model's cell), and the grid levels above it. */
    static final int PATCH_SHIFT = SurfaceModel.SHIFT, CHUNK_SHIFT = 4, COARSE_SHIFT = 7;

    /** What the source job copies on the world's thread, for {@link #build} on a worker. Never shared with anything that changes. */
    public static final class Copy {
        record Cell(int x, int z, int topY, double coreC, double crustM, double airC, GeoScale scale, LavaConfig config) {}

        record Column(int x, int z, int topY, double frozenC, double slabM, double frozenAtS, double volumetricHeat, double airC,
                GeoScale scale) {}

        record Vent(int x, int topY, int z, double radiusM, double heightM, double exitK, double airC, GeoScale scale) {}

        /**
         * One segment of a fissure's fountain (P10d): a curtain from the floor of its column, {@code lengthM}
         * along the strike (cos, sin) in (x, z) and {@code thicknessM} across, centred on (x, z) in blocks.
         * {@code openEnds}: {@link #OPEN_START} (at −along), {@link #OPEN_END} (at +along), where no other
         * segment of the fissure goes on.
         */
        public record Curtain(double x, int topY, double z, double lengthM, double thicknessM, double strikeRad, int openEnds, double heightM,
                double exitK, double airC, GeoScale scale) {
            public static final int OPEN_START = 1, OPEN_END = 2, OPEN_BOTH = 3;
        }

        /**
         * The molten lava tops, a field per array: a record per top and pass was made for every hot cell (performance, not
         * physics). Kept from pass to pass.
         */
        static final class Cells {
            int size;
            int[] x = new int[0], z = new int[0], topY = new int[0];
            double[] coreC = new double[0], crustM = new double[0], airC = new double[0];
            GeoScale[] scale = new GeoScale[0];
            LavaConfig[] config = new LavaConfig[0];

            int size() {
                return size;
            }

            void add(Cell c) {
                add(c.x, c.z, c.topY, c.coreC, c.crustM, c.airC, c.scale, c.config);
            }

            void add(int x, int z, int topY, double coreC, double crustM, double airC, GeoScale scale, LavaConfig config) {
                if (size == this.x.length) {
                    int n = Math.max(64, size * 2);
                    this.x = java.util.Arrays.copyOf(this.x, n);
                    this.z = java.util.Arrays.copyOf(this.z, n);
                    this.topY = java.util.Arrays.copyOf(this.topY, n);
                    this.coreC = java.util.Arrays.copyOf(this.coreC, n);
                    this.crustM = java.util.Arrays.copyOf(this.crustM, n);
                    this.airC = java.util.Arrays.copyOf(this.airC, n);
                    this.scale = java.util.Arrays.copyOf(this.scale, n);
                    this.config = java.util.Arrays.copyOf(this.config, n);
                }
                int i = size++;
                this.x[i] = x;
                this.z[i] = z;
                this.topY[i] = topY;
                this.coreC[i] = coreC;
                this.crustM[i] = crustM;
                this.airC[i] = airC;
                this.scale[i] = scale;
                this.config[i] = config;
            }

            void clear() {
                java.util.Arrays.fill(scale, 0, size, null);
                java.util.Arrays.fill(config, 0, size, null);
                size = 0;
            }
        }

        /** The hot deposit tops, as {@link Cells}. */
        static final class Columns {
            int size;
            int[] x = new int[0], z = new int[0], topY = new int[0];
            double[] frozenC = new double[0], slabM = new double[0], frozenAtS = new double[0], volumetricHeat = new double[0], airC = new double[0];
            GeoScale[] scale = new GeoScale[0];

            int size() {
                return size;
            }

            void add(Column c) {
                add(c.x, c.z, c.topY, c.frozenC, c.slabM, c.frozenAtS, c.volumetricHeat, c.airC, c.scale);
            }

            void add(int x, int z, int topY, double frozenC, double slabM, double frozenAtS, double volumetricHeat, double airC, GeoScale scale) {
                if (size == this.x.length) {
                    int n = Math.max(64, size * 2);
                    this.x = java.util.Arrays.copyOf(this.x, n);
                    this.z = java.util.Arrays.copyOf(this.z, n);
                    this.topY = java.util.Arrays.copyOf(this.topY, n);
                    this.frozenC = java.util.Arrays.copyOf(this.frozenC, n);
                    this.slabM = java.util.Arrays.copyOf(this.slabM, n);
                    this.frozenAtS = java.util.Arrays.copyOf(this.frozenAtS, n);
                    this.volumetricHeat = java.util.Arrays.copyOf(this.volumetricHeat, n);
                    this.airC = java.util.Arrays.copyOf(this.airC, n);
                    this.scale = java.util.Arrays.copyOf(this.scale, n);
                }
                int i = size++;
                this.x[i] = x;
                this.z[i] = z;
                this.topY[i] = topY;
                this.frozenC[i] = frozenC;
                this.slabM[i] = slabM;
                this.frozenAtS[i] = frozenAtS;
                this.volumetricHeat[i] = volumetricHeat;
                this.airC[i] = airC;
                this.scale[i] = scale;
            }

            void clear() {
                java.util.Arrays.fill(scale, 0, size, null);
                size = 0;
            }
        }

        final Cells cells = new Cells();
        final Columns columns = new Columns();
        final ArrayList<Vent> vents = new ArrayList<>();
        final ArrayList<Curtain> curtains = new ArrayList<>();
        /** The world's clock when the copy began (s), the ledger's ground diffusivity (m²/s), and the deposits' surface. */
        double clockS, diffusivity;
        LavaConfig surface = new LavaConfig();

        /**
         * Whether a build may still read the copy: a pass's copy is used again by the next pass once its build is done
         * ({@link #clear}).
         */
        volatile boolean busy;

        /** Empties the copy for the next pass, keeping its arrays. */
        void clear() {
            cells.clear();
            columns.clear();
            vents.clear();
            curtains.clear();
        }

        public int cells() {
            return cells.size();
        }

        public int columns() {
            return columns.size();
        }

        public int vents() {
            return vents.size();
        }

        public int curtains() {
            return curtains.size();
        }
    }

    public static final RadianceSources EMPTY = build(new Copy());

    // ---- elements, ordered by patch ----
    final int elements;
    final byte[] type;
    /** Centre in blocks: for a top, its middle at the top face; for a fountain segment, the middle of the segment on the vent's axis. */
    final double[] ex, ey, ez;
    /** Net exitance (W/m²), radiating area (m²; the lateral area of a fountain segment), segment radius and height (m). */
    final double[] e, area, radiusM, heightM;
    final int[] scale;
    /** Whether a fountain segment is the top one of its vent: its upper end is open and radiates as a disc (a curtain's as a rectangle). */
    final boolean[] cap;
    /**
     * Of a curtain element: half its length along the strike (m; {@link #radiusM} holds half its
     * thickness), the strike's (cos, sin) in (x, z), and which ends are open ({@link Copy.Curtain#OPEN_START}, {@link Copy.Curtain#OPEN_END}).
     */
    final double[] halfLengthM, strikeX, strikeZ;
    final byte[] ends;
    final GeoScale[] scales;

    // ---- the three levels: patches (0), chunks (1), coarse cells (2) ----
    /** Box each node's elements cover (blocks), and its power (W). */
    final double[][] x0 = new double[3][], x1 = new double[3][], z0 = new double[3][], z1 = new double[3][], power = new double[3][];
    /** Children of chunks (patch indices) and of coarse cells (chunk indices). */
    final int[][][] children = new int[3][][];
    /**
     * Per patch: first element and count, power of its tops alone, the power-weighted centre of its tops
     * (of its segments when it has no tops), highest top, largest E, scale.
     */
    final int[] first, count, patchScale;
    final double[] planarPower, cx, cy, cz, topY, maxE;
    final double totalPower;
    /** The least metres per block of every element: block distances times this are never longer than the real ones. */
    final double minBlockM;

    private RadianceSources(Copy copy) {
        IdentityHashMap<GeoScale, Integer> scaleIndex = new IdentityHashMap<>();
        ArrayList<GeoScale> scaleList = new ArrayList<>();
        int n = copy.cells.size() + copy.columns.size();
        for (Copy.Vent v : copy.vents) n += (int) Math.ceil(v.heightM / v.scale.metresPerBlock());
        for (Copy.Curtain c : copy.curtains) n += (int) Math.ceil(c.heightM / curtainStepM(c));
        byte[] t = new byte[n];
        double[] x = new double[n], y = new double[n], z = new double[n], ee = new double[n], a = new double[n], r = new double[n],
                h = new double[n];
        int[] s = new int[n];
        boolean[] c0 = new boolean[n];
        double[] hl = new double[n], sx0 = new double[n], sz0 = new double[n];
        byte[] en = new byte[n];
        int m = 0;
        Copy.Cells cells = copy.cells;
        for (int i = 0; i < cells.size; i++) {
            double air = cells.airC[i] + Radiance.ZERO_C;
            LavaConfig config = cells.config[i];
            double exitance = Radiance.netExitance(config.emissivity, Radiance.lavaSurfaceK(cells.coreC[i], cells.crustM[i], cells.airC[i], config), air);
            if (!(exitance >= Radiance.Q_FLOOR)) continue;
            double bm = cells.scale[i].metresPerBlock();
            t[m] = CELL;
            x[m] = cells.x[i] + 0.5;
            y[m] = cells.topY[i];
            z[m] = cells.z[i] + 0.5;
            ee[m] = exitance;
            a[m] = bm * bm;
            s[m++] = index(scaleIndex, scaleList, cells.scale[i]);
        }
        LavaConfig surface = copy.surface;
        Copy.Columns columns = copy.columns;
        for (int i = 0; i < columns.size; i++) {
            double surfaceK = Radiance.depositSurfaceK(columns.frozenC[i], columns.slabM[i], copy.clockS - columns.frozenAtS[i], copy.diffusivity,
                    columns.volumetricHeat[i], columns.airC[i], surface.emissivity, surface.convectionWPerM2K);
            double exitance = Radiance.netExitance(surface.emissivity, surfaceK, columns.airC[i] + Radiance.ZERO_C);
            if (!(exitance >= Radiance.Q_FLOOR)) continue;
            double bm = columns.scale[i].metresPerBlock();
            t[m] = COLUMN;
            x[m] = columns.x[i] + 0.5;
            y[m] = columns.topY[i] + 1;
            z[m] = columns.z[i] + 0.5;
            ee[m] = exitance;
            a[m] = bm * bm;
            s[m++] = index(scaleIndex, scaleList, columns.scale[i]);
        }
        for (Copy.Vent v : copy.vents) {
            double exitance = Radiance.netExitance(surface.emissivity, v.exitK, v.airC + Radiance.ZERO_C);
            if (!(exitance >= Radiance.Q_FLOOR) || !(v.radiusM > 0)) continue;
            // segments one block high by the vent's scale, the last one what is left: they add up to the fountain
            double bm = v.scale.metresPerBlock();
            int segments = (int) Math.ceil(v.heightM / bm), si = index(scaleIndex, scaleList, v.scale);
            for (int i = 0; i < segments; i++) {
                double dh = Math.min(bm, v.heightM - i * bm);
                if (!(dh > 0)) continue;
                t[m] = SEGMENT;
                x[m] = v.x + 0.5;
                y[m] = v.topY + (i * bm + dh / 2) / bm;
                z[m] = v.z + 0.5;
                ee[m] = exitance;
                r[m] = v.radiusM;
                h[m] = dh;
                a[m] = 2 * Math.PI * v.radiusM * dh;
                if (i == segments - 1) {
                    // the open upper end: a disc of the fountain's radius
                    c0[m] = true;
                    a[m] += Math.PI * v.radiusM * v.radiusM;
                }
                s[m++] = si;
            }
        }
        for (Copy.Curtain c : copy.curtains) {
            double exitance = Radiance.netExitance(surface.emissivity, c.exitK, c.airC + Radiance.ZERO_C);
            if (!(exitance >= Radiance.Q_FLOOR) || !(c.lengthM > 0) || !(c.thicknessM > 0)) continue;
            // stacked elements about as tall as the segment is long, the last what is left: they add up to the curtain
            double bm = c.scale.metresPerBlock(), step = curtainStepM(c), cos = Math.cos(c.strikeRad), sin = Math.sin(c.strikeRad);
            int stack = (int) Math.ceil(c.heightM / step), si = index(scaleIndex, scaleList, c.scale);
            for (int i = 0; i < stack; i++) {
                double dh = Math.min(step, c.heightM - i * step);
                if (!(dh > 0)) continue;
                t[m] = CURTAIN;
                x[m] = c.x;
                y[m] = c.topY + (i * step + dh / 2) / bm;
                z[m] = c.z;
                ee[m] = exitance;
                r[m] = c.thicknessM / 2;
                h[m] = dh;
                hl[m] = c.lengthM / 2;
                sx0[m] = cos;
                sz0[m] = sin;
                en[m] = (byte) c.openEnds;
                // both faces, and the ends that are open
                a[m] = 2 * c.lengthM * dh + Integer.bitCount(c.openEnds & 3) * c.thicknessM * dh;
                if (i == stack - 1) {
                    c0[m] = true;
                    a[m] += c.lengthM * c.thicknessM;
                }
                s[m++] = si;
            }
        }
        scales = scaleList.toArray(new GeoScale[0]);
        double least = Double.POSITIVE_INFINITY;
        for (GeoScale g : scales) least = Math.min(least, g.metresPerBlock());
        minBlockM = least;

        // patches: count the elements of each, then lay them out patch by patch
        Long2IntOpenHashMap patchOf = new Long2IntOpenHashMap();
        patchOf.defaultReturnValue(-1);
        int[] patchOfElement = new int[m];
        ArrayList<Long> patchKeys = new ArrayList<>();
        for (int i = 0; i < m; i++) {
            long key = Keys.column((int) Math.floor(x[i]) >> PATCH_SHIFT, (int) Math.floor(z[i]) >> PATCH_SHIFT);
            int p = patchOf.get(key);
            if (p < 0) {
                patchOf.put(key, p = patchKeys.size());
                patchKeys.add(key);
            }
            patchOfElement[i] = p;
        }
        int patches = patchKeys.size();
        first = new int[patches];
        count = new int[patches];
        for (int i = 0; i < m; i++) count[patchOfElement[i]]++;
        for (int p = 1; p < patches; p++) first[p] = first[p - 1] + count[p - 1];
        int[] at = first.clone();
        elements = m;
        type = new byte[m];
        ex = new double[m];
        ey = new double[m];
        ez = new double[m];
        e = new double[m];
        area = new double[m];
        radiusM = new double[m];
        heightM = new double[m];
        scale = new int[m];
        cap = new boolean[m];
        halfLengthM = new double[m];
        strikeX = new double[m];
        strikeZ = new double[m];
        ends = new byte[m];
        for (int i = 0; i < m; i++) {
            int j = at[patchOfElement[i]]++;
            type[j] = t[i];
            ex[j] = x[i];
            ey[j] = y[i];
            ez[j] = z[i];
            e[j] = ee[i];
            area[j] = a[i];
            radiusM[j] = r[i];
            heightM[j] = h[i];
            scale[j] = s[i];
            cap[j] = c0[i];
            halfLengthM[j] = hl[i];
            strikeX[j] = sx0[i];
            strikeZ[j] = sz0[i];
            ends[j] = en[i];
        }
        patchScale = new int[patches];
        planarPower = new double[patches];
        cx = new double[patches];
        cy = new double[patches];
        cz = new double[patches];
        topY = new double[patches];
        maxE = new double[patches];
        double[] px0 = new double[patches], px1 = new double[patches], pz0 = new double[patches], pz1 = new double[patches],
                pp = new double[patches];
        double total = 0;
        for (int p = 0; p < patches; p++) {
            double sum = 0, sx = 0, sy = 0, sz = 0, top = Double.NaN, most = 0, planar = 0, tx = 0, ty = 0, tz = 0;
            double bx0 = Double.POSITIVE_INFINITY, bx1 = Double.NEGATIVE_INFINITY, bz0 = Double.POSITIVE_INFINITY, bz1 = Double.NEGATIVE_INFINITY;
            for (int j = first[p]; j < first[p] + count[p]; j++) {
                double w = e[j] * area[j];
                sum += w;
                sx += w * ex[j];
                sy += w * ey[j];
                sz += w * ez[j];
                most = Math.max(most, e[j]);
                double hx, hz;
                if (type[j] == CURTAIN) {
                    double bm = scales[scale[j]].metresPerBlock();
                    hx = (Math.abs(strikeX[j]) * halfLengthM[j] + Math.abs(strikeZ[j]) * radiusM[j]) / bm;
                    hz = (Math.abs(strikeZ[j]) * halfLengthM[j] + Math.abs(strikeX[j]) * radiusM[j]) / bm;
                } else {
                    hx = hz = type[j] == SEGMENT ? radiusM[j] / scales[scale[j]].metresPerBlock() : 0.5;
                }
                bx0 = Math.min(bx0, ex[j] - hx);
                bx1 = Math.max(bx1, ex[j] + hx);
                bz0 = Math.min(bz0, ez[j] - hz);
                bz1 = Math.max(bz1, ez[j] + hz);
                if (!fountain(type[j])) {
                    planar += w;
                    tx += w * ex[j];
                    ty += w * ey[j];
                    tz += w * ez[j];
                    top = top == top ? Math.max(top, ey[j]) : ey[j];
                }
            }
            patchScale[p] = scale[first[p]];
            pp[p] = sum;
            planarPower[p] = planar;
            // the far form stands the tops alone at this centre: fountain segments, high above them, must not pull it up
            cx[p] = planar > 0 ? tx / planar : sx / sum;
            cy[p] = planar > 0 ? ty / planar : sy / sum;
            cz[p] = planar > 0 ? tz / planar : sz / sum;
            topY[p] = top;
            maxE[p] = most;
            px0[p] = bx0;
            px1[p] = bx1;
            pz0[p] = bz0;
            pz1[p] = bz1;
            total += sum;
        }
        totalPower = total;
        x0[0] = px0;
        x1[0] = px1;
        z0[0] = pz0;
        z1[0] = pz1;
        power[0] = pp;
        long[] keys = new long[patches];
        for (int p = 0; p < patches; p++) keys[p] = patchKeys.get(p);
        long[] chunkKeys = group(1, keys, CHUNK_SHIFT - PATCH_SHIFT);
        group(2, chunkKeys, COARSE_SHIFT - CHUNK_SHIFT);
    }

    /** Groups the nodes of the level below by their key shifted right: the next level's nodes, their boxes, power and children. */
    private long[] group(int level, long[] below, int shift) {
        Long2IntOpenHashMap of = new Long2IntOpenHashMap();
        of.defaultReturnValue(-1);
        ArrayList<Long> keys = new ArrayList<>();
        int[] parent = new int[below.length];
        for (int i = 0; i < below.length; i++) {
            long key = Keys.column(Keys.columnX(below[i]) >> shift, Keys.columnZ(below[i]) >> shift);
            int p = of.get(key);
            if (p < 0) {
                of.put(key, p = keys.size());
                keys.add(key);
            }
            parent[i] = p;
        }
        int n = keys.size();
        int[] sizes = new int[n];
        for (int p : parent) sizes[p]++;
        int[][] kids = new int[n][];
        for (int p = 0; p < n; p++) kids[p] = new int[sizes[p]];
        int[] fill = new int[n];
        double[] bx0 = new double[n], bx1 = new double[n], bz0 = new double[n], bz1 = new double[n], pw = new double[n];
        java.util.Arrays.fill(bx0, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(bz0, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(bx1, Double.NEGATIVE_INFINITY);
        java.util.Arrays.fill(bz1, Double.NEGATIVE_INFINITY);
        int lower = level - 1;
        for (int i = 0; i < below.length; i++) {
            int p = parent[i];
            kids[p][fill[p]++] = i;
            bx0[p] = Math.min(bx0[p], x0[lower][i]);
            bx1[p] = Math.max(bx1[p], x1[lower][i]);
            bz0[p] = Math.min(bz0[p], z0[lower][i]);
            bz1[p] = Math.max(bz1[p], z1[lower][i]);
            pw[p] += power[lower][i];
        }
        x0[level] = bx0;
        x1[level] = bx1;
        z0[level] = bz0;
        z1[level] = bz1;
        power[level] = pw;
        children[level] = kids;
        long[] out = new long[n];
        for (int p = 0; p < n; p++) out[p] = keys.get(p);
        return out;
    }

    /** Whether an element is part of a fountain (a pipe's segment or a curtain's), not a top. */
    static boolean fountain(byte type) {
        return type == SEGMENT || type == CURTAIN;
    }

    /**
     * Height of a curtain's stacked elements (m): about as tall as the segment is long, so each is
     * about square and its one shielding ray stands for no more than its pipe's would over a segment's
     * length; at least one block (chosen).
     */
    static double curtainStepM(Copy.Curtain c) {
        return Math.max(c.scale.metresPerBlock(), c.lengthM);
    }

    private static int index(IdentityHashMap<GeoScale, Integer> index, List<GeoScale> list, GeoScale scale) {
        Integer i = index.get(scale);
        if (i != null) return i;
        index.put(scale, list.size());
        list.add(scale);
        return list.size() - 1;
    }

    /** Builds the set from a copy: solves every surface, leaves out what is under the floor, and groups the rest. Pure; for a worker. */
    public static RadianceSources build(Copy copy) {
        return new RadianceSources(copy);
    }

    public boolean isEmpty() {
        return elements == 0;
    }

    /** Elements (tops and fountain segments) in the set. */
    public int elements() {
        return elements;
    }

    public int patches() {
        return first.length;
    }

    /** Power of every element (W). */
    public double totalPowerW() {
        return totalPower;
    }

    /** Horizontal distance (blocks) from a point to a node's box. */
    double boxDistance(int level, int i, double x, double z) {
        double dx = Math.max(0, Math.max(x0[level][i] - x, x - x1[level][i]));
        double dz = Math.max(0, Math.max(z0[level][i] - z, z - z1[level][i]));
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Whether a receiver at (x, z) may get at least the floor: all the power, at the distance of the
     * nearest coarse cell, with cos = 1 and τ = 1. A receiver that may not needs no rays.
     */
    public boolean reaches(double x, double z) {
        if (elements == 0) return false;
        double nearest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < power[2].length; i++) nearest = Math.min(nearest, boxDistance(2, i, x, z));
        double d = nearest * minBlockM;
        return totalPower / (Math.PI * d * d) >= Radiance.Q_FLOOR;
    }
}
