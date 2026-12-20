package me.alex4386.typhon.core.products.lahar;

import me.alex4386.typhon.core.products.pdc.DenseLayer;
import me.alex4386.typhon.core.settings.GeoScale;

import java.util.Arrays;
import java.util.List;

/**
 * A lahar or flood over the ground (products plan P26a): depth-averaged water and sediment on a grid of cells, solved
 * for one event. Pure: it reads only its {@link Input} and returns a {@link Result}; no world, no settings, no randomness.
 *
 * <p>Model:
 * <ul>
 * <li>the mixture's vertical depth {@code h} and its momentum {@code (hu, hv)} on the horizontal grid, driven by
 *     pressure and gravity together as {@code -g h ∂η/∂x}, η the flow's surface;</li>
 * <li>the sediment {@code s = h C_v} carried as a tracer: water and solids move together;</li>
 * <li>one stress from water to mud, the depth-integrated friction slope of O'Brien, Julien &amp; Fullerton 1993
 *     (eq. 9, read): {@code S_f = τ_y/(γ_m h) + K η V/(8 γ_m h²) + n² V²/h^{4/3}}, with
 *     {@code τ_y = α₂ e^{β₂ C_v}} and {@code η = α₁ e^{β₁ C_v}} (their eqs. 10, 11). At small C_v it is Manning water;
 *     as C_v rises it becomes a Bingham-quadratic mud. No class is chosen beforehand: the flow's class is named after
 *     the run from its concentration ({@link FlowClass});</li>
 * <li>loose ground taken up where the bed shear passes a threshold ({@link Erosion}), the taken solids entering at rest;</li>
 * <li>water lost into the ground at each cell's infiltration rate; only the water above what fills the pores of the
 *     solids at {@link #PACKING}.</li>
 * </ul>
 *
 * <p>Numerics: first-order finite volumes on the cells of {@link DenseLayer}, explicit, time step by {@link #CFL}.
 * Not DenseLayer's scheme: its slope source along the ground kept cells next to cliffs flowing for ever (see the
 * stage note, As built P26a).
 * <ul>
 * <li>Two cells are in contact through a face unless one's surface lies below the other's ground; there the face is a
 *     wall for the lower one and the upper one spills over it with its own velocity.</li>
 * <li>Through a contact face the mass moves at the mean of the two velocities, taken from the upwind cell; a cell at
 *     rest gives nothing. A diffusion of half the signal speed times the smaller of the depth and the surface
 *     difference comes only from a moving side.</li>
 * <li>No cell gives more than it holds (each face's share scaled down). What crosses carries its giver's velocity and
 *     concentration.</li>
 * <li>The surface-slope source is averaged over the faces in contact and taken from the new depths
 *     (forward-backward).</li>
 * </ul>
 * The yield stress is applied after the explicit step as a stress that never reverses the motion, so a mud at rest
 * stays at rest until its driving beats it. The viscous and turbulent terms are applied semi-implicitly, as FullSWOF
 * does for Manning friction (Delestre et al. 2014, read; after Bristeau &amp; Coussin 2001):
 * {@code q ← q / (1 + Δt (K η / (8 ρ h²) + g n² |q| / h^{7/3}))}, stable on thin layers and never reversing.
 * A flow with nothing entering is set at rest when its depths stop changing ({@link #SETTLED_M_PER_S}) or when it
 * keeps more energy than its friction allows ({@link #PUMPED_SHARE}). The loops run in a fixed order with no
 * parallel sums: two runs are equal bit for bit.
 *
 * <p>The ground is lowered by the bed taken up as it is taken, so a breach in a dam of loose ground deepens as it is cut
 * (products P26e). Deposits are laid only when the flow comes to rest, after the solve.
 *
 * <p>Books (m³): water in + solids in + solids eroded = solids and pore water deposited + water ponded + water and solids
 * into standing water + water and solids out of the domain + water and solids still flowing + water infiltrated.
 */
public final class LaharLayer {
    private LaharLayer() {}

    /** Gravity (m/s²). */
    public static final double G = DenseLayer.G;
    /** Blocks per cell edge: the PDC's own (40 m at the default 10 m a block). */
    public static final int BLOCKS_PER_CELL = DenseLayer.BLOCKS_PER_CELL;
    /** Courant number on the fastest signal |u| + √(g h); 1/4, as DenseLayer, for the unsplit 2D step. */
    public static final double CFL = 0.25;
    /** Below this thickness (m) a cell is dry: no velocity, at rest. Numerical. */
    public static final double MIN_FLOWING_M = 1e-3;
    /** A cell counts as inundated (area, runout, arrival, peaks) where the flow was at least this thick (m): as the PDC. */
    public static final double INUNDATED_M = DenseLayer.INUNDATED_M;
    /**
     * A flow whose depths change nowhere faster than this (m/s) over two steps with nothing entering has settled, and is set at rest
     * (numerical). It ends states where cells still move but carry nothing on, such as mud swapping between the cells
     * at the bottom of a dip narrower than a cell, which the cells cannot fill.
     */
    public static final double SETTLED_M_PER_S = 1e-6;
    /**
     * A closed flow (nothing entering, leaving or eroded) that, over the time a gravity wave takes to cross it, loses
     * less than this share of the energy its friction took out is held in motion by the scheme and is set at rest
     * (numerical, flag). Friction is the only sink of a closed flow and the scheme's diffusion only adds to it, so a
     * physical flow loses at least all of it; the first-order scheme on coarse cells can drive a slow circulation in
     * a pool next to walls, which this ends.
     */
    public static final double PUMPED_SHARE = 0.5;
    /** Density of water (kg/m³). */
    public static final double WATER_DENSITY = 1000;
    /**
     * Volume share of solids in a deposit at rest, and the most a flow can carry (flag: random loose packing, about 0.6).
     * Deposits are written at it; infiltration takes only the water above what fills the deposit's pores, and erosion
     * stops when the flow is this full.
     */
    public static final double PACKING = 0.6;
    /**
     * Upper concentrations (by volume) of streamflow and hyperconcentrated flow, for naming the flow afterwards (Pierson
     * &amp; Costa 1987, not read, <b>verify</b>).
     */
    public static final double STREAMFLOW_MAX_CV = 0.2, HYPERCONCENTRATED_MAX_CV = 0.5;

