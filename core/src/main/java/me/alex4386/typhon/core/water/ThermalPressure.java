package me.alex4386.typhon.core.water;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.field.Iapws97;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.field.WaterViscosity;
import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.SnapshotJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.Arrays;
import java.util.concurrent.Executor;

/**
 * Thermal pressurisation of the pore water under a volcano (products plan P22d): the excess pore pressure Δp over the
 * hydrostatic one that heating gives water held in the pores, and its diffusion through the rock.
 *
 * <p>Rice (2006, read) writes the fluid mass in a porous rock as dm/ρ_f = β dp − Λ dT (eq. 10, A16), with the storage
 * β = n (β_f + β_n) and the undrained pressurisation Λ = (λ_f − λ_n) / (β_f + β_n), and its balance as
 * ∂p/∂t − Λ ∂T/∂t = ∇·(α_hy ∇p), α_hy = k / (η_f β) (eq. 11, B1). Heating water in pores that cannot drain raises its
 * pressure by Λ per kelvin, about 1 MPa/K for liquid water; the pressure then diffuses far faster than the heat
 * (Delaney 1982, through Reid 2004, read). Reid (2004) showed that a pressure front from an intrusion 2.5 km down can
 * reach a volcano's core within a year, while the heat has not, and bring it to deep-seated failure, for a hydraulic
 * diffusivity between the extremes: higher, it drains (under 5 %); lower, it exceeds the lithostatic stress at the
 * intrusion (hydrofracture). Alteration lowers the permeability and helps it (Reid 2004, p. 376).
 *
 * <p>The field lives on the heat field's sections under the volcano: {@link #CELL}-block columns over the stress
 * field's inner patch, one cell per section in height. A cell's temperature is its section's mean; its rise between two
 * passes is the source. Per cell, from its pressure and temperature:
 * <ul>
 * <li>λ_f, β_f and the density of water from IAPWS-IF97 ({@link Iapws97#expansivity}), η_f from IAPWS 2008
 * ({@link WaterViscosity});</li>
 * <li>β_n = (β_d − β_s) / n − β_s, the pore space's compressibility at a fixed confining stress (Rice eq. A2), with β_d
 * the drained compressibility of the rock from the stress field's shear modulus and Poisson ratio, β_s
 * {@link #GRAIN_COMPRESSIBILITY} and λ_n = λ_s {@link #GRAIN_EXPANSION} (Rice's values for the solid grains, flagged
 * choices). Rock so porous that this is negative takes 0 (flagged);</li>
 * <li>n from the rock's kind at the cell's middle ({@link RockTable#porosity}), k from the groundwater's conductivity at
 * that depth, which carries its fractures, its alteration to clay and its seal;</li>
 * <li>α_hy scaled by the domain's hydrothermal speed, as the groundwater's flow is (flagged: one clock for both).</li>
 * </ul>
 * The diffusion step is implicit (backward Euler, unconditionally stable), solved by conjugate gradients, off the
 * world's thread on a copy of the inputs ({@link SnapshotJob}); the result is applied a column at a time. Cells above
 * the water table or the ground, and void cells, are drained (Δp = 0): the pressure leaves through the water table, as
 * in Reid's model through the ground. The grid's sides and bottom carry no flow (flagged). Magma carries no pore water:
 * its cells hold nothing and pass nothing.
 *
 * <p>Δp is capped at the vertical stress of the rock over the cell less the hydrostatic pressure: there the water lifts
 * its load and fractures the rock (Reid 2004: hydrofracture is very likely above the lithostatic stress). The stress
 * test reads the pore pressure with Δp in it ({@code PorePressure}), so the rock fails there as damage. Δp does not
 * fall below minus the hydrostatic pressure (flagged). The excess is not saved: a restart drains it (flagged).
 *
 * <p>Re-testing follows the changes, with no timer: a pass runs while the heat field steps sections in the grid or
 * some cell's Δp is at least {@link #FLOOR_PA}, and columns whose Δp moved by that much are told to the listener.
 *
 * <p>Used on the world's thread, except {@link Solver}, which the worker uses on a copy.
 */
