package me.alex4386.typhon.core.field;

/**
 * Water and steam by IAPWS-IF97 (IAPWS R7-97(2012), read): region 1 (liquid), region 2 (vapour) and region 4 (the
 * saturation line, {@link WaterSaturation}). Each region's basic equation is a Gibbs free energy in p and T; the properties
 * are its derivatives (the release's Tables 3, 4, 12, 13 and 14).
 *
 * <p>Region 3 (near the critical point) and region 5 (above 1073.15 K) are not implemented. So the pressure is held at or
 * below {@link #MAX_PRESSURE_PA}, where region 3 begins at 623.15 K, and region 2 is extrapolated above 1073.15 K (flag:
 * there the ideal-gas part dominates and region 5 differs little).
 *
 * <p>Units are SI: Pa, K, J/kg, J/kg/K, m³/kg.
 */
public final class Iapws97 {
    private Iapws97() {}

    /** Specific gas constant of water (J/kg/K), the release's Eq. 1. */
    public static final double R = 461.526;
    /**
     * Saturation pressure at 623.15 K (Pa): above it region 3 lies between regions 1 and 2. The callers here hold their
     * pressure to it (flag).
     */
    public static final double MAX_PRESSURE_PA = 16.529164253e6;

    /** Indices of the properties {@link #region1} and {@link #region2} write. */
    public static final int H = 0, S = 1, U = 2, V = 3, CP = 4;

