package me.alex4386.typhon.core.stress;

/**
 * The internal displacement of an elastic half-space around a rectangular dislocation that opens
 * (tensile), after Okada (1992), Bull. Seismol. Soc. Am. 82(2):1018–1040: the infinite-medium part
 * f^A of the source and of its image, the corrections f^B and z f^C (table 6, tensile column), each
 * summed over the corners of the rectangle in Chinnery's notation. Written from the paper's
 * equations; no code was ported.
 *
 * <p>Frame of the paper: x along strike, y horizontal and normal to strike, z up, the half-space
 * z ≤ 0; the rectangle's reference point is (0, 0, −c), it runs from x = L1 to L2 along strike and
 * from η = W1 to W2 up dip, and up dip moves towards +y. The derivatives come with the displacement
 * ({@link Dual}) instead of from the paper's tables 7 and 8; the tests check them against finite
 * differences, a traction-free surface and equilibrium, and the surface against Okada (1985).
 */
final class Okada92 {
    private Okada92() {}

    /** Below this |cos δ| a sheet is vertical: the paper's separate cos δ = 0 forms (its program uses 1e-6). */
    static final double VERTICAL_COS = 1e-6;

    /**
     * Displacement (m) and its gradient at (x, y, z) of an opening {@code opening} (m) over the
     * rectangle. {@code grad[3i + j]} is ∂u_i/∂x_j.
     *
     * @param alpha (λ + μ) / (λ + 2μ) = 1 / (2 (1 − ν))
     */
    static void tensile(double x, double y, double z, double c, double dipRad, double l1, double l2, double w1, double w2,
                        double opening, double alpha, double[] u, double[] grad) {
        double sd = Math.sin(dipRad), cd = Math.cos(dipRad);
        if (Math.abs(cd) < VERTICAL_COS) {
            cd = 0;
            sd = sd > 0 ? 1 : -1;
        }
        Dual X = Dual.variable(x, 0), Y = Dual.variable(y, 1), Z = Dual.variable(z, 2);
        Dual[] acc = {Dual.constant(0), Dual.constant(0), Dual.constant(0)};
        // the source, seen from the point (d = c + z), and its image (d = c − z)
        for (int image = 0; image < 2; image++) {
            Dual d = image == 0 ? Z.plus(c) : Z.negate().plus(c);
            Dual p = Y.times(cd).plus(d.times(sd)), q = Y.times(sd).minus(d.times(cd));
            for (int j = 0; j < 2; j++) {
                Dual xi = X.minus(j == 0 ? l1 : l2);
                for (int k = 0; k < 2; k++) {
                    Dual et = p.minus(k == 0 ? w1 : w2);
                    double sign = j == k ? 1 : -1;
                    corner(xi, et, q, Z, sd, cd, alpha, image == 1, sign, acc);
                }
            }
        }
        double f = opening / (2 * Math.PI);
        for (int i = 0; i < 3; i++) {
            u[i] = acc[i].v * f;
            grad[3 * i] = acc[i].x * f;
            grad[3 * i + 1] = acc[i].y * f;
            grad[3 * i + 2] = acc[i].z * f;
        }
    }

    /** R + a, computed as (R² − a²) / (R − a) where a is negative so that it does not cancel. */
    private static Dual rPlus(Dual r, Dual a, Dual rest2) {
        return a.v >= 0 ? r.plus(a) : rest2.over(r.minus(a));
    }

