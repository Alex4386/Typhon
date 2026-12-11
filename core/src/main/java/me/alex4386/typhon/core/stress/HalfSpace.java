package me.alex4386.typhon.core.stress;

/**
 * Closed-form point solutions of an elastic half-space with a free, flat surface: a centre of
 * dilatation at depth (Mindlin &amp; Cheng 1950) and a vertical point load on the surface (Boussinesq;
 * Johnson 1985, <i>Contact Mechanics</i>, §3.2). Axes are east, north and up, the surface at up = 0.
 */
final class HalfSpace {
    private HalfSpace() {}

    /**
     * Displacement and its gradient ({@code grad[3i + j]} = ∂u_i/∂x_j) of a centre of dilatation of
     * strength {@code strength} (m³: the full-space field is strength × r / r³) at depth {@code c} below
     * the origin, seen at (x, y, z), z ≤ 0. In depth coordinates ζ = −z (Mindlin &amp; Cheng 1950; the
     * tests check the free surface and equilibrium), with R1 to the source and R2 to its image:
     *
     * <pre>
     * u_x = C x [1/R1³ + (3 − 4ν)/R2³ − 6ζ(ζ + c)/R2⁵]           (u_y alike)
     * u_ζ = C [(ζ − c)/R1³ − (3 − 4ν)(ζ + c)/R2³ − 6ζ(ζ + c)²/R2⁵ + 2ζ/R2³]
     * </pre>
     *
     * At the surface this is Mogi's field, u = 4 (1 − ν) C (x, y, c) / R³.
     */
    static void dilatation(double x, double y, double z, double c, double strength, double nu, double[] u, double[] grad) {
        Dual X = Dual.variable(x, 0), Y = Dual.variable(y, 1), zeta = Dual.variable(z, 2).negate();
        Dual h2 = X.square().plus(Y.square());
        Dual zm = zeta.minus(c), zp = zeta.plus(c);
        Dual r1 = h2.plus(zm.square()).sqrt(), r2 = h2.plus(zp.square()).sqrt();
        Dual i13 = r1.times(r1).times(r1).inverse(), i23 = r2.times(r2).times(r2).inverse(), i25 = i23.over(r2.square());
        double k = 3 - 4 * nu;
        Dual horizontal = i13.plus(i23.times(k)).minus(zeta.times(zp).times(i25).times(6));
        Dual down = zm.times(i13).minus(zp.times(i23).times(k)).minus(zeta.times(zp.square()).times(i25).times(6))
                .plus(zeta.times(i23).times(2));
        Dual[] d = {X.times(horizontal), Y.times(horizontal), down.negate()};
        for (int i = 0; i < 3; i++) {
            u[i] = d[i].v * strength;
            grad[3 * i] = d[i].x * strength;
            grad[3 * i + 1] = d[i].y * strength;
            grad[3 * i + 2] = d[i].z * strength;
        }
    }

    /**
     * Adds the stress of a downward point force {@code forceN} on the surface above the origin, seen
     * at (x, y) and {@code depth} below the surface (Johnson 1985, eq. 3.21; compression negative):
     *
     * <pre>
     * σ_r = F/2π [(1 − 2ν) / (ρ(ρ + ζ)) − 3ζ r²/ρ⁵]
     * σ_θ = −F/2π (1 − 2ν) [1 / (ρ(ρ + ζ)) − ζ/ρ³]
     * σ_ζ = −3F/2π ζ³/ρ⁵,  τ_rζ = −3F/2π r ζ²/ρ⁵
     * </pre>
     *
     * ((1 − ζ/ρ)/r² written as 1/(ρ(ρ + ζ)), which holds on the axis.)
     */
    static void pointLoad(double x, double y, double depth, double forceN, double nu, StressTensor out) {
        double r2 = x * x + y * y, rho = Math.sqrt(r2 + depth * depth);
        if (rho == 0) return;
        double k = forceN / (2 * Math.PI), rho5 = rho * rho * rho * rho * rho, a = 1 / (rho * (rho + depth));
        double sr = k * ((1 - 2 * nu) * a - 3 * depth * r2 / rho5);
        double st = -k * (1 - 2 * nu) * (a - depth / (rho * rho * rho));
        double sz = -3 * k * depth * depth * depth / rho5;
        double r = Math.sqrt(r2), trz = -3 * k * r * depth * depth / rho5;
        double cx = r == 0 ? 1 : x / r, cy = r == 0 ? 0 : y / r;
        out.ee += sr * cx * cx + st * cy * cy;
        out.nn += sr * cy * cy + st * cx * cx;
        out.en += (sr - st) * cx * cy;
        out.uu += sz;
        // ζ points down: the up component of the r–ζ shear changes sign
        out.eu -= trz * cx;
        out.nu -= trz * cy;
    }
}
