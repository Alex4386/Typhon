package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.ArrayList;

/**
 * What a flank search reads of the world, copied on the world's thread in budgeted pieces (products plan P22b, P22c).
 * The job first finds the edifice's footprint, then reads each column's ground and inputs into the {@link FlankColumns}
 * the search runs on, which nothing on the world's thread touches while the search runs.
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
 * number of blocks wide. A column's ground is the height at its middle block (a DEM's point sample), plus the uplift
 * the ground's deformation has not written to blocks yet ({@link FlankStability.World#upliftNotWrittenM}). Its
 * strength, weight and water come as a depth profile ({@link FlankInputs#layout}) from
 * {@link FlankStability.World#inputs}, {@link #PIECE_LEVELS} levels a piece; the failed cells it reports are kept for
 * the search's seeds.
 *
 * <p>Read again (P22c): the same reading over the columns marked changed, compared with what the last search read. A
 * column counts as changed where its strength or weight changed at all, or where its ground, its water table or the
 * head of its extra pore pressure moved by a block or more: under a block the change waits, as the deformation
 * writer's does (flagged). Only changed columns are written into the search's ground. A column marked for its water
 * alone is read in full only where its table moved by a block or its ground boils.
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
    /** Levels of a column read in one piece, two budget units (an estimate, flagged). */
    static final int PIECE_LEVELS = 8;
    /** What a column is read again for: everything, or only its water. */
    static final byte ALL = 1, WATER = 2;

    final long uid;
    final int ventX, ventZ;
    final GeoScale scale;
    private final FlankStability.World world;
    private final FlankStability.ColumnInputs inputs = new FlankStability.ColumnInputs();

    // the rays
    private final float[] profile;
    private int ray, step;
    private double top, low, topAt;
    /** Footprint radius (blocks) and the relief over it (m): the highest top less the lowest low of the rays. */
    int footprintBlocks;
    double reliefM, highestM = Double.NEGATIVE_INFINITY, lowestM = Double.POSITIVE_INFINITY;

    // the grid
    int originX, originZ, cellBlocks, n;
    private boolean sized;
    /** The columns read; null where there is no footprint. */
    FlankColumns cols;
    /** The failed cells found under the columns read, for the seeds. */
    final ArrayList<FlankInputs.Failed> failed = new ArrayList<>();
    private int next, piece;
    private double readGround;
    private boolean done;

    // reading again: the cells and what for, and the cells that changed
    private final int[] cells;
    private final byte[] what;
    final IntArrayList changed = new IntArrayList();
    /** Columns read again, and of those only for their water table. */
    int reread, tableOnly;

    FlankSnapshot(long uid, int ventX, int ventZ, GeoScale scale, FlankStability.World world) {
        this.uid = uid;
        this.ventX = ventX;
        this.ventZ = ventZ;
        this.scale = scale;
        this.world = world;
        profile = new float[MAX_REACH_BLOCKS + 1];
        cells = null;
        what = null;
    }

    /** Reads again the given cells of a map's grid into its search's ground ({@code cols}), each for {@link #ALL} or {@link #WATER}. */
    FlankSnapshot(FlankStability.Map map, FlankColumns cols, int[] cells, byte[] what, FlankStability.World world) {
        uid = map.uid;
        ventX = ventZ = 0;
        scale = map.scale;
        this.world = world;
        profile = null;
        ray = RAYS;
        sized = true;
        footprintBlocks = map.footprintBlocks;
        reliefM = map.reliefM;
        originX = map.originX;
        originZ = map.originZ;
        cellBlocks = map.cellBlocks;
        n = map.n;
        this.cols = cols;
        this.cells = cells;
        this.what = what;
    }

    @Override
    public boolean step(StepBudget budget) {
        while (!done) {
            if (budget.spent()) return false;
            if (cells != null) {
                if (next < cells.length) {
                    if (again(cells[next], what[next], budget)) next++;
                } else {
                    done = true;
                }
            } else if (ray < RAYS) {
                walk(budget);
            } else if (!sized) {
                grid();
                sized = true;
                budget.work(1);
            } else if (cols != null && next < n * n) {
                if (read(next, budget)) {
                    store(next);
                    keepFailed(next);
                    next++;
                }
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
        if (n == 0) return;
        double mpb = scale.metresPerBlock();
        double[] layout = FlankInputs.layout(reliefM, mpb);
        cols = new FlankColumns(n, n, cellBlocks * mpb, originX * mpb, originZ * mpb, (int) layout[0], layout[1]);
    }

    /** The block column in the middle of a cell. */
    private int middleX(int c) {
        return originX + (c % n) * cellBlocks + cellBlocks / 2;
    }

    private int middleZ(int c) {
        return originZ + (c / n) * cellBlocks + cellBlocks / 2;
    }

    /**
     * Reads a piece of a cell's ground and inputs into the scratch: its ground first, then {@link #PIECE_LEVELS}
     * levels a piece. True once the cell is read ({@link #readGround} its ground, NaN where not known).
     */
    private boolean read(int c, StepBudget budget) {
        int x = middleX(c), z = middleZ(c), L = cols.levels;
        if (piece == 0) {
            inputs.reset(L, cols.levelM);
            double g = height(x, z);
            if (!Double.isNaN(g)) g += world.upliftNotWrittenM(x, z);
            readGround = g;
            if (Double.isNaN(g)) {
                budget.work(2);
                return true;
            }
        }
        int to = Math.min(L, piece + PIECE_LEVELS);
        world.inputs(uid, x, z, readGround, reliefM, piece, to, inputs);
        budget.work(2);
        piece = to;
        if (piece < L) return false;
        piece = 0;
        return true;
    }

    private void store(int c) {
        int L = cols.levels;
        cols.ground[c] = readGround;
        cols.unitWeight[c] = inputs.unitWeight;
        cols.piezometric[c] = inputs.piezometricM;
        System.arraycopy(inputs.cohesion, 0, cols.levelCohesion, c * L, L);
        System.arraycopy(inputs.tanPhi, 0, cols.levelTanPhi, c * L, L);
        System.arraycopy(inputs.extraPore, 0, cols.levelExtraPore, c * L, L);
    }

    private void keepFailed(int c) {
        double mpb = scale.metresPerBlock();
        for (int k = 0; k < inputs.failedM.size(); k++) {
            failed.add(new FlankInputs.Failed(c % n, c / n, (middleX(c) + 0.5) * mpb, (middleZ(c) + 0.5) * mpb, inputs.failedM.getDouble(k)));
        }
    }

    /** Reads a cell again in pieces; once read, writes it into the grid where it changed. True once the cell is done. */
    private boolean again(int c, byte why, StepBudget budget) {
        double block = scale.metresPerBlock();
        int L = cols.levels;
        if (piece == 0) {
            reread++;
            if (why == WATER) {
                // the water table first, one read; all of the column only where it moved or the ground boils
                int x = middleX(c), z = middleZ(c);
                double table = world.waterTableM(x, z), g = cols.ground[c];
                double pz = Double.isNaN(table) || Double.isNaN(g) ? Double.NaN : Math.min(table, g);
                boolean boiling = false;
                for (int k = 0; k < L && !boiling; k++) boiling = cols.levelExtraPore[c * L + k] != 0;
                if (!boiling && !moved(cols.piezometric[c], pz, block)) {
                    tableOnly++;
                    budget.work(1);
                    return true;
                }
            }
        }
        if (!read(c, budget)) return false;
        double g = readGround;
        boolean differs = moved(cols.ground[c], g, block) || moved(cols.piezometric[c], inputs.piezometricM, block)
                || cols.unitWeight[c] != inputs.unitWeight;
        double headPa = FlankColumns.WATER_UNIT_WEIGHT * block;
        for (int k = 0; k < L && !differs; k++) {
            differs = cols.levelCohesion[c * L + k] != inputs.cohesion[k] || cols.levelTanPhi[c * L + k] != inputs.tanPhi[k]
                    || Math.abs(cols.levelExtraPore[c * L + k] - inputs.extraPore[k]) >= headPa;
        }
        if (differs) {
            store(c);
            changed.add(c);
            keepFailed(c);
        }
        return true;
    }

    /** Whether a height moved by a block or more, or became known or unknown. */
    private static boolean moved(double was, double now, double block) {
        if (Double.isNaN(was) || Double.isNaN(now)) return Double.isNaN(was) != Double.isNaN(now);
        return Math.abs(now - was) >= block;
    }

    /** Elevation (m) of the top of the ground at a column; NaN where not known. */
    private double height(int x, int z) {
        double y = world.surfaceY(x, z);
        return Double.isNaN(y) ? Double.NaN : scale.elevationM(y);
    }

    /** The columns read, for the search; null where there is no footprint. */
    FlankColumns columns() {
        return cols;
    }

    /** The seeds from the failed cells read: groups joined over a column's width in height, fitted no larger than the grid. */
    java.util.List<FlankSearch.Seed> seeds() {
        if (cols == null) return java.util.List.of();
        return FlankInputs.seeds(failed, cols.cell, n * cols.cell);
    }
}