    /** Cell edge (m) at a volcano's scale. */
    public static double cellM(GeoScale scale) {
        return BLOCKS_PER_CELL * scale.metresPerBlock();
    }

    /** Mixture density (kg/m³) at a volume concentration of solids: {@code ρ_w + C_v (ρ_s − ρ_w)}. */
    public static double mixtureDensity(double cv, double solidDensity) {
        return WATER_DENSITY + cv * (solidDensity - WATER_DENSITY);
    }

    /** The flow's class by its concentration, named after the run (Pierson &amp; Costa 1987 terms). */
    public enum FlowClass {
        STREAMFLOW, HYPERCONCENTRATED, DEBRIS_FLOW;

        public static FlowClass of(double cv) {
            return cv < STREAMFLOW_MAX_CV ? STREAMFLOW : cv < HYPERCONCENTRATED_MAX_CV ? HYPERCONCENTRATED : DEBRIS_FLOW;
        }

        /** The class in words, for messages and the inspect tool. */
        public static String label(FlowClass c) {
            return switch (c) {
                case STREAMFLOW -> "streamflow";
                case HYPERCONCENTRATED -> "hyperconcentrated flow";
                case DEBRIS_FLOW -> "debris flow";
            };
        }
    }

    /**
     * The stress law (O'Brien, Julien &amp; Fullerton 1993, eq. 9, read).
     *
     * @param manningN       turbulent-dispersive resistance as a Manning n (s m^-1/3)
     * @param laminarK       laminar resistance K (24 for smooth wide channels, more for rough ones)
     * @param viscosityPaS   α₁ of {@code η = α₁ e^{β₁ C_v}} (Pa s)
     * @param viscosityExp   β₁
     * @param yieldPa        α₂ of {@code τ_y = α₂ e^{β₂ C_v}} (Pa)
     * @param yieldExp       β₂
     */
    public record Rheology(double manningN, double laminarK, double viscosityPaS, double viscosityExp, double yieldPa,
                           double yieldExp) {
        public Rheology {
            if (!(manningN >= 0) || !(laminarK >= 0) || !(viscosityPaS >= 0) || !(yieldPa >= 0) || !Double.isFinite(viscosityExp)
                    || !Double.isFinite(yieldExp))
                throw new IllegalArgumentException("bad rheology");
        }

        /**
         * The default (all flagged):
         * <ul>
         * <li>Manning n 0.05, the value Shrestha et al. 2011 (read) gave moderately vegetated slopes and inside the 0.035–0.10
         *     O'Brien et al. 1993 (read) used on the Rudd Creek fan;</li>
         * <li>K 24, smooth wide channels (O'Brien et al. 1993); rougher ground has more;</li>
         * <li>η: α₁ 0.000602 poise, β₁ 22.5, an intermediate value of the FLO-2D manual's library as Shrestha et al. 2011
         *     took it;</li>
         * <li>τ_y: α₂ 1.75 dyn/cm², β₂ 17.475, their fit to La Conchita's debris (5 257 Pa at C_v 0.59).</li>
         * </ul>
         * The library itself is O'Brien &amp; Julien 1988, Table 3 (not read, <b>verify</b>).
         */
        public static final Rheology DEFAULT = new Rheology(0.05, 24, 0.000602 * 0.1, 22.5, 1.75 * 0.1, 17.475);

        /** Yield stress (Pa) at a volume concentration. */
        public double yieldStress(double cv) {
            return yieldPa * Math.exp(yieldExp * cv);
        }

        /** Dynamic viscosity (Pa s) at a volume concentration. */
        public double viscosity(double cv) {
            return viscosityPaS * Math.exp(viscosityExp * cv);
        }

        /** Bed shear stress (Pa) of a layer {@code h} thick moving at {@code u}, of density {@code rho}: ρ g h S_f. */
        public double bedStress(double h, double u, double cv, double rho) {
            return yieldStress(cv) + laminarK * viscosity(cv) * u / (8 * h) + rho * G * manningN * manningN * u * u / Math.cbrt(h);
        }
    }

    /**
     * Bed erosion (bulking): where the bed shear τ_b of a moving flow passes {@code criticalPa}, loose ground goes at
     * {@code ratePerPa (τ_b − τ_c)} metres of bed a second, while the bed has loose ground and the flow is not full
     * ({@link #PACKING}). An excess-shear law; form and constants flagged until a sourced entrainment law is read (owner
     * question 8; Iverson et al. 2011 asked for). The solids taken enter at rest and slow the flow; the bed's pores are
     * taken as dry (flag).
     */
    public record Erosion(double ratePerPa, double criticalPa) {
        public Erosion {
            if (!(ratePerPa >= 0) || !(criticalPa >= 0)) throw new IllegalArgumentException("bad erosion");
        }

        /**
         * The default (flag): 1e-6 m of bed a second per Pa over a threshold of 1 Pa (about the Shields stress of 1 mm
         * ash, not read). A 3 m flow at 10 m/s on loose ground (τ_b near 3 kPa) takes some 3 mm a second.
         */
        public static final Erosion DEFAULT = new Erosion(1e-6, 1);
        /** No erosion. */
        public static final Erosion NONE = new Erosion(0, 0);
    }

