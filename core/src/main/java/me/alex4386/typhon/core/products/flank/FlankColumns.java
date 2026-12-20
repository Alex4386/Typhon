package me.alex4386.typhon.core.products.flank;

import java.util.Arrays;

/**
 * The ground of a flank as square columns, the input of {@link Bishop3D} (products plan P22a). Cell (i, j) spans
 * {@code x0 + i·cell .. x0 + (i+1)·cell} and {@code y0 + j·cell .. y0 + (j+1)·cell}; arrays are indexed {@code i + j·nx}.
 * Heights are the ground at the cell centres, as in a DEM; z is up.
 *
 * <p>Each column carries the strength and weight of the ground at its base and the water in it:
 * <ul>
 * <li>{@link #cohesion} c (Pa) and {@link #tanPhi} tan φ, a linear Coulomb–Terzaghi strength (Scoops3D eq. 2.7);</li>
 * <li>{@link #unitWeight} γ (N/m³), one total unit weight for the whole column (Scoops3D splits partly saturated and
 * saturated weights at the water table; not done here, flagged);</li>
 * <li>{@link #piezometric}: the elevation of the piezometric surface (m), NaN for none. The water is hydrostatic below
 * it, u = γ_w (z_pz − z) (Scoops3D eq. 2.38);</li>
 * <li>{@link #extraPore}: a pore pressure (Pa) added at the base on top of that, for the pressures the water table does
 * not give (boiling ground, thermal pressurisation).</li>
 * </ul>
 * Strength and extra pore pressure may vary with depth instead (products plan P22c): with {@link #levels} above 0, a
 * base at depth d below its column's ground takes level {@code min(levels − 1, ⌊d / levelM⌋)} of
 * {@link #levelCohesion}, {@link #levelTanPhi} and {@link #levelExtraPore} (index {@code c·levels + k}), and the
 * per-column {@link #cohesion}, {@link #tanPhi} and {@link #extraPore} are not read. Below the deepest level the
 * deepest one holds.
 * A NaN height leaves the cell out of every trial mass. Call {@link #cornersFromGround} after the heights change.
 */
public final class FlankColumns {
    /** Unit weight of water (N/m³). */
    public static final double WATER_UNIT_WEIGHT = 1000 * 9.80665;

    public final int nx, ny;
    /** Column width (m). */
    public final double cell;
    /** The grid's lower corner (m). */
    public final double x0, y0;
    public final double[] ground, cohesion, tanPhi, unitWeight, piezometric, extraPore;
    /** Ground at the cell corners, {@code (nx+1)·(ny+1)}, index {@code i + j·(nx+1)}: the mean of the cells around it. */
    final double[] corner;
    /** The highest corner (m), set by {@link #cornersFromGround}; −∞ where every corner is NaN. */
    public double maxGround = Double.NEGATIVE_INFINITY;
    /** Levels of the depth profile (0: one strength per column) and their thickness (m). */
    public final int levels;
    public final double levelM;
    /** The depth profile, {@code nx·ny·levels}, index {@code c·levels + k}: c (Pa), tan φ, extra pore pressure (Pa). */
    public final float[] levelCohesion, levelTanPhi, levelExtraPore;

    public FlankColumns(int nx, int ny, double cell, double x0, double y0) {
        this(nx, ny, cell, x0, y0, 0, 0);
    }

    /** Columns with a depth profile of {@code levels} levels of {@code levelM} each. */
    public FlankColumns(int nx, int ny, double cell, double x0, double y0, int levels, double levelM) {
        if (nx < 1 || ny < 1 || !(cell > 0)) throw new IllegalArgumentException("bad grid " + nx + "×" + ny + " of " + cell);
        this.nx = nx;
        this.ny = ny;
        this.cell = cell;
        this.x0 = x0;
        this.y0 = y0;
        int n = nx * ny;
        ground = new double[n];
        cohesion = new double[n];
        tanPhi = new double[n];
        unitWeight = new double[n];
        piezometric = new double[n];
        extraPore = new double[n];
        Arrays.fill(piezometric, Double.NaN);
        corner = new double[(nx + 1) * (ny + 1)];
        if (levels < 0 || levels > 0 && !(levelM > 0)) throw new IllegalArgumentException("bad profile " + levels + " of " + levelM);
        this.levels = levels;
        this.levelM = levels > 0 ? levelM : 0;
        levelCohesion = new float[n * levels];
        levelTanPhi = new float[n * levels];
        levelExtraPore = new float[n * levels];
    }

    /** The profile level a base {@code depthM} below its column's ground falls in. */
    int level(double depthM) {
        int k = (int) Math.floor(depthM / levelM);
        return k < 0 ? 0 : Math.min(k, levels - 1);
    }

    /** A copy of the inputs (heights, strength, water, profile); corners are set. */
    public FlankColumns copy() {
        FlankColumns c = new FlankColumns(nx, ny, cell, x0, y0, levels, levelM);
        System.arraycopy(ground, 0, c.ground, 0, ground.length);
        System.arraycopy(cohesion, 0, c.cohesion, 0, ground.length);
        System.arraycopy(tanPhi, 0, c.tanPhi, 0, ground.length);
        System.arraycopy(unitWeight, 0, c.unitWeight, 0, ground.length);
        System.arraycopy(piezometric, 0, c.piezometric, 0, ground.length);
        System.arraycopy(extraPore, 0, c.extraPore, 0, ground.length);
        System.arraycopy(levelCohesion, 0, c.levelCohesion, 0, levelCohesion.length);
        System.arraycopy(levelTanPhi, 0, c.levelTanPhi, 0, levelTanPhi.length);
        System.arraycopy(levelExtraPore, 0, c.levelExtraPore, 0, levelExtraPore.length);
        c.cornersFromGround();
        return c;
    }