public final class ThermalPressure {
    /** What the field reads of the world, on the world's thread. */
    public interface World {
        /** Mean temperature (°C) of the heat section with this key; NaN when the heat field does not hold it in memory. */
        double sectionMeanC(long sectionKey);

        /** Temperature (°C) where the heat field holds nothing: its background at a block. */
        double backgroundC(int x, int y, int z);

        /** Elevation of the water table at a block column (m); NaN for none. */
        double tableM(int x, int z);

        /** Elevation of the ground at a block column (m); NaN where unknown. */
        double groundM(int x, int z);

        /** Intrinsic permeability (m², without the hydrothermal speed) at a block column, a depth (m) below its ground. */
        double permeabilityM2(int x, int z, double depthM);

        /** The rock at a block; null where unknown. */
        BlockKind kind(int x, int y, int z);
    }

    /** Told of the block columns whose Δp moved by at least {@link #FLOOR_PA} in a pass. */
    @FunctionalInterface
    public interface Listener {
        void changed(int x0, int z0, int x1, int z1);
    }

    /**
     * A pore pressure change below which nothing is told and no pass runs (Pa): King, Stein &amp; Lin's (1994) 0.1 bar,
     * below which static stress changes are not seen to trigger failure (as the stress test's floor).
     */
    public static final double FLOOR_PA = 1e4;
    /** Compressibility of the solid grains (1/Pa): Rice 2006 (sec. A1), between mica and granite. A choice, flagged. */
    public static final double GRAIN_COMPRESSIBILITY = 1.6e-11;
    /** Volumetric thermal expansion of the solid grains (1/K): Rice 2006 (sec. A1), three times granite's linear one. Flagged. */
    public static final double GRAIN_EXPANSION = 2.4e-5;
    /** Columns of a cell (blocks): a heat section's. */
    public static final int CELL = 16;
    static final double WATER_DENSITY = 1000, GRAVITY = 9.81;

    // ---- geometry ----

    /** A regular grid of cells: {@code nx × nz} columns of {@code dxM}, {@code ny} layers of {@code dyM[l]}, layer 0 lowest. */
    public static final class Geometry {
        public final int nx, nz, ny;
        public final double dxM;
        public final double[] dyM;

        public Geometry(int nx, int nz, double dxM, double[] dyM) {
            this.nx = nx;
            this.nz = nz;
            this.ny = dyM.length;
            this.dxM = dxM;
            this.dyM = dyM.clone();
        }

        public int cells() {
            return nx * nz * ny;
        }

        public int index(int i, int j, int l) {
            return (l * nz + j) * nx + i;
        }

        public double volumeM3(int l) {
            return dxM * dxM * dyM[l];
        }
    }

    // ---- the solver: pure, on a copy ----

    /**
     * Steps Δp over a time: the source Λ ΔT, then the implicit diffusion step. Its arrays are reused from step to step
     * (no allocation once sized). Not thread-safe: one per field.
     */
    public static final class Solver {
        /** Per cell: storage β (1/Pa), mobility k/η (m²/(Pa·s)), Λ (Pa/K), cap and floor of Δp (Pa). */
        double[] beta = new double[0], mobility = beta, lambda = beta, cap = beta, floor = beta;
        /** Per cell: drained (Δp held at 0). */
        boolean[] drained = new boolean[0];
        private double[] tx = new double[0], tz = tx, ty = tx, diag = tx, b = tx, r = tx, zz = tx, p = tx, q = tx;
        private final double[] water = new double[3];
        /** Iterations of the last solve, and whether it reached its tolerance. */
        public int iterations;
        public boolean converged;
        /** Relative residual a solve stops at, and its most iterations (a cost bound, flagged). */
        public static final double TOLERANCE = 1e-10;
        public static final int MAX_ITERATIONS = 2000;

