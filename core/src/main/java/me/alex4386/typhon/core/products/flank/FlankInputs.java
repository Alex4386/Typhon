package me.alex4386.typhon.core.products.flank;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.stress.PorePressure;

import java.util.ArrayList;
import java.util.List;

/**
 * A column's ground as the flank search takes it (products plan P22c): strength, weight and water, from what the world
 * says of the column. Reused on the world's thread; not thread-safe.
 *
 * <p>The column is read as a depth profile of {@link FlankStability.ColumnInputs#levels} levels, each sampled at its
 * middle depth below the ground:
 * <ul>
 * <li>Rock: the heat field's cell material where it holds the point, else the crust's kind at that elevation
 * ({@link Ground#kind}). Its strength is the Hoek–Brown 2002 equivalent c', φ' for a slope of the edifice's relief
 * ({@link RockTable#slopeStrength}). A loose kind, which has no rock-mass strength, and a void (a cave, ice, a lake's
 * water in the ground) get no cohesion and the residual friction (flagged).</li>
 * <li>Magma: a share m of the cell molten takes that share of c and tan φ away; a molten body has no shear strength
 * (a linear mix, flagged).</li>
 * <li>Alteration a (0..1, {@link Ground#alteration}): c and tan φ go from the fresh value towards the highly altered
 * one in proportion to a, the share being Reid, Sisson &amp; Brien's (2001, read) classes at Mount Rainier: fresh
 * 40° and 500 kPa, highly altered 28° and 300 kPa, so tan φ × {@link #ALTERED_TAN_SHARE} and c ×
 * {@link #ALTERED_COHESION_SHARE} at a = 1. Their lightly altered class (35°, 400 kPa) is the line's middle within
 * 0.6° and exactly. The line itself is a choice, flagged. Unit weight falls the same way, 24 to 21 kN/m³.</li>
 * <li>Damage: a level whose depth band holds a failed stress cell takes residual strength, c = 0 and tan φ no more
 * than the residual friction (Reid et al. 2010, read: shattered dome rock at Mount St. Helens fell from 35° with
 * cohesion to 27–29° without after large shear strain). The band's weakest ground is taken because a slip surface
 * through the band runs where it is weakest (flagged).</li>
 * <li>Water: the water table is the piezometric surface, no higher than the ground (water standing over the ground
 * loads the rock as much as its pores, as {@link PorePressure} takes it). Where the ground boils the liquid is at
 * the saturation pressure of its temperature; what that adds over the hydrostatic pressure is the level's extra pore
 * pressure. The excess pressure of heated pore water (thermal pressurisation, P22d) is added to the hydrostatic one
 * first, and boiling sets a floor under the sum ({@link PorePressure}).</li>
 * </ul>
 * One unit weight per column: that of the top level's rock (flagged; Bishop takes one γ per column).
 */
public final class FlankInputs {
    /** What the flank search reads of a column's ground. Block coordinates, elevations in m. */
    public interface Ground {
        /** The rock at a point: the heat field's cell material where it holds one, else the crust's kind; null where unknown. */
        BlockKind kind(int x, double elevationM, int z);

        /** Share of the cell at a point that is magma (0..1). */
        double magmaShare(int x, double elevationM, int z);

        /** How far acid turned the rock at a point to clay (0..1). */
        double alteration(int x, int z, double elevationM);

        /** Visits the elevations (m, the cells' middles) of the failed stress cells under a column. */
        void failed(int x, int z, java.util.function.DoubleConsumer elevationM);

        /** Elevation of the water table at a column (m); NaN for none. */
        double tableM(int x, int z);

        /** Temperature of the rock at a point (°C). */
        double temperatureC(int x, double elevationM, int z);

        /** Excess pore pressure of heated pore water at a point (Pa; {@code water.ThermalPressure}, products P22d). */
        default double excessPa(int x, double elevationM, int z) {
            return 0;
        }
    }

    /** tan 28° / tan 40°: what full alteration leaves of tan φ (Reid et al. 2001's highly altered over fresh rock). */
    public static final double ALTERED_TAN_SHARE = Math.tan(Math.toRadians(28)) / Math.tan(Math.toRadians(40));
    /** 300 / 500 kPa: what full alteration leaves of the cohesion (Reid et al. 2001). */
    public static final double ALTERED_COHESION_SHARE = 300.0 / 500.0;
    /** 21 / 24 kN/m³: what full alteration leaves of the unit weight (Reid et al. 2001). */
    public static final double ALTERED_WEIGHT_SHARE = 21.0 / 24.0;
    /** Depth of the profile in reliefs of the edifice (a choice, flagged): below it the deepest level holds. */
    public static final double PROFILE_RELIEFS = 2;
    /** Most levels of a profile (a cost bound, flagged): their thickness grows past a block where the profile is deeper. */
    public static final int MAX_LEVELS = 32;
    /** Standard gravity (m/s²). */
    private static final double G = 9.80665;

