package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.plumbing.Deformation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tensile rectangle against Okada (1985) at the surface, and against elasticity itself inside. */
class Okada92Test {
    static final double NU = 0.25, MU = 3e9, LAMBDA = 2 * MU * NU / (1 - 2 * NU), ALPHA = 1 / (2 * (1 - NU));
    static final double C = 3000, L1 = -2000, L2 = 2000, W1 = 0, W2 = 2500, U = 2;
    static final double[] DIPS = {90, 60, 30, 0};

    static double[] displacement(double x, double y, double z, double dipDeg) {
        double[] u = new double[3], g = new double[9];
        Okada92.tensile(x, y, z, C, Math.toRadians(dipDeg), L1, L2, W1, W2, U, ALPHA, u, g);
        return u;
    }

    static double[] stress(double x, double y, double z, double dipDeg) {
        double[] u = new double[3], g = new double[9], s = new double[9];
        Okada92.tensile(x, y, z, C, Math.toRadians(dipDeg), L1, L2, W1, W2, U, ALPHA, u, g);
        double trace = g[0] + g[4] + g[8];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) s[3 * i + j] = MU * (g[3 * i + j] + g[3 * j + i]) + (i == j ? LAMBDA * trace : 0);
        return s;
    }

    /**
     * Okada (1985), Bull. Seismol. Soc. Am. 75(4):1135–1154, surface displacement of a tensile fault
     * (eqs. 27–30 with the I terms of eq. 28 and their cos δ = 0 forms), written out separately here.
     */
    static double[] okada85(double x, double y, double dipDeg) {
        double dip = Math.toRadians(dipDeg), sd = Math.sin(dip), cd = Math.cos(dip);
        if (Math.abs(cd) < 1e-6) {
            cd = 0;
            sd = 1;
        }
        double p = y * cd + C * sd, q = y * sd - C * cd, m = MU / (LAMBDA + MU);
        double[] u = new double[3], xis = {x - L1, x - L2}, ets = {p - W1, p - W2};
        for (int j = 0; j < 2; j++) {
            for (int k = 0; k < 2; k++) {
                double xi = xis[j], et = ets[k], sign = j == k ? 1 : -1;
                double r = Math.sqrt(xi * xi + et * et + q * q), yt = et * cd + q * sd, dt = et * sd - q * cd, bx = Math.sqrt(xi * xi + q * q);
                double i1, i3, i4, i5;
                if (cd != 0) {
                    i5 = xi == 0 ? 0 : m * 2 / cd * Math.atan((et * (bx + q * cd) + bx * (r + bx) * sd) / (xi * (r + bx) * cd));
                    i4 = m / cd * (Math.log(r + dt) - sd * Math.log(r + et));
                    i3 = m * (yt / (cd * (r + dt)) - Math.log(r + et)) + sd / cd * i4;
                    i1 = m * (-xi / (cd * (r + dt))) - sd / cd * i5;
                } else {
                    double rd2 = (r + dt) * (r + dt);
                    i1 = -m / 2 * xi * q / rd2;
                    i3 = m / 2 * (et / (r + dt) + yt * q / rd2 - Math.log(r + et));
                    i4 = -m * q / (r + dt);
                    i5 = -m * xi * sd / (r + dt);
                }
                double theta = q == 0 ? 0 : Math.atan(xi * et / (q * r));
                u[0] += sign * (q * q / (r * (r + et)) - i3 * sd * sd);
                u[1] += sign * (-dt * q / (r * (r + xi)) - sd * (xi * q / (r * (r + et)) - theta) - i1 * sd * sd);
                u[2] += sign * (yt * q / (r * (r + xi)) + cd * (xi * q / (r * (r + et)) - theta) - i5 * sd * sd);
            }
        }
        for (int i = 0; i < 3; i++) u[i] *= U / (2 * Math.PI);
        return u;
    }

    @Test
    void theSurfaceIsOkada1985() {
        double[][] points = {{1300, -700}, {-500, 2200}, {3100, 400}, {0, -4000}, {250, 30}};
        for (double dip : DIPS) {
            for (double[] p : points) {
                double[] a = displacement(p[0], p[1], 0, dip), b = okada85(p[0], p[1], dip);
                for (int i = 0; i < 3; i++) assertEquals(b[i], a[i], 1e-9 * U, "dip " + dip + " at " + p[0] + ", " + p[1] + " component " + i);
            }
        }
    }

    /** The cos δ = 0 forms join the general ones. */
    @Test
    void theVerticalFormsJoinTheInclinedOnes() {
        double[] a = stress(900, 1200, -1700, 90), b = stress(900, 1200, -1700, 90 - 1e-4);
        double scale = 0;
        for (double v : a) scale = Math.max(scale, Math.abs(v));
        for (int i = 0; i < 9; i++) assertEquals(a[i], b[i], 1e-4 * scale, "component " + i);
    }

    @Test
    void theGradientIsTheDerivativeOfTheDisplacement() {
        double h = 1e-3;
        for (double dip : DIPS) {
            double[] u = new double[3], g = new double[9], at = {900, 1200, -1700};
            Okada92.tensile(at[0], at[1], at[2], C, Math.toRadians(dip), L1, L2, W1, W2, U, ALPHA, u, g);
            for (int j = 0; j < 3; j++) {
                double[] plus = at.clone(), minus = at.clone();
                plus[j] += h;
                minus[j] -= h;
                double[] a = displacement(plus[0], plus[1], plus[2], dip), b = displacement(minus[0], minus[1], minus[2], dip);
                for (int i = 0; i < 3; i++) assertEquals((a[i] - b[i]) / (2 * h), g[3 * i + j], 1e-9, "dip " + dip + " du" + i + "/dx" + j);
            }
        }
    }

    @Test
    void theSurfaceIsFreeOfTraction() {
        for (double dip : DIPS) {
            for (double[] p : new double[][] {{1300, -700}, {-2500, 600}, {40, 3000}}) {
                double[] s = stress(p[0], p[1], 0, dip);
                double scale = Math.abs(s[0]) + Math.abs(s[4]);
                assertTrue(scale > 1e3, "a field to compare with");
                for (int i : new int[] {2, 5, 8}) assertEquals(0, s[i], 1e-9 * scale, "dip " + dip + " σ" + i);
            }
        }
    }

    /** ∂σ_ij/∂x_j = 0 away from the sheet. */
    @Test
    void theFieldIsInEquilibrium() {
        double h = 0.5;
        for (double dip : DIPS) {
            double[] at = {900, 1200, -1700};
            double[] div = new double[3];
            for (int j = 0; j < 3; j++) {
                double[] plus = at.clone(), minus = at.clone();
                plus[j] += h;
                minus[j] -= h;
                double[] a = stress(plus[0], plus[1], plus[2], dip), b = stress(minus[0], minus[1], minus[2], dip);
                for (int i = 0; i < 3; i++) div[i] += (a[3 * i + j] - b[3 * i + j]) / (2 * h);
            }
            double scale = Math.abs(stress(at[0], at[1], at[2], dip)[0]) / 1000; // Pa per m over the distance to the sheet
            for (int i = 0; i < 3; i++) assertEquals(0, div[i], 1e-5 * scale, "dip " + dip + " row " + i);
        }
    }

    /**
     * {@link Deformation#dike} is a two-dimensional solution, tapered beyond the ends. Over the middle
     * of a dike much longer than it is deep the rectangle lifts the ground the same. Its horizontal part
     * is not compared: it lacks the d x / (x² + d²) terms of the exact solution and is too large near
     * the dike (docs/ai/s8-design.md).
     */
    @Test
    void aLongDikeAgreesWithTheDeformationColumns() {
        double scale = 10, length = 200_000, top = 500, bottom = 4000, opening = 2;
        Deformation d = new Deformation(null);
        d.dike(8, 8, 0, length, top, bottom, opening, scale);
        double[] column = new double[3], u = new double[3], g = new double[9];
        for (int cells : new int[] {2, 5, 10, 20}) {
            int z = 8 + 16 * cells;
            d.vector(8, z, column);
            double across = 16 * cells * scale;
            // strike along +x; +z (south) is −y of the strike frame
            Okada92.tensile(0, -across, 0, bottom, Math.PI / 2, -length / 2, length / 2, 0, bottom - top, opening, ALPHA, u, g);
            assertEquals(u[2], column[2], 0.02 * opening, "uplift at " + across + " m");
        }
    }
}
