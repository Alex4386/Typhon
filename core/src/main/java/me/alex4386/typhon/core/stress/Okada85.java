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
}
