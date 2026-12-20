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

    /**
     * The surface form of the opening rectangle is Okada (1992) at z = 0 (its u^B term alone): for
     * dips steep, shallow, flat, overturned and with sin δ &lt; 0, a sheet that reaches the surface
     * included, at points on the extensions of its edges too.
     */
    @Test
    void theOpeningRectangleIsOkada92AtTheSurface() {
        double l1 = -1500, l2 = 2500, w1 = -500, w2 = 1000, c = 3000;
        double[] dips = {90, 60, 30, 0, 120, -90, -45, 89.99999999};
        double[] out = new double[3], u = new double[3], g = new double[9];
        for (double deg : dips) {
            double dip = Math.toRadians(deg), sd = Math.sin(dip), cd = Math.cos(dip);
            // a sheet whose top edge (or, with sin δ < 0, its w1 edge) is at the surface
            double[] depths = {c, sd > 0 ? w2 * sd : sd < 0 ? w1 * sd : c};
            for (double depth : depths) {
                double qZeroY = Math.abs(sd) > 1e-9 ? depth * cd / sd : 0;
                double[][] points = {{600, 300}, {-800, 1200}, {1500, -400}, {-3000, -900}, {50, 4000}, {0, 0}, {l1, 700},
                        {l2, -2200}, {900, qZeroY + 1700}, {4000, 0.5}};
                double scale = 0;
                double[][] got = new double[points.length][3], want = new double[points.length][3];
                for (int i = 0; i < points.length; i++) {
                    Okada85.rectangle(points[i][0], points[i][1], depth, dip, l1, l2, w1, w2, 0, 0, 1.5, NU, out);
                    Okada92.tensile(points[i][0], points[i][1], 0, depth, dip, l1, l2, w1, w2, 1.5, ALPHA, u, g);
                    for (int k = 0; k < 3; k++) {
                        got[i][k] = out[k];
                        want[i][k] = u[k];
                        scale = Math.max(scale, Math.abs(u[k]));
                    }
                }
                for (int i = 0; i < points.length; i++)
                    for (int k = 0; k < 3; k++)
                        assertEquals(want[i][k], got[i][k], 1e-9 * scale,
                                "dip " + deg + " depth " + depth + " at " + points[i][0] + ", " + points[i][1] + " component " + k);
            }
        }
    }

    /** The shear rectangle is the sum of point shear sources over it (eq. 21), far from its edges. */
    @Test
    void theShearRectangleIsTheSumOfItsPoints() {
        double length = 1000, width = 800, c = 3000;
        int n = 200;
        double h = length / n, k = width / n;
        double[] out = new double[3], point = new double[3];
        double[][] at = {{2500, 1800}, {-3000, -2000}, {500, 4500}, {-4000, 3000}};
        for (double deg : new double[] {90, 45, 20}) {
            double dip = Math.toRadians(deg), sd = Math.sin(dip), cd = Math.cos(dip);
            for (double rakeDeg : new double[] {0, 90, -90, 30}) {
                double rake = Math.toRadians(rakeDeg), slip = 2;
                for (double[] p : at) {
                    double sx = 0, sy = 0, sz = 0;
                    for (int i = 0; i < n; i++) {
                        double xi = -length / 2 + (i + 0.5) * h;
                        for (int j = 0; j < n; j++) {
                            double et = (j + 0.5) * k;
                            Okada85.pointShear(p[0] - xi, p[1] - et * cd, c - et * sd, dip, rake, slip * h * k, NU, point);
                            sx += point[0];
                            sy += point[1];
                            sz += point[2];
                        }
                    }
                    Okada85.rectangle(p[0], p[1], c, dip, -length / 2, length / 2, 0, width, slip * Math.cos(rake), slip * Math.sin(rake), 0,
                            NU, out);
                    double scale = Math.max(Math.abs(sx), Math.max(Math.abs(sy), Math.abs(sz)));
                    String what = "dip " + deg + " rake " + rakeDeg + " at " + p[0] + ", " + p[1];
                    assertEquals(sx, out[0], 1e-5 * scale, what + " x");
                    assertEquals(sy, out[1], 1e-5 * scale, what + " y");
                    assertEquals(sz, out[2], 1e-5 * scale, what + " z");
                }
            }
        }
    }

    /**
     * On the lines where q = 0, ξ = 0 or R + η = 0 at a corner (p. 1148) the field stays finite and
     * goes on smoothly: the rules there pick the limits of the integral, not a jump.
     */
    @Test
    void theRectangleHasNoSingularityOnTheExtensionsOfItsEdges() {
        double l1 = -600, l2 = 900, w1 = 0, w2 = 700, c = 2000, eps = 1e-6;
        double[] at = new double[3], near = new double[3];
        for (double deg : new double[] {90, 50, -90, -40}) {
            double dip = Math.toRadians(deg), sd = Math.sin(dip), cd = Math.cos(dip);
            double depth = c;
            double qZeroY = Math.abs(cd) > 1e-9 ? depth * cd / sd : 0;
            double[][] points = {{l1, qZeroY}, {l2, qZeroY}, {l1, 300}, {200, qZeroY}, {l2, -1500}};
            for (double[] u : new double[][] {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}) {
                for (double[] p : points) {
                    Okada85.rectangle(p[0], p[1], depth, dip, l1, l2, w1, w2, u[0], u[1], u[2], NU, at);
                    for (double[] d : new double[][] {{eps, 0}, {-eps, 0}, {0, eps}, {0, -eps}}) {
                        Okada85.rectangle(p[0] + d[0], p[1] + d[1], depth, dip, l1, l2, w1, w2, u[0], u[1], u[2], NU, near);
                        for (int i = 0; i < 3; i++) {
                            String what = "dip " + deg + " source " + java.util.Arrays.toString(u) + " at " + p[0] + ", " + p[1] + " component " + i;
                            org.junit.jupiter.api.Assertions.assertTrue(Double.isFinite(at[i]), what);
                            assertEquals(at[i], near[i], 1e-6, what);
                        }
                    }
                }
            }
        }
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
