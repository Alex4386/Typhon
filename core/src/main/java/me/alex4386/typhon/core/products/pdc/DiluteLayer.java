package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;

/**
 * The dilute layer (surge) of a pyroclastic density current (products plan P12a), stepped by {@link DenseLayer#solve}
 * on the dense layer's cells in the same time loop. Pure: no world, no settings, no randomness.
 *
 * <p>Model, after Kelfoun 2017 (eqs. 5–20, read) and Kelfoun et al. 2017 (Merapi 2010, read):
 * <ul>
 * <li>state per cell: thickness {@code hs}, mass per area {@code ρs hs} and momentum per area {@code ρs hs v};</li>
 * <li>pressure {@code ½ (ρs − ρa) g cos α hs²} and slope term {@code (ρs − ρa) g hs sin α}, α the slope of the ground
 *     plus the dense layer;</li>
 * <li>turbulent drag {@code R = a2 ρs |v| v} (eq. 9);</li>
 * <li>dense to surge {@code φm = a3 |u|³} (eq. 10): the surge thickens by {@code φm / ρm} and gains mass {@code φm}
 *     and momentum {@code φm u}; the dense layer thins by {@code φm / ρd}, its speed unchanged (eqs. 11–13);</li>
 * <li>surge to dense {@code φs = (ρs − ρg) w_sed}, {@code w_sed = √(4 (ρp − ρs) g dp / (3 Cd ρs))} (eqs. 14–20): the
 *     surge's density falls, not its thickness (Doyle et al. 2010); the mass joins the dense layer with its momentum and
 *     is traced there;</li>
 * <li>lift-off: where {@code ρs ≤ ρa} the cell's surge leaves the system, booked as lofted with its place and time.</li>
 * </ul>
 * Isothermal, no air entrainment, as both papers (flag). One particle size.
 *
 * <p>Carried mass (products plan P12b): of a source's mass, the share that is not clasts (the collapsing column's magmatic
 * vapour, entrained air and liquid water) is traced as it moves. It never settles: settling takes only clasts, so a cell
 * keeps at least its carried mass. It leaves by lift-off, by the domain's edge, or is still aloft when time runs out. The
 * liquid water is carried, not settled or boiled (flag).
 *
 * <p>Numerics: the dense layer's first-order Rusanov scheme on {@code (hs, ρs hs, ρs hs v)}. Settling is integrated
 * exactly over a step at the step's settling speed, so the density never falls below {@code ρg}; the drag is implicit
 * and never reverses the motion.
 */
public final class DiluteLayer {
    /**
     * Kelfoun et al. 2017's fit to Merapi 26 October 2010 (Table 1, read), one calibration (flag): turbulent drag a2,
     * entrainment a3 (kg s² m⁻⁵), settling drag Cd and the density ρm of the mixture leaving the dense layer
     * (kg/m³). Fitted with T₀ 5 kPa and a1 0.01 ({@link DenseLayer#RETARDING_STRESS_PA}, {@link DenseLayer#VELOCITY_COEFF})
     * and dp 0.25 mm. The 5 November fit (a2 0.3, a3 6.6e-4, Cd 25, ρm 8, T₀ 2.5 kPa) is the other; the paper knows no
     * physical cause for the difference.
     */
    public static final double SURGE_DRAG = 0.05, ENTRAINMENT = 7e-4, SETTLING_DRAG = 32, MIXTURE_DENSITY = 3;
    /**
     * Particle diameter (m) where no sizes are given: Kelfoun et al. 2017's 0.25 mm from the field, the size Cd was fitted
     * with. A world phase is to take the median of its sizes finer than 2 mm (P12b).
     */
    public static final double FITTED_DIAMETER_M = 0.25e-3;

    /** The surge's constants: drag a2, entrainment a3 (kg s² m⁻⁵), settling drag Cd, mixture density ρm (kg/m³). */
    public record Params(double surgeDrag, double entrainment, double settlingDrag, double mixtureDensity) {
        public static final Params MERAPI_26_OCTOBER = new Params(SURGE_DRAG, ENTRAINMENT, SETTLING_DRAG, MIXTURE_DENSITY);

        public Params {
            if (!(surgeDrag >= 0) || !(entrainment >= 0) || !(settlingDrag > 0) || !(mixtureDensity > 0))
                throw new IllegalArgumentException("bad surge constants");
        }
    }

