package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.stress.Okada85;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Ground deformation as a vector per surface column: east (+x), north (−z) and up, in metres,
 * accumulated from every change of the plumbing below — Mogi for a volume change at a point
 * (reservoir pressure, displaced cells), an opening rectangle of Okada (1985) for a dike or a sill
 * (the same rectangles {@code StressField} takes for them), and Okada's point sources, or rectangles
 * near the surface, for the failures of the crust. Kept per 16 × 16 block cell in the 2D region layer
 * {@code deform.columns}. It marks the cells it changes for {@link DeformationWriter}, which keeps
 * what has been written to each block column and what is owed; a failed patch that breaks the surface
 * books its step at the trace there.
 */
public final class Deformation {
    /** Cells of 16 blocks; a source reaches {@link #REACH_DEPTHS} depths, at most {@link #MAX_REACH_CELLS} cells (truncated beyond: flagged). */
    public static final int CELL_SHIFT = 4;
    static final double REACH_DEPTHS = 4;
    static final int MAX_REACH_CELLS = 48, SIDE = 1 << (Keys.REGION_SHIFT - CELL_SHIFT);
    /**
     * A failed patch whose shallowest point is within this many patch sides of the surface is a
     * rectangle, deeper ones are point sources (numerical, flagged): a point source gives no step at
     * the surface, a finite patch that reaches it does, and further down the two agree.
     */
    static final double SURFACE_PATCH_SIDES = 1;
    /**
     * What one cell of a source costs (ns, with its patch lookup): Mogi, an Okada point source and a
     * rectangle's four corners. Measured on the development machine, 25, 180 and 450 ns (flagged:
     * hardware differs); {@link #drain} charges a row of them in {@code StepBudget} units of about a
     * microsecond.
     */
    static final int MOGI_NS = 30, POINT_NS = 200, RECTANGLE_NS = 500;

    static final class Patch {
        final long key;
        final float[] east = new float[SIDE * SIDE], north = new float[SIDE * SIDE], up = new float[SIDE * SIDE];
        /** Cells changed since the writer last looked ({@link #changedPatches}). */
        final long[] changed = new long[SIDE * SIDE >> 6];
        boolean dirty, used, anyChanged;

        Patch(long key) {
            this.key = key;
        }
    }

    private final class Layer implements RegionLayer<Patch> {
        @Override
        public String id() {
            return "deform.columns";
        }

        @Override
        public int version() {
            return 1;
        }

        @Override
        public Patch empty(long regionKey) {
            return new Patch(regionKey);
        }

        @Override
        public boolean isEmpty(Patch p) {
            return !p.used;
        }

        @Override
        public boolean keep(Patch p) {
            return true;
        }

        @Override
        public void write(Patch p, DataOutput out) throws IOException {
            for (int i = 0; i < p.up.length; i++) {
                out.writeFloat(p.east[i]);
                out.writeFloat(p.north[i]);
                out.writeFloat(p.up[i]);
            }
        }

        @Override
        public Patch read(long regionKey, DataInput in) throws IOException {
            if (Keys.regionY(regionKey) != 0) throw new IOException("a deformation patch outside region y 0");
            Patch p = new Patch(regionKey);
            p.used = true;
            for (int i = 0; i < p.up.length; i++) {
                p.east[i] = in.readFloat();
                p.north[i] = in.readFloat();
                p.up[i] = in.readFloat();
                if (!Float.isFinite(p.east[i]) || !Float.isFinite(p.north[i]) || !Float.isFinite(p.up[i])) throw new IOException("a displacement that is not a number");
            }
            return p;
        }

        @Override
        public boolean reconcile(Patch region, long sectionKey, HostWorld world) {
            return false;
        }
    }

