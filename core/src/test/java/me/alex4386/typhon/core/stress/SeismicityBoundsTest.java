package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The eigenvalue bounds {@link Seismicity} charges margins with hold over the half-space. */
class SeismicityBoundsTest {
    static final double MU = 3e9, NU = 0.25, BLOCK = 10;

    static StressField empty() {
        return new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, BLOCK);
    }

    static double largest(StressTensor with, StressTensor without) {
        StressTensor d = new StressTensor().set(with);
        d.ee -= without.ee;
        d.nn -= without.nn;
        d.uu -= without.uu;
        d.en -= without.en;
        d.eu -= without.eu;
        d.nu -= without.nu;
        double[] v = new double[3], vec = new double[9];
        d.principal(v, vec);
        return Math.max(Math.abs(v[0]), Math.abs(v[2]));
    }

    @Test
    void theReservoirBoundHolds() {
        StressField none = empty();
        double worst = 0;
        for (double depth : new double[] {600, 1500, 5000}) {
            double a = depth / 3, p = 1e7;
            StressField f = empty();
            f.reservoir(0, -depth, 0, a, p);
            for (double e = -4 * depth; e <= 4 * depth; e += depth / 8)
                for (double u = -2.5 * depth; u <= 0; u += depth / 16) {
                    double r = Math.hypot(e * 0.8, Math.hypot(e * 0.6, u + depth));
                    double bound = p * Math.pow(a / Math.max(r, a), 3);
                    double got = largest(f.at(e * 0.8 / BLOCK, u, -e * 0.6 / BLOCK), none.at(e * 0.8 / BLOCK, u, -e * 0.6 / BLOCK));
                    worst = Math.max(worst, got / bound);
                }
        }
        System.out.println("reservoir: largest eigenvalue over (a/r)^3 dP = " + worst);
        assertTrue(worst <= Seismicity.K_SPHERE, "worst " + worst);
    }

    @Test
    void theSheetBoundHolds() {
        StressField none = empty();
        double h = 20, worst = 0;
        double[][] sheets = {
            // x, z, strike, dip, l1, l2, w1, w2, reference, opening
            {0, 0, 0.3, Math.PI / 2, -1500, 1500, 0, 2500, -4000, 1.5},
            {0, 0, 1.1, Math.PI / 2, -200, 200, 0, 300, -800, 0.5},
            {0, 0, 0, 0, -700, 700, -700, 700, -1500, 2},
            {0, 0, 0.7, Math.toRadians(40), -500, 500, 0, 600, -1800, 1},
        };
        for (double[] s : sheets) {
            StressField f = empty();
            f.rectangle(s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7], s[8], s[9]);
            Seismicity.Sheet sheet = new Seismicity.Sheet(1, s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7], s[8], s[9]);
            double area = sheet.area(), span = Math.max(s[5] - s[4], s[7] - s[6]);
            for (double e = -2 * span; e <= 2 * span; e += span / 13)
                for (double n = -2 * span; n <= 2 * span; n += span / 11)
                    for (double u = s[8] - span; u <= 0; u += span / 9) {
                        double d = distance(sheet, e, n, u);
                        if (d < h) continue;
                        double bound = MU * s[9] * Math.min(1 / d, area / (d * d * d));
                        double got = largest(f.at(e / BLOCK, u, -n / BLOCK), none.at(e / BLOCK, u, -n / BLOCK));
                        worst = Math.max(worst, got / bound);
                    }
        }
        System.out.println("sheet: largest eigenvalue over mu w min(1/d, A/d^3) = " + worst);
        assertTrue(worst <= Seismicity.K_SHEET, "worst " + worst);
    }

    @Test
    void theLoadBoundHolds() {
        double worst = 0, cell = 160;
        StressField none = empty(), f = empty();
        none.surface(-1, -1, 3, 3, new double[9]);
        f.surface(-1, -1, 3, 3, new double[9]);
        double force = f.surfaceCell(8, 8, 300); // one 16-block cell rises 300 m
        for (double e = -4 * cell; e <= 4 * cell; e += cell / 6)
            for (double u = f.referenceSurfaceM() - 20; u >= -2000; u -= 37) {
                double d = Math.max(20, Math.hypot(e - 80, Math.max(0, f.referenceSurfaceM() - u)));
                double bound = Math.abs(force) / (d * d);
                double got = largest(f.at(e / BLOCK, u, -0.4 * e / BLOCK + 8), none.at(e / BLOCK, u, -0.4 * e / BLOCK + 8));
                worst = Math.max(worst, got / bound);
            }
        System.out.println("load: largest eigenvalue over F/d^2 = " + worst);
        assertTrue(worst <= Seismicity.K_LOAD, "worst " + worst);
    }

    static double distance(Seismicity.Sheet s, double e, double n, double u) {
        double se = Math.cos(s.strikeRad()), sn = -Math.sin(s.strikeRad()), cd = Math.cos(s.dipRad()), sd = Math.sin(s.dipRad());
        double de = e - s.x() * BLOCK, dn = n + s.z() * BLOCK, du = u - s.referenceM();
        double x = de * se + dn * sn, y = -de * sn + dn * se;
        double eta = y * cd + du * sd, zeta = -y * sd + du * cd;
        double a = x - Math.max(s.l1(), Math.min(s.l2(), x)), b = eta - Math.max(s.w1(), Math.min(s.w2(), eta));
        return Math.sqrt(a * a + b * b + zeta * zeta);
    }
}
