package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.settings.GeoScale;

import java.util.Arrays;

/**
 * The dense basal layer of a pyroclastic density current (products plan P11): depth-averaged mass and momentum
 * on a grid of cells over the ground, solved for one release phase. Pure: it reads only its {@link Input} and
 * returns a {@link Result}; no world, no settings, no randomness.
 *
 * <p>Model, after VolcFlow (Kelfoun &amp; Druitt 2005, as Ogburn &amp; Calder 2017 describe it, read):
 * <ul>
 * <li>thickness {@code h} normal to the ground, momentum {@code (hu, hv)} on the horizontal grid;</li>
 * <li>gravity along the ground's slope, {@code -g h sin α} in the steepest direction;</li>
 * <li>earth pressure coefficient 1: the pressure flux is {@code ½ g cos α h²};</li>
 * <li>a retarding stress against the motion, {@code T = T₀ + ζ ρ u²}: the constant retarding stress T₀
 *     of Kelfoun et al. 2009 and a dimensionless velocity term ζ (VolcFlow's {@code coef_u2});</li>
 * <li>plastic yield: a cell whose driving over a step does not beat the stress comes to rest, and a cell at rest
 *     stays at rest until it does. What rests when the flow has stopped is the deposit.</li>
 * </ul>
 * A uniform layer on an incline rests when it is no thicker than {@code T₀ / (ρ g sin θ)}.
 *
 * <p>Numerics: first-order finite volumes with the Rusanov flux, explicit, unsplit, time step by
 * {@link #CFL}. Between two cells at rest no mass moves and only the mean pressure acts, so a deposit does not
 * creep by the scheme's diffusion. The stress is applied after the explicit step and never reverses the motion.
 * The loops run in a fixed order with no parallel sums: two runs are equal bit for bit.
 *
 * <p>Books (kg of solids): in = deposited + under water + left the domain + still flowing.
 */
public final class DenseLayer {
    private DenseLayer() {}

    /** Gravity (m/s²). */
    public static final double G = 9.81;
    /** Blocks per cell edge: the plan's 4 × 4 (40 m at the default 10 m a block). Flagged choice. */
    public static final int BLOCKS_PER_CELL = 4;
    /** Courant number on the fastest signal |u| + √(g h cos α); 1/4 keeps the unsplit 2D Rusanov step positive. */
    public static final double CFL = 0.25;
    /** Below this thickness (m) a cell is dry: no velocity, at rest. Numerical. */
    public static final double MIN_FLOWING_M = 1e-3;
    /**
     * A cell counts as inundated (area, runout, arrival, peaks) where the flow was at least this thick (m):
     * the 10 cm filter of Charbonnier &amp; Gertisser 2009, which drops the scheme's thin fringe and less than 5 %
     * of the volume (Ogburn &amp; Calder 2017, read).
     */
    public static final double INUNDATED_M = 0.10;
    /**
     * Constant retarding stress T₀ (Pa): 5 kPa, the value Kelfoun et al. 2009 fitted to Tungurahua's 2006 flows from
     * a collapsing fountain (via Ogburn &amp; Calder 2017, read; the paper itself not read, <b>verify</b>). Fits run
     * 5–50 kPa, larger and thicker flows higher; it cannot be estimated from volume (Ogburn &amp; Calder 2017).
     */
    public static final double RETARDING_STRESS_PA = 5_000;
    /**
     * Velocity term ζ of the stress (dimensionless): 0, a constant stress only, as the VolcFlow runs Ogburn &amp;
     * Calder 2017 report. Kelfoun 2011's form and values are <b>verify</b>.
     */
    public static final double VELOCITY_COEFF = 0;
    /** Volume share of solids in the dense current: 0.5, a granular flow near loose packing. <b>verify</b>. */
    public static final double SOLIDS_FRACTION = 0.5;

    /** Cell edge (m) at a volcano's scale. */
    public static double cellM(GeoScale scale) {
        return BLOCKS_PER_CELL * scale.metresPerBlock();
    }

    /** Bulk density of the dense current (kg/m³): its solids; the gas's mass is left out. */
    public static double bulkDensity(double clastDensity) {
        return SOLIDS_FRACTION * clastDensity;
    }

    /** Speed (m/s) of a collapsing fountain landing from {@code collapseM}: √(2 g H). */
    public static double entrySpeed(double collapseM) {
        return Math.sqrt(2 * G * Math.max(0, collapseM));
    }

