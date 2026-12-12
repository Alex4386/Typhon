package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Ground deformation as a vector per surface column: east (+x), north (−z) and up, in metres,
 * accumulated from every change of the plumbing below — Mogi for a volume change at a point
 * (reservoir pressure, sill inflation, intruded volume), the dislocation solution for an opening
 * dike (the walls are pushed apart sideways). Kept per 16 × 16 block cell in the 2D region layer
 * {@code deform.columns}. This stage accumulates, persists and shows it; moving blocks by it (terrain
 * raised when the vertical part crosses a whole block, shifted when the horizontal part does) is the
 * products stage's, which also needs the horizontal part: the push direction is the slide direction.
 */
public final class Deformation {
    /** Cells of 16 blocks; a source reaches {@link #REACH_DEPTHS} depths, at most {@link #MAX_REACH_CELLS} cells (truncated beyond: flagged). */
    public static final int CELL_SHIFT = 4;
    static final double REACH_DEPTHS = 4;
    static final int MAX_REACH_CELLS = 48, SIDE = 1 << (Keys.REGION_SHIFT - CELL_SHIFT);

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
        queue(reach, dz -> {
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, s = ((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                double q = depthM * depthM + e * e + s * s, g = c / (q * Math.sqrt(q));
                add(cx + dx, cz + dz, g * e, -g * s, g * depthM);
            }
        });
    }

    /**
     * An opening vertical dike (the hephaestus dislocation solution): the walls move apart along the
     * normal of the strike, the ground rises beside the dike and sinks over it.
     *
     * @param strikeRad from +x towards +z
     * @param lengthM along the strike, centred on x, z
     * @param topDepthM depth of its top and bottom below the surface (m)
     */
    public void dike(double x, double z, double strikeRad, double lengthM, double topDepthM, double bottomDepthM, double openingM,
                     double metresPerBlock) {
        if (openingM == 0) return;
        sources++;
        double sx = Math.cos(strikeRad), sz = Math.sin(strikeRad), half = lengthM / 2;
        double d1 = Math.max(0.5, topDepthM), d2 = Math.max(d1 + 1, bottomDepthM), taperScale = d1 * d1 + 1, k = openingM / Math.PI;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock;
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil((REACH_DEPTHS * d2 + half) / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        queue(reach, dz -> {
            for (int dx = -reach; dx <= reach; dx++) {
                double px = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, pz = ((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                double along = px * sx + pz * sz, across = -px * sz + pz * sx;
                double beyond = Math.abs(along) - half, kt = k * (beyond <= 0 ? 1 : Math.exp(-beyond * beyond / taperScale));
                if (kt == 0) continue;
                double perpendicular = kt * (Math.atan(across / d1) - Math.atan(across / d2));
                double up = kt * (d2 * d2 / (across * across + d2 * d2) - d1 * d1 / (across * across + d1 * d1));
                // the normal is (−sz, sx) in x, z; north is −z
                add(cx + dx, cz + dz, perpendicular * -sz, -(perpendicular * sx), up);
            }
        });
    }

    /**
     * Slip on a small fault (Okada 1985, point shear source; {@code stress.Okada85}): what one failure of
     * the crust moves at the surface. Reaches as far as {@link #mogi} does.
     *
     * @param x block coordinates of the source; {@code depthM} below the surface
     * @param strikeRad from +x towards +z, the plane dipping to its right; {@code rakeRad} of the hanging wall's slip
     * @param potencyM3 slip times area
     */
    public void shear(double x, double z, double depthM, double strikeRad, double dipRad, double rakeRad, double potencyM3, double poisson,
                      double metresPerBlock) {
        if (potencyM3 == 0 || !(depthM > 0) || rakeRad != rakeRad) return;
        sources++;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil(REACH_DEPTHS * depthM / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        double[] u = new double[3];
        queue(reach, dz -> {
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, n = -((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                me.alex4386.typhon.core.stress.Okada85.pointShear(e * se + n * sn, -e * sn + n * se, depthM, dipRad, rakeRad, potencyM3, poisson, u);
                add(cx + dx, cz + dz, u[0] * se - u[1] * sn, u[0] * sn + u[1] * se, u[2]);
            }
        });
    }

    /**
     * A small crack that opens (Okada 1985, point tensile source; {@code stress.Okada85}): what one
     * opening failure of the crust moves at the surface. Its moment tensor is ΔV (λ I + 2μ n n), not a
     * Mogi source's, so a vertical crack lets the ground over it sink. Reaches as far as {@link #mogi}.
     *
     * @param x block coordinates of the source; {@code depthM} below the surface
     * @param strikeRad from +x towards +z, the plane dipping {@code dipRad} to its right
     * @param potencyM3 opening times area
     */
    public void tensile(double x, double z, double depthM, double strikeRad, double dipRad, double potencyM3, double poisson,
                        double metresPerBlock) {
        if (potencyM3 == 0 || !(depthM > 0)) return;
        sources++;
        double cellM = (1 << CELL_SHIFT) * metresPerBlock, se = Math.cos(strikeRad), sn = -Math.sin(strikeRad);
        int reach = (int) Math.min(MAX_REACH_CELLS, Math.ceil(REACH_DEPTHS * depthM / cellM));
        int cx = (int) Math.floor(x) >> CELL_SHIFT, cz = (int) Math.floor(z) >> CELL_SHIFT;
        double[] u = new double[3];
        queue(reach, dz -> {
            for (int dx = -reach; dx <= reach; dx++) {
                double e = ((cx + dx + 0.5) * (1 << CELL_SHIFT) - x) * metresPerBlock, n = -((cz + dz + 0.5) * (1 << CELL_SHIFT) - z) * metresPerBlock;
                me.alex4386.typhon.core.stress.Okada85.pointTensile(e * se + n * sn, -e * sn + n * se, depthM, dipRad, potencyM3, poisson, u);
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
        final int reach;
        final Row row;
        int dz;

        Pending(int reach, Row row) {
            this.reach = reach;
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

    private void queue(int reach, Row row) {
        Pending p = new Pending(reach, row);
        if (!deferred) {
            for (; p.dz <= reach; p.dz++) row.run(p.dz);
            return;
        }
        pending.addLast(p);
    }

    /** Adds the sources that wait, row by row in the order they came, while the budget lasts. */
    public void drain(me.alex4386.typhon.core.engine.StepBudget budget) {
        while (!pending.isEmpty() && !budget.spent()) {
            Pending p = pending.peekFirst();
            if (p.dz > p.reach) {
                pending.pollFirst();
                continue;
            }
            p.row.run(p.dz++);
            // about a microsecond and a half per cell of a row (an Okada point source and a patch lookup)
            budget.work(2 * (2 * p.reach + 1));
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
        drain(me.alex4386.typhon.core.engine.StepBudget.unlimited());
        for (Patch p : patches.values()) {
            if (!p.dirty) continue;
            p.dirty = false;
            layer.markDirty(p.key);
        }
    }
}