    /** Mass flux from the dense layer into the surge, φm = a3 |u|³ (kg m⁻² s⁻¹; Kelfoun 2017 eq. 10). */
    public static double entrainmentFlux(double a3, double u) {
        double s = Math.abs(u);
        return a3 * s * s * s;
    }

    /** Settling speed w_sed = √(4 (ρp − ρs) g dp / (3 Cd ρs)) (m/s; Kelfoun 2017 eq. 14); 0 where the grains are not denser. */
    public static double settlingSpeed(double particleDensity, double surgeDensity, double diameterM, double cd) {
        if (!(surgeDensity > 0) || !(particleDensity > surgeDensity)) return 0;
        return Math.sqrt(4 * (particleDensity - surgeDensity) * DenseLayer.G * diameterM / (3 * cd * surgeDensity));
    }

    /** Mass flux settling out of the surge, φs = (ρs − ρg) w_sed (kg m⁻² s⁻¹; Kelfoun 2017 eq. 17). */
    public static double settlingFlux(double surgeDensity, double gasDensity, double settlingSpeed) {
        return Math.max(0, surgeDensity - gasDensity) * settlingSpeed;
    }

    /**
     * Density of the surge's gas (kg/m³): air's molar mass at the current's temperature and the air's pressure (flag:
     * the column's mixture in thermal equilibrium, its gas taken as air; magmatic steam would make it lighter).
     */
    public static double gasDensity(double temperatureC, double pressurePa) {
        return pressurePa * GasSpecies.AIR_MOLAR_MASS / (Magma.GAS_CONSTANT * (temperatureC + 273.15));
    }

    /** Air density (kg/m³) of the ICAO standard atmosphere at each height (m above the datum). */
    public static float[] standardAir(float[] heightM) {
        float[] rho = new float[heightM.length];
        double[] out = new double[5];
        for (int c = 0; c < heightM.length; c++) {
            Column.Air.STANDARD.at(heightM[c], out);
            rho[c] = (float) out[2];
        }
        return rho;
    }

    /** Air pressure (Pa) of the ICAO standard atmosphere at a height (m above the datum). */
    public static double standardPressure(double heightM) {
        double[] out = new double[5];
        Column.Air.STANDARD.at(heightM, out);
        return out[1];
    }

    /**
     * The surge's inputs.
     *
     * @param airDensity air density over each cell (kg/m³)
     * @param gasDensity ρg, the surge's gas (kg/m³)
     * @param sourceKgPerS surge entering on the dense layer's ring over its phase (kg/s of the mixture)
     * @param sourceDensity its density (kg/m³)
     * @param entrySpeedMPerS its speed at entry, outward from the ring's centre
     * @param particleDensity ρp (kg/m³)
     * @param particleDiameterM dp (m)
     * @param sourceCarriedShare share of the source's mass that is not clasts and never settles (0 to 1)
     */
    public record Input(float[] airDensity, double gasDensity, double sourceKgPerS, double sourceDensity, double entrySpeedMPerS,
                        double particleDensity, double particleDiameterM, Params params, double sourceCarriedShare) {
        public Input {
            if (airDensity == null || !(gasDensity >= 0) || !(sourceKgPerS >= 0) || !(entrySpeedMPerS >= 0) || !(particleDensity > 0)
                    || !(particleDiameterM > 0) || params == null || (sourceKgPerS > 0 && !(sourceDensity > 0))
                    || !(sourceCarriedShare >= 0 && sourceCarriedShare <= 1))
                throw new IllegalArgumentException("bad surge input");
        }

        /** A source of clasts only: nothing carried. */
        public Input(float[] airDensity, double gasDensity, double sourceKgPerS, double sourceDensity, double entrySpeedMPerS,
                     double particleDensity, double particleDiameterM, Params params) {
            this(airDensity, gasDensity, sourceKgPerS, sourceDensity, entrySpeedMPerS, particleDensity, particleDiameterM, params, 0);
        }
    }

    // ---- state, stepped by DenseLayer.solve ----