    private final double[] strength = new double[2 * BlockKind.values().length];
    private final boolean[] known = new boolean[BlockKind.values().length];
    private double strengthReliefM = Double.NaN;

    /** Levels of the profile for an edifice of the given relief, at least a block (m) thick each: {levels, thickness}. */
    public static double[] layout(double reliefM, double blockM) {
        double depth = PROFILE_RELIEFS * Math.max(reliefM, blockM);
        double thick = Math.max(blockM, depth / MAX_LEVELS);
        int levels = (int) Math.min(MAX_LEVELS, Math.max(1, Math.ceil(depth / thick - 1e-9)));
        return new double[] {levels, thick};
    }

    /** A whole column into {@code out}, whose {@code levels} and {@code levelM} are set and the rest reset. */
    public void column(Ground ground, int x, int z, double groundM, double reliefM, double residualTanPhi, FlankStability.ColumnInputs out) {
        column(ground, x, z, groundM, reliefM, residualTanPhi, 0, out.levels, out);
    }

    /**
     * Reads levels {@code from} to {@code to} (exclusive) of a column into {@code out}, whose {@code levels} and
     * {@code levelM} are set and the rest reset before the first piece. The column's failed cells and water table are
     * read with level 0; pieces come in order.
     *
     * @param groundM elevation of the column's ground (m)
     * @param reliefM relief of the edifice (m): the slope height H of the Hoek–Brown slope strength
     * @param residualTanPhi the residual friction of failed ground ({@code stress.residualFriction})
     */
    public void column(Ground ground, int x, int z, double groundM, double reliefM, double residualTanPhi, int from, int to,
                       FlankStability.ColumnInputs out) {
        double h = Math.max(reliefM, 1);
        if (h != strengthReliefM) {
            java.util.Arrays.fill(known, false);
            strengthReliefM = h;
        }
        int levels = out.levels;
        double dz = out.levelM;
        if (from == 0) {
            ground.failed(x, z, e -> {
                out.failedM.add(e);
                double depth = groundM - e;
                if (!(depth >= 0)) return;
                int k = (int) Math.floor(depth / dz);
                out.weak[Math.min(k, levels - 1)] = true;
            });
            out.tableM = ground.tableM(x, z);
            out.piezometricM = Double.isNaN(out.tableM) ? Double.NaN : Math.min(out.tableM, groundM);
        }
        double table = out.tableM;
        for (int k = from; k < to; k++) {
            double e = groundM - (k + 0.5) * dz;
            BlockKind kind = ground.kind(x, e, z);
            double c, tan;
            if (kind == null || RockTable.isVoid(kind)) {
                c = 0;
                tan = residualTanPhi;
            } else {
                int o = kind.ordinal();
                if (!known[o]) {
                    double[] cphi = RockTable.slopeStrength(kind, h);
                    strength[2 * o] = cphi[0];
                    strength[2 * o + 1] = Double.isNaN(cphi[1]) ? Double.NaN : Math.tan(cphi[1]);
                    known[o] = true;
                }
                c = strength[2 * o];
                tan = strength[2 * o + 1];
                if (Double.isNaN(c)) {
                    c = 0;
                    tan = residualTanPhi;
                }
            }
            double a = Math.clamp(ground.alteration(x, z, e), 0, 1);
            if (a > 0) {
                c *= 1 - a * (1 - ALTERED_COHESION_SHARE);
                tan *= 1 - a * (1 - ALTERED_TAN_SHARE);
            }
            double m = Math.clamp(ground.magmaShare(x, e, z), 0, 1);
            if (m > 0) {
                c *= 1 - m;
                tan *= 1 - m;
            }
            if (out.weak[k]) {
                c = 0;
                tan = Math.min(tan, residualTanPhi);
            }
            if (k == 0) {
                double rho = kind == null ? 0 : RockTable.density(kind);
                out.unitWeight = rho * G * (1 - a * (1 - ALTERED_WEIGHT_SHARE));
            }
            double extra = 0;
            if (e < table) {
                double t = ground.temperatureC(x, e, z);
                extra = Math.max(0, PorePressure.pressurePa(e, table, groundM, t, ground.excessPa(x, e, z)) - PorePressure.pressurePa(e, table, groundM, Double.NaN));
            }
            out.cohesion[k] = (float) c;
            out.tanPhi[k] = (float) tan;
            out.extraPore[k] = (float) extra;
        }
        if (to == levels && out.unitWeight == 0) {
            // the top level is no rock: the first level below it that is
            for (int k = 1; k < levels && out.unitWeight == 0; k++) {
                BlockKind kind = ground.kind(x, groundM - (k + 0.5) * dz, z);
                if (kind != null) out.unitWeight = RockTable.density(kind) * G;
            }
        }
    }

    /** A failed cell found under a column of the grid: the column (i, j) and its position (m). */
    public record Failed(int i, int j, double x, double y, double elevationM) {}

