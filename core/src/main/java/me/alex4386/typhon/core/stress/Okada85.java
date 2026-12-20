package me.alex4386.typhon.core.stress;

/**
 * Surface displacement of a point dislocation in an elastic half-space, after Okada (1985), Bull.
 * Seismol. Soc. Am. 75(4):1135–1154, eqs. (25) and (26) with the I⁰ terms of eq. (28): strike-slip,
 * dip-slip and opening (tensile) on a plane of any dip. Written from the paper's equations; no code
 * was ported. The tests check the shear source against the difference of two tensile point sources
 * ({@link Okada92}), which is the same moment tensor, and the tensile one against a small opening
 * rectangle of {@link Okada92}.
 *
 * <p>Frame of the paper: x along strike, y = up × strike, z up, the source at depth d; the plane
 * dips towards −y (to the right of the strike seen from above), as in {@link Okada92}. U1 &gt; 0 is
 * left-lateral, U2 &gt; 0 moves the hanging wall up dip (reverse): with the rake λ of Aki &amp; Richards,
 * U1 = D cos λ and U2 = D sin λ.
 *
 * <p>{@link #rectangle} is the finite rectangle of the same paper, eqs. (24)–(30) with the rules of
 * p. 1148 for its singular points, in plain doubles: the surface field of Okada (1992) is its u^B
 * term alone (eqs. 18–21 there), so it needs none of {@link Okada92}'s internal terms or derivatives.
 */
public final class Okada85 {
    private Okada85() {}

    /**
     * Displacement at the surface point (x, y) into {@code out} (x, y, z; m).
     *
     * @param depthM depth of the source (m), &gt; 0
     * @param potencyM3 slip times area (m³)
     * @param poisson ν; μ / (λ + μ) = 1 − 2ν
     */
    public static void pointShear(double x, double y, double depthM, double dipRad, double rakeRad, double potencyM3, double poisson,
                                  double[] out) {
        double d = depthM, sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        double p = y * cd + d * sd, q = y * sd - d * cd;
        double r2 = x * x + y * y + d * d, r = Math.sqrt(r2), r3 = r2 * r, r5 = r3 * r2;
        double rd = r + d, m = 1 - 2 * poisson;
        double i1 = m * y * (1 / (r * rd * rd) - x * x * (3 * r + d) / (r3 * rd * rd * rd));
        double i2 = m * x * (1 / (r * rd * rd) - y * y * (3 * r + d) / (r3 * rd * rd * rd));
        double i3 = m * x / r3 - i2;
        double i4 = m * -x * y * (2 * r + d) / (r3 * rd * rd);
        double i5 = m * (1 / (r * rd) - x * x * (2 * r + d) / (r3 * rd * rd));
        double u1 = potencyM3 * Math.cos(rakeRad) / (2 * Math.PI), u2 = potencyM3 * Math.sin(rakeRad) / (2 * Math.PI);
        out[0] = -u1 * (3 * x * x * q / r5 + i1 * sd) - u2 * (3 * x * p * q / r5 - i3 * sd * cd);
        out[1] = -u1 * (3 * x * y * q / r5 + i2 * sd) - u2 * (3 * y * p * q / r5 - i1 * sd * cd);
        out[2] = -u1 * (3 * x * d * q / r5 + i4 * sd) - u2 * (3 * d * p * q / r5 - i5 * sd * cd);
    }

    /**
     * Displacement at the surface point (x, y) of a point crack that opens, into {@code out} (x, y, z;
     * m): the tensile terms of eq. (25), u = U3 / 2π (3 (x, y, d) q² / R⁵ − (I3⁰, I1⁰, I5⁰) sin²δ). Over
     * a vertical crack the ground sinks between two uplifted flanks; over a horizontal one it rises
     * by 3 ΔV / (2π d²), twice what a Mogi source of the same volume lifts at ν = 0.25.
     *
     * @param depthM depth of the source (m), &gt; 0
     * @param potencyM3 opening times area (m³)
     * @param poisson ν; μ / (λ + μ) = 1 − 2ν
     */
    public static void pointTensile(double x, double y, double depthM, double dipRad, double potencyM3, double poisson, double[] out) {
        double d = depthM, sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        double q = y * sd - d * cd;
        double r2 = x * x + y * y + d * d, r = Math.sqrt(r2), r3 = r2 * r, r5 = r3 * r2;
        double rd = r + d, m = 1 - 2 * poisson;
        double i1 = m * y * (1 / (r * rd * rd) - x * x * (3 * r + d) / (r3 * rd * rd * rd));
        double i2 = m * x * (1 / (r * rd * rd) - y * y * (3 * r + d) / (r3 * rd * rd * rd));
        double i3 = m * x / r3 - i2;
        double i5 = m * (1 / (r * rd) - x * x * (2 * r + d) / (r3 * rd * rd));
        double u3 = potencyM3 / (2 * Math.PI), s2 = sd * sd, q2 = q * q;
        out[0] = u3 * (3 * x * q2 / r5 - i3 * s2);
        out[1] = u3 * (3 * y * q2 / r5 - i1 * s2);
        out[2] = u3 * (3 * d * q2 / r5 - i5 * s2);
    }
    /**
     * Displacement at the surface point (x, y) of a rectangular dislocation into {@code out} (x, y, z;
     * m), eqs. (25)–(27) summed over its corners in Chinnery's notation (24). The reference point is at
     * (0, 0, −{@code depthM}); the rectangle runs from {@code l1} to {@code l2} along strike and from
     * {@code w1} to {@code w2} up dip, as {@link Okada92#tensile}. A plane that would reach above the
     * surface is the caller's to cut. Allocates nothing.
     *
     * @param u1 strike-slip (m), &gt; 0 left-lateral
     * @param u2 dip-slip (m), &gt; 0 the hanging wall up dip
     * @param u3 opening (m)
     * @param poisson ν; μ / (λ + μ) = 1 − 2ν
     */
    public static void rectangle(double x, double y, double depthM, double dipRad, double l1, double l2, double w1, double w2,
                                 double u1, double u2, double u3, double poisson, double[] out) {
        double sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        if (Math.abs(cd) < Okada92.VERTICAL_COS) {
            // eq. (29); the sign of sin δ matters (p. 1145)
            cd = 0;
            sd = sd > 0 ? 1 : -1;
        }
        double p = y * cd + depthM * sd, q = y * sd - depthM * cd, m = 1 - 2 * poisson;
        out[0] = out[1] = out[2] = 0;
        corner(x - l1, p - w1, q, sd, cd, m, u1, u2, u3, 1, out);
        corner(x - l1, p - w2, q, sd, cd, m, u1, u2, u3, -1, out);
        corner(x - l2, p - w1, q, sd, cd, m, u1, u2, u3, -1, out);
        corner(x - l2, p - w2, q, sd, cd, m, u1, u2, u3, 1, out);
        double f = 1 / (2 * Math.PI);
        out[0] *= f;
        out[1] *= f;
        out[2] *= f;
    }