    /**
     * Water and solids entering at one cell (m³/s), linear between the given times (s after the event began) and none
     * outside them, at the given velocity (m/s).
     */
    public record Hydrograph(int cell, double[] timesS, double[] waterM3PerS, double[] solidsM3PerS, double speedX, double speedZ) {
        public Hydrograph {
            if (timesS.length < 1 || waterM3PerS.length != timesS.length || solidsM3PerS.length != timesS.length)
                throw new IllegalArgumentException("hydrograph arrays disagree");
            for (int i = 0; i < timesS.length; i++) {
                if (!(waterM3PerS[i] >= 0) || !(solidsM3PerS[i] >= 0) || (i > 0 && !(timesS[i] >= timesS[i - 1])))
                    throw new IllegalArgumentException("bad hydrograph");
                double all = waterM3PerS[i] + solidsM3PerS[i];
                if (all > 0 && solidsM3PerS[i] > PACKING * all) throw new IllegalArgumentException("hydrograph fuller than packing");
            }
        }

        /** A constant inflow from 0 to {@code durationS}. */
        public static Hydrograph constant(int cell, double waterM3PerS, double solidsM3PerS, double durationS) {
            return new Hydrograph(cell, new double[]{0, durationS}, new double[]{waterM3PerS, waterM3PerS},
                    new double[]{solidsM3PerS, solidsM3PerS}, 0, 0);
        }

        /** When the inflow ends (s). */
        public double endS() {
            return timesS[timesS.length - 1];
        }

        /** Rate at {@code t}: {@code which} 0 water, 1 solids. */
        double rate(double t, int which) {
            double[] v = which == 0 ? waterM3PerS : solidsM3PerS;
            if (t < timesS[0] || t > timesS[timesS.length - 1]) return 0;
            for (int i = 1; i < timesS.length; i++)
                if (t <= timesS[i]) {
                    double span = timesS[i] - timesS[i - 1];
                    return span > 0 ? v[i - 1] + (v[i] - v[i - 1]) * (t - timesS[i - 1]) / span : v[i];
                }
            return v[v.length - 1];
        }
    }