        void size(int n) {
            if (beta.length == n) return;
            beta = new double[n];
            mobility = new double[n];
            lambda = new double[n];
            cap = new double[n];
            floor = new double[n];
            drained = new boolean[n];
            tx = new double[n];
            tz = new double[n];
            ty = new double[n];
            diag = new double[n];
            b = new double[n];
            r = new double[n];
            zz = new double[n];
            p = new double[n];
            q = new double[n];
        }

        /**
         * Each cell's coefficients from its state (see the class): β, mobility, Λ, cap, floor and whether it is drained.
         *
         * @param centreM elevation of each layer's middle (m)
         * @param betaD the rock's drained compressibility (1/Pa)
         * @param speed the domain's hydrothermal speed
         */
        public void properties(Geometry g, double[] centreM, Input in, double betaD, double speed) {
            size(g.cells());
            for (int j = 0; j < g.nz; j++) {
                for (int i = 0; i < g.nx; i++) {
                    int column = j * g.nx + i;
                    double table = in.tableM[column], ground = in.groundM[column];
                    double top = Math.min(table, ground);
                    for (int l = 0; l < g.ny; l++) {
                        int c = g.index(i, j, l);
                        double e = centreM[l], n = in.porosity[c];
                        // magma: no pore water, no flow; above the water table, the ground, or a void: drained
                        if (in.molten[c]) {
                            drained[c] = false;
                            beta[c] = mobility[c] = lambda[c] = 0;
                            cap[c] = floor[c] = 0;
                            continue;
                        }
                        if (!(e < top) || !(n > 0)) {
                            drained[c] = true;
                            beta[c] = mobility[c] = lambda[c] = cap[c] = floor[c] = 0;
                            continue;
                        }
                        drained[c] = false;
                        double hydro = WATER_DENSITY * GRAVITY * (table - e);
                        double pAbs = Math.max(WaterSaturation.atmosphericPressurePa(table) + hydro + in.dp[c], 1e3);
                        double tK = in.tC[c] + 273.15;
                        Iapws97.expansivity(pAbs, tK, water);
                        double betaF = water[Iapws97.KAPPA], lambdaF = water[Iapws97.ALPHA];
                        double eta = WaterViscosity.viscosityPaS(tK, water[Iapws97.DENSITY]);
                        double betaN = Math.max(0, (betaD - GRAIN_COMPRESSIBILITY) / n - GRAIN_COMPRESSIBILITY);
                        beta[c] = n * (betaF + betaN);
                        lambda[c] = (lambdaF - GRAIN_EXPANSION) / (betaF + betaN);
                        mobility[c] = in.k[c] > 0 ? in.k[c] / eta * speed : 0;
                        // the rock's own weight over the cell (one density, the cell's: flagged), and the water standing on it
                        double load = in.rho[c] * GRAVITY * (ground - e) + (table > ground ? WATER_DENSITY * GRAVITY * (table - ground) : 0);
                        cap[c] = Math.max(0, load - hydro);
                        floor[c] = -hydro;
                    }
                }
            }
        }

        /** Sets constant coefficients on every cell (for tests): none drained, no cap. */
        void uniform(Geometry g, double beta, double mobility, double lambda) {
            size(g.cells());
            Arrays.fill(this.beta, beta);
            Arrays.fill(this.mobility, mobility);
            Arrays.fill(this.lambda, lambda);
            Arrays.fill(this.cap, Double.POSITIVE_INFINITY);
            Arrays.fill(this.floor, Double.NEGATIVE_INFINITY);
            Arrays.fill(this.drained, false);
        }