    final int nx, nz, n;
    final double dx;
    final Input in;
    /** Thickness (m), mass per area ρs hs (kg/m²), momentum per area (kg m⁻¹ s⁻¹), carried mass per area (kg/m²). */
    final double[] hs, m, px, pz, g;
    private final double[] dhs, dm, dpx, dpz, dg;
    /** Carried mass that left the domain (kg). */
    double carriedLeftKg;
    /** Slope of the ground plus the dense layer: sin α per axis, cos α of the steepest. */
    private final double[] sx, sz, cosA;
    private final double a2, a3, rhoM, cd, rhoG, rhoP, dp;

    DiluteLayer(int nx, int nz, double dx, Input in) {
        this.nx = nx;
        this.nz = nz;
        this.n = nx * nz;
        this.dx = dx;
        this.in = in;
        if (in.airDensity.length != n) throw new IllegalArgumentException("air and grid disagree");
        hs = new double[n];
        m = new double[n];
        px = new double[n];
        pz = new double[n];
        g = new double[n];
        dhs = new double[n];
        dm = new double[n];
        dpx = new double[n];
        dpz = new double[n];
        dg = new double[n];
        sx = new double[n];
        sz = new double[n];
        cosA = new double[n];
        a2 = in.params.surgeDrag();
        a3 = in.params.entrainment();
        rhoM = in.params.mixtureDensity();
        cd = in.params.settlingDrag();
        rhoG = in.gasDensity;
        rhoP = in.particleDensity;
        dp = in.particleDiameterM;
    }

    /** Whether any cell holds surge. */
    boolean any() {
        for (int c = 0; c < n; c++) if (hs[c] != 0 || m[c] != 0) return true;
        return false;
    }

    /** Fastest signal (m/s): |v| + √(g′ hs cos α), g′ = g (ρs − ρa) / ρs. Takes the surface slope first. */
    double maxSpeed(float[] ground, double[] h) {
        surface(ground, h);
        double s = 0;
        for (int c = 0; c < n; c++) {
            if (!(hs[c] > 0) || !(m[c] > 0)) continue;
            double v = hs[c] < DenseLayer.MIN_FLOWING_M ? 0 : Math.hypot(px[c], pz[c]) / m[c];
            s = Math.max(s, v + wave(c));
        }
        return s;
    }

    /** √(g′ hs cos α) of a cell. */
    private double wave(int c) {
        double rho = m[c] / hs[c], excess = Math.max(0, rho - in.airDensity[c]);
        return Math.sqrt(DenseLayer.G * excess / rho * hs[c] * cosA[c]);
    }