    /** R + a where a may be negative: (R² − a²) / (R − a), so that it does not cancel. */
    private static double rPlus(double r, double a, double rest2) {
        return a >= 0 ? r + a : rest2 / (r - a);
    }

    /** One corner of eqs. (25)–(27) times {@code sign}, without the 1 / 2π, added to {@code out}. */
    private static void corner(double xi, double et, double q, double sd, double cd, double m, double u1, double u2, double u3,
                               double sign, double[] out) {
        double xi2 = xi * xi, et2 = et * et, q2 = q * q;
        double r = Math.sqrt(xi2 + et2 + q2);
        if (r == 0) return; // a corner on the surface point itself: the field is singular there, its share is left out
        double yt = et * cd + q * sd, dt = et * sd - q * cd;
        // rule (iii): R + η = 0 only where sin δ < 0 and ξ = q = 0; the terms over R + η are dropped, ln(R + η) is −ln(R − η)
        double restEt = xi2 + q2, lnRe, overRe;
        if (et < 0 && restEt == 0) {
            lnRe = -Math.log(r - et);
            overRe = 0;
        } else {
            double re = rPlus(r, et, restEt);
            lnRe = Math.log(re);
            overRe = 1 / re;
        }
        // R + ξ = 0 where η = q = 0, ξ < 0: its terms carry a factor q, which is 0 there
        double restXi = et2 + q2, overRx = xi < 0 && restXi == 0 ? 0 : 1 / rPlus(r, xi, restXi);
        double rd = rPlus(r, dt, xi2 + yt * yt);
        // rule (i): q = 0 sets the arctangent to 0
        double theta = q == 0 ? 0 : Math.atan(xi * et / (q * r));
        double i1, i2, i3, i4, i5;
        if (cd == 0) {
            // eq. (29)
            i1 = -m / 2 * xi * q / (rd * rd);
            i3 = m / 2 * (et / rd + yt * q / (rd * rd) - lnRe);
            i4 = -m * q / rd;
            i5 = -m * xi * sd / rd;
        } else {
            // eq. (28); rule (ii): ξ = 0 sets I5 to 0
            double bigX = Math.sqrt(xi2 + q2);
            i5 = xi == 0 ? 0 : m * 2 / cd * Math.atan((et * (bigX + q * cd) + bigX * (r + bigX) * sd) / (xi * (r + bigX) * cd));
            i4 = m / cd * (Math.log(rd) - sd * lnRe);
            i3 = m * (yt / (cd * rd) - lnRe) + sd / cd * i4;
            i1 = m * (-xi / (cd * rd)) - sd / cd * i5;
        }
        i2 = m * -lnRe - i3;
        double overRRe = overRe / r, overRRx = overRx / r, sd2 = sd * sd;
        double ux = 0, uy = 0, uz = 0;
        if (u1 != 0) {
            // eq. (25), strike-slip
            ux -= u1 * (xi * q * overRRe + theta + i1 * sd);
            uy -= u1 * (yt * q * overRRe + q * cd * overRe + i2 * sd);
            uz -= u1 * (dt * q * overRRe + q * sd * overRe + i4 * sd);
        }
        if (u2 != 0) {
            // eq. (26), dip-slip
            ux -= u2 * (q / r - i3 * sd * cd);
            uy -= u2 * (yt * q * overRRx + cd * theta - i1 * sd * cd);
            uz -= u2 * (dt * q * overRRx + sd * theta - i5 * sd * cd);
        }
        if (u3 != 0) {
            // eq. (27), tensile
            double t = xi * q * overRRe - theta;
            ux += u3 * (q2 * overRRe - i3 * sd2);
            uy += u3 * (-dt * q * overRRx - sd * t - i1 * sd2);
            uz += u3 * (yt * q * overRRx + cd * t - i5 * sd2);
        }
        out[0] += sign * ux;
        out[1] += sign * uy;
        out[2] += sign * uz;
    }
}