        /**
         * Advances {@code dp} (Pa, per cell, in place) by {@code dtS}: Λ ΔT from {@code dT} (K per cell over the step),
         * then the diffusion β ∂p/∂t = ∇·(k/η ∇p) by backward Euler. Face conductances are the harmonic means of the two
         * cells' (finite volumes), so what leaves one cell enters the next: the water is conserved but for what the drained
         * cells take.
         */
        public void advance(Geometry g, double dtS, double[] dT, double[] dp) {
            int n = g.cells();
            for (int c = 0; c < n; c++) {
                if (drained[c]) {
                    dp[c] = 0;
                    continue;
                }
                double v = dp[c] + (dT == null ? 0 : lambda[c] * dT[c]);
                dp[c] = Math.min(cap[c], Math.max(floor[c], v));
            }
            if (!(dtS > 0)) return;
            double dx = g.dxM;
            // conductances to the next cell in x, z and up (0 at the grid's sides and top: no flow)
            for (int l = 0; l < g.ny; l++) {
                double ah = dx * g.dyM[l], av = dx * dx;
                for (int j = 0; j < g.nz; j++) {
                    for (int i = 0; i < g.nx; i++) {
                        int c = g.index(i, j, l);
                        tx[c] = i + 1 < g.nx ? face(ah, dx / 2, c, dx / 2, c + 1) : 0;
                        tz[c] = j + 1 < g.nz ? face(ah, dx / 2, c, dx / 2, c + g.nx) : 0;
                        ty[c] = l + 1 < g.ny ? face(av, g.dyM[l] / 2, c, g.dyM[l + 1] / 2, c + g.nx * g.nz) : 0;
                    }
                }
            }
            int layer = g.nx * g.nz;
            double bNorm = 0;
            for (int l = 0; l < g.ny; l++) {
                double v = g.volumeM3(l);
                for (int j = 0; j < g.nz; j++) {
                    for (int i = 0; i < g.nx; i++) {
                        int c = g.index(i, j, l);
                        if (drained[c]) {
                            diag[c] = 1;
                            b[c] = 0;
                            continue;
                        }
                        double s = beta[c] * v / dtS;
                        double d = s + tx[c] + ty[c] + tz[c] + (i > 0 ? tx[c - 1] : 0) + (j > 0 ? tz[c - g.nx] : 0) + (l > 0 ? ty[c - layer] : 0);
                        if (!(d > 0)) {
                            // no storage and no flow (magma): holds no excess
                            diag[c] = 1;
                            b[c] = 0;
                            continue;
                        }
                        diag[c] = d;
                        b[c] = s * dp[c];
                        bNorm += b[c] * b[c];
                    }
                }
            }
            iterations = 0;
            converged = true;
            if (!(bNorm > 0)) {
                Arrays.fill(dp, 0, n, 0);
                return;
            }
            double tol2 = TOLERANCE * TOLERANCE * bNorm;
            // preconditioned conjugate gradients from the pressures before the step
            multiply(g, dp, q);
            double rz = 0, rr = 0;
            for (int c = 0; c < n; c++) {
                r[c] = b[c] - q[c];
                zz[c] = r[c] / diag[c];
                p[c] = zz[c];
                rz += r[c] * zz[c];
                rr += r[c] * r[c];
            }
            while (rr > tol2 && iterations < MAX_ITERATIONS) {
                multiply(g, p, q);
                double pq = 0;
                for (int c = 0; c < n; c++) pq += p[c] * q[c];
                if (!(pq > 0)) break;
                double alpha = rz / pq, rzNew = 0;
                rr = 0;
                for (int c = 0; c < n; c++) {
                    dp[c] += alpha * p[c];
                    r[c] -= alpha * q[c];
                    rr += r[c] * r[c];
                    zz[c] = r[c] / diag[c];
                    rzNew += r[c] * zz[c];
                }
                double k = rzNew / rz;
                rz = rzNew;
                for (int c = 0; c < n; c++) p[c] = zz[c] + k * p[c];
                iterations++;
            }
            converged = rr <= tol2;
            for (int c = 0; c < n; c++) dp[c] = drained[c] ? 0 : Math.min(cap[c], Math.max(floor[c], dp[c]));
        }