    /**
     * Radius (m) of the ring a collapse enters on: one cell, the ring of the vent cell's neighbours. Flagged: the
     * fountain's own landing radius is not modelled.
     */
    public static double ringRadiusM(double cellM) {
        return cellM;
    }

    /**
     * One release phase. Cell {@code (i, k)} is index {@code i + k * nx}; its centre lies {@code (i + ½, k + ½)}
     * cell lengths from the grid's corner, which is block {@code (originX, originZ)}.
     *
     * @param ground ground height of each cell (m, any datum)
     * @param water standing water on a cell: what enters it is booked under water
     * @param solidsKgPerS solids entering, constant over the phase
     * @param durationS length of the phase (s)
     * @param centreXM entry ring centre, metres from the grid's corner along x
     * @param centreZM the same along z
     * @param ringRadiusM radius of the entry ring (m)
     * @param entrySpeedMPerS speed at entry, outward from the centre
     * @param bulkDensity the current's bulk density (kg/m³)
     * @param temperatureC the current's temperature
     * @param retardingStressPa T₀
     * @param velocityCoeff ζ
     * @param maxS longest the solver runs (s after the phase began); what still moves then is booked flowing
     */
    public record Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water,
                        double solidsKgPerS, double durationS, double centreXM, double centreZM, double ringRadiusM,
                        double entrySpeedMPerS, double bulkDensity, double temperatureC, double clastDensity,
                        double silica, double retardingStressPa, double velocityCoeff, double maxS) {
        public Input {
            if (nx < 1 || nz < 1 || ground.length != nx * nz || water.length != nx * nz)
                throw new IllegalArgumentException("grid and arrays disagree");
            if (!(cellM > 0) || !(bulkDensity > 0) || !(solidsKgPerS >= 0) || !(durationS >= 0) || !(maxS >= durationS)
                    || !(retardingStressPa >= 0) || !(velocityCoeff >= 0) || !(entrySpeedMPerS >= 0) || !(ringRadiusM >= 0))
                throw new IllegalArgumentException("bad dense-layer input");
        }
    }

    /** One flow's record: deposited volume (m³), runout L and drop H (m) from the ring's centre, H/L, inundated area (m²). */
    public record Event(double volumeM3, double runoutM, double dropM, double hOverL, double areaM2) {}

    /** Mass books (kg of solids). */
    public record Books(double inKg, double depositedKg, double underWaterKg, double leftKg, double flowingKg) {
        /** in − (deposited + under water + left + flowing). */
        public double imbalanceKg() {
            return inKg - (depositedKg + underWaterKg + leftKg + flowingKg);
        }
    }

    /**
     * Per cell, by index: deposit thickness (m) and its temperature (NaN where none); peak dynamic pressure ½ ρ u²
     * (Pa), peak temperature (NaN where never inundated), flow vector (m/s) at the peak, arrival time (s after
     * the phase began, NaN where never inundated); on a water cell, the thickness at the current's bulk density of
     * what entered it ({@code underWaterM}) and its arrival is when the first of it did. Water cells count for
     * neither the peaks nor the {@link Event}.
     *
     * @param endS when the solver stopped (s)
     * @param substeps time steps taken
     */
    public record Result(float[] depositM, float[] depositC, float[] peakPressurePa, float[] peakC, float[] flowX,
                         float[] flowZ, float[] arrivalS, float[] underWaterM, Event event, Books books, double endS, long substeps) {}

    /** Solves one phase until the flow has stopped or {@link Input#maxS} has passed. */
    public static Result solve(Input in) {
        final int nx = in.nx, nz = in.nz, n = nx * nz;
        final double dx = in.cellM, area = dx * dx, rho = in.bulkDensity;
        final double t0 = in.retardingStressPa / rho, zeta = in.velocityCoeff;

        // ground slope: sin α per axis and cos α of the steepest slope, central differences (one-sided at edges)
        double[] sx = new double[n], sz = new double[n], cosA = new double[n];
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                double gx = (in.ground[i < nx - 1 ? c + 1 : c] - in.ground[i > 0 ? c - 1 : c])
                        / (dx * ((i < nx - 1 ? 1 : 0) + (i > 0 ? 1 : 0)));
                double gz = (in.ground[k < nz - 1 ? c + nx : c] - in.ground[k > 0 ? c - nx : c])
                        / (dx * ((k < nz - 1 ? 1 : 0) + (k > 0 ? 1 : 0)));
                if (nx == 1) gx = 0;
                if (nz == 1) gz = 0;
                double norm = Math.sqrt(1 + gx * gx + gz * gz);
                sx[c] = gx / norm;
                sz[c] = gz / norm;
                cosA[c] = 1 / norm;
            }

        // entry ring: cells whose centre lies within half a cell of the ring; the nearest cell if none
        int ringCount = 0;
        int[] ring = new int[n];
        int nearest = 0;
        double nearestD = Double.POSITIVE_INFINITY;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                double d = Math.hypot((i + 0.5) * dx - in.centreXM, (k + 0.5) * dx - in.centreZM);
                if (Math.abs(d - in.ringRadiusM) <= 0.5 * dx) ring[ringCount++] = i + k * nx;
                if (d < nearestD) {
                    nearestD = d;
                    nearest = i + k * nx;
                }
            }
        if (ringCount == 0) ring[ringCount++] = nearest;
        ring = Arrays.copyOf(ring, ringCount);
        double[] ringUx = new double[ringCount], ringUz = new double[ringCount];
        for (int r = 0; r < ringCount; r++) {
            int c = ring[r];
            double ex = (c % nx + 0.5) * dx - in.centreXM, ez = (c / nx + 0.5) * dx - in.centreZM, d = Math.hypot(ex, ez);
            if (d > 0) {
                ringUx[r] = in.entrySpeedMPerS * ex / d;
                ringUz[r] = in.entrySpeedMPerS * ez / d;
            }
        }
        // thickness rate per ring cell (m/s)
        final double ringRate = in.solidsKgPerS / (rho * area * ringCount);

        double[] h = new double[n], qx = new double[n], qz = new double[n];
        double[] dh = new double[n], dqx = new double[n], dqz = new double[n];
        boolean[] rest = new boolean[n];
        float[] peakP = new float[n], peakC = new float[n], flowX = new float[n], flowZ = new float[n], arrival = new float[n];
        double[] under = new double[n];
        Arrays.fill(peakC, Float.NaN);
        Arrays.fill(arrival, Float.NaN);
        double inKg = 0, underKg = 0, leftKg = 0;
        double t = 0;
        long steps = 0;
        // a step never outruns a layer as deep as a cell is long (numerical bound for a still, filling source)
        final double dtMax = CFL * Math.sqrt(dx / G);

        while (true) {
            boolean sourceOn = t < in.durationS && in.solidsKgPerS > 0;
            double smax = sourceOn ? in.entrySpeedMPerS : 0;
            boolean moving = false;
            for (int c = 0; c < n; c++) {
                rest[c] = qx[c] == 0 && qz[c] == 0;
                if (!rest[c]) {
                    moving = true;
                    double u = Math.hypot(qx[c], qz[c]) / h[c];
                    smax = Math.max(smax, u + Math.sqrt(G * Math.max(0, h[c]) * cosA[c]));
                }
            }
            if (!sourceOn && !moving) break;
            if (t >= in.maxS) break;
            double dt = smax > 0 ? Math.min(dtMax, CFL * dx / smax) : dtMax;
            if (sourceOn && t + dt > in.durationS) dt = in.durationS - t;
            if (t + dt > in.maxS) dt = in.maxS - t;
            double r = dt / dx;

            Arrays.fill(dh, 0);
            Arrays.fill(dqx, 0);
            Arrays.fill(dqz, 0);
            // x faces, west edge to east edge
            for (int k = 0; k < nz; k++) {
                int row = k * nx;
                for (int f = 0; f <= nx; f++) {
                    int lc = f > 0 ? row + f - 1 : -1, rc = f < nx ? row + f : -1;
                    double fh, fn, ft;
                    if (lc >= 0 && rc >= 0) {
                        if (rest[lc] && rest[rc]) {
                            if (h[lc] <= 0 && h[rc] <= 0) continue;
                            fh = 0;
                            fn = 0.25 * G * (cosA[lc] * h[lc] * h[lc] + cosA[rc] * h[rc] * h[rc]);
                            ft = 0;
                        } else {
                            double[] fl = flux(h[lc], qx[lc], qz[lc], cosA[lc]), fr = flux(h[rc], qx[rc], qz[rc], cosA[rc]);
                            double a = Math.max(speed(h[lc], qx[lc], cosA[lc]), speed(h[rc], qx[rc], cosA[rc]));
                            fh = 0.5 * (fl[0] + fr[0]) - 0.5 * a * (h[rc] - h[lc]);
                            fn = 0.5 * (fl[1] + fr[1]) - 0.5 * a * (qx[rc] - qx[lc]);
                            ft = 0.5 * (fl[2] + fr[2]) - 0.5 * a * (qz[rc] - qz[lc]);
                        }
                    } else {
                        int c = lc >= 0 ? lc : rc;
                        double out = lc >= 0 ? qx[c] : -qx[c]; // outward normal momentum
                        if (out > 0 && !rest[c]) {
                            double[] fc = flux(h[c], qx[c], qz[c], cosA[c]);
                            fh = fc[0];
                            fn = fc[1];
                            ft = fc[2];
                            leftKg += rho * Math.abs(fh) * dt * dx;
                        } else {
                            if (h[c] <= 0) continue;
                            fh = 0;
                            fn = 0.5 * G * cosA[c] * h[c] * h[c];
                            ft = 0;
                        }
                    }
                    if (lc >= 0) {
                        dh[lc] -= fh;
                        dqx[lc] -= fn;
                        dqz[lc] -= ft;
                    }
                    if (rc >= 0) {
                        dh[rc] += fh;
                        dqx[rc] += fn;
                        dqz[rc] += ft;
                    }
                }
            }
            // z faces, north edge to south edge; the normal is z, the tangent x
            for (int i = 0; i < nx; i++) {
                for (int f = 0; f <= nz; f++) {
                    int lc = f > 0 ? i + (f - 1) * nx : -1, rc = f < nz ? i + f * nx : -1;
                    double fh, fn, ft;
                    if (lc >= 0 && rc >= 0) {
                        if (rest[lc] && rest[rc]) {
                            if (h[lc] <= 0 && h[rc] <= 0) continue;
                            fh = 0;
                            fn = 0.25 * G * (cosA[lc] * h[lc] * h[lc] + cosA[rc] * h[rc] * h[rc]);
                            ft = 0;
                        } else {
                            double[] fl = flux(h[lc], qz[lc], qx[lc], cosA[lc]), fr = flux(h[rc], qz[rc], qx[rc], cosA[rc]);
                            double a = Math.max(speed(h[lc], qz[lc], cosA[lc]), speed(h[rc], qz[rc], cosA[rc]));
                            fh = 0.5 * (fl[0] + fr[0]) - 0.5 * a * (h[rc] - h[lc]);
                            fn = 0.5 * (fl[1] + fr[1]) - 0.5 * a * (qz[rc] - qz[lc]);
                            ft = 0.5 * (fl[2] + fr[2]) - 0.5 * a * (qx[rc] - qx[lc]);
                        }
                    } else {
                        int c = lc >= 0 ? lc : rc;
                        double out = lc >= 0 ? qz[c] : -qz[c];
                        if (out > 0 && !rest[c]) {
                            double[] fc = flux(h[c], qz[c], qx[c], cosA[c]);
                            fh = fc[0];
                            fn = fc[1];
                            ft = fc[2];
                            leftKg += rho * Math.abs(fh) * dt * dx;
                        } else {
                            if (h[c] <= 0) continue;
                            fh = 0;
                            fn = 0.5 * G * cosA[c] * h[c] * h[c];
                            ft = 0;
                        }
                    }
                    if (lc >= 0) {
                        dh[lc] -= fh;
                        dqz[lc] -= fn;
                        dqx[lc] -= ft;
                    }
                    if (rc >= 0) {
                        dh[rc] += fh;
                        dqz[rc] += fn;
                        dqx[rc] += ft;
                    }
                }
            }
            // gravity along the ground, from the old thickness
            for (int c = 0; c < n; c++) {
                if (h[c] <= 0) continue;
                dqx[c] -= dx * G * h[c] * sx[c];
                dqz[c] -= dx * G * h[c] * sz[c];
            }
            // update
            for (int c = 0; c < n; c++) {
                h[c] += r * dh[c];
                qx[c] += r * dqx[c];
                qz[c] += r * dqz[c];
            }
            // source
            if (sourceOn) {
                double add = ringRate * dt;
                for (int s = 0; s < ringCount; s++) {
                    int c = ring[s];
                    h[c] += add;
                    qx[c] += add * ringUx[s];
                    qz[c] += add * ringUz[s];
                    inKg += rho * area * add;
                }
            }
            t += dt;
            steps++;
            // retarding stress, plastic yield; water; peaks
            for (int c = 0; c < n; c++) {
                double hc = h[c];
                if (in.water[c]) {
                    if (hc != 0) {
                        underKg += rho * area * hc;
                        under[c] += hc;
                        if (Float.isNaN(arrival[c])) arrival[c] = (float) t;
                        h[c] = 0;
                    }
                    qx[c] = 0;
                    qz[c] = 0;
                    continue;
                }
                if (hc < MIN_FLOWING_M) {
                    qx[c] = 0;
                    qz[c] = 0;
                    continue;
                }
                double q = Math.hypot(qx[c], qz[c]);
                if (q > 0) {
                    double u = q / hc;
                    double stop = dt * (t0 + zeta * u * u);
                    if (q <= stop) {
                        qx[c] = 0;
                        qz[c] = 0;
                    } else {
                        double keep = 1 - stop / q;
                        qx[c] *= keep;
                        qz[c] *= keep;
                    }
                }
                if (hc >= INUNDATED_M) {
                    if (Float.isNaN(arrival[c])) {
                        arrival[c] = (float) t;
                        peakC[c] = (float) in.temperatureC;
                    }
                    double ux = qx[c] / hc, uz = qz[c] / hc;
                    double p = 0.5 * rho * (ux * ux + uz * uz);
                    if (p > peakP[c]) {
                        peakP[c] = (float) p;
                        flowX[c] = (float) ux;
                        flowZ[c] = (float) uz;
                    }
                }
            }
        }

        // what rests is deposit; what still moves when time ran out is flowing
        float[] depM = new float[n], depC = new float[n];
        Arrays.fill(depC, Float.NaN);
        double depKg = 0, flowKg = 0, depVol = 0;
        float[] underM = new float[n];
        for (int c = 0; c < n; c++) {
            underM[c] = (float) under[c];
            if (h[c] == 0) continue;
            if (qx[c] != 0 || qz[c] != 0) {
                flowKg += rho * area * h[c];
                continue;
            }
            depKg += rho * area * h[c];
            depVol += area * h[c];
            if (h[c] > 0) {
                depM[c] = (float) h[c];
                depC[c] = (float) in.temperatureC;
            }
        }

        // event: runout to the farthest inundated cell, drop from the ground at the ring's centre
        int ci = Math.min(nx - 1, Math.max(0, (int) Math.floor(in.centreXM / dx)));
        int ck = Math.min(nz - 1, Math.max(0, (int) Math.floor(in.centreZM / dx)));
        double zc = in.ground[ci + ck * nx];
        double runout = 0, drop = 0;
        int wet = 0;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                if (Float.isNaN(arrival[c]) || in.water[c]) continue;
                wet++;
                double d = Math.hypot((i + 0.5) * dx - in.centreXM, (k + 0.5) * dx - in.centreZM);
                if (d > runout) {
                    runout = d;
                    drop = zc - in.ground[c];
                }
            }
        Event event = new Event(depVol, runout, drop, runout > 0 ? drop / runout : Double.NaN, wet * area);
        return new Result(depM, depC, peakP, peakC, flowX, flowZ, arrival, underM, event,
                new Books(inKg, depKg, underKg, leftKg, flowKg), t, steps);
    }

    /** Physical flux along a face's normal: mass, normal momentum (with pressure), tangential momentum. */
    private static double[] flux(double h, double qn, double qt, double cosA) {
        if (h < MIN_FLOWING_M) return new double[] {0, 0.5 * G * cosA * Math.max(0, h) * h, 0};
        double un = qn / h;
        return new double[] {qn, qn * un + 0.5 * G * cosA * h * h, qt * un};
    }

    /** Largest signal speed along a face's normal. */
    private static double speed(double h, double qn, double cosA) {
        if (h <= 0) return 0;
        return (h < MIN_FLOWING_M ? 0 : Math.abs(qn / h)) + Math.sqrt(G * h * cosA);
    }
}