    // Region 1, Table 2: I, J, n
    private static final int[] I1 = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5, 8, 8, 21, 23, 29, 30, 31, 32};
    private static final int[] J1 = {-2, -1, 0, 1, 2, 3, 4, 5, -9, -7, -1, 0, 1, 3, -3, 0, 1, 3, 17, -4, 0, 6, -5, -2, 10, -8, -11, -6, -29, -31,
            -38, -39, -40, -41};
    private static final double[] N1 = {
            0.14632971213167, -0.84548187169114, -0.37563603672040e1, 0.33855169168385e1, -0.95791963387872, 0.15772038513228,
            -0.16616417199501e-1, 0.81214629983568e-3, 0.28319080123804e-3, -0.60706301565874e-3, -0.18990068218419e-1,
            -0.32529748770505e-1, -0.21841717175414e-1, -0.52838357969930e-4, -0.47184321073267e-3, -0.30001780793026e-3,
            0.47661393906987e-4, -0.44141845330846e-5, -0.72694996297594e-15, -0.31679644845054e-4, -0.28270797985312e-5,
            -0.85205128120103e-9, -0.22425281908000e-5, -0.65171222895601e-6, -0.14341729937924e-12, -0.40516996860117e-6,
            -0.12734301741641e-8, -0.17424871230634e-9, -0.68762131295531e-18, 0.14478307828521e-19, 0.26335781662795e-22,
            -0.11947622640071e-22, 0.18228094581404e-23, -0.93537087292458e-25};

    // Region 2, Table 10 (ideal-gas part) and Table 11 (residual part)
    private static final int[] J0 = {0, 1, -5, -4, -3, -2, -1, 2, 3};
    private static final double[] N0 = {-0.96927686500217e1, 0.10086655968018e2, -0.56087911283020e-2, 0.71452738081455e-1,
            -0.40710498223928, 0.14240819171444e1, -0.43839511319450e1, -0.28408632460772, 0.21268463753307e-1};
    private static final int[] IR = {1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3, 4, 4, 4, 5, 6, 6, 6, 7, 7, 7, 8, 8, 9, 10, 10, 10, 16, 16, 18, 20,
            20, 20, 21, 22, 23, 24, 24, 24};
    private static final int[] JR = {0, 1, 2, 3, 6, 1, 2, 4, 7, 36, 0, 1, 3, 6, 35, 1, 2, 3, 7, 3, 16, 35, 0, 11, 25, 8, 36, 13, 4, 10, 14, 29, 50,
            57, 20, 35, 48, 21, 53, 39, 26, 40, 58};
    private static final double[] NR = {
            -0.17731742473213e-2, -0.17834862292358e-1, -0.45996013696365e-1, -0.57581259083432e-1, -0.50325278727930e-1,
            -0.33032641670203e-4, -0.18948987516315e-3, -0.39392777243355e-2, -0.43797295650573e-1, -0.26674547914087e-4,
            0.20481737692309e-7, 0.43870667284435e-6, -0.32277677238570e-4, -0.15033924542148e-2, -0.40668253562649e-1,
            -0.78847309559367e-9, 0.12790717852285e-7, 0.48225372718507e-6, 0.22922076337661e-5, -0.16714766451061e-10,
            -0.21171472321355e-2, -0.23895741934104e2, -0.59059564324270e-17, -0.12621808899101e-5, -0.38946842435739e-1,
            0.11256211360459e-10, -0.82311340897998e1, 0.19809712802088e-7, 0.10406965210174e-18, -0.10234747095929e-12,
            -0.10018179379511e-8, -0.80882908646985e-10, 0.10693031879409, -0.33662250574171, 0.89185845355421e-24,
            0.30629316876232e-12, -0.42002467698208e-5, -0.59056029685639e-25, 0.37826947613457e-5, -0.12768608934681e-14,
            0.73087610595061e-28, 0.55414715350778e-16, -0.94369707241210e-6};

    /**
     * Liquid water at p and T, region 1 (the release's Eq. 7; valid 273.15–623.15 K from the saturation pressure to
     * 100 MPa, and reasonable a little into the superheated liquid): writes h, s, u, v and cp into {@code out}.
     */
    public static void region1(double pPa, double tK, double[] out) {
        double pi = pPa / 16.53e6, tau = 1386 / tK;
        double a = 7.1 - pi, b = tau - 1.222;
        double[][] scratch = SCRATCH.get();
        double[] ap = powers(a, A1, scratch[0]), bp = powers(b, B1, scratch[1]);
        double g = 0, gp = 0, gt = 0, gtt = 0;
        for (int i = 0; i < N1.length; i++) {
            int ii = I1[i], jj = J1[i];
            double ai = ap[ii - A1[0]], bj = bp[jj - B1[0]], n = N1[i];
            g += n * ai * bj;
            if (ii != 0) gp -= n * ii * ap[ii - 1 - A1[0]] * bj;
            if (jj != 0) {
                double bj1 = bp[jj - 1 - B1[0]];
                gt += n * ai * jj * bj1;
                if (jj != 1) gtt += n * ai * jj * (jj - 1) * bp[jj - 2 - B1[0]];
            }
        }
        write(pPa, tK, pi, tau, g, gp, gt, gtt, out);
    }

    /**
     * Steam at p and T, region 2 (the release's Eqs. 15–17; valid 273.15–1073.15 K up to the saturation pressure, and to
     * 16.53 MPa where it bounds region 3; extrapolated above 1073.15 K here): writes h, s, u, v and cp into {@code out}.
     */
    public static void region2(double pPa, double tK, double[] out) {
        double pi = pPa / 1e6, tau = 540 / tK, b = tau - 0.5;
        double[][] scratch = SCRATCH.get();
        double[] tp = powers(tau, T0, scratch[2]), pp = powers(pi, PR, scratch[3]), bp = powers(b, BR, scratch[4]);
        double g = Math.log(pi), gp = 1 / pi, gt = 0, gtt = 0;
        for (int i = 0; i < N0.length; i++) {
            int jj = J0[i];
            g += N0[i] * tp[jj - T0[0]];
            if (jj != 0) {
                gt += N0[i] * jj * tp[jj - 1 - T0[0]];
                if (jj != 1) gtt += N0[i] * jj * (jj - 1) * tp[jj - 2 - T0[0]];
            }
        }
        for (int i = 0; i < NR.length; i++) {
            int ii = IR[i], jj = JR[i];
            double pii = pp[ii - PR[0]], bj = bp[jj - BR[0]], n = NR[i];
            g += n * pii * bj;
            gp += n * ii * pp[ii - 1 - PR[0]] * bj;
            if (jj != 0) {
                gt += n * pii * jj * bp[jj - 1 - BR[0]];
                if (jj != 1) gtt += n * pii * jj * (jj - 1) * bp[jj - 2 - BR[0]];
            }
        }
        write(pPa, tK, pi, tau, g, gp, gt, gtt, out);
    }

    /** Indices of what {@link #expansivity} writes. */
    public static final int ALPHA = 0, KAPPA = 1, DENSITY = 2;

    /**
     * The isobaric cubic expansion coefficient α_v = (1/v)(∂v/∂T)_p (1/K), the isothermal compressibility
     * κ_T = −(1/v)(∂v/∂p)_T (1/Pa) and the density (kg/m³) of water at p and T, into {@code out} ({@link #ALPHA},
     * {@link #KAPPA}, {@link #DENSITY}): what thermal pressurisation needs (Rice 2006, λ_f and β_f).
     *
     * <p>From the same Gibbs energy as the other properties: v = RT γ_π / p* gives α_v = (1 − τ γ_πτ / γ_π) / T and
     * κ_T = −γ_ππ / (γ_π p*), in both regions (p* 16.53 MPa in region 1, 1 MPa in region 2). The release's Table 3 lists
     * v, u, s, h, c_p, c_v and w; these two are derived here from its γ the same way (flag: not a tabulated relation).
     * Liquid (region 1) below the saturation temperature of p, vapour (region 2) above it. At and above
     * {@link #MAX_PRESSURE_PA} and 623.15 K lies region 3 (and beyond the critical point the dense fluid), not
     * implemented: there region 1 is taken at 623.15 K, so the properties go on from the liquid's without a jump
     * (flagged: the dense fluid's expansivity and compressibility grow towards the critical point and are understated).
     */
    public static void expansivity(double pPa, double tK, double[] out) {
        double[][] scratch = SCRATCH.get();
        double g1, gpp, gpt, pStar, tau;
        boolean dense = pPa >= MAX_PRESSURE_PA;
        boolean liquid = dense || tK <= 623.15 && tK < saturationTemperatureK(pPa);
        if (dense) tK = Math.min(tK, 623.15);
        if (liquid) {
            double pi = pPa / 16.53e6;
            tau = 1386 / tK;
            double a = 7.1 - pi, b = tau - 1.222;
            double[] ap = powers(a, A1, scratch[0]), bp = powers(b, B1, scratch[1]);
            g1 = 0;
            gpp = 0;
            gpt = 0;
            for (int i = 0; i < N1.length; i++) {
                int ii = I1[i], jj = J1[i];
                if (ii == 0) continue;
                double n = N1[i], bj = bp[jj - B1[0]];
                g1 -= n * ii * ap[ii - 1 - A1[0]] * bj;
                if (ii != 1) gpp += n * ii * (ii - 1) * ap[ii - 2 - A1[0]] * bj;
                if (jj != 0) gpt -= n * ii * ap[ii - 1 - A1[0]] * jj * bp[jj - 1 - B1[0]];
            }
            pStar = 16.53e6;
        } else {
            double pi = pPa / 1e6;
            tau = 540 / tK;
            double b = tau - 0.5;
            double[] pp = powers(pi, PR, scratch[3]), bp = powers(b, BR, scratch[4]);
            g1 = 1 / pi;
            gpp = -1 / (pi * pi);
            gpt = 0;
            for (int i = 0; i < NR.length; i++) {
                int ii = IR[i], jj = JR[i];
                double n = NR[i], bj = bp[jj - BR[0]];
                g1 += n * ii * pp[ii - 1 - PR[0]] * bj;
                if (ii != 1) gpp += n * ii * (ii - 1) * pp[ii - 2 - PR[0]] * bj;
                if (jj != 0) gpt += n * ii * pp[ii - 1 - PR[0]] * jj * bp[jj - 1 - BR[0]];
            }
            pStar = 1e6;
        }
        out[ALPHA] = (1 - tau * gpt / g1) / tK;
        out[KAPPA] = -gpp / (g1 * pStar);
        out[DENSITY] = pStar / (R * tK * g1);
    }

    /** The properties from γ and its derivatives (the release's Tables 3 and 12). */
    private static void write(double pPa, double tK, double pi, double tau, double g, double gp, double gt, double gtt, double[] out) {
        double rt = R * tK;
        out[H] = tau * gt * rt;
        out[S] = (tau * gt - g) * R;
        out[U] = (tau * gt - pi * gp) * rt;
        out[V] = pi * gp * rt / pPa;
        out[CP] = -tau * tau * gtt * R;
    }

    /**
     * The exponents each region's sums take of each variable, as {lowest, then every one used}: an exponent n of the table
     * and, for the derivatives, n − 1 and n − 2 where they are taken. Each power is worked out once per call, by {@link #pow},
     * so the sums are the same to the bit as with a power per term.
     */
    private static final int[] A1 = exponents(I1, 2), B1 = exponents(J1, 2), T0 = exponents(J0, 2), PR = exponents(IR, 2), BR = exponents(JR, 2);

    private static int[] exponents(int[] table, int derivatives) {
        java.util.TreeSet<Integer> used = new java.util.TreeSet<>();
        for (int n : table) {
            used.add(n);
            // as the sums take them: n − 1 where n ≠ 0, n − 2 where n ≠ 0 and n ≠ 1
            if (n != 0) used.add(n - 1);
            if (derivatives > 1 && n != 0 && n != 1) used.add(n - 2);
        }
        int[] out = new int[used.size() + 1];
        out[0] = used.first();
        int i = 1;
        for (int n : used) out[i++] = n;
        return out;
    }

    /**
     * x to the exponents of {@code exponents} ({@link #exponents}), indexed by the exponent less the lowest, into
     * {@code out}; the places of exponents not used are not written, and never read.
     */
    private static double[] powers(double x, int[] exponents, double[] out) {
        for (int i = 1; i < exponents.length; i++) out[exponents[i] - exponents[0]] = pow(x, exponents[i]);
        return out;
    }

    private static double[] room(int[] exponents) {
        return new double[exponents[exponents.length - 1] - exponents[0] + 1];
    }

    /**
     * The powers of each sum, per thread: the two regions are asked per conduit step and per solve, on the world's thread and
     * on workers, and made five arrays on every call (performance, not physics).
     */
    private static final ThreadLocal<double[][]> SCRATCH = ThreadLocal.withInitial(
            () -> new double[][] {room(A1), room(B1), room(T0), room(PR), room(BR)});

    /** x to an integer power (negative allowed) by repeated squaring: cheaper than {@link Math#pow}. */
    static double pow(double x, int n) {
        if (n < 0) return 1 / pow(x, -n);
        double r = 1;
        while (n > 0) {
            if ((n & 1) != 0) r *= x;
            x *= x;
            n >>= 1;
        }
        return r;
    }

    /** Saturation temperature (K) at p (Pa), region 4 (the release's Eq. 31). */
    public static double saturationTemperatureK(double pPa) {
        return WaterSaturation.saturationTemperatureC(pPa) + 273.15;
    }

    /** Saturation pressure (Pa) at T (K), region 4 (the release's Eq. 30). */
    public static double saturationPressurePa(double tK) {
        return WaterSaturation.saturationPressurePa(tK - 273.15);
    }
}