        /**
         * Conductance of a face of area {@code a} between two cells {@code h1} and {@code h2} from it. A drained cell
         * holds Δp = 0 at the face: only the other cell's half counts.
         */
        private double face(double a, double h1, int c1, double h2, int c2) {
            boolean d1 = drained[c1], d2 = drained[c2];
            if (d1 && d2) return 0;
            double m1 = mobility[c1], m2 = mobility[c2];
            if (d1) return m2 > 0 ? a * m2 / h2 : 0;
            if (d2) return m1 > 0 ? a * m1 / h1 : 0;
            if (!(m1 > 0) || !(m2 > 0)) return 0;
            return a / (h1 / m1 + h2 / m2);
        }

        /** out = A x: the diagonal less the conductances to the cells that are not drained. */
        private void multiply(Geometry g, double[] x, double[] out) {
            int layer = g.nx * g.nz;
            for (int l = 0; l < g.ny; l++) {
                for (int j = 0; j < g.nz; j++) {
                    for (int i = 0; i < g.nx; i++) {
                        int c = g.index(i, j, l);
                        double s = diag[c] * x[c];
                        if (!drained[c]) {
                            if (i + 1 < g.nx && !drained[c + 1]) s -= tx[c] * x[c + 1];
                            if (i > 0 && !drained[c - 1]) s -= tx[c - 1] * x[c - 1];
                            if (j + 1 < g.nz && !drained[c + g.nx]) s -= tz[c] * x[c + g.nx];
                            if (j > 0 && !drained[c - g.nx]) s -= tz[c - g.nx] * x[c - g.nx];
                            if (l + 1 < g.ny && !drained[c + layer]) s -= ty[c] * x[c + layer];
                            if (l > 0 && !drained[c - layer]) s -= ty[c - layer] * x[c - layer];
                        }
                        out[c] = s;
                    }
                }
            }
        }

        /** Water stored in excess (Σ β V Δp, m³ of water at the pores' pressure): what the diffusion conserves. */
        double storedM3(Geometry g, double[] dp) {
            double sum = 0;
            for (int l = 0; l < g.ny; l++) {
                double v = g.volumeM3(l);
                for (int c = l * g.nx * g.nz, end = c + g.nx * g.nz; c < end; c++) sum += beta[c] * v * dp[c];
            }
            return sum;
        }
    }

    /** What a pass copies on the world's thread for the worker. Two are kept and used in turn. */
    public static final class Input {
        public double dtS;
        public final double[] tC, dT, dp, k, porosity, rho;
        public final boolean[] molten;
        public final double[] tableM, groundM;

        public Input(Geometry g) {
            int n = g.cells(), columns = g.nx * g.nz;
            tC = new double[n];
            dT = new double[n];
            dp = new double[n];
            k = new double[n];
            porosity = new double[n];
            rho = new double[n];
            molten = new boolean[n];
            tableM = new double[columns];
            groundM = new double[columns];
        }
    }

    // ---- the field on the world's thread ----

    public final GeoScale scale;
    public final Geometry geometry;
    /** The grid's lowest block x and z (multiples of {@link #CELL}) and lowest section y. */
    public final int originX, originZ, sy0;
    private final double[] centreM;
    private final World world;
    private final Executor workers;
    private final double betaD;
    private final java.util.function.DoubleSupplier speed;
    private Listener listener;

