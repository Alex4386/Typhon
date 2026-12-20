package me.alex4386.typhon.core.products.flank;

import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.GeoScale;

/**
 * What a flank search reads of the world, copied on the world's thread in budgeted pieces (products plan P22b). The
 * job first finds the edifice's footprint, then copies each column's ground and inputs; {@link #result} is a plain copy
 * the worker turns into {@link FlankColumns}, sharing nothing that changes.
 *
 * <p>The footprint. Along {@link #RAYS} rays from the vent the ground is followed outward block by block: up to the
 * ray's top, then down. The walk ends where the ground has risen again above the lowest point since the top by
 * {@link #RISE_SHARE} of the ray's drop (at least a block), at {@link #MAX_REACH_BLOCKS}, or where the height is not
 * known. The ray's base is the first point past its top within {@link #RISE_SHARE} of the drop above that lowest point,
 * so a plain's small dips far out do not count. The footprint's radius is the farthest base; both shares are choices
 * that bound the search's extent, flagged.
 *
 * <p>The grid: a square around the vent over the footprint and {@link #BUFFER} columns beyond (Scoops3D's buffer of
 * about 10 cells, sec. 5.3.3), at most {@link #MAX_CELLS} columns on a side (a cost bound, flagged), each column a whole
 * number of blocks wide. A column's ground is the height at its middle block (a DEM's point sample).
 */
final class FlankSnapshot implements ResumableJob<FlankSnapshot> {
    /** Rays the footprint is found along. */
    static final int RAYS = 16;
    /** Farthest a ray goes (blocks; a cost bound, flagged). */
    static final int MAX_REACH_BLOCKS = 2048;
    /** Share of a ray's drop that ends it, and that its base lies within (a choice, flagged). */
    static final double RISE_SHARE = 0.1;
    /** Columns beyond the footprint on each side (Scoops3D sec. 5.3.3). */
    static final int BUFFER = 10;
    /** Most columns on a side (a cost bound, flagged): the search's time grows with their number. */
    static final int MAX_CELLS = 128;

    final long uid;
    final int ventX, ventZ;
    final GeoScale scale;
    private final FlankStability.World world;
    private final FlankStability.ColumnInputs inputs = new FlankStability.ColumnInputs();

    // the rays
    private final float[] profile = new float[MAX_REACH_BLOCKS + 1];
    private int ray, step;
    private double top, low, topAt;
    /** Footprint radius (blocks) and the relief over it (m): the highest top less the lowest low of the rays. */
    int footprintBlocks;
    double reliefM, highestM = Double.NEGATIVE_INFINITY, lowestM = Double.POSITIVE_INFINITY;

    // the grid
    int originX, originZ, cellBlocks, n;
    double[] ground, cohesion, tanPhi, unitWeight, piezometric, extraPore;
    private int next;
    private boolean done;

    FlankSnapshot(long uid, int ventX, int ventZ, GeoScale scale, FlankStability.World world) {
        this.uid = uid;
        this.ventX = ventX;
        this.ventZ = ventZ;
        this.scale = scale;
        this.world = world;
    }

    @Override
    public boolean step(StepBudget budget) {
        while (!done) {
            if (budget.spent()) return false;
            if (ray < RAYS) {
                walk(budget);
            } else if (ground == null) {
                grid();
                budget.work(1);
            } else if (next < n * n) {
                column(next++);
                budget.work(2);
            } else {
                done = true;
            }
        }
        return true;
    }

    @Override
    public FlankSnapshot result() {
        return this;
    }

    /** Walks the current ray while the budget lasts. */
    private void walk(StepBudget budget) {
        double a = 2 * Math.PI * ray / RAYS, cos = Math.cos(a), sin = Math.sin(a), floor = scale.metresPerBlock();
        while (!budget.spent()) {
            int d = step;
            double h = height(ventX + (int) Math.round(d * cos), ventZ + (int) Math.round(d * sin));
            boolean end = Double.isNaN(h) || d >= MAX_REACH_BLOCKS;
            if (!Double.isNaN(h)) {
                profile[d] = (float) h;
                if (d == 0 || h > top) {
                    top = h;
                    low = h;
                    topAt = d;
                } else if (h < low) {
                    low = h;
                } else if (h - low >= Math.max(floor, RISE_SHARE * (top - low))) {
                    end = true;
                }
            }
            budget.work(1);
            if (end) {
                endRay(Double.isNaN(h) ? d - 1 : d);
                return;
            }
            step++;
        }
    }

    private void endRay(int last) {
        if (last >= 0) {
            double near = low + RISE_SHARE * (top - low);
            int base = (int) topAt;
            while (base < last && profile[base] > near) base++;
            footprintBlocks = Math.max(footprintBlocks, base);
            highestM = Math.max(highestM, top);
            lowestM = Math.min(lowestM, low);
        }
        ray++;
        step = 0;
    }

    /** Sizes the grid from the footprint. */
    private void grid() {
        reliefM = highestM > lowestM ? highestM - lowestM : 0;
        int r = footprintBlocks;
        cellBlocks = Math.max(1, (int) Math.ceil(2.0 * r / (MAX_CELLS - 2 * BUFFER)));
        n = r < 1 ? 0 : (int) Math.ceil(2.0 * r / cellBlocks) + 2 * BUFFER;
        originX = ventX - n * cellBlocks / 2;
        originZ = ventZ - n * cellBlocks / 2;
        int c = n * n;
        ground = new double[c];
        cohesion = new double[c];
        tanPhi = new double[c];
        unitWeight = new double[c];
        piezometric = new double[c];
        extraPore = new double[c];
    }

    /** Copies one column: its ground at its middle block and what the world says of it. */
    private void column(int c) {
        int x = originX + (c % n) * cellBlocks + cellBlocks / 2, z = originZ + (c / n) * cellBlocks + cellBlocks / 2;
        double g = height(x, z);
        ground[c] = g;
        inputs.reset();
        if (!Double.isNaN(g)) world.inputs(uid, x, z, g, reliefM, inputs);
        cohesion[c] = inputs.cohesionPa;
        tanPhi[c] = inputs.tanPhi;
        unitWeight[c] = inputs.unitWeight;
        piezometric[c] = inputs.piezometricM;
        extraPore[c] = inputs.extraPorePa;
    }

    /** Elevation (m) of the top of the ground at a column; NaN where not known. */
    private double height(int x, int z) {
        double y = world.surfaceY(x, z);
        return Double.isNaN(y) ? Double.NaN : scale.elevationM(y);
    }

    /** The copy as columns, on the worker; null where there is no footprint. */
    FlankColumns columns() {
        if (n == 0) return null;
        double mpb = scale.metresPerBlock();
        FlankColumns g = new FlankColumns(n, n, cellBlocks * mpb, originX * mpb, originZ * mpb);
        System.arraycopy(ground, 0, g.ground, 0, n * n);
        System.arraycopy(cohesion, 0, g.cohesion, 0, n * n);
        System.arraycopy(tanPhi, 0, g.tanPhi, 0, n * n);
        System.arraycopy(unitWeight, 0, g.unitWeight, 0, n * n);
        System.arraycopy(piezometric, 0, g.piezometric, 0, n * n);
        System.arraycopy(extraPore, 0, g.extraPore, 0, n * n);
        g.cornersFromGround();
        return g;
    }
}
