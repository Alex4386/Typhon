package me.alex4386.typhon.core.physics;

/**
 * Whether a flowing conduit's wall holds against the magma's pressure on it, and how wide the conduit must be for it to hold
 * (Aravena, Cioni, de'Michieli Vitturi &amp; Neri 2018, read with their supplement).
 *
 * <p>The wall is a vertical borehole in rock under its own stresses. Kirsch's solution at the wall, where the hoop stress is
 * largest: σθ = A − P, σr = P, σz = B, with A = 3σH − σh and B = σv + 2ν (σH − σh). The rock fails in shear by the
 * Mogi–Coulomb criterion on the effective stresses (pore pressure P0). The least magma pressure that holds the wall,
 * P_collapse, is in closed form for each order of the three stresses (Aravena et al. 2018 Table S7, after Al-Ajmi &amp;
 * Zimmerman 2006, verify: not read). The table heads the column "collapse occurs if P ≥ P_collapse"; P_collapse is the
 * least pressure that holds the wall, so it collapses where P &lt; P_collapse (their text: "minimum pressure needed to avoid
 * conduit collapse"). Case 3's root is solved again here: the table prints a sign that puts its pressure off the envelope.
 *
 * <p>Not wired into the run yet (products P17e): Typhon's fragmented column is not choked at the vent, so this index rises
 * with the radius instead of falling as theirs does.
 *
 * <p>The instability index is max(P_collapse(z) − P(z)) over the conduit (their eq. 1): positive, the wall collapses. It
 * falls as the conduit widens, so the critical radius is where it is zero. They find it highest near and above the
 * fragmentation level, where the magma's pressure drops.
 *
 * <p>Pure: the profile comes from {@link Conduit#pressure}, the wall's stresses and strength from the caller.
 */
public final class WallStability {
    private WallStability() {}

    /**
     * The rock around the conduit, by depth below the vent (m). Stresses compressive positive, absolute (Pa).
     */
    public interface Wall {
        /** Vertical stress σv. */
        double verticalPa(double depthM);

        /** Largest horizontal stress σH. */
        double maxHorizontalPa(double depthM);

        /** Least horizontal stress σh. */
        double minHorizontalPa(double depthM);

        /** Pore pressure P0. */
        double porePa(double depthM);

        /** Cohesion c of the rock mass. */
        double cohesionPa(double depthM);

        /** Angle of internal friction φ (rad). */
        double frictionRad(double depthM);

        /** Poisson's ratio ν. */
        double poisson();
    }

    /**
     * A wall whose stresses grow linearly from the vent: Aravena et al.'s Table S8 has c 5 MPa, φ 38°, σv 26 kPa/m and both
     * horizontal stresses 18 kPa/m.
     *
     * @param topPa the stresses' and the pore pressure's value at the vent (the air's)
     */
    public static Wall gradients(double topPa, double verticalPaPerM, double horizontalPaPerM, double porePaPerM, double cohesionPa,
                                 double frictionRad, double poisson) {
        return new Wall() {
            public double verticalPa(double d) {
                return topPa + verticalPaPerM * d;
            }

            public double maxHorizontalPa(double d) {
                return topPa + horizontalPaPerM * d;
            }

            public double minHorizontalPa(double d) {
                return topPa + horizontalPaPerM * d;
            }

            public double porePa(double d) {
                return topPa + porePaPerM * d;
            }

            public double cohesionPa(double d) {
                return cohesionPa;
            }

            public double frictionRad(double d) {
                return frictionRad;
            }

            public double poisson() {
                return poisson;
            }
        };
    }

    /**
     * The least magma pressure that holds the wall (Pa; Table S7): the case whose order of σθ, σz and σr holds at it. Where
     * the rock holds at any pressure in the hole the value is below the pore pressure and may be negative.
     */
    public static double collapsePa(double sv, double sH, double sh, double p0, double cohesionPa, double frictionRad, double poisson) {
        double a1 = 2 * cohesionPa * Math.cos(frictionRad), b1 = Math.sin(frictionRad);
        double a = 3 * sH - sh, b = sv + 2 * poisson * (sH - sh);
        double k = a1 + b1 * (b - 2 * p0), g = k + b1 * a;
        double h = a * a * (4 * b1 * b1 - 3) + (b * b - a * b) * (4 * b1 * b1 - 12);
        double over = 1 / (6 - 2 * b1 * b1);
        // a small slack for the orders' round-off (numerical)
        double slack = 1e-9 * (Math.abs(a) + Math.abs(b) + 1);
        double best = Double.NaN;
        // case 1: σz ≥ σθ ≥ σr
        double p1 = over * ((3 * a + 2 * b1 * k) - Math.sqrt(h + 12 * (k * k + b1 * a * k)));
        if (b >= a - p1 - slack && a - p1 >= p1 - slack) best = max(best, p1);
        // case 2: σθ ≥ σz ≥ σr
        double s = a1 + b1 * (a - 2 * p0);
        double p2 = a / 2 - Math.sqrt(12 * s * s - 3 * (a - 2 * b) * (a - 2 * b)) / 6;
        if (a - p2 >= b - slack && b >= p2 - slack) best = max(best, p2);
        // case 3: σθ ≥ σr ≥ σz. Table S7 prints 12 (G² + b′AG) under the root; solving the criterion in this order gives
        // 12 (G² − b′AG) (the test checks the envelope), as case 1's K² + b′AK comes out with σ1 and σ3 swapped
        double p3 = over * ((3 * a - 2 * b1 * g) - Math.sqrt(h + 12 * (g * g - b1 * a * g)));
        if (a - p3 >= p3 - slack && p3 >= b - slack) best = max(best, p3);
        return best;
    }