    /** The excess pore pressure the world reads (Pa per cell). */
    private final float[] dp;
    /** The temperature the last pass took (°C), and what the cells' properties were read as. */
    private final double[] lastT, k, porosity, rho;
    private final boolean[] molten;
    /** Columns whose properties are to be read again. */
    private final boolean[] stale;
    private int staleCount;
    /** Sections in the grid the heat field stepped since the last pass, and those a pass under way reads. */
    private final LongOpenHashSet stepped = new LongOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.LongArrayList reading = new it.unimi.dsi.fastutil.longs.LongArrayList();
    /** Temperature change taken since the last pass (K per cell), handed over with it. */
    private final double[] pendingDT;
    private final Input[] inputs = new Input[2];
    private int nextInput;
    private final Solver solver = new Solver();
    private ResumableJob<Void> job;
    private double lastClockS = Double.NaN;
    private double maxAbsPa;
    /** Passes started, applied (solved: not quiet) and columns told; solver iterations of the last solve. */
    public long passes, applied, told;
    public int lastIterations;

    /**
     * @param originX,originZ lowest block of the grid (multiples of {@link #CELL})
     * @param nx,nz columns of {@link #CELL} blocks
     * @param sy0,sy1 lowest and highest section y
     * @param shearModulusPa,poisson the rock's elastic constants (the stress field's): β_d = 3 (1 − 2ν) / (2 μ (1 + ν))
     * @param speed the domain's hydrothermal speed, read at each pass
     * @param workers where the solve runs
     */
    public ThermalPressure(GeoScale scale, int originX, int originZ, int nx, int nz, int sy0, int sy1, double shearModulusPa, double poisson,
                           java.util.function.DoubleSupplier speed, World world, Executor workers) {
        this.scale = scale;
        this.originX = originX;
        this.originZ = originZ;
        this.sy0 = sy0;
        int ny = sy1 - sy0 + 1;
        double[] dy = new double[ny];
        centreM = new double[ny];
        for (int l = 0; l < ny; l++) {
            int y0 = (sy0 + l) << 4;
            double bottom = scale.elevationM(y0), top = scale.elevationM(y0 + 16);
            dy[l] = top - bottom;
            centreM[l] = (top + bottom) / 2;
        }
        geometry = new Geometry(nx, nz, CELL * scale.horizontalMetresPerBlock(), dy);
        this.world = world;
        this.workers = workers;
        this.betaD = 3 * (1 - 2 * poisson) / (2 * shearModulusPa * (1 + poisson));
        this.speed = speed;
        int n = geometry.cells();
        dp = new float[n];
        lastT = new double[n];
        Arrays.fill(lastT, Double.NaN);
        k = new double[n];
        porosity = new double[n];
        rho = new double[n];
        molten = new boolean[n];
        pendingDT = new double[n];
        stale = new boolean[nx * nz];
        Arrays.fill(stale, true);
        staleCount = nx * nz;
    }

    public void listen(Listener listener) {
        this.listener = listener;
    }

    /** Elevation of the middle of each layer (m). */
    public double centreM(int layer) {
        return centreM[layer];
    }

    /** The excess pore pressure at a block column and an elevation (Pa): the cell's, 0 outside the grid. */
    public double excessPa(int x, double elevationM, int z) {
        int i = Math.floorDiv(x - originX, CELL), j = Math.floorDiv(z - originZ, CELL);
        if (i < 0 || j < 0 || i >= geometry.nx || j >= geometry.nz) return 0;
        int y = (int) Math.floor(scale.yAtElevation(elevationM)), l = (y >> 4) - sy0;
        if (l < 0 || l >= geometry.ny) return 0;
        return dp[geometry.index(i, j, l)];
    }

    /** The largest |Δp| of the last pass (Pa). */
    public double maxAbsPa() {
        return maxAbsPa;
    }

    /** The heat field stepped a section: its temperature is read at the next pass if it lies in the grid. */
    public void sectionStepped(long sectionKey) {
        int l = Keys.sectionY(sectionKey) - sy0;
        int i = (Keys.sectionX(sectionKey) << 4) - originX, j = (Keys.sectionZ(sectionKey) << 4) - originZ;
        if (l < 0 || l >= geometry.ny || i < 0 || j < 0 || i >= geometry.nx * CELL || j >= geometry.nz * CELL) return;
        stepped.add(sectionKey);
    }

