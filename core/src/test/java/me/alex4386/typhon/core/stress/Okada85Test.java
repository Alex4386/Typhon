package me.alex4386.typhon.core.stress;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Okada85Test {
    static final double NU = 0.25, ALPHA = 1 / (2 * (1 - NU));

    /**
     * A shear dislocation of potency P on a plane of normal n slipping along s has the moment tensor
     * μ P (n s + s n) = μ P (a a − b b), a = (n + s)/√2, b = (n − s)/√2; a tensile one of normal m has
     * P (λ I + 2μ m m). So the shear source is half the difference of tensile sources of normals a and b.
     */
    @Test
    void pointShearIsHalfTheDifferenceOfTwoTensileSources() {
        double depth = 1000;
        for (double dip : new double[] {Math.toRadians(90), Math.toRadians(70), Math.toRadians(45), Math.toRadians(20)}) {
            for (double rake : new double[] {0, Math.PI / 2, -Math.PI / 2, Math.toRadians(30), Math.PI}) {
                double[] n = {0, -Math.sin(dip), Math.cos(dip)};
                double[] s = {Math.cos(rake), Math.sin(rake) * Math.cos(dip), Math.sin(rake) * Math.sin(dip)};
                double[] a = new double[3], b = new double[3];
                for (int i = 0; i < 3; i++) {
                    a[i] = (n[i] + s[i]) / Math.sqrt(2);
                    b[i] = (n[i] - s[i]) / Math.sqrt(2);
                }
                for (double[] at : new double[][] {{600, 300}, {-800, 1200}, {1500, -400}, {-300, -900}, {50, 2000}}) {
                    double[] shear = new double[3], ta = tensile(at[0], at[1], depth, a), tb = tensile(at[0], at[1], depth, b);
                    Okada85.pointShear(at[0], at[1], depth, dip, rake, 1, NU, shear);
                    double scale = 1 / (2 * Math.PI * depth * depth);
                    for (int i = 0; i < 3; i++)
                        assertEquals((ta[i] - tb[i]) / 2, shear[i], 1e-4 * scale,
                                "dip " + Math.toDegrees(dip) + " rake " + Math.toDegrees(rake) + " component " + i);
                }
            }
        }
    }

    /** The point crack is the limit of a small opening rectangle (Okada 1992 at the surface). */
    @Test
    void pointTensileIsASmallOpeningRectangle() {
        double depth = 1000;
        for (double dip : new double[] {Math.toRadians(90), Math.toRadians(60), Math.toRadians(30), 0}) {
            double[] n = {0, -Math.sin(dip), Math.cos(dip)};
            for (double[] at : new double[][] {{600, 300}, {-800, 1200}, {1500, -400}, {-300, -900}, {50, 2000}, {0, 0}}) {
                double[] point = new double[3], rect = tensile(at[0], at[1], depth, n);
                Okada85.pointTensile(at[0], at[1], depth, dip, 1, NU, point);
                double scale = 1 / (2 * Math.PI * depth * depth);
                for (int i = 0; i < 3; i++) assertEquals(rect[i], point[i], 1e-4 * scale, "dip " + Math.toDegrees(dip) + " component " + i);
            }
        }
    }

    /** Over a vertical crack the ground sinks; over a horizontal one it rises 3 ΔV / (2π d²), twice Mogi's at ν = 0.25. */
    @Test
    void aVerticalCrackLetsTheGroundOverItSink() {
        double depth = 1000;
        double[] u = new double[3];
        Okada85.pointTensile(0, 0, depth, Math.PI / 2, 1, NU, u);
        assertEquals(-(1 - 2 * NU) / (4 * Math.PI * depth * depth), u[2], 1e-12 / (depth * depth));
        double[] flank = new double[3];
        Okada85.pointTensile(0, 1500, depth, Math.PI / 2, 1, NU, flank);
        org.junit.jupiter.api.Assertions.assertTrue(flank[2] > 0, "the flanks rise");
        Okada85.pointTensile(0, 0, depth, 0, 1, NU, u);
        assertEquals(3 / (2 * Math.PI * depth * depth), u[2], 1e-12 / (depth * depth));
        assertEquals(2 * (1 - NU) / (Math.PI * depth * depth), u[2], 1e-12 / (depth * depth));
    }

    /** Surface displacement of a 1 m² tensile rectangle opening 1 m with unit normal m, centred at a depth. */
    static double[] tensile(double x, double y, double depth, double[] m) {
        double mx = m[0], my = m[1], mz = m[2];
        if (mz < 0) {
            mx = -mx;
            my = -my;
            mz = -mz;
        }
        double h = Math.hypot(mx, my), dip = Math.acos(Math.min(1, mz));
        // the plane dips towards −y of its own frame: y of the frame is −(horizontal normal); strike = y turned clockwise
        double ye = h > 1e-12 ? -mx / h : 0, yn = h > 1e-12 ? -my / h : 1;
        double se = yn, sn = -ye;
        double lx = x * se + y * sn, ly = x * ye + y * yn;
        double[] u = new double[3], g = new double[9];
        Okada92.tensile(lx, ly, 0, depth, dip, -0.5, 0.5, -0.5, 0.5, 1, ALPHA, u, g);
        return new double[] {u[0] * se + u[1] * ye, u[0] * sn + u[1] * yn, u[2]};
    }
}
