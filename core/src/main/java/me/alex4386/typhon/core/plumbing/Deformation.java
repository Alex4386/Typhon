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
 * {@code deform.columns}. This stage accumulates, persists and shows it; moving blocks by it (terrain
 * raised when the vertical part crosses a whole block, shifted when the horizontal part does) is the
 * products stage's, which also needs the horizontal part: the push direction is the slide direction.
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
        boolean dirty, used;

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
    /** Sources applied and cells touched, for the benchmark. */
    public long sources, cellsTouched;

    public Deformation(WorldStore store) {
        Layer l = new Layer();
        layer = store == null ? LayerStore.inMemory(l) : store.layer(l);
        for (long key : layer.stored()) patches.put(key, layer.region(key));
    }

    private Patch patch(int cellX, int cellZ, boolean make) {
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
                metresPerBlock);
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
                metresPerBlock);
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
                    slipM * Math.sin(rakeRad), 0, poisson, metresPerBlock);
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
            rectangle(x, z, strikeRad, dipRad, -side / 2, side / 2, -side / 2, side / 2, depthM, 0, 0, openingM, poisson, metresPerBlock);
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
     * point beyond its map view.
     */
    private void rectangle(double x, double z, double strikeRad, double dipRad, double l1, double l2, double w1, double w2, double depthM,
                           double u1, double u2, double u3, double poisson, double metresPerBlock) {
        double sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        if (sd > 0 && depthM - w2 * sd < 0) w2 = depthM / sd;
        if (sd < 0 && depthM - w1 * sd < 0) w1 = depthM / sd;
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
    }

    // ---- sources worked off within the budget ----

    /** One row (dz) of a source's square of cells. */
    private interface Row {
        void run(int dz);
    }

    /** A source not yet added in full: its rows from {@code dz} to {@code reach}. */
    private static final class Pending {
        final int reach, rowUnits;
        final Row row;
        int dz;

        Pending(int reach, int cellNs, Row row) {
            this.reach = reach;
            this.rowUnits = Math.max(1, (int) Math.ceil((2 * reach + 1) * (double) cellNs / 1000));
            this.row = row;
            this.dz = -reach;
        }
    }

    private final java.util.ArrayDeque<Pending> pending = new java.util.ArrayDeque<>();
    /**
     * Whether sources wait to be added within a step budget ({@link #drain}): the plumbing of a world
     * sets it, so that a failure does not move the ground in one go. Off, a source is added at once.
     */
    public boolean deferred;

    private void queue(int reach, int cellNs, Row row) {
        Pending p = new Pending(reach, cellNs, row);
        if (!deferred) {
            for (; p.dz <= reach; p.dz++) row.run(p.dz);
            return;
        }
        pending.addLast(p);
    }

    /** Adds the sources that wait, row by row in the order they came, while the budget lasts. */
    public void drain(me.alex4386.typhon.core.job.StepBudget budget) {
        while (!pending.isEmpty() && !budget.spent()) {
            Pending p = pending.peekFirst();
            if (p.dz > p.reach) {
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