    private final LayerStore<Patch> layer;
    /** One displacement at a time: the rows of the sources run one after another. */
    private final double[] scratch = new double[3];
    private final Long2ObjectOpenHashMap<Patch> patches = new Long2ObjectOpenHashMap<>();
    /** Patches with cells changed since the writer last looked, in the order they changed. */
    final java.util.ArrayList<Patch> changedPatches = new java.util.ArrayList<>();
    /** Who keeps what is written to the blocks: it takes the trace steps. Null: no one (they are dropped). */
    DeformationWriter writer;
    /** The displacements on either side of a trace. */
    private final double[] plus = new double[3], minus = new double[3];
    /** Sources applied and cells touched, for the benchmark. */
    public long sources, cellsTouched;

    public Deformation(WorldStore store) {
        Layer l = new Layer();
        layer = store == null ? LayerStore.inMemory(l) : store.layer(l);
        for (long key : layer.stored()) patches.put(key, layer.region(key));
    }

    Patch patch(int cellX, int cellZ, boolean make) {
        long key = Keys.region(cellX >> (Keys.REGION_SHIFT - CELL_SHIFT), 0, cellZ >> (Keys.REGION_SHIFT - CELL_SHIFT));
        Patch p = patches.get(key);
        if (p == null && make) patches.put(key, p = layer.region(key));
        return p;
    }

    private void add(int cellX, int cellZ, double east, double north, double up) {
        Patch p = patch(cellX, cellZ, true);
        int i = (cellZ & SIDE - 1) * SIDE + (cellX & SIDE - 1);
        p.east[i] += (float) east;
        p.north[i] += (float) north;
        p.up[i] += (float) up;
        p.used = p.dirty = true;
        p.changed[i >> 6] |= 1L << i;
        if (!p.anyChanged) {
            p.anyChanged = true;
            changedPatches.add(p);
        }
        cellsTouched++;
    }

