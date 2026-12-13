package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * Whether rock breaks under a stress, and along which plane.
 *
 * <p>Terzaghi's effective stress: the pore pressure is taken off every normal stress. Two ways to
 * break, the nearer one wins:
 *
 * <ul>
 *   <li><b>Shear</b>, Mohr–Coulomb: τ ≥ c + μ σ_n' on the best-oriented plane. μ is {@code stress.friction}
 *   (0.6, Byerlee 1978). Cohesion c and tensile strength T are the rock mass's ({@link RockTable#cohesionPa},
 *   from Hoek–Brown and GSI). The plane contains σ_2 and lies at 45° − φ/2 from σ_1, tan φ = μ.</li>
 *   <li><b>Tension</b>: the least compressive effective stress pulls harder than the tensile strength,
 *   σ_3' &gt; T (tension positive). The crack is normal to σ_3.</li>
 * </ul>
 *
 * <p>A shear plane has a conjugate at the same margin: Mohr–Coulomb cannot choose between them. The
 * result gives both. Which one slips is left to the cascade ({@link Seismicity}): the plane whose slip
 * brings the rock next to it nearer to failure. Where only this class is asked, the plane given first
 * is the steeper of the two (a label, not a choice: the conjugate is in the same result).
 *
 * <p>Two principal stresses closer than the 0.01 MPa trigger floor of {@link Seismicity} are tied (the
 * floor {@link DikePlane} takes too): their axes are any pair in their plane, and the eigen solver
 * would pick them by round-off (on flat ground away from bodies Heim's rule makes σ_h = σ_v exactly).
 * The tie is broken by the vertical, the axis the free surface makes principal (Anderson 1951): of the
 * tied pair the axis nearest the vertical is the more compressive one, the other horizontal. So with
 * σ_2 = σ_3 under a horizontal σ_1 the crack is vertical and holds σ_1, the plane {@link DikePlane}
 * takes for the same tie. Where the tied plane is horizontal (σ_1 or σ_3 vertical), the horizontal axis
 * normal to the direction away from the largest source there ({@link StressField.Sample#awayE}) is the
 * least compressive (a radial crack around a source), and without a source the one along x. A rule,
 * flagged: the stress cannot choose.
 *
 * <p>Angles: strike in radians from +x towards +z, like a dike's, with the plane dipping to the
 * right of it seen from above; dip from the horizontal; rake (Aki &amp; Richards) of the hanging wall's
 * slip from the strike, −90° normal, +90° reverse, NaN for an opening crack. A horizontal plane has
 * strike 0.
 */
public final class Failure {
    private Failure() {}

    public enum Mode { SHEAR, TENSILE }

    /**
     * @param marginPa strength minus load (Pa) of the nearer way to break: negative means the rock fails
     * @param mode the nearer way
     * @param strikeRad the plane: an opening crack's, or the steeper of the two shear conjugates
     * @param conjugateStrikeRad the other shear conjugate (NaN for an opening crack)
     */
    public record Result(double marginPa, Mode mode, double strikeRad, double dipRad, double rakeRad, double conjugateStrikeRad,
                         double conjugateDipRad, double conjugateRakeRad) {
        public boolean fails() {
            return marginPa < 0;
        }

        /** The same failure on the conjugate plane (a shear failure only; an opening crack has one plane). */
        public Result conjugate() {
            if (mode != Mode.SHEAR) return this;
            return new Result(marginPa, mode, conjugateStrikeRad, conjugateDipRad, conjugateRakeRad, strikeRad, dipRad, rakeRad);
        }
    }

    public static Result test(StressField.Sample sample, BlockKind rock, double friction) {
        return test(sample.stress, sample.porePa, RockTable.tensileStrengthPa(rock), RockTable.cohesionPa(rock), friction, sample.awayE,
                sample.awayN);
    }

    /**
     * @param stress total stress, tension positive
     * @param porePa pore pressure above the atmosphere
     * @param tensilePa tensile strength T
     * @param cohesionPa cohesion c
     * @param friction μ
     * @param awayE horizontal direction (east, north) away from the largest source, for tied principal stresses; 0, 0: none
     */
    public static Result test(StressTensor stress, double porePa, double tensilePa, double cohesionPa, double friction, double awayE,
                              double awayN) {
        StressTensor effective = new StressTensor().set(stress).addIsotropic(porePa);
        double[] values = new double[3], vectors = new double[9];
        effective.principal(values, vectors);
        resolveTies(values, vectors, awayE, awayN);
        // compression positive for Mohr's circle
        double s1 = -values[0], s3 = -values[2], centre = (s1 + s3) / 2, radius = (s1 - s3) / 2;
        double shear = cohesionPa + friction * centre - radius * Math.sqrt(1 + friction * friction);
        double tensile = tensilePa - values[2];
        double[] n = new double[3];
        if (tensile <= shear) {
            for (int i = 0; i < 3; i++) n[i] = vectors[6 + i];
            double[] sr = plane(n, effective, Mode.TENSILE);
            return new Result(tensile, Mode.TENSILE, sr[0], sr[1], sr[2], Double.NaN, Double.NaN, Double.NaN);
        }
        double psi = Math.PI / 4 + Math.atan(friction) / 2, c = Math.cos(psi), s = Math.sin(psi);
        double[] a = new double[3], b = new double[3];
        for (int i = 0; i < 3; i++) {
            a[i] = c * vectors[i] + s * vectors[6 + i];
            b[i] = c * vectors[i] - s * vectors[6 + i];
        }
        up(a);
        up(b);
        // the steeper first: the smaller vertical part of the upward normal
        double[] first = b[2] < a[2] ? b : a, second = first == a ? b : a;
        double[] p = plane(first, effective, Mode.SHEAR), q = plane(second, effective, Mode.SHEAR);
        return new Result(shear, Mode.SHEAR, p[0], p[1], p[2], q[0], q[1], q[2]);
    }

    /**
     * How close intact rock is to breaking: load over strength, 1 where it fails, by the nearer way.
     * In tension the least compressive effective stress over T; in shear the Mohr radius times
     * √(1 + μ²) over c + μ times the circle's centre (the two sides of the shear margin of
     * {@link #test}). 0 where nothing pulls or shears; infinite where the rock has no strength left
     * that way and is loaded.
     */
    public static double loadRatio(StressTensor stress, double porePa, double tensilePa, double cohesionPa, double friction) {
        StressTensor effective = new StressTensor().set(stress).addIsotropic(porePa);
        double[] values = new double[3], vectors = new double[9];
        effective.principal(values, vectors);
        double s1 = -values[0], s3 = -values[2], centre = (s1 + s3) / 2, radius = (s1 - s3) / 2;
        double load = radius * Math.sqrt(1 + friction * friction), strength = cohesionPa + friction * centre;
        double shear = strength > 0 ? load / strength : load > 0 ? Double.POSITIVE_INFINITY : 0;
        double tensile = values[2] <= 0 ? 0 : tensilePa > 0 ? values[2] / tensilePa : Double.POSITIVE_INFINITY;
        return Math.max(shear, tensile);
    }

    /** Principal stresses closer than this are tied (Pa): {@link Seismicity#TRIGGER_FLOOR_PA}. */
    static final double RESOLVED_PA = Seismicity.TRIGGER_FLOOR_PA;

    /**
     * Breaks ties between principal stresses (ascending {@code values}, unit {@code vectors} in rows: σ_1,
     * σ_2, σ_3) by the rule of the class comment: rewrites the axes of a tied pair, keeps the values.
     */
    static void resolveTies(double[] values, double[] vectors, double awayE, double awayN) {
        boolean tie23 = values[2] - values[1] < RESOLVED_PA, tie12 = values[1] - values[0] < RESOLVED_PA;
        if (!tie23 && !tie12) return;
        if (tie23 && tie12) {
            // isotropic: the vertical is σ_1, the horizontal pair by the direction away from the source
            vectors[0] = vectors[1] = 0;
            vectors[2] = 1;
            horizontal(vectors, 6, 3, awayE, awayN, false);
            return;
        }
        // the axis that is not tied, and the pair to choose in the plane normal to it
        int fixed = tie23 ? 0 : 6, more = tie23 ? 3 : 0, less = tie23 ? 6 : 3;
        double fe = vectors[fixed], fn = vectors[fixed + 1], fu = vectors[fixed + 2];
        // the vertical less its part along the fixed axis: the more compressive of the pair
        double ve = -fu * fe, vn = -fu * fn, vu = 1 - fu * fu, size = Math.sqrt(ve * ve + vn * vn + vu * vu);
        if (size < 1e-6) {
            // the fixed axis is vertical: the pair is horizontal
            if (tie23) horizontal(vectors, less, more, awayE, awayN, false);
            else horizontal(vectors, more, less, awayE, awayN, true);
            return;
        }
        vectors[more] = ve / size;
        vectors[more + 1] = vn / size;
        vectors[more + 2] = vu / size;
        cross(vectors, fixed, more, less);
    }

    /**
     * Sets a horizontal pair: the axis at {@code at} normal to the direction away from the source (along
     * x without one), or along it when {@code along}; the axis at {@code other} horizontal and normal to it.
     */
    private static void horizontal(double[] v, int at, int other, double awayE, double awayN, boolean along) {
        double h = Math.hypot(awayE, awayN), e, n;
        if (h > 0) {
            e = along ? awayE / h : -awayN / h;
            n = along ? awayN / h : awayE / h;
        } else {
            e = 1;
            n = 0;
        }
        v[at] = e;
        v[at + 1] = n;
        v[at + 2] = 0;
        v[other] = -n;
        v[other + 1] = e;
        v[other + 2] = 0;
    }

    private static void cross(double[] v, int a, int b, int out) {
        v[out] = v[a + 1] * v[b + 2] - v[a + 2] * v[b + 1];
        v[out + 1] = v[a + 2] * v[b] - v[a] * v[b + 2];
        v[out + 2] = v[a] * v[b + 1] - v[a + 1] * v[b];
    }

    /** Turns a normal to point up (into the hanging wall); a vertical one to point east, then north. */
    private static void up(double[] n) {
        boolean flip = n[2] < 0 || n[2] == 0 && (n[0] < 0 || n[0] == 0 && n[1] < 0);
        if (flip) for (int i = 0; i < 3; i++) n[i] = -n[i];
    }

    /** Strike and dip (rad) of the plane with normal {@code n} (turned to point up in place). */
    static double[] strikeDip(double[] n) {
        up(n);
        double horizontal = Math.hypot(n[0], n[1]);
        double se = horizontal < 1e-12 ? 1 : -n[1] / horizontal, sn = horizontal < 1e-12 ? 0 : n[0] / horizontal;
        double strike = Math.atan2(-sn, se);
        if (strike < 0) strike += 2 * Math.PI;
        return new double[] {strike, Math.atan2(horizontal, n[2])};
    }

    /** Strike, dip and rake (rad) of the plane with normal {@code n} (turned to point up in place). */
    private static double[] plane(double[] n, StressTensor effective, Mode mode) {
        up(n);
        double horizontal = Math.hypot(n[0], n[1]);
        // strike: the dip direction turned 90° anticlockwise seen from above (the plane dips to its right)
        double se, sn;
        if (horizontal < 1e-12) {
            se = 1;
            sn = 0;
        } else {
            se = -n[1] / horizontal;
            sn = n[0] / horizontal;
        }
        double strike = Math.atan2(-sn, se);
        if (strike < 0) strike += 2 * Math.PI;
        double rake = Double.NaN;
        if (mode == Mode.SHEAR) {
            double[] t = new double[3];
            effective.traction(n, t);
            double sigma = t[0] * n[0] + t[1] * n[1] + t[2] * n[2];
            double te = t[0] - sigma * n[0], tn = t[1] - sigma * n[1], tu = t[2] - sigma * n[2];
            // up dip = n × strike
            double ue = n[1] * 0 - n[2] * sn, un = n[2] * se - n[0] * 0, uu = n[0] * sn - n[1] * se;
            rake = Math.atan2(te * ue + tn * un + tu * uu, te * se + tn * sn);
        }
        return new double[] {strike, Math.atan2(horizontal, n[2]), rake};
    }

    /**
     * Strength minus load (Pa) of intact rock by the nearer way to break, as {@link #test} gives it,
     * without finding the plane. {@code values} (3) and {@code vectors} (9) are scratch.
     */
    public static double margin(StressTensor stress, double porePa, double tensilePa, double cohesionPa, double friction,
                                double[] values, double[] vectors) {
        StressTensor effective = new StressTensor().set(stress).addIsotropic(porePa);
        effective.principal(values, vectors);
        double s1 = -values[0], s3 = -values[2];
        double shear = cohesionPa + friction * (s1 + s3) / 2 - (s1 - s3) / 2 * Math.sqrt(1 + friction * friction);
        return Math.min(shear, tensilePa - values[2]);
    }
}