    private static double max(double best, double p) {
        if (!(p == p)) return best;
        return best == best ? Math.max(best, p) : p;
    }

    /** {@link #collapsePa(double, double, double, double, double, double, double)} at a depth of the wall. */
    public static double collapsePa(Wall wall, double depthM) {
        return collapsePa(wall.verticalPa(depthM), wall.maxHorizontalPa(depthM), wall.minHorizontalPa(depthM), wall.porePa(depthM),
                wall.cohesionPa(depthM), wall.frictionRad(depthM), wall.poisson());
    }

    /**
     * Depths the index samples the conduit at, evenly from the vent to its base (numerical, flagged): the profile and
     * P_collapse are both smooth but for the fragmentation level and the crust's layers, which a 5 km conduit's 20 m steps
     * place to within a step.
     */
    public static final int SAMPLES = 256;

    /**
     * The instability index max(P_collapse − P) over the conduit (Pa; their eq. 1), and the part of it that collapses.
     *
     * @param band where given, takes the shallowest and the deepest depth at which the wall collapses (m) and the length of the
     *        conduit over which it does (m, the samples' steps); NaN, NaN, 0 where it holds everywhere
     */
    public static double index(ConduitPressure profile, double lengthM, Wall wall, double[] band) {
        double worst = Double.NEGATIVE_INFINITY, top = Double.NaN, bottom = Double.NaN, span = 0, step = lengthM / SAMPLES;
        for (int i = 0; i <= SAMPLES; i++) {
            double d = i * step;
            double excess = collapsePa(wall, d) - profile.pressurePa(d);
            if (!(excess == excess)) continue;
            worst = Math.max(worst, excess);
            if (excess > 0) {
                if (!(top == top)) top = d;
                bottom = d;
                span += i == 0 || i == SAMPLES ? step / 2 : step;
            }
        }
        if (band != null) {
            band[0] = top;
            band[1] = bottom;
            band[2] = span;
        }
        return worst;
    }

    /**
     * Doublings of the radius the search for a stable conduit tries before it gives up (numerical, flagged): 1024 times the
     * radius it starts from.
     */
    static final int WIDEN_STEPS = 10;
    /** The critical radius is found to this share of itself (numerical, flagged). */
    static final double RADIUS_TOLERANCE = 0.01;

    /**
     * The least radius at which the wall holds (m; Aravena et al.'s critical radius), the feed's overpressure held: the
     * conduit's own radius where it holds already. Doubled until the wall holds, then bisected. NaN where it holds at none
     * of the {@link #WIDEN_STEPS} doublings. A pipe's: each try is one drain solve.
     */
    public static double criticalRadiusM(ConduitInput in, Magma m, double overpressurePa, VentEnvironment env, Wall wall) {
        double r = in.radiusM();
        if (!(r > 0)) return Double.NaN;
        if (!(index(Conduit.pressure(in, m, overpressurePa, env), in.lengthM(), wall, null) > 0)) return r;
        double lo = r, hi = Double.NaN;
        for (int i = 0; i < WIDEN_STEPS; i++) {
            double wider = 2 * lo;
            if (!(index(Conduit.pressure(at(in, wider), m, overpressurePa, env), in.lengthM(), wall, null) > 0)) {
                hi = wider;
                break;
            }
            lo = wider;
        }
        if (!(hi == hi)) return Double.NaN;
        while (hi - lo > RADIUS_TOLERANCE * hi) {
            double mid = 0.5 * (lo + hi);
            if (index(Conduit.pressure(at(in, mid), m, overpressurePa, env), in.lengthM(), wall, null) > 0) lo = mid;
            else hi = mid;
        }
        return hi;
    }

    private static ConduitInput at(ConduitInput in, double r) {
        return new ConduitInput(in.lengthM(), r, in.crustDensityKgPerM3(), in.config(), in.fissure());
    }
}