    /**
     * A volume change at a point (Mogi 1958): u = (1 − ν) ΔV / π × (e, n, d) / (d² + r²)^(3/2).
     *
     * @param x block coordinates of the source
     * @param depthM its depth below the surface (m)
     * @param metresPerBlock the horizontal scale
     */
    public void mogi(double x, double z, double depthM, double volumeChangeM3, double poisson, double metresPerBlock) {
        if (volumeChangeM3 == 0 || !(depthM > 0)) return;
        sources++;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, c = (1 - poisson) * volumeChangeM3 / Math.PI;
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil(REACH_DEPTHS * depthM / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        queue(reach, MOGI_NS, dz -> {
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, s = ((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                double q = depthM * depthM + e * e + s * s, g = c / (q * Math.sqrt(q));
                add(cx + dx, cz + dz, g * e, -g * s, g * depthM);
            }
        });
    }

    /**
     * An opening vertical dike: the rectangle {@code StressField.dike} takes for it, from its top to its
     * bottom and {@code lengthM} along the strike (Okada 1985, eq. 27). The walls move apart, the ground
     * rises beside the dike and sinks over it; beyond its ends the field falls off as the paper's does.
     *
     * @param strikeRad from +x towards +z
     * @param lengthM along the strike, centred on x, z
     * @param topDepthM depth of its top and bottom below the surface (m)
     */
    public void dike(double x, double z, double strikeRad, double lengthM, double topDepthM, double bottomDepthM, double openingM,
                     double poisson, double metresPerBlock) {
        if (openingM == 0 || !(lengthM > 0)) return;
        double top = Math.max(0, topDepthM), bottom = Math.max(top + 1, bottomDepthM);
        rectangle(x, z, strikeRad, Math.PI / 2, -lengthM / 2, lengthM / 2, 0, bottom - top, bottom, 0, 0, openingM, poisson,
                metresPerBlock, false);
    }

    /**
     * A sill that gained {@code volumeChangeM3}: the horizontal square of its area that
     * {@code StressField.sill} takes for it, opening by the volume over that area (Okada 1985, eq. 27
     * with δ = 0). A shallow sill lifts up to about twice what a Mogi source of the same volume would.
     *
     * @param depthM depth of the sill below the surface (m)
     */
    public void sill(double x, double z, double depthM, double radiusM, double volumeChangeM3, double poisson, double metresPerBlock) {
        if (volumeChangeM3 == 0 || !(depthM > 0)) return;
        if (!(radiusM > 0)) {
            tensile(x, z, depthM, 0, 0, volumeChangeM3, 0, poisson, metresPerBlock);
            return;
        }
        double side = radiusM * Math.sqrt(Math.PI);
        rectangle(x, z, 0, 0, -side / 2, side / 2, -side / 2, side / 2, depthM, 0, 0, volumeChangeM3 / (side * side), poisson,
                metresPerBlock, false);
    }

    /**
     * Slip on a small fault: what one failure of the crust moves at the surface. A patch near the
     * surface ({@link #SURFACE_PATCH_SIDES}) is the square of its area, cut at the surface, so a patch
     * that reaches it leaves a step; a deeper one is Okada's (1985) point shear source.
     *
     * @param x block coordinates of the patch's centre; {@code depthM} below the surface
     * @param strikeRad from +x towards +z, the plane dipping to its right; {@code rakeRad} of the hanging wall's slip
     * @param radiusM of the patch; its potency is slip × π r²
     */
    public void shear(double x, double z, double depthM, double strikeRad, double dipRad, double rakeRad, double slipM, double radiusM,
                      double poisson, double metresPerBlock) {
        if (slipM == 0 || !(depthM > 0) || rakeRad != rakeRad) return;
        double side = radiusM * Math.sqrt(Math.PI);
        if (nearSurface(depthM, dipRad, side)) {
            rectangle(x, z, strikeRad, dipRad, -side / 2, side / 2, -side / 2, side / 2, depthM, slipM * Math.cos(rakeRad),
                    slipM * Math.sin(rakeRad), 0, poisson, metresPerBlock, true);
            return;
        }
        double potencyM3 = slipM * Math.PI * radiusM * radiusM;
        sources++;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil(REACH_DEPTHS * depthM / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        queue(reach, POINT_NS, dz -> {
            double[] u = scratch;
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, n = -((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                Okada85.pointShear(e * se + n * sn, -e * sn + n * se, depthM, dipRad, rakeRad, potencyM3, poisson, u);
                add(cx + dx, cz + dz, u[0] * se - u[1] * sn, u[0] * sn + u[1] * se, u[2]);
            }
        });
    }

    /**
     * A small crack that opens: what one opening failure of the crust moves at the surface. Its moment
     * tensor is ΔV (λ I + 2μ n n), not a Mogi source's, so a vertical crack lets the ground over it
     * sink. Near the surface it is a rectangle as in {@link #shear}, else Okada's (1985) point crack.
     *
     * @param x block coordinates of the patch's centre; {@code depthM} below the surface
     * @param strikeRad from +x towards +z, the plane dipping {@code dipRad} to its right
     * @param radiusM of the patch; 0 for a point crack of potency {@code openingM}
     */
    public void tensile(double x, double z, double depthM, double strikeRad, double dipRad, double openingM, double radiusM,
                        double poisson, double metresPerBlock) {
        if (openingM == 0 || !(depthM > 0)) return;
        double side = radiusM * Math.sqrt(Math.PI);
        if (radiusM > 0 && nearSurface(depthM, dipRad, side)) {
            rectangle(x, z, strikeRad, dipRad, -side / 2, side / 2, -side / 2, side / 2, depthM, 0, 0, openingM, poisson, metresPerBlock, true);
            return;
        }
        double potencyM3 = radiusM > 0 ? openingM * Math.PI * radiusM * radiusM : openingM;
        sources++;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil(REACH_DEPTHS * depthM / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        queue(reach, POINT_NS, dz -> {
            double[] u = scratch;
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, n = -((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                Okada85.pointTensile(e * se + n * sn, -e * sn + n * se, depthM, dipRad, potencyM3, poisson, u);
                add(cx + dx, cz + dz, u[0] * se - u[1] * sn, u[0] * sn + u[1] * se, u[2]);
            }
        });
    }

    /** Whether a square patch of a side centred at a depth comes within {@link #SURFACE_PATCH_SIDES} sides of the surface. */
    private static boolean nearSurface(double depthM, double dipRad, double side) {
        return side > 0 && depthM - side / 2 * Math.abs(Math.sin(dipRad)) <= SURFACE_PATCH_SIDES * side;
    }

    /**
     * A rectangular dislocation (Okada 1985, eqs. 25–27): reference point at block (x, z) and
     * {@code depthM} below the surface, x along {@code strikeRad}, from {@code l1} to {@code l2} along
     * strike and from {@code w1} to {@code w2} up dip, in the frame of {@code StressField.Rectangle}.
     * The part above the surface is cut off, as there. Reaches {@link #REACH_DEPTHS} of its deepest
     * point beyond its map view. A failed patch ({@code failure}) cut at the surface also books its
     * step at the trace ({@link #trace}), once its field is in.
     */
    private void rectangle(double x, double z, double strikeRad, double dipRad, double l1, double l2, double w1, double w2, double depthM,
                           double u1, double u2, double u3, double poisson, double metresPerBlock, boolean failure) {
        double sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        boolean breaks = false;
        if (sd > 0 && depthM - w2 * sd <= 0) {
            w2 = depthM / sd;
            breaks = true;
        }
        if (sd < 0 && depthM - w1 * sd <= 0) {
            w1 = depthM / sd;
            breaks = true;
        }
        if (!(w2 > w1) || depthM - Math.min(w1 * sd, w2 * sd) < 0 || (sd == 0 && !(depthM > 0))) return;
        sources++;
        double bottom = depthM - Math.min(w1 * sd, w2 * sd), extent = Math.max(Math.abs(l1), Math.abs(l2)) + Math.max(Math.abs(w1), Math.abs(w2)) * Math.abs(cd);
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil((REACH_DEPTHS * bottom + extent) / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        double top = w2, base = w1;
        queue(reach, RECTANGLE_NS, dz -> {
            double[] u = scratch;
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, n = -((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                Okada85.rectangle(e * se + n * sn, -e * sn + n * se, depthM, dipRad, l1, l2, base, top, u1, u2, u3, poisson, u);
                add(cx + dx, cz + dz, u[0] * se - u[1] * sn, u[0] * sn + u[1] * se, u[2]);
            }
        });
        if (failure && breaks && writer != null && Math.abs(sd) > 1e-9)
            trace(x, z, strikeRad, dipRad, l1, l2, base, top, depthM, u1, u2, u3, poisson, metresPerBlock);
    }

    /** About what one block column of a trace costs (ns): the step, its four cell centres and the writer's books (flagged: an estimate, not measured). */
    static final int TRACE_NS = 120;

    /**
     * The step of a rectangle cut at the surface, booked per block column at its trace. On the fault
     * each side holds half the jump of the displacement (Okada 1992, p. 1034), which the cells of
     * 16 blocks smear: the writer interpolates them across the trace. So each column near the trace
     * books its own side's half, ± J / 2, less what the interpolation of the cell centres' halves
     * gives there. Far from the trace both are the same and nothing is booked, and across the trace
     * the column field then jumps by J. The half fades to nothing one cell away from the trace and
     * stops at the patch's ends (presentation, flagged: near the ends the real field turns round the
     * tip, which the cells cannot hold). J is the field's own jump, taken just either side of the
     * trace. A tensile patch also books its opening across the trace on the columns it runs through,
     * for the cracks.
     */
    private void trace(double x, double z, double strikeRad, double dipRad, double l1, double l2, double w1, double w2, double depthM,
                       double u1, double u2, double u3, double poisson, double metresPerBlock) {
        double sd = Math.sin(dipRad), cd = Math.cos(dipRad), se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        double yt = depthM * cd / sd, mid = (l1 + l2) / 2, eps = 1e-6 * Math.max(1, w2 - w1);
        Okada85.rectangle(mid, yt + eps, depthM, dipRad, l1, l2, w1, w2, u1, u2, u3, poisson, plus);
        Okada85.rectangle(mid, yt - eps, depthM, dipRad, l1, l2, w1, w2, u1, u2, u3, poisson, minus);
        double j0 = plus[0] - minus[0], j1 = plus[1] - minus[1], j2 = plus[2] - minus[2];
        double je = j0 * se - j1 * sn, jn = j0 * sn + j1 * se, ju = j2;
        double crack = u3 != 0 ? Math.abs(j1) : 0;
        if (!(Math.abs(je) + Math.abs(jn) + Math.abs(ju) > 0) || !Double.isFinite(je + jn + ju)) return;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, fade = cellM;
        // the local box the steps can reach: the trace's length and the fade, and one cell of interpolation beyond
        double a0 = l1 - cellM, a1 = l2 + cellM, b0 = yt - fade - cellM, b1 = yt + fade + cellM;
        double minE = Double.MAX_VALUE, maxE = -Double.MAX_VALUE, minN = Double.MAX_VALUE, maxN = -Double.MAX_VALUE;
        for (int k = 0; k < 4; k++) {
            double xs = (k & 1) == 0 ? a0 : a1, ys = (k & 2) == 0 ? b0 : b1;
            double e = xs * se - ys * sn, n = xs * sn + ys * se;
            minE = Math.min(minE, e);
            maxE = Math.max(maxE, e);
            minN = Math.min(minN, n);
            maxN = Math.max(maxN, n);
        }
        int bx0 = (int) Math.floor(x + minE / metresPerBlock), bx1 = (int) Math.ceil(x + maxE / metresPerBlock);
        int bz0 = (int) Math.floor(z - maxN / metresPerBlock), bz1 = (int) Math.ceil(z - minN / metresPerBlock);
        double halfColumn = metresPerBlock * (Math.abs(se) + Math.abs(sn)) / 2;
        DeformationWriter w = writer;
        queue(bz0, bz1, (bx1 - bx0 + 1) * TRACE_NS, bz -> {
            for (int bx = bx0; bx <= bx1; bx++) {
                double f = half(bx + 0.5, bz + 0.5, x, z, se, sn, l1, l2, yt, fade, metresPerBlock);
                // the cell centres round the column, as the writer interpolates them
                double fx = (bx + 0.5 - (1 << CELL_SHIFT - 1)) / (1 << CELL_SHIFT), fz = (bz + 0.5 - (1 << CELL_SHIFT - 1)) / (1 << CELL_SHIFT);
                int cx = (int) Math.floor(fx), cz = (int) Math.floor(fz);
                double tx = fx - cx, tz = fz - cz;
                for (int c = 0; c < 4; c++) {
                    int ix = cx + (c & 1), iz = cz + (c >> 1);
                    double weight = ((c & 1) == 0 ? 1 - tx : tx) * ((c >> 1) == 0 ? 1 - tz : tz);
                    if (weight == 0) continue;
                    f -= weight * half(((ix << CELL_SHIFT) + (1 << CELL_SHIFT - 1)), ((iz << CELL_SHIFT) + (1 << CELL_SHIFT - 1)), x, z, se, sn, l1,
                            l2, yt, fade, metresPerBlock);
                }
                double e = (bx + 0.5 - x) * metresPerBlock, n = -(bz + 0.5 - z) * metresPerBlock;
                double xs = e * se + n * sn, ys = -e * sn + n * se;
                double open = crack > 0 && xs >= l1 && xs <= l2 && Math.abs(ys - yt) <= halfColumn ? crack : 0;
                if (f != 0 || open != 0) w.step(bx, bz, f * je, f * jn, f * ju, open);
            }
        });
    }

    /**
     * About what a caldera floor costs (ns, flagged: an estimate): a cell's share; a column looked at
     * and passed by; a column near the ring, with its four cell centres and the writer's books.
     */
    static final int FLOOR_CELL_NS = 60, FLOOR_PASS_NS = 10, FLOOR_EDGE_NS = 400;

    /**
     * A caldera's block dropped by {@code dropM} (products P21.3): the ground inside its ring comes
     * down by its share of the drop ({@link Caldera.Floor#share}), outside it stays. The cells take the
     * share at their centres; the columns near the ring then book, as a trace's step, their own share
     * less what the writer's interpolation of the cell centres gives there, so the column field has
     * the ring's sharp edge: a scarp. Away from the edge the cells alone hold it (a trapdoor's share is
     * linear, which the interpolation keeps). The cell rows come first in the queue, so a scan never
     * sees the edge without the field.
     *
     * <p>Not a source at depth: the block is rigid, so the ground over it drops by the slip itself, as
     * Segall &amp; Anderson's (2021) cylinder does. What the drop pressed out of the body is stored
     * elastically ({@code Plumbing.press}) and books no Mogi source of its own.
     */
    void caldera(Caldera.Floor floor, double dropM) {
        if (dropM == 0 || floor == null || !floor.valid()) return;
        sources++;
        double mpb = floor.metresPerBlock(), outer = floor.maxRadiusM() / mpb, cellBlocks = 1 << CELL_SHIFT;
        int cx0 = (int) Math.floor((floor.axisX() - outer) / cellBlocks), cx1 = (int) Math.floor((floor.axisX() + outer) / cellBlocks);
        int cz0 = (int) Math.floor((floor.axisZ() - outer) / cellBlocks), cz1 = (int) Math.floor((floor.axisZ() + outer) / cellBlocks);
        int half = 1 << CELL_SHIFT - 1;
        queue(cz0, cz1, (cx1 - cx0 + 1) * FLOOR_CELL_NS, cz -> {
            for (int cx = cx0; cx <= cx1; cx++) {
                double share = floor.share((cx << CELL_SHIFT) + half, (cz << CELL_SHIFT) + half);
                if (share != 0) add(cx, cz, 0, 0, -dropM * share);
            }
        });
        if (writer == null) return;
        // the columns whose cell centres the edge can run between: within a cell's diagonal of the outline
        double reach = Math.sqrt(2) * cellBlocks;
        double inner = Math.max(0, floor.minRadiusM() / mpb - reach), out = outer + reach;
        int bx0 = (int) Math.floor(floor.axisX() - out), bx1 = (int) Math.ceil(floor.axisX() + out);
        int bz0 = (int) Math.floor(floor.axisZ() - out), bz1 = (int) Math.ceil(floor.axisZ() + out);
        long rowNs = (long) (bx1 - bx0 + 1) * FLOOR_PASS_NS + (long) Math.ceil(2 * (out - inner + 1)) * FLOOR_EDGE_NS;
        DeformationWriter w = writer;
        queue(bz0, bz1, (int) Math.min(Integer.MAX_VALUE, rowNs), bz -> {
            double dz = bz + 0.5 - floor.axisZ();
            for (int bx = bx0; bx <= bx1; bx++) {
                double h = Math.hypot(bx + 0.5 - floor.axisX(), dz);
                if (h < inner || h > out) continue;
                double f = floor.share(bx + 0.5, bz + 0.5);
                // the cell centres round the column, as the writer interpolates them
                double fx = (bx + 0.5 - half) / cellBlocks, fz = (bz + 0.5 - half) / cellBlocks;
                int cx = (int) Math.floor(fx), cz = (int) Math.floor(fz);
                double tx = fx - cx, tz = fz - cz;
                for (int c = 0; c < 4; c++) {
                    int ix = cx + (c & 1), iz = cz + (c >> 1);
                    double weight = ((c & 1) == 0 ? 1 - tx : tx) * ((c >> 1) == 0 ? 1 - tz : tz);
                    if (weight != 0) f -= weight * floor.share((ix << CELL_SHIFT) + half, (iz << CELL_SHIFT) + half);
                }
                if (Math.abs(f) > 1e-9) w.step(bx, bz, 0, 0, -dropM * f, 0);
            }
        });
    }

    /** The share of the jump a point holds at a trace: ± 1/2 on either side, fading to 0 a cell away and beyond the ends. */
    private static double half(double px, double pz, double x, double z, double se, double sn, double l1, double l2, double yt, double fade,
                               double metresPerBlock) {
        double e = (px - x) * metresPerBlock, n = -(pz - z) * metresPerBlock;
        double xs = e * se + n * sn, ys = -e * sn + n * se;
        if (xs < l1 || xs > l2) return 0;
        double a = ys - yt, w = 1 - Math.abs(a) / fade;
        return w <= 0 ? 0 : Math.signum(a) * w / 2;
    }

    // ---- sources worked off within the budget ----

    /** One row (dz) of a source's square of cells, or of the block columns of a trace. */
    private interface Row {
        void run(int dz);
    }

    /** A source not yet added in full: its rows from {@code dz} to {@code last}. */
    private static final class Pending {
        final int last, rowUnits;
        final Row row;
        int dz;

        Pending(int first, int last, int rowNs, Row row) {
            this.last = last;
            this.rowUnits = Math.max(1, (int) Math.ceil(rowNs / 1000.0));
            this.row = row;
            this.dz = first;
        }
    }

    private final java.util.ArrayDeque<Pending> pending = new java.util.ArrayDeque<>();
    /**
     * Whether sources wait to be added within a step budget ({@link #drain}): the plumbing of a world
     * sets it, so that a failure does not move the ground in one go. Off, a source is added at once.
     */
    public boolean deferred;

    private void queue(int reach, int cellNs, Row row) {
        queue(-reach, reach, (2 * reach + 1) * cellNs, row);
    }

    private void queue(int first, int last, int rowNs, Row row) {
        if (!deferred) {
            for (int dz = first; dz <= last; dz++) row.run(dz);
            return;
        }
        pending.addLast(new Pending(first, last, rowNs, row));
    }

    /** Adds the sources that wait, row by row in the order they came, while the budget lasts. */
    public void drain(me.alex4386.typhon.core.job.StepBudget budget) {
        while (!pending.isEmpty() && !budget.spent()) {
            Pending p = pending.peekFirst();
            if (p.dz > p.last) {
                pending.pollFirst();
                continue;
            }
            p.row.run(p.dz++);
            budget.work(p.rowUnits);
        }
    }

    /** Sources not yet added in full. */
    public int pendingSources() {
        return pending.size();
    }

    /** The accumulated displacement of the column of a block into {@code out}: east, north, up (m). */
    public void vector(int x, int z, double[] out) {
        Patch p = patch(x >> CELL_SHIFT, z >> CELL_SHIFT, false);
        if (p == null) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        int i = (z >> CELL_SHIFT & SIDE - 1) * SIDE + (x >> CELL_SHIFT & SIDE - 1);
        out[0] = p.east[i];
        out[1] = p.north[i];
        out[2] = p.up[i];
    }

    /** The displacement held at a cell of 16 blocks into {@code out}: east, north, up (m); 0 where nothing moved. */
    void cell(int cellX, int cellZ, double[] out) {
        Patch p = patch(cellX, cellZ, false);
        if (p == null) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        int i = (cellZ & SIDE - 1) * SIDE + (cellX & SIDE - 1);
        out[0] = p.east[i];
        out[1] = p.north[i];
        out[2] = p.up[i];
    }

    public double upM(int x, int z) {
        Patch p = patch(x >> CELL_SHIFT, z >> CELL_SHIFT, false);
        return p == null ? 0 : p.up[(z >> CELL_SHIFT & SIDE - 1) * SIDE + (x >> CELL_SHIFT & SIDE - 1)];
    }

    void beforeSave() {
        // what still waits is added before the save, so that no save holds half a source (flagged: not within a budget)
        drain(me.alex4386.typhon.core.job.StepBudget.unlimited());
        for (Patch p : patches.values()) {
            if (!p.dirty) continue;
            p.dirty = false;
            layer.markDirty(p.key);
        }
    }
}
