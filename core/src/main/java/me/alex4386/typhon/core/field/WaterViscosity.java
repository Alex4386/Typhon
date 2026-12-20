package me.alex4386.typhon.core.field;

/**
 * Viscosity of water and steam: the IAPWS Formulation 2008 (IAPWS R12-08, read), μ = μ0(T̄) · μ1(T̄, ρ̄) · μ2. The
 * critical enhancement μ2 is taken as 1, as the release recommends for industrial use (sec. 3); it matters only within
 * about 2.4 K and 80 kg/m³ of the critical point (eq. 13). The density comes from {@link Iapws97}, as the release
 * allows for industrial use.
 */
public final class WaterViscosity {
    private WaterViscosity() {}

    /** Reference constants (eq. 1–4): K, kg/m³, Pa·s. */
    static final double T_STAR = 647.096, RHO_STAR = 322.0, MU_STAR = 1.0e-6;

    /** Table 1: the dilute-gas coefficients H_i. */
    private static final double[] H = {1.67752, 2.20462, 0.6366564, -0.241605};

    /** Table 2: H_ij, i the power of (1/T̄ − 1) (0–5), j of (ρ̄ − 1) (0–6); the omitted ones are 0. */
    private static final double[][] HIJ = new double[6][7];

    static {
        HIJ[0][0] = 5.20094e-1;
        HIJ[1][0] = 8.50895e-2;
        HIJ[2][0] = -1.08374;
        HIJ[3][0] = -2.89555e-1;
        HIJ[0][1] = 2.22531e-1;
        HIJ[1][1] = 9.99115e-1;
        HIJ[2][1] = 1.88797;
        HIJ[3][1] = 1.26613;
        HIJ[5][1] = 1.20573e-1;
        HIJ[0][2] = -2.81378e-1;
        HIJ[1][2] = -9.06851e-1;
        HIJ[2][2] = -7.72479e-1;
        HIJ[3][2] = -4.89837e-1;
        HIJ[4][2] = -2.57040e-1;
        HIJ[0][3] = 1.61913e-1;
        HIJ[1][3] = 2.57399e-1;
        HIJ[0][4] = -3.25372e-2;
        HIJ[3][4] = 6.98452e-2;
        HIJ[4][5] = 8.72102e-3;
        HIJ[3][6] = -4.35673e-3;
        HIJ[5][6] = -5.93264e-4;
    }

    /** Viscosity (Pa·s) at a temperature (K) and density (kg/m³): eq. 10–12 with μ2 = 1. */
    public static double viscosityPaS(double tK, double densityKgPerM3) {
        double t = tK / T_STAR, rho = densityKgPerM3 / RHO_STAR;
        double sum = 0, ti = 1;
        for (int i = 0; i < H.length; i++) {
            sum += H[i] / ti;
            ti *= t;
        }
        double mu0 = 100 * Math.sqrt(t) / sum;
        double a = 1 / t - 1, b = rho - 1, outer = 0, ai = 1;
        for (int i = 0; i < 6; i++) {
            double inner = 0, bj = 1;
            for (int j = 0; j < 7; j++) {
                inner += HIJ[i][j] * bj;
                bj *= b;
            }
            outer += ai * inner;
            ai *= a;
        }
        double mu1 = Math.exp(rho * outer);
        return MU_STAR * mu0 * mu1;
    }
}