    /** Slope of ground + dense thickness, central differences (one-sided at the edges), as the dense layer's ground slope. */
    private void surface(float[] ground, double[] h) {
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                int e = i < nx - 1 ? c + 1 : c, w = i > 0 ? c - 1 : c, s = k < nz - 1 ? c + nx : c, nn = k > 0 ? c - nx : c;
                double gx = nx == 1 ? 0 : ((ground[e] + h[e]) - (ground[w] + h[w])) / (dx * ((i < nx - 1 ? 1 : 0) + (i > 0 ? 1 : 0)));
                double gz = nz == 1 ? 0 : ((ground[s] + h[s]) - (ground[nn] + h[nn])) / (dx * ((k < nz - 1 ? 1 : 0) + (k > 0 ? 1 : 0)));
                double norm = Math.sqrt(1 + gx * gx + gz * gz);
                sx[c] = gx / norm;
                sz[c] = gz / norm;
                cosA[c] = 1 / norm;
            }
    }

    /**
     * One explicit Rusanov step of the surge over {@code dt} with the slopes {@link #maxSpeed} took; returns the mass
     * that left the domain (kg).
     */
    double step(double dt) {
        java.util.Arrays.fill(dhs, 0);
        java.util.Arrays.fill(dm, 0);
        java.util.Arrays.fill(dpx, 0);
        java.util.Arrays.fill(dpz, 0);
        java.util.Arrays.fill(dg, 0);
        double left = 0;
        double[] fl = new double[4], fr = new double[4];
        // x faces, west edge to east edge
        for (int k = 0; k < nz; k++) {
            int row = k * nx;
            for (int f = 0; f <= nx; f++) {
                int lc = f > 0 ? row + f - 1 : -1, rc = f < nx ? row + f : -1;
                left += face(lc, rc, px, pz, dpx, dpz, dt, fl, fr);
            }
        }
        // z faces, north edge to south edge; the normal is z, the tangent x
        for (int i = 0; i < nx; i++) {
            for (int f = 0; f <= nz; f++) {
                int lc = f > 0 ? i + (f - 1) * nx : -1, rc = f < nz ? i + f * nx : -1;
                left += face(lc, rc, pz, px, dpz, dpx, dt, fl, fr);
            }
        }
        // slope term (ρs − ρa) g hs sin α, from the old state
        for (int c = 0; c < n; c++) {
            if (!(hs[c] > 0) || !(m[c] > 0)) continue;
            double excess = Math.max(0, m[c] - in.airDensity[c] * hs[c]); // (ρs − ρa) hs
            dpx[c] -= dx * DenseLayer.G * excess * sx[c];
            dpz[c] -= dx * DenseLayer.G * excess * sz[c];
        }
        double r = dt / dx;
        for (int c = 0; c < n; c++) {
            hs[c] += r * dhs[c];
            m[c] += r * dm[c];
            px[c] += r * dpx[c];
            pz[c] += r * dpz[c];
            g[c] += r * dg[c];
        }
        return left;
    }

    /** One face's Rusanov flux along the normal {@code pn} (tangent {@code pt}); returns the mass that left by it (kg). */
    private double face(int lc, int rc, double[] pn, double[] pt, double[] dpn, double[] dpt, double dt, double[] fl, double[] fr) {
        double fh, fm, fn, ft, fg, left = 0;
        if (lc >= 0 && rc >= 0) {
            boolean le = hs[lc] == 0 && m[lc] == 0, re = hs[rc] == 0 && m[rc] == 0;
            if (le && re) return 0;
            flux(lc, pn[lc], pt[lc], fl);
            flux(rc, pn[rc], pt[rc], fr);
            double a = Math.max(speed(lc, pn[lc]), speed(rc, pn[rc]));
            fh = 0.5 * (fl[0] + fr[0]) - 0.5 * a * (hs[rc] - hs[lc]);
            fm = 0.5 * (fl[1] + fr[1]) - 0.5 * a * (m[rc] - m[lc]);
            fn = 0.5 * (fl[2] + fr[2]) - 0.5 * a * (pn[rc] - pn[lc]);
            ft = 0.5 * (fl[3] + fr[3]) - 0.5 * a * (pt[rc] - pt[lc]);
            fg = 0.5 * (fl[1] * carried(lc) + fr[1] * carried(rc)) - 0.5 * a * (g[rc] - g[lc]);
        } else {
            int c = lc >= 0 ? lc : rc;
            if (hs[c] == 0 && m[c] == 0) return 0;
            double out = lc >= 0 ? pn[c] : -pn[c]; // outward normal momentum
            flux(c, pn[c], pt[c], fl);
            if (out > 0 && fl[1] != 0) {
                fh = fl[0];
                fm = fl[1];
                fn = fl[2];
                ft = fl[3];
                fg = fm * carried(c);
                left = Math.abs(fm) * dt * dx;
                carriedLeftKg += Math.abs(fg) * dt * dx;
            } else {
                fh = 0;
                fm = 0;
                fn = pressure(c); // a wall: the pressure only
                ft = 0;
                fg = 0;
            }
        }
        if (lc >= 0) {
            dhs[lc] -= fh;
            dm[lc] -= fm;
            dpn[lc] -= fn;
            dpt[lc] -= ft;
            dg[lc] -= fg;
        }
        if (rc >= 0) {
            dhs[rc] += fh;
            dm[rc] += fm;
            dpn[rc] += fn;
            dpt[rc] += ft;
            dg[rc] += fg;
        }
        return left;
    }

    /** The carried share of a cell's mass, for the flux of the carried mass. */
    private double carried(int c) {
        return m[c] > 0 ? g[c] / m[c] : 0;
    }

    /** Physical flux along a face's normal: thickness, mass, normal momentum (with the pressure), tangential momentum. */
    private void flux(int c, double qn, double qt, double[] out) {
        double h = hs[c], mass = m[c], pressure = pressure(c);
        if (h < DenseLayer.MIN_FLOWING_M || !(mass > 0)) {
            out[0] = 0;
            out[1] = 0;
            out[2] = pressure;
            out[3] = 0;
            return;
        }
        double vn = qn / mass;
        out[0] = h * vn;
        out[1] = qn;
        out[2] = qn * vn + pressure;
        out[3] = qt * vn;
    }

    /** ½ (ρs − ρa) g cos α hs² of a cell. */
    private double pressure(int c) {
        double h = hs[c];
        return h > 0 ? 0.5 * DenseLayer.G * cosA[c] * Math.max(0, m[c] - in.airDensity[c] * h) * h : 0;
    }

    /** Largest signal speed along a face's normal. */
    private double speed(int c, double qn) {
        if (!(hs[c] > 0) || !(m[c] > 0)) return 0;
        return (hs[c] < DenseLayer.MIN_FLOWING_M ? 0 : Math.abs(qn / m[c])) + wave(c);
    }

    /** Adds a source over {@code dt}: mass {@code kgPerM2} per area at {@code density}, moving at (vx, vz), {@code carried} of it no clasts. */
    void add(int c, double kgPerM2, double density, double vx, double vz, double carried) {
        hs[c] += kgPerM2 / density;
        m[c] += kgPerM2;
        g[c] += kgPerM2 * carried;
        px[c] += kgPerM2 * vx;
        pz[c] += kgPerM2 * vz;
    }

    /**
     * Trades mass with the dense layer in cell {@code c} over {@code dt}: φm from a moving dense layer (thickness
     * {@code h}, momentum {@code q}, traced surge part {@code tr}, density {@code rhoD}), then φs back with the surge's
     * momentum. Arrays of the dense layer are changed in place.
     */
    void exchange(int c, double dt, double[] h, double[] qx, double[] qz, double[] tr, double rhoD) {
        double hc = h[c];
        if (a3 > 0 && hc >= DenseLayer.MIN_FLOWING_M && (qx[c] != 0 || qz[c] != 0)) {
            double ux = qx[c] / hc, uz = qz[c] / hc;
            double kg = Math.min(entrainmentFlux(a3, Math.hypot(ux, uz)) * dt, rhoD * hc);
            double keep = 1 - kg / (rhoD * hc);
            h[c] = hc * keep;
            qx[c] *= keep;
            qz[c] *= keep;
            tr[c] *= keep;
            hs[c] += kg / rhoM;
            m[c] += kg;
            px[c] += kg * ux;
            pz[c] += kg * uz;
        }
        double hsc = hs[c], mc = m[c];
        if (hsc > 0 && mc > rhoG * hsc) {
            double w = settlingSpeed(rhoP, mc / hsc, dp, cd);
            // d(ρs − ρg)/dt = −(ρs − ρg) w / hs over the step, at the step's w
            // only clasts settle: never below the carried mass
            double kg = Math.min((mc - rhoG * hsc) * -Math.expm1(-w * dt / hsc), mc - g[c]);
            if (kg > 0) {
                double vx = px[c] / mc, vz = pz[c] / mc;
                m[c] = mc - kg;
                px[c] -= kg * vx;
                pz[c] -= kg * vz;
                double add = kg / rhoD;
                h[c] += add;
                tr[c] += add;
                qx[c] += add * vx;
                qz[c] += add * vz;
            }
        }
    }

    /** Implicit turbulent drag over {@code dt}: dp/dt = −a2 ρs |v| v = −a2 |p| p / (m hs); a thin surge has no velocity. */
    void drag(int c, double dt) {
        if (hs[c] < DenseLayer.MIN_FLOWING_M || !(m[c] > 0)) {
            px[c] = 0;
            pz[c] = 0;
            return;
        }
        double p = Math.hypot(px[c], pz[c]);
        if (p == 0) return;
        double keep = 1 / (1 + dt * a2 * p / (m[c] * hs[c]));
        px[c] *= keep;
        pz[c] *= keep;
    }

    /** Whether the cell's surge is no denser than the air (or has no thickness left): it lifts off. */
    boolean lifts(int c) {
        double h = hs[c], mass = m[c];
        if (h == 0 && mass == 0) return false;
        return !(h > 0) || mass <= in.airDensity[c] * h;
    }

    /** Removes the cell's surge; returns its mass (kg per m²). */
    double remove(int c) {
        double mass = m[c];
        hs[c] = 0;
        m[c] = 0;
        px[c] = 0;
        pz[c] = 0;
        g[c] = 0;
        return mass;
    }
}