    /**
     * One event. Cell {@code (i, k)} is index {@code i + k * nx}; its centre lies {@code (i + ½, k + ½)} cell lengths from
     * the grid's corner, block {@code (originX, originZ)}. Arrays that may be null mean none.
     *
     * @param ground            ground height of each cell (m, any datum)
     * @param water             standing water or sea: what enters it is booked into water
     * @param bedM              loose ground on each cell that the flow can take up (m; null: none)
     * @param bedSolids         volume share of solids in that loose ground
     * @param infiltrationMPerS rate water goes into the ground on each cell (m/s; null: none)
     * @param runoffMPerS       water entering each cell from rain or melt (m/s; null: none), from 0 to {@code runoffEndS}
     * @param initialM          mixture standing on each cell at the start, at rest (m; null: none)
     * @param initialCv         its volume concentration of solids
     * @param hydrographs       point inflows
     * @param solidDensity      the solids' density (kg/m³)
     * @param refXM             the point runout and drop are measured from, metres from the grid's corner along x
     * @param refZM             the same along z
     * @param maxS              longest the solver runs (s); what still moves then is booked flowing
     */
    public record Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water, float[] bedM,
                        double bedSolids, float[] infiltrationMPerS, float[] runoffMPerS, double runoffEndS, float[] initialM,
                        double initialCv, List<Hydrograph> hydrographs, double solidDensity, Rheology rheology, Erosion erosion,
                        double refXM, double refZM, double maxS) {
        public Input {
            int n = nx * nz;
            if (nx < 1 || nz < 1 || ground.length != n || water.length != n || (bedM != null && bedM.length != n)
                    || (infiltrationMPerS != null && infiltrationMPerS.length != n) || (runoffMPerS != null && runoffMPerS.length != n)
                    || (initialM != null && initialM.length != n))
                throw new IllegalArgumentException("grid and arrays disagree");
            if (!(cellM > 0) || !(solidDensity > 0) || !(maxS >= 0) || !(runoffEndS >= 0) || !(bedSolids >= 0 && bedSolids <= PACKING)
                    || !(initialCv >= 0 && initialCv <= PACKING) || rheology == null || erosion == null || hydrographs == null)
                throw new IllegalArgumentException("bad lahar input");
            for (Hydrograph hg : hydrographs)
                if (hg.cell < 0 || hg.cell >= n) throw new IllegalArgumentException("hydrograph outside the grid");
            hydrographs = List.copyOf(hydrographs);
        }
    }

    /**
     * Volume books (m³): water and solids in; solids taken from the bed; solids deposited and the water in their pores;
     * water ponded on land at rest; water and solids into standing water; out of the domain; still flowing when time ran
     * out; water infiltrated.
     */
    public record Books(double waterInM3, double solidsInM3, double erodedM3, double depositedM3, double poreWaterM3,
                        double pondedM3, double waterIntoWaterM3, double solidsIntoWaterM3, double waterLeftM3, double solidsLeftM3,
                        double waterFlowingM3, double solidsFlowingM3, double infiltratedM3) {
        /** Water in − water out, all routes. */
        public double waterImbalanceM3() {
            return waterInM3 - (poreWaterM3 + pondedM3 + waterIntoWaterM3 + waterLeftM3 + waterFlowingM3 + infiltratedM3);
        }

        /** Solids in + eroded − solids out, all routes. */
        public double solidsImbalanceM3() {
            return solidsInM3 + erodedM3 - (depositedM3 + solidsIntoWaterM3 + solidsLeftM3 + solidsFlowingM3);
        }
    }

    /**
     * The event: the volume that flowed (water and solids in plus solids eroded, m³); the peak discharge out of the domain
     * (m³/s); the inundated area on land (m²); runout and drop (m) from the reference point to the farthest inundated
     * cell; the flow's concentration when the most was flowing, and its class by it.
     */
    public record Event(double volumeM3, double peakOutflowM3PerS, double areaM2, double runoutM, double dropM, double cv,
                        FlowClass flowClass) {}

    /**
     * Per cell, by index (land cells; water cells only {@code intoWaterM}):
     * <ul>
     * <li>peak thickness (m), peak speed (m/s), peak dynamic pressure ½ ρ_m u² (Pa), and arrival (s, NaN where never at
     *     least {@link #INUNDATED_M} thick);</li>
     * <li>deposit: solids at {@link #PACKING} (m), the concentration of the mixture that came to rest there (NaN where
     *     none), water ponded on top (m);</li>
     * <li>loose ground taken up (m of bed);</li>
     * <li>on a water cell, the mixture that entered it (m);</li>
     * <li>the last time the flow was at least {@link #INUNDATED_M} thick (s, NaN where never), and at the peak dynamic
     *     pressure the flow's velocity (m/s, east and south) and its concentration C_v (products plan P26f: what the
     *     hosts show and what pushes an entity).</li>
     * </ul>
     *
     * @param endS     when the solver stopped (s)
     * @param substeps  time steps taken
     * @param cellSteps cells worked, summed over the steps (the cost)
     */
    public record Result(float[] peakDepthM, float[] peakSpeed, float[] peakPressurePa, float[] arrivalS, float[] depositM,
                         float[] depositCv, float[] pondedM, float[] erodedM, float[] intoWaterM, Event event, Books books, double endS,
                         long substeps, long cellSteps, float[] lastS, float[] peakX, float[] peakZ, float[] peakCv) {}

    /** Solves one event until nothing moves and nothing enters, or {@link Input#maxS} has passed. */
    public static Result solve(Input in) {
        final int nx = in.nx, nz = in.nz, n = nx * nz;
        final double dx = in.cellM, area = dx * dx, rhoS = in.solidDensity;
        final Rheology rh = in.rheology;
        final double nn = rh.manningN * rh.manningN, kEta = rh.laminarK / 8;
        final Erosion ero = in.erosion;
        final boolean erodes = in.bedM != null && in.bedSolids > 0 && ero.ratePerPa > 0;

        double[] h = new double[n], qx = new double[n], qz = new double[n], s = new double[n];
        double[] dh = new double[n], dqx = new double[n], dqz = new double[n], ds = new double[n];
        double[] qOld = new double[n], hOld = new double[n];
        double[] bed = new double[n], eroded = new double[n], into = new double[n];
        boolean[] rest = new boolean[n];
        float[] peakH = new float[n], peakU = new float[n], peakP = new float[n], arrival = new float[n];
        float[] lastAt = new float[n], peakX = new float[n], peakZ = new float[n], cellCv = new float[n];
        Arrays.fill(arrival, Float.NaN);
        Arrays.fill(lastAt, Float.NaN);
        if (in.bedM != null) for (int c = 0; c < n; c++) bed[c] = Math.max(0, in.bedM[c]);

        final Box held = new Box(nx, nz), box = new Box(nx, nz), sources = new Box(nx, nz), runoffBox = new Box(nx, nz);
        double waterIn = 0, solidsIn = 0, erodedM3 = 0, waterInto = 0, solidsInto = 0, waterLeft = 0, solidsLeft = 0, infiltrated = 0;
        if (in.initialM != null)
            for (int c = 0; c < n; c++) {
                double hc = Math.max(0, in.initialM[c]);
                if (hc == 0) continue;
                h[c] = hc;
                s[c] = hc * in.initialCv;
                waterIn += area * (hc - s[c]);
                solidsIn += area * s[c];
                held.include(c % nx, c / nx);
            }
        if (in.runoffMPerS != null)
            for (int c = 0; c < n; c++) if (in.runoffMPerS[c] > 0) runoffBox.include(c % nx, c / nx);
        double hydroEnd = 0;
        for (Hydrograph hg : in.hydrographs) {
            sources.include(hg.cell % nx, hg.cell / nx);
            hydroEnd = Math.max(hydroEnd, hg.endS());
        }

        double peakOut = 0, peakFlowM3 = 0, peakCv = 0;
        double t = 0;
        long steps = 0, cellSteps = 0;
        final double dtMax = CFL * Math.sqrt(dx / G);
        // the ground follows the erosion within the solve: a breach deepens as it is cut (products P26e)
        final float[] gnd = in.ground.clone();
        final Faces faces = new Faces(dx, gnd, h, s, rest, dh, ds);
        final double[] xL = new double[(nx + 1) * nz], xR = new double[(nx + 1) * nz], zL = new double[nx * (nz + 1)], zR = new double[nx * (nz + 1)];
        final double[] theta = new double[n];
        final Box feed = new Box(nx, nz);
        boolean wasStill = false;
        double windowEnd = -1, windowEnergy = 0, friction = 0;

        while (t < in.maxS) {
            final boolean runoffOn = in.runoffMPerS != null && t < in.runoffEndS;
            final boolean hydroOn = t < hydroEnd;
            feed.clear();
            if (runoffOn) feed.take(runoffBox);
            if (hydroOn) feed.take(sources);
            box.around(held, feed);
            if (box.i0 > box.i1) break;
            cellSteps += (long) (box.i1 - box.i0 + 1) * (box.k1 - box.k0 + 1);

            // signal speeds over every wet cell; the state at the start of the step for the implicit friction
            double smax = 0;
            for (int k = box.k0; k <= box.k1; k++)
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    rest[c] = qx[c] == 0 && qz[c] == 0;
                    hOld[c] = h[c];
                    qOld[c] = Math.hypot(qx[c], qz[c]);
                    if (h[c] <= 0) continue;
                    double u = rest[c] ? 0 : qOld[c] / h[c];
                    smax = Math.max(smax, u + Math.sqrt(G * h[c]));
                }
            for (Hydrograph hg : in.hydrographs) smax = Math.max(smax, Math.hypot(hg.speedX, hg.speedZ));
            double dt = smax > 0 ? Math.min(dtMax, CFL * dx / smax) : dtMax;
            if (runoffOn && t + dt > in.runoffEndS && in.runoffEndS > t) dt = in.runoffEndS - t;
            if (t + dt > in.maxS) dt = in.maxS - t;
            final double r = dt / dx;
            double outM3 = 0;

            for (int k = box.k0; k <= box.k1; k++) {
                int from = box.i0 + k * nx, to = box.i1 + 1 + k * nx;
                Arrays.fill(dh, from, to, 0);
                Arrays.fill(dqx, from, to, 0);
                Arrays.fill(dqz, from, to, 0);
                Arrays.fill(ds, from, to, 0);
            }
            // what each side of each face gives across it (m²/s), x faces row by row, then z faces column by column
            for (int k = box.k0; k <= box.k1; k++)
                for (int f = box.i0; f <= box.i1 + 1; f++)
                    faces.give(f > 0 ? f - 1 + k * nx : -1, f < nx ? f + k * nx : -1, qx, xL, xR, f + k * (nx + 1));
            for (int i = box.i0; i <= box.i1; i++)
                for (int f = box.k0; f <= box.k1 + 1; f++)
                    faces.give(f > 0 ? i + (f - 1) * nx : -1, f < nz ? i + f * nx : -1, qz, zL, zR, i + f * nx);
            // no cell gives more than it holds (the scale of what each gives)
            for (int k = box.k0; k <= box.k1; k++)
                for (int i = box.i0; i <= box.i1; i++) {
                    int c = i + k * nx;
                    double out = r * (xR[i + k * (nx + 1)] + xL[i + 1 + k * (nx + 1)] + zR[i + k * nx] + zL[i + (k + 1) * nx]);
                    theta[c] = out > h[c] ? h[c] / out : 1;
                }
            double leftW = 0, leftS = 0;
            for (int k = box.k0; k <= box.k1; k++)
                for (int f = box.i0; f <= box.i1 + 1; f++) {
                    int fi = f + k * (nx + 1);
                    if (xL[fi] == 0 && xR[fi] == 0) continue;
                    double[] lost = faces.carry(f > 0 ? f - 1 + k * nx : -1, f < nx ? f + k * nx : -1, xL[fi], xR[fi], qx, qz, dqx, dqz, theta);
                    leftW += lost[0];
                    leftS += lost[1];
                }
            for (int i = box.i0; i <= box.i1; i++)
                for (int f = box.k0; f <= box.k1 + 1; f++) {
                    int fi = i + f * nx;
                    if (zL[fi] == 0 && zR[fi] == 0) continue;
                    double[] lost = faces.carry(f > 0 ? i + (f - 1) * nx : -1, f < nz ? i + f * nx : -1, zL[fi], zR[fi], qz, qx, dqz, dqx, theta);
                    leftW += lost[0];
                    leftS += lost[1];
                }
            waterLeft += leftW * dt * dx;
            solidsLeft += leftS * dt * dx;
            outM3 += (leftW + leftS) * dt * dx;
            // the update of what crossed; then pressure and gravity, g h ∂η/∂x, from the new depths (forward-backward:
            // a gravity wave neither grows nor decays by the stepping)
            double change = 0;
            for (int k = box.k0; k <= box.k1; k++)
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    change = Math.max(change, Math.abs(dh[c]));
                    h[c] += r * dh[c];
                    qx[c] += r * dqx[c];
                    qz[c] += r * dqz[c];
                    s[c] += r * ds[c];
                }
            for (int k = box.k0; k <= box.k1; k++)
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    if (h[c] <= 0) continue;
                    int i = c - k * nx;
                    dqx[c] = faces.surfaceSlope(c, i > 0 ? c - 1 : -1, i < nx - 1 ? c + 1 : -1);
                    dqz[c] = faces.surfaceSlope(c, k > 0 ? c - nx : -1, k < nz - 1 ? c + nx : -1);
                }
            for (int k = box.k0; k <= box.k1; k++)
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    if (h[c] <= 0) continue;
                    qx[c] -= dt * G * h[c] * dqx[c];
                    qz[c] -= dt * G * h[c] * dqz[c];
                }
            // sources: runoff over its cells, hydrographs at the middle of the step
            if (runoffOn) {
                for (int k = runoffBox.k0; k <= runoffBox.k1; k++)
                    for (int c = runoffBox.i0 + k * nx, end = runoffBox.i1 + k * nx; c <= end; c++) {
                        double add = in.runoffMPerS[c] * dt;
                        if (!(add > 0)) continue;
                        h[c] += add;
                        waterIn += area * add;
                    }
            }
            if (hydroOn) {
                double mid = t + 0.5 * dt;
                for (Hydrograph hg : in.hydrographs) {
                    double w = hg.rate(mid, 0) * dt, sv = hg.rate(mid, 1) * dt;
                    if (w + sv <= 0) continue;
                    double add = (w + sv) / area;
                    h[hg.cell] += add;
                    s[hg.cell] += sv / area;
                    qx[hg.cell] += add * hg.speedX;
                    qz[hg.cell] += add * hg.speedZ;
                    waterIn += w;
                    solidsIn += sv;
                }
            }
            t += dt;
            steps++;
            peakOut = Math.max(peakOut, outM3 / dt);

            // water; stress; infiltration; erosion; peaks; the cells held now
            held.clear();
            boolean moving = false, disturbed = leftW + leftS > 0;
            double energy = 0, hTop = 0;
            double flowM3 = 0, flowS = 0;
            for (int k = box.k0; k <= box.k1; k++)
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    double hc = h[c];
                    if (in.water[c]) {
                        if (hc != 0) {
                            disturbed = true;
                            waterInto += area * (hc - s[c]);
                            solidsInto += area * s[c];
                            into[c] += hc;
                            if (Float.isNaN(arrival[c])) arrival[c] = (float) t;
                            h[c] = 0;
                            s[c] = 0;
                        }
                        qx[c] = 0;
                        qz[c] = 0;
                        continue;
                    }
                    if (hc < MIN_FLOWING_M) {
                        qx[c] = 0;
                        qz[c] = 0;
                    } else {
                        double cv = Math.clamp(s[c] / hc, 0, PACKING);
                        double rho = mixtureDensity(cv, rhoS);
                        double q = Math.hypot(qx[c], qz[c]);
                        if (q > 0) {
                            double keBefore = 0.5 * q * q / hc;
                            // yield: a stress that never reverses the motion
                            double stop = dt * rh.yieldStress(cv) / rho;
                            if (q <= stop) {
                                qx[c] = 0;
                                qz[c] = 0;
                                q = 0;
                            } else {
                                double keep = 1 - stop / q;
                                qx[c] *= keep;
                                qz[c] *= keep;
                                q *= keep;
                                // viscous and turbulent, semi-implicit
                                double ho = Math.max(hOld[c], MIN_FLOWING_M);
                                double damp = 1 + dt * (kEta * rh.viscosity(cv) / (rho * hc * hc)
                                        + G * nn * qOld[c] / (ho * hc * Math.cbrt(hc)));
                                qx[c] /= damp;
                                qz[c] /= damp;
                                q /= damp;
                            }
                            friction += area * (keBefore - 0.5 * q * q / hc);
                        }
                        // erosion of loose ground under a moving flow
                        if (erodes && q > 0 && bed[c] > 0) {
                            double u = q / hc, tau = rh.bedStress(hc, u, cv, rho);
                            if (tau > ero.criticalPa) {
                                double e = Math.min(bed[c], ero.ratePerPa * (tau - ero.criticalPa) * dt);
                                double room = (PACKING * hc - s[c]) / ((1 - PACKING) * in.bedSolids);
                                e = Math.min(e, Math.max(0, room));
                                if (e > 0) {
                                    double add = e * in.bedSolids;
                                    bed[c] -= e;
                                    eroded[c] += e;
                                    gnd[c] -= (float) e;
                                    h[c] += add;
                                    s[c] += add;
                                    erodedM3 += area * add;
                                    disturbed = true;
                                    hc = h[c];
                                }
                            }
                        }
                    }
                    // infiltration: the water above what fills the solids' pores
                    if (in.infiltrationMPerS != null && in.infiltrationMPerS[c] > 0 && hc > 0) {
                        double free = hc - s[c] / PACKING;
                        double take = Math.min(Math.max(0, free), in.infiltrationMPerS[c] * dt);
                        if (take > 0) {
                            h[c] -= take;
                            infiltrated += area * take;
                            hc = h[c];
                            if (hc < MIN_FLOWING_M) {
                                qx[c] = 0;
                                qz[c] = 0;
                            }
                        }
                    }
                    if (hc > 0) energy += area * (0.5 * (qx[c] * qx[c] + qz[c] * qz[c]) / hc + G * hc * (gnd[c] + 0.5 * hc));
                    boolean mv = qx[c] != 0 || qz[c] != 0;
                    if (mv) {
                        moving = true;
                        flowM3 += hc;
                        flowS += s[c];
                    }
                    hTop = Math.max(hTop, hc);
                    if (hc >= INUNDATED_M) {
                        if (Float.isNaN(arrival[c])) arrival[c] = (float) t;
                        lastAt[c] = (float) t;
                        double cv = Math.clamp(s[c] / hc, 0, PACKING), u = Math.hypot(qx[c], qz[c]) / hc;
                        double p = 0.5 * mixtureDensity(cv, rhoS) * u * u;
                        if (hc > peakH[c]) peakH[c] = (float) hc;
                        if (u > peakU[c]) peakU[c] = (float) u;
                        if (p > peakP[c]) {
                            peakP[c] = (float) p;
                            peakX[c] = (float) (qx[c] / hc);
                            peakZ[c] = (float) (qz[c] / hc);
                            cellCv[c] = (float) cv;
                        }
                    }
                    if (hc != 0 || qx[c] != 0 || qz[c] != 0) held.include(c % nx, k);
                }
            if (flowM3 * area > peakFlowM3) {
                peakFlowM3 = flowM3 * area;
                peakCv = flowS / flowM3;
            }
            boolean feeding = (in.runoffMPerS != null && t < in.runoffEndS) || t < hydroEnd;
            if (!moving && !feeding) break;
            boolean still = change / dx < SETTLED_M_PER_S;
            // the energy books of a closed flow: with nothing coming in, leaving or eroded over the time a gravity
            // wave takes to cross the flow, friction alone takes energy out and the scheme's own diffusion only
            // adds to that; a flow that keeps more than half of what friction took is driven by the scheme
            boolean pumped = false;
            if (feeding || disturbed || windowEnd < 0) {
                windowEnd = t + Math.max(held.i1 - held.i0 + 1, held.k1 - held.k0 + 1) * dx / Math.sqrt(G * Math.max(hTop, MIN_FLOWING_M));
                windowEnergy = energy;
                friction = 0;
            } else if (t >= windowEnd) {
                pumped = friction > 0 && energy - windowEnergy > -PUMPED_SHARE * friction;
                windowEnd = -1;
            }
            if (!feeding && (pumped || still && wasStill)) {
                // moving but carrying nothing: the flow has settled
                for (int k = box.k0; k <= box.k1; k++)
                    for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                        qx[c] = 0;
                        qz[c] = 0;
                    }
                break;
            }
            wasStill = still;
        }

        // what rests is deposit and ponded water; what still moves is flowing
        float[] depM = new float[n], depCv = new float[n], ponded = new float[n], erodedF = new float[n], intoF = new float[n];
        Arrays.fill(depCv, Float.NaN);
        double deposited = 0, pore = 0, pondedM3 = 0, waterFlowing = 0, solidsFlowing = 0;
        for (int c = 0; c < n; c++) {
            erodedF[c] = (float) eroded[c];
            intoF[c] = (float) into[c];
            double hc = h[c];
            if (hc == 0) continue;
            if (qx[c] != 0 || qz[c] != 0) {
                waterFlowing += area * (hc - s[c]);
                solidsFlowing += area * s[c];
                continue;
            }
            double sc = s[c], w = hc - sc, poreW = Math.min(w, sc * (1 - PACKING) / PACKING);
            deposited += area * sc;
            pore += area * poreW;
            pondedM3 += area * (w - poreW);
            if (sc > 0) {
                depM[c] = (float) (sc / PACKING);
                depCv[c] = (float) (sc / hc);
            }
            ponded[c] = (float) (w - poreW);
        }

        // event: inundated land, runout and drop from the reference point
        int ri = Math.min(nx - 1, Math.max(0, (int) Math.floor(in.refXM / dx)));
        int rk = Math.min(nz - 1, Math.max(0, (int) Math.floor(in.refZM / dx)));
        double zr = in.ground[ri + rk * nx], runout = 0, drop = 0;
        int wet = 0;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                if (in.water[c] || Float.isNaN(arrival[c])) continue;
                wet++;
                double d = Math.hypot((i + 0.5) * dx - in.refXM, (k + 0.5) * dx - in.refZM);
                if (d > runout) {
                    runout = d;
                    drop = zr - in.ground[c];
                }
            }
        Event event = new Event(waterIn + solidsIn + erodedM3, peakOut, wet * area, runout, drop, peakCv, FlowClass.of(peakCv));
        Books books = new Books(waterIn, solidsIn, erodedM3, deposited, pore, pondedM3, waterInto, solidsInto, waterLeft, solidsLeft,
                waterFlowing, solidsFlowing, infiltrated);
        return new Result(peakH, peakU, peakP, arrival, depM, depCv, ponded, erodedF, intoF, event, books, t, steps, cellSteps, lastAt, peakX, peakZ,
                cellCv);
    }

    /** A box of cells, as {@code DenseLayer}'s: a step works only on the cells held and one around them. */
    static final class Box {
        final int nx, nz;
        int i0, i1, k0, k1;

        Box(int nx, int nz) {
            this.nx = nx;
            this.nz = nz;
            clear();
        }

        void clear() {
            i0 = k0 = Integer.MAX_VALUE;
            i1 = k1 = Integer.MIN_VALUE;
        }

        void include(int i, int k) {
            if (i < i0) i0 = i;
            if (i > i1) i1 = i;
            if (k < k0) k0 = k;
            if (k > k1) k1 = k;
        }

        void around(Box a, Box b) {
            clear();
            take(a);
            take(b);
            if (i0 > i1) return;
            i0 = Math.max(0, i0 - 1);
            k0 = Math.max(0, k0 - 1);
            i1 = Math.min(nx - 1, i1 + 1);
            k1 = Math.min(nz - 1, k1 + 1);
        }

        void take(Box o) {
            if (o == null || o.i0 > o.i1) return;
            include(o.i0, o.k0);
            include(o.i1, o.k1);
        }

        int faceX0() {
            return i0 == 0 ? 0 : i0 + 1;
        }

        int faceX1() {
            return i1 == nx - 1 ? nx : i1;
        }

        int faceZ0() {
            return k0 == 0 ? 0 : k0 + 1;
        }

        int faceZ1() {
            return k1 == nz - 1 ? nz : k1;
        }
    }

    /**
     * The faces between cells and at the grid's edges, and the surface's slope.
     *
     * <p>Each side of a face gives what its own velocity carries across, {@code h max(u, 0)} toward the other side, and
     * the deeper side also gives the scheme's diffusion, {@code ½ a minmod(Δh, Δη)} with {@code a} the faster signal
     * |u| + √(g h): a flux-vector split upwind scheme whose diffusion is zero in a lake at rest (Δη = 0) and in uniform
     * flow down a slope (Δh = 0). What crosses carries the giver's velocity and concentration. A side at rest gives no
     * diffusion: a mixture held by its yield does not spill. No cell gives more than it holds: what it gives is scaled
     * down to its depth if it would. A side whose surface stands under the other side's ground is not in contact: it
     * gives nothing, and the face is a wall for it; the side above spills over the step with its own velocity.
     *
     * <p>Pressure and gravity act together as a source, {@code −g h ∂η/∂x} with η the surface, so a lake at rest feels
     * nothing and a flow down a slope is driven by the slope, also where the ground steps by more than the flow is deep
     * (a reconstruction to the face's higher ground drives it there by {@code ½ g h²} alone, the coarse-cell failure
     * Delestre et al. 2014, read, warn of). The surface's slope is taken over the faces the cell is in contact through.
     * (Flag: the pressure is not in conservation form, so the momentum across a bore is not conserved exactly; the
     * Stoker test bounds the error.)
     */
    private static final class Faces {
        final double dx;
        final float[] ground;
        final double[] h, s, dh, ds;
        final boolean[] rest;
        final double[] lost = new double[2];

        Faces(double dx, float[] ground, double[] h, double[] s, boolean[] rest, double[] dh, double[] ds) {
            this.dx = dx;
            this.ground = ground;
            this.h = h;
            this.s = s;
            this.rest = rest;
            this.dh = dh;
            this.ds = ds;
        }

        /** Whether cell {@code c}'s surface reaches cell {@code o}'s ground. */
        boolean contact(int c, int o) {
            return ground[o] <= ground[c] + h[c];
        }

        /**
         * The surface's slope (rise per metre along the axis) at cell {@code c}, from its faces with {@code before} and
         * {@code after} (−1: none): the mean over the faces it is in contact through, 0 if none.
         */
        double surfaceSlope(int c, int before, int after) {
            double eta = ground[c] + h[c], sum = 0;
            int m = 0;
            if (before >= 0 && contact(c, before)) {
                sum += (eta - ground[before] - h[before]) / dx;
                m++;
            }
            if (after >= 0 && contact(c, after)) {
                sum += (ground[after] + h[after] - eta) / dx;
                m++;
            }
            return m == 0 ? 0 : sum / m;
        }

        private double velocity(int c, double[] q) {
            return h[c] >= MIN_FLOWING_M ? q[c] / h[c] : 0;
        }

        /**
         * What each side of the face between {@code lc} and {@code rc} (−1: the grid's edge; rc after lc along the axis)
         * gives across it, into {@code toR[f]} and {@code toL[f]}. Normal momentum {@code qn}. At an edge a cell gives
         * what flows out; nothing comes in.
         */
        void give(int lc, int rc, double[] qn, double[] toR, double[] toL, int f) {
            double gl = 0, gr = 0;
            if (lc >= 0 && rc >= 0) {
                double hl = h[lc], hr = h[rc];
                if (hl > 0 || hr > 0) {
                    boolean cl = contact(lc, rc), cr = contact(rc, lc);
                    double ul = velocity(lc, qn), ur = velocity(rc, qn);
                    if (cl && cr) {
                        // in contact: the face's velocity is the mean of the two, the depth the giver's
                        double uf = 0.5 * (ul + ur);
                        if (uf > 0 && !rest[lc]) gl = hl * uf;
                        else if (uf < 0 && !rest[rc]) gr = -hr * uf;
                    } else if (cl) gl = hl * Math.max(ul, 0); // over a step: the upper side spills with its own velocity
                    else if (cr) gr = hr * Math.max(-ur, 0);
                    if (cl && cr) {
                        double dH = hr - hl, dEta = ground[rc] + hr - ground[lc] - hl;
                        double d = Math.abs(dEta) < Math.abs(dH) ? dEta : dH;
                        if (d != 0) {
                            double a = Math.max(Math.abs(ul) + Math.sqrt(G * Math.max(0, hl)), Math.abs(ur) + Math.sqrt(G * Math.max(0, hr)));
                            if (d < 0 && !rest[lc]) gl += -0.5 * a * d;
                            else if (d > 0 && !rest[rc]) gr += 0.5 * a * d;
                        }
                    }
                }
            } else if (lc >= 0) {
                gl = h[lc] * Math.max(velocity(lc, qn), 0);
            } else if (rc >= 0) {
                gr = h[rc] * Math.max(-velocity(rc, qn), 0);
            }
            toR[f] = gl;
            toL[f] = gr;
        }

        /**
         * Carries what the two sides give, scaled by their {@code theta}, with their velocities and concentrations. Returns
         * the water and solids (m²/s) that left the grid over this face.
         */
        double[] carry(int lc, int rc, double gl, double gr, double[] qn, double[] qt, double[] dqn, double[] dqt, double[] theta) {
            lost[0] = 0;
            lost[1] = 0;
            double fh = 0, fn = 0, ft = 0, fs = 0;
            if (gl > 0) {
                double m = gl * theta[lc], c = share(s[lc], h[lc]);
                fh += m;
                fn += m * velocity(lc, qn);
                ft += m * velocity(lc, qt);
                fs += m * c;
                if (rc < 0) {
                    lost[0] += m * (1 - c);
                    lost[1] += m * c;
                }
            }
            if (gr > 0) {
                double m = gr * theta[rc], c = share(s[rc], h[rc]);
                fh -= m;
                fn -= m * velocity(rc, qn);
                ft -= m * velocity(rc, qt);
                fs -= m * c;
                if (lc < 0) {
                    lost[0] += m * (1 - c);
                    lost[1] += m * c;
                }
            }
            if (lc >= 0) {
                dh[lc] -= fh;
                dqn[lc] -= fn;
                dqt[lc] -= ft;
                ds[lc] -= fs;
            }
            if (rc >= 0) {
                dh[rc] += fh;
                dqn[rc] += fn;
                dqt[rc] += ft;
                ds[rc] += fs;
            }
            return lost;
        }
    }

    private static double share(double s, double h) {
        return h > 0 ? s / h : 0;
    }
}
