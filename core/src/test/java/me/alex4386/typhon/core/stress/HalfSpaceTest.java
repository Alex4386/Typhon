package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.Deformation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The point solutions: Mindlin–Cheng against Mogi and Lamé, Boussinesq against its displacement. */
class HalfSpaceTest {
    static final double NU = 0.25, MU = 3e9, LAMBDA = 2 * MU * NU / (1 - 2 * NU);

    static double[] dilatationStress(double x, double y, double z, double c) {
        double[] u = new double[3], g = new double[9], s = new double[9];
        HalfSpace.dilatation(x, y, z, c, 1e7, NU, u, g);
        double trace = g[0] + g[4] + g[8];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) s[3 * i + j] = MU * (g[3 * i + j] + g[3 * j + i]) + (i == j ? LAMBDA * trace : 0);
        return s;
    }

    /** At the surface the centre of dilatation is {@link Deformation#mogi}, with ΔV = 4π × strength. */
    @Test
    void theSurfaceIsMogi() {
        double depth = 3000, strength = 1e7, scale = 10;
        Deformation d = new Deformation(null);
        d.mogi(8, 8, depth, 4 * Math.PI * strength, NU, scale);
        double[] column = new double[3], u = new double[3], g = new double[9];
        for (int[] cell : new int[][] {{0, 0}, {5, 0}, {0, -7}, {12, 9}}) {
            int x = 8 + 16 * cell[0], z = 8 + 16 * cell[1];
            d.vector(x, z, column);
            HalfSpace.dilatation(16 * cell[0] * scale, -16 * cell[1] * scale, 0, depth, strength, NU, u, g);
            for (int i = 0; i < 3; i++) assertEquals(column[i], u[i], 1e-5 * Math.abs(column[2]) + 1e-9, "cell " + cell[0] + ", " + cell[1] + " component " + i);
        }
    }

    @Test
    void theSurfaceIsFreeOfTractionAndTheFieldInEquilibrium() {
        double c = 1000;
        double[] s = dilatationStress(700, 300, 0, c);
        for (int i : new int[] {2, 5, 8}) assertEquals(0, s[i], 1e-9 * Math.abs(s[0]), "σ" + i);
        double h = 0.5;
        double[] at = {600, 200, -500}, div = new double[3];
        for (int j = 0; j < 3; j++) {
            double[] plus = at.clone(), minus = at.clone();
            plus[j] += h;
            minus[j] -= h;
            double[] a = dilatationStress(plus[0], plus[1], plus[2], c), b = dilatationStress(minus[0], minus[1], minus[2], c);
            for (int i = 0; i < 3; i++) div[i] += (a[3 * i + j] - b[3 * i + j]) / (2 * h);
        }
        double scale = Math.abs(dilatationStress(at[0], at[1], at[2], c)[0]) / 500;
        for (int i = 0; i < 3; i++) assertEquals(0, div[i], 1e-5 * scale, "row " + i);
    }

    /** Lamé: around a sphere of radius a at pressure ΔP, σ_rr = −ΔP (a/r)³ and σ_θθ = σ_φφ = ΔP/2 (a/r)³. */
    @Test
    void aDeepSphereIsLame() {
        double depth = 20_000, a = 500, dp = 2e7;
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, 10);
        f.reservoir(0, -depth, 0, a, dp);
        for (double r : new double[] {a * 1.001, 1.5 * a, 3 * a}) {
            // east of the centre: radial is east
            double elevation = -depth;
            StressTensor s = f.at(r / 10, elevation, 0).addIsotropic(f.lithostaticPa(elevation));
            double k = Math.pow(a / r, 3);
            assertEquals(-dp * k, s.ee, 0.01 * dp * k, "σ_rr at r = " + r);
            assertEquals(dp / 2 * k, s.nn, 0.01 * dp * k, "σ_θθ at r = " + r);
            assertEquals(dp / 2 * k, s.uu, 0.01 * dp * k, "σ_φφ at r = " + r);
        }
        // inside, the magma's pressure
        StressTensor inside = f.at(0, -depth + a / 2, 0).addIsotropic(f.lithostaticPa(-depth + a / 2));
        assertEquals(-dp, inside.ee, 1e-6 * dp);
    }

    /** Boussinesq's displacement (Johnson 1985, eq. 3.20), differentiated, against the closed-form stress. */
    @Test
    void thePointLoadIsBoussinesq() {
        double force = 1e12;
        for (double[] p : new double[][] {{300, -200, 400}, {0, 0, 250}, {1500, 700, 90}, {10, 0, 2000}}) {
            Dual x = Dual.variable(p[0], 0), y = Dual.variable(p[1], 1), zeta = Dual.variable(p[2], 2);
            Dual rho = x.square().plus(y.square()).plus(zeta.square()).sqrt();
            double k = force / (4 * Math.PI * MU);
            // u_r / r = k [ζ/ρ³ − (1 − 2ν)/(ρ(ρ + ζ))], u_ζ = k [ζ²/ρ³ + 2(1 − ν)/ρ]
            Dual rho3 = rho.times(rho).times(rho);
            Dual radial = zeta.over(rho3).minus(rho.times(rho.plus(zeta)).inverse().times(1 - 2 * NU)).times(k);
            Dual down = zeta.square().over(rho3).plus(rho.inverse().times(2 * (1 - NU))).times(k);
            Dual[] u = {x.times(radial), y.times(radial), down};
            double[] g = new double[9];
            for (int i = 0; i < 3; i++) {
                g[3 * i] = u[i].x;
                g[3 * i + 1] = u[i].y;
                g[3 * i + 2] = u[i].z;
            }
            double trace = g[0] + g[4] + g[8];
            StressTensor closed = new StressTensor();
            HalfSpace.pointLoad(p[0], p[1], p[2], force, NU, closed);
            double scale = Math.abs(closed.uu);
            assertEquals(LAMBDA * trace + 2 * MU * g[0], closed.ee, 1e-9 * scale);
            assertEquals(LAMBDA * trace + 2 * MU * g[4], closed.nn, 1e-9 * scale);
            assertEquals(LAMBDA * trace + 2 * MU * g[8], closed.uu, 1e-9 * scale);
            assertEquals(MU * (g[1] + g[3]), closed.en, 1e-9 * scale);
            // ζ is down: the up components change sign
            assertEquals(-MU * (g[2] + g[6]), closed.eu, 1e-9 * scale);
            assertEquals(-MU * (g[5] + g[7]), closed.nu, 1e-9 * scale);
            assertEquals(-3 * force * Math.pow(p[2], 3) / (2 * Math.PI * Math.pow(rho.v, 5)), closed.uu, 1e-9 * scale);
        }
    }

    /** Under the middle of a wide load the vertical stress is the load's weight. */
    @Test
    void aWidePlateauWeighsOnTheGroundBelowIt() {
        int cells = 41;
        double[] surface = new double[cells * cells];
        java.util.Arrays.fill(surface, 0);
        // a plateau 100 m high, 9 × 9 cells (1440 m) wide, in the middle of a flat patch
        for (int j = 16; j < 25; j++)
            for (int i = 16; i < 25; i++) surface[j * cells + i] = 100;
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, 10);
        f.surface(-20, -20, cells, cells, surface);
        double reference = f.referenceSurfaceM(), weight = 2650 * 9.81 * (100 - reference);
        assertTrue(reference > 0 && reference < 10, "the mean surface");
        double depth = 50;
        StressTensor s = f.at(8, reference - depth, 8).addIsotropic(f.lithostaticPa(reference - depth));
        assertEquals(-weight, s.uu, 0.05 * weight, "under the middle");
        StressTensor far = f.at(8 + 16 * 15, reference - depth, 8).addIsotropic(f.lithostaticPa(reference - depth));
        assertTrue(Math.abs(far.uu) < 0.1 * weight, "beside it the load is spread out: " + far.uu);
    }
}