    /** One strength, weight and no water for every column. */
    public void fill(double cohesionPa, double phiRad, double unitWeightNPerM3) {
        Arrays.fill(cohesion, cohesionPa);
        Arrays.fill(tanPhi, Math.tan(phiRad));
        Arrays.fill(unitWeight, unitWeightNPerM3);
        Arrays.fill(piezometric, Double.NaN);
        Arrays.fill(extraPore, 0);
    }

    /**
     * Corner heights as the mean of the (up to four) cells around each corner, as Scoops3D does (sec. 2.1); a corner
     * next to a NaN cell is NaN, so that cell's neighbours stay out of the trial masses there too.
     */
    public void cornersFromGround() {
        double top = Double.NEGATIVE_INFINITY;
        for (int j = 0; j <= ny; j++) {
            for (int i = 0; i <= nx; i++) {
                double sum = 0;
                int n = 0;
                for (int dj = -1; dj <= 0; dj++) {
                    int cj = j + dj;
                    if (cj < 0 || cj >= ny) continue;
                    for (int di = -1; di <= 0; di++) {
                        int ci = i + di;
                        if (ci < 0 || ci >= nx) continue;
                        sum += ground[ci + cj * nx];
                        n++;
                    }
                }
                double h = sum / n;
                corner[i + j * (nx + 1)] = h;
                if (h > top) top = h;
            }
        }
        maxGround = top;
        // the highest corner of each tile of TILE × TILE columns, its edge corners included
        tilesX = (nx + TILE - 1) / TILE;
        tilesY = (ny + TILE - 1) / TILE;
        if (tileMax.length < tilesX * tilesY) tileMax = new double[tilesX * tilesY];
        for (int tj = 0; tj < tilesY; tj++) {
            for (int ti = 0; ti < tilesX; ti++) {
                double m = Double.NEGATIVE_INFINITY;
                for (int j = tj * TILE; j <= Math.min(ny, (tj + 1) * TILE); j++) {
                    for (int i = ti * TILE; i <= Math.min(nx, (ti + 1) * TILE); i++) {
                        double h = corner[i + j * (nx + 1)];
                        if (h > m) m = h;
                    }
                }
                tileMax[ti + tj * tilesX] = m;
            }
        }
    }

    /** Columns on a side of a tile of {@link #tileMax}. */
    static final int TILE = 8;
    /** The highest corner of each tile (m), {@code tilesX · tilesY}; −∞ where all are NaN. Set by {@link #cornersFromGround}. */
    double[] tileMax = new double[0];
    int tilesX, tilesY;

    /**
     * The same ground on columns twice as wide (products plan P22b: a larger trial mass on wider columns keeps about the
     * same number of them). Each new column is the mean of the (up to) four it covers; a column that covers a NaN height,
     * or reaches past this grid's edge, is NaN. Strength, unit weight and extra pore pressure are means. The piezometric
     * surface is the mean of the covered columns that have one where at least half of them do, else NaN (none): a
     * choice, flagged. A depth profile keeps its levels; each level is the mean of the covered columns' at that depth.
     * Corners are set.
     */
    public FlankColumns coarsen() {
        int cx = (nx + 1) / 2, cy = (ny + 1) / 2, L = levels;
        FlankColumns c = new FlankColumns(cx, cy, 2 * cell, x0, y0, L, levelM);
        for (int j = 0; j < cy; j++) {
            for (int i = 0; i < cx; i++) {
                int to = i + j * cx;
                if (2 * i + 1 >= nx || 2 * j + 1 >= ny) {
                    c.ground[to] = Double.NaN;
                    continue;
                }
                double h = 0, coh = 0, tp = 0, gam = 0, pz = 0, ex = 0;
                int wet = 0;
                for (int dj = 0; dj < 2; dj++) {
                    for (int di = 0; di < 2; di++) {
                        int from = 2 * i + di + (2 * j + dj) * nx;
                        h += ground[from];
                        coh += cohesion[from];
                        tp += tanPhi[from];
                        gam += unitWeight[from];
                        ex += extraPore[from];
                        if (!Double.isNaN(piezometric[from])) {
                            pz += piezometric[from];
                            wet++;
                        }
                        for (int k = 0; k < L; k++) {
                            c.levelCohesion[to * L + k] += levelCohesion[from * L + k] / 4;
                            c.levelTanPhi[to * L + k] += levelTanPhi[from * L + k] / 4;
                            c.levelExtraPore[to * L + k] += levelExtraPore[from * L + k] / 4;
                        }
                    }
                }
                c.ground[to] = h / 4;
                c.cohesion[to] = coh / 4;
                c.tanPhi[to] = tp / 4;
                c.unitWeight[to] = gam / 4;
                c.extraPore[to] = ex / 4;
                c.piezometric[to] = wet >= 2 ? pz / wet : Double.NaN;
            }
        }
        c.cornersFromGround();
        return c;
    }

    public double cornerHeight(int i, int j) {
        return corner[i + j * (nx + 1)];
    }
}
