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
 *   (0.6, Byerlee 1978). The cohesion is twice the tensile strength (Griffith; Jaeger, Cook &amp;
 *   Zimmerman 2007, ch. 10). The plane contains σ_2 and lies at 45° − φ/2 from σ_1, tan φ = μ.</li>
 *   <li><b>Tension</b>: the least compressive effective stress pulls harder than the tensile strength,
 *   σ_3' &gt; T (tension positive). The crack is normal to σ_3.</li>
 * </ul>
 *
 * <p>A shear plane has a conjugate at the same margin. The tie is broken by the sample's tie direction
 * (from the largest source term there, {@link StressField.Sample#tieE}): the plane that dips away from
 * an inflating source and towards a deflating one, the ring-fault sense the design names (outward over
 * inflation, inward over withdrawal). Where σ_1 is inclined both conjugates may dip the same way;
 * then the one whose dip direction is nearer the tie direction. A rule, flagged: Mohr–Coulomb cannot
 * choose. Where no source gives a direction, the plane dipping more to the east, then to the north,
 * is taken (flagged).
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
     */
    public record Result(double marginPa, Mode mode, double strikeRad, double dipRad, double rakeRad) {
        public boolean fails() {
            return marginPa < 0;
        }
    }

    public static Result test(StressField.Sample sample, BlockKind rock, double friction) {
        return test(sample.stress, sample.porePa, RockTable.tensileStrengthPa(rock), friction, sample.tieE, sample.tieN);
    }

    /**
     * @param stress total stress, tension positive
     * @param porePa pore pressure above the atmosphere
     * @param tensilePa tensile strength T; the cohesion is 2T
     * @param friction μ
     * @param tieE horizontal direction (east, north) a tied shear plane dips towards; 0, 0: none
     */
    public static Result test(StressTensor stress, double porePa, double tensilePa, double friction, double tieE, double tieN) {
        StressTensor effective = new StressTensor().set(stress).addIsotropic(porePa);
        double[] values = new double[3], vectors = new double[9];
        effective.principal(values, vectors);
        // compression positive for Mohr's circle
        double s1 = -values[0], s3 = -values[2], centre = (s1 + s3) / 2, radius = (s1 - s3) / 2;
        double shear = 2 * tensilePa + friction * centre - radius * Math.sqrt(1 + friction * friction);
        double tensile = tensilePa - values[2];
        double[] n = new double[3];
        if (tensile <= shear) {
            for (int i = 0; i < 3; i++) n[i] = vectors[6 + i];
            return plane(n, effective, Mode.TENSILE, tensile, tieE, tieN);
        }
        double psi = Math.PI / 4 + Math.atan(friction) / 2, c = Math.cos(psi), s = Math.sin(psi);
        double[] a = new double[3], b = new double[3];
        for (int i = 0; i < 3; i++) {
            a[i] = c * vectors[i] + s * vectors[6 + i];
            b[i] = c * vectors[i] - s * vectors[6 + i];
        }
        up(a);
        up(b);
        double da = a[0] * tieE + a[1] * tieN, db = b[0] * tieE + b[1] * tieN;
        boolean takeA;
        if (da != db && (tieE != 0 || tieN != 0)) takeA = da > db;
        else if (a[0] != b[0]) takeA = a[0] > b[0];
        else takeA = a[1] >= b[1];
        return plane(takeA ? a : b, effective, Mode.SHEAR, shear, tieE, tieN);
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

    private static Result plane(double[] n, StressTensor effective, Mode mode, double margin, double tieE, double tieN) {
        up(n);
        double horizontal = Math.hypot(n[0], n[1]);
        double dip = Math.atan2(horizontal, n[2]);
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
        return new Result(margin, mode, strike, dip, rake);
    }
}