    private static void corner(Dual xi, Dual et, Dual q, Dual z, double sd, double cd, double alpha, boolean image, double sign,
                               Dual[] acc) {
        Dual xi2 = xi.square(), et2 = et.square(), q2 = q.square();
        Dual r = xi2.plus(et2).plus(q2).sqrt(), r3 = r.times(r).times(r);
        // On the line where R + ξ (or R + η) vanishes, the paper sets X11 (Y11) and X32 (Y32) to 0 and takes
        // ln(R + ξ) as −ln(R − ξ); the pair of corners on that line cancels either way.
        Dual alx, x11, x32, ale, y11, y32;
        Dual restXi = et2.plus(q2), restEt = xi2.plus(q2);
        if (xi.v < 0 && restXi.v == 0) {
            alx = r.minus(xi).log().negate();
            x11 = x32 = Dual.constant(0);
        } else {
            Dual rx = rPlus(r, xi, restXi);
            alx = rx.log();
            x11 = r.times(rx).inverse();
            x32 = r.times(2).plus(xi).over(r3.times(rx.square()));
        }
        if (et.v < 0 && restEt.v == 0) {
            ale = r.minus(et).log().negate();
            y11 = y32 = Dual.constant(0);
        } else {
            Dual re = rPlus(r, et, restEt);
            ale = re.log();
            y11 = r.times(re).inverse();
            y32 = r.times(2).plus(et).over(r3.times(re.square()));
        }
        Dual theta = Dual.atanRatio(xi.times(et), q.times(r));
        Dual qy = q.times(y11), qx = q.times(x11);
        Dual etqxXiqy = et.times(qx).plus(xi.times(qy)); // q (η X11 + ξ Y11)
        double a1 = (1 - alpha) / 2, a2 = alpha / 2;
        // f^A, tensile
        Dual fa1 = ale.times(-a1).minus(q.times(qy).times(a2));
        Dual fa2 = alx.times(-a1).minus(q.times(qx).times(a2));
        Dual fa3 = theta.times(0.5).minus(etqxXiqy.times(a2));
        if (!image) {
            acc[0] = acc[0].minus(fa1.times(sign));
            acc[1] = acc[1].minus(fa2.times(cd).minus(fa3.times(sd)).times(sign));
            acc[2] = acc[2].minus(fa2.times(sd).plus(fa3.times(cd)).times(sign));
            return;
        }
        Dual yt = et.times(cd).plus(q.times(sd)), dt = et.times(sd).minus(q.times(cd));
        Dual rd = rPlus(r, dt, xi2.plus(yt.square()));
        Dual i3, i4;
        if (cd == 0) {
            Dual rd2 = rd.square();
            i3 = et.over(rd).plus(yt.times(q).over(rd2)).minus(ale).times(0.5);
            i4 = xi.times(yt).over(rd2).times(0.5);
        } else {
            Dual bigX = xi2.plus(q2).sqrt();
            Dual num = et.times(bigX.plus(q.times(cd))).plus(bigX.times(r.plus(bigX)).times(sd));
            Dual den = xi.times(r.plus(bigX)).times(cd);
            i4 = xi.over(rd).times(sd / cd).plus(Dual.atanRatio(num, den).times(2 / (cd * cd)));
            i3 = yt.over(rd).times(1 / cd).minus(ale.minus(rd.log().times(sd)).times(1 / (cd * cd)));
        }
        double a3 = (1 - alpha) / alpha, sd2 = sd * sd;
        // f^B, tensile
        Dual fb1 = q.times(qy).minus(i3.times(a3 * sd2));
        Dual fb2 = q.times(qx).plus(xi.over(rd).times(a3 * sd2));
        Dual fb3 = etqxXiqy.minus(theta).minus(i4.times(a3 * sd2));
        // f^C, tensile
        Dual h = q.times(cd).minus(z), ct = dt.plus(z);
        Dual z32 = r3.inverse().times(sd).minus(h.times(y32));
        Dual xy = xi.times(y11);
        Dual fc1 = r.inverse().times(sd).plus(qy.times(cd)).times(-(1 - alpha))
                .minus(z.times(y11).minus(q2.times(z32)).times(alpha));
        Dual fc2 = xy.times(2 * (1 - alpha) * sd).plus(dt.times(x11))
                .minus(ct.times(x11.minus(q2.times(x32))).times(alpha));
        Dual fc3 = yt.times(x11).plus(xy.times(cd)).times(1 - alpha)
                .plus(q.times(ct.times(et).times(x32).plus(xi.times(z32))).times(alpha));
        Dual s1 = fa1.plus(fb1), s2 = fa2.plus(fb2), s3 = fa3.plus(fb3);
        Dual zc1 = z.times(fc1), zc2 = z.times(fc2), zc3 = z.times(fc3);
        acc[0] = acc[0].plus(s1.plus(zc1).times(sign));
        acc[1] = acc[1].plus(s2.plus(zc2).times(cd).minus(s3.plus(zc3).times(sd)).times(sign));
        acc[2] = acc[2].plus(s2.minus(zc2).times(sd).plus(s3.minus(zc3).times(cd)).times(sign));
    }
}