    /**
     * Spheres fitted to the failed ground, for the search's seeds (P22c): the failed cells are joined where their columns
     * touch (sides or corners) and their elevations differ by no more than {@code joinM} (a choice, flagged); each group
     * of at least {@link #SEED_CELLS} is fitted by least squares (Kåsa's algebraic fit of x² + y² + z² + Dx + Ey + Fz + G
     * = 0). A fit whose centre is not above the group's mean (no slip surface: the sphere's lower half must hold the
     * cells), or whose radius is not finite or beyond {@code maxRadiusM}, gives no seed.
     */
    public static List<FlankSearch.Seed> seeds(List<Failed> failed, double joinM, double maxRadiusM) {
        int n = failed.size();
        List<FlankSearch.Seed> out = new ArrayList<>();
        if (n < SEED_CELLS) return out;
        // the cells by column, then joined by a union-find over neighbouring columns
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<IntArrayList> byColumn = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        for (int k = 0; k < n; k++) byColumn.computeIfAbsent(colKey(failed.get(k).i(), failed.get(k).j()), q -> new IntArrayList()).add(k);
        int[] parent = new int[n];
        for (int k = 0; k < n; k++) parent[k] = k;
        for (int k = 0; k < n; k++) {
            Failed a = failed.get(k);
            for (int dj = -1; dj <= 1; dj++) {
                for (int di = -1; di <= 1; di++) {
                    IntArrayList near = byColumn.get(colKey(a.i() + di, a.j() + dj));
                    if (near == null) continue;
                    for (int q = 0; q < near.size(); q++) {
                        int o = near.getInt(q);
                        if (o <= k || Math.abs(failed.get(o).elevationM() - a.elevationM()) > joinM) continue;
                        int ra = root(parent, k), rb = root(parent, o);
                        if (ra != rb) parent[Math.max(ra, rb)] = Math.min(ra, rb);
                    }
                }
            }
        }
        it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<IntArrayList> groups = new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<>();
        for (int k = 0; k < n; k++) groups.computeIfAbsent(root(parent, k), q -> new IntArrayList()).add(k);
        for (IntArrayList group : groups.values()) {
            if (group.size() < SEED_CELLS) continue;
            FlankSearch.Seed s = fit(failed, group, maxRadiusM);
            if (s != null) out.add(s);
        }
        return out;
    }

    /** Cells a group needs for a seed: four points fix a sphere. */
    public static final int SEED_CELLS = 4;

    private static long colKey(int i, int j) {
        return ((long) i << 32) ^ (j & 0xFFFFFFFFL);
    }

    private static int root(int[] parent, int k) {
        while (parent[k] != k) k = parent[k] = parent[parent[k]];
        return k;
    }

    /** Kåsa's least-squares sphere through the group's cells, about their mean; null where it gives none. */
    private static FlankSearch.Seed fit(List<Failed> failed, IntArrayList group, double maxRadiusM) {
        int n = group.size();
        double mx = 0, my = 0, mz = 0;
        for (int q = 0; q < n; q++) {
            Failed f = failed.get(group.getInt(q));
            mx += f.x();
            my += f.y();
            mz += f.elevationM();
        }
        mx /= n;
        my /= n;
        mz /= n;
        // normal equations of [x y z 1]·[D E F G] = −(x² + y² + z²)
        double[][] a = new double[4][5];
        for (int q = 0; q < n; q++) {
            Failed f = failed.get(group.getInt(q));
            double x = f.x() - mx, y = f.y() - my, z = f.elevationM() - mz, r2 = x * x + y * y + z * z;
            double[] row = {x, y, z, 1};
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) a[i][j] += row[i] * row[j];
                a[i][4] -= row[i] * r2;
            }
        }
        double scale = 0;
        for (int i = 0; i < 4; i++) scale = Math.max(scale, Math.abs(a[i][i]));
        // Gaussian elimination with partial pivoting
        for (int col = 0; col < 4; col++) {
            int p = col;
            for (int r = col + 1; r < 4; r++) if (Math.abs(a[r][col]) > Math.abs(a[p][col])) p = r;
            if (!(Math.abs(a[p][col]) > 1e-12 * scale)) return null; // the cells lie in a plane or a line
            double[] t = a[p];
            a[p] = a[col];
            a[col] = t;
            for (int r = 0; r < 4; r++) {
                if (r == col) continue;
                double k = a[r][col] / a[col][col];
                for (int c = col; c < 5; c++) a[r][c] -= k * a[col][c];
            }
        }
        double d = a[0][4] / a[0][0], e = a[1][4] / a[1][1], fz = a[2][4] / a[2][2], gg = a[3][4] / a[3][3];
        double cx = -d / 2, cy = -e / 2, cz = -fz / 2, r2 = cx * cx + cy * cy + cz * cz - gg;
        if (!(r2 > 0)) return null;
        double r = Math.sqrt(r2);
        if (!(r <= maxRadiusM) || !(cz > 0)) return null;
        return new FlankSearch.Seed(cx + mx, cy + my, cz + mz, r);
    }
}