    /** The ground of block columns changed (its water, alteration or seal): their cells' properties are read again. */
    public void groundChanged(int x0, int z0, int x1, int z1) {
        int i0 = Math.max(0, Math.floorDiv(x0 - originX, CELL)), i1 = Math.min(geometry.nx - 1, Math.floorDiv(x1 - originX, CELL));
        int j0 = Math.max(0, Math.floorDiv(z0 - originZ, CELL)), j1 = Math.min(geometry.nz - 1, Math.floorDiv(z1 - originZ, CELL));
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                int c = j * geometry.nx + i;
                if (!stale[c]) {
                    stale[c] = true;
                    staleCount++;
                }
            }
        }
    }

    /** Whether a pass is under way (its copy, its solve or its application). */
    public boolean busy() {
        return job != null;
    }

    /**
     * Goes on with the pass under way within the budget, or starts one if anything changed: sections stepped, cells to
     * read, or an excess still to diffuse.
     */
    public void step(double clockS, StepBudget budget) {
        if (job != null) {
            if (!job.ready()) return;
            if (job.step(budget)) job = null;
            return;
        }
        if (stepped.isEmpty() && staleCount == 0 && !(maxAbsPa >= FLOOR_PA)) return;
        passes++;
        Input in = inputs[nextInput];
        if (in == null) in = inputs[nextInput] = new Input(geometry);
        nextInput ^= 1;
        double dt = lastClockS == lastClockS ? Math.max(0, clockS - lastClockS) : 0;
        lastClockS = clockS;
        in.dtS = dt;
        Input input = in;
        double speedNow = speed == null ? 1 : speed.getAsDouble();
        job = SnapshotJob.of(new Copy(input), workers, s -> solve(s, speedNow), s -> s == null ? Jobs.done(null) : new Apply(s));
        if (job.step(budget)) job = null;
    }

    /** The solve, on a worker: null where nothing is to be done. */
    private Input solve(Input in, double speedNow) {
        boolean any = false;
        for (int c = 0; c < in.dT.length && !any; c++) any = in.dT[c] != 0 || Math.abs(in.dp[c]) >= FLOOR_PA;
        if (!any) return null;
        solver.properties(geometry, centreM, in, betaD, speedNow);
        solver.advance(geometry, in.dtS, in.dT, in.dp);
        return in;
    }

    /** Copies the inputs on the world's thread: properties of stale columns, the water and ground, the stepped sections. */
    private final class Copy implements ResumableJob<Input> {
        private final Input in;
        private int column, phase, section;

        Copy(Input in) {
            this.in = in;
        }

        @Override
        public boolean step(StepBudget budget) {
            Geometry g = geometry;
            int columns = g.nx * g.nz;
            boolean least = true;
            if (phase == 0) {
                // the columns: their water and ground, and the properties of those marked
                while (column < columns) {
                    if (!least && budget.spent()) return false;
                    least = false;
                    int i = column % g.nx, j = column / g.nx, x = originX + i * CELL + CELL / 2, z = originZ + j * CELL + CELL / 2;
                    in.tableM[column] = world.tableM(x, z);
                    double ground = world.groundM(x, z);
                    in.groundM[column] = ground;
                    int work = 1;
                    if (stale[column]) {
                        readColumn(i, j, x, z, ground);
                        stale[column] = false;
                        staleCount--;
                        work += g.ny;
                    }
                    column++;
                    budget.work(work);
                }
                phase = 1;
                // the sections stepped from here on are the next pass's
                reading.clear();
                for (LongIterator it = stepped.iterator(); it.hasNext(); ) reading.add(it.nextLong());
                stepped.clear();
                budget.work(reading.size() >> 4);
            }
            if (phase == 1) {
                // the stepped sections' temperatures: the change since the last pass is the source
                while (section < reading.size()) {
                    if (!least && budget.spent()) return false;
                    least = false;
                    long key = reading.getLong(section++);
                    int i = ((Keys.sectionX(key) << 4) - originX) / CELL, j = ((Keys.sectionZ(key) << 4) - originZ) / CELL, l = Keys.sectionY(key) - sy0;
                    int c = g.index(i, j, l);
                    double t = world.sectionMeanC(key);
                    budget.work(4);
                    if (!(t == t) || molten[c]) continue;
                    if (lastT[c] == lastT[c]) pendingDT[c] += t - lastT[c];
                    lastT[c] = t;
                }
                phase = 2;
                column = 0;
            }
            // the copy, a layer at a time
            int layer = g.nx * g.nz;
            while (column < g.ny) {
                if (!least && budget.spent()) return false;
                least = false;
                int from = column * layer, to = from + layer;
                for (int c = from; c < to; c++) {
                    in.tC[c] = lastT[c];
                    in.dp[c] = dp[c];
                    in.dT[c] = in.dtS > 0 ? pendingDT[c] : 0;
                    in.k[c] = k[c];
                    in.porosity[c] = porosity[c];
                    in.rho[c] = rho[c];
                    in.molten[c] = molten[c];
                }
                // the change is handed over with a pass that has a time to step over; the first pass only reads
                if (in.dtS > 0) Arrays.fill(pendingDT, from, to, 0);
                column++;
                budget.work(layer >> 4);
            }
            return true;
        }

        @Override
        public Input result() {
            return in;
        }
    }

    /** Reads a column's cells: rock, porosity, density, permeability, and the temperature of those never read. */
    private void readColumn(int i, int j, int x, int z, double groundM) {
        Geometry g = geometry;
        for (int l = 0; l < g.ny; l++) {
            int c = g.index(i, j, l), y = ((sy0 + l) << 4) + 8;
            double e = centreM[l];
            BlockKind kind = world.kind(x, y, z);
            boolean melt = kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST;
            molten[c] = melt;
            if (kind == null || RockTable.isVoid(kind) || melt) {
                porosity[c] = 0;
                k[c] = 0;
                rho[c] = 0;
            } else {
                porosity[c] = RockTable.porosity(kind);
                rho[c] = RockTable.density(kind);
                double depth = groundM - e;
                k[c] = depth > 0 ? world.permeabilityM2(x, z, depth) : 0;
            }
            if (lastT[c] != lastT[c]) {
                double t = world.sectionMeanC(Keys.section((originX >> 4) + i, sy0 + l, (originZ >> 4) + j));
                lastT[c] = t == t ? t : world.backgroundC(x, y, z);
            }
        }
    }

    /** Applies a solved pass a layer of columns at a time: the new Δp, and the columns told where it moved. */
    private final class Apply implements ResumableJob<Void> {
        private final Input in;
        private int column;
        private double max;

        Apply(Input in) {
            this.in = in;
        }

        @Override
        public boolean step(StepBudget budget) {
            Geometry g = geometry;
            int columns = g.nx * g.nz;
            boolean least = true;
            while (column < columns) {
                if (!least && budget.spent()) return false;
                least = false;
                int i = column % g.nx, j = column / g.nx;
                boolean moved = false;
                for (int l = 0; l < g.ny; l++) {
                    int c = g.index(i, j, l);
                    float now = (float) in.dp[c];
                    if (Math.abs(now - dp[c]) >= FLOOR_PA) moved = true;
                    dp[c] = now;
                    max = Math.max(max, Math.abs(now));
                }
                if (moved && listener != null) {
                    int x0 = originX + i * CELL, z0 = originZ + j * CELL;
                    listener.changed(x0, z0, x0 + CELL - 1, z0 + CELL - 1);
                    told++;
                }
                column++;
                budget.work(1 + (g.ny >> 2));
            }
            maxAbsPa = max;
            applied++;
            lastIterations = solver.iterations;
            return true;
        }

        @Override
        public Void result() {
            return null;
        }
    }
}
