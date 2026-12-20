package me.alex4386.typhon.core.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Conduit wall collapse (Aravena et al. 2018 and their supplement's Tables S7 and S8). */
class WallStabilityTest {
    static final ConduitConfig C = new ConduitConfig();
    static final double MPA = 1e6;

    /**
     * How far past the Mogi–Coulomb envelope the wall's stresses are at a magma pressure P (Pa; positive: it fails): √J2 −
     * (a′ + b′ (σ1 + σ3 − 2 P0)) / √3, with Kirsch's σθ = A − P, σr = P, σz = B, sorted. Its zero is the collapse pressure, so this
     * checks Table S7's three closed forms against the criterion they solve.
     */
    static double excess(double p, double sv, double sH, double sh, double p0, double c, double phi, double nu) {
        double a = 3 * sH - sh, b = sv + 2 * nu * (sH - sh);
        double[] s = {a - p, b, p};
        java.util.Arrays.sort(s);
        double s1 = s[2], s2 = s[1], s3 = s[0];
        double j2 = ((s1 - s2) * (s1 - s2) + (s2 - s3) * (s2 - s3) + (s3 - s1) * (s3 - s1)) / 6;
        return Math.sqrt(j2) - (2 * c * Math.cos(phi) + Math.sin(phi) * (s1 + s3 - 2 * p0)) / Math.sqrt(3);
    }

    /** Which of Table S7's cases holds at P: 1 σz ≥ σθ ≥ σr, 2 σθ ≥ σz ≥ σr, 3 σθ ≥ σr ≥ σz. */
    static int order(double p, double sv, double sH, double sh, double nu) {
        double a = 3 * sH - sh, b = sv + 2 * nu * (sH - sh), t = a - p;
        if (b >= t && t >= p) return 1;
        if (t >= b && b >= p) return 2;
        if (t >= p && p >= b) return 3;
        return 0;
    }

    @Test
    void theCollapsePressureIsWhereTheWallMeetsTheMogiCoulombEnvelopeInEachOrderOfTheStresses() {
        boolean[] seen = new boolean[4];
        double nu = 0.25, c = 5 * MPA;
        for (double sv : new double[] {10, 26, 52, 78, 100, 130}) {
            for (double ratio : new double[] {0.3, 0.5, 0.69, 1, 1.5, 2.5, 4, 6}) {
                for (double differential : new double[] {0, 0.2}) {
                    for (double phi : new double[] {Math.toRadians(25), Math.toRadians(38), Math.toRadians(50)}) {
                        for (double poreShare : new double[] {0, 0.4}) {
                            double v = sv * MPA, sh = ratio * v, sH = sh * (1 + differential), p0 = poreShare * v;
                            double pc = WallStability.collapsePa(v, sH, sh, p0, c, phi, nu);
                            if (!(pc == pc)) continue;
                            int k = order(pc, v, sH, sh, nu);
                            assertTrue(k > 0, "an order of the stresses holds at P_collapse");
                            seen[k] = true;
                            String at = "σv " + sv + " MPa, σh/σv " + ratio + ", φ " + Math.toDegrees(phi) + ", P0 " + p0;
                            assertEquals(0, excess(pc, v, sH, sh, p0, c, phi, nu), 1e-9 * v, "on the envelope: " + at);
                            double dp = 1e-4 * v;
                            assertTrue(excess(pc - dp, v, sH, sh, p0, c, phi, nu) > 0, "a lower pressure fails: " + at);
                            assertTrue(excess(pc + dp, v, sH, sh, p0, c, phi, nu) < 0, "a higher one holds: " + at);
                        }
                    }
                }
            }
        }
        assertTrue(seen[1] && seen[2] && seen[3], "all three cases are met: " + seen[1] + " " + seen[2] + " " + seen[3]);
    }

    /**
     * Aravena et al.'s Fig. 1, with their Table S8 wall (c 5 MPa, φ 38°, σv 26 kPa/m, σh = σH 18 kPa/m): the least pressure that
     * holds the wall is about 0 at 1 km, about 10 MPa at 2 km and about 16 MPa at 3 km (read off the figure). A dry wall
     * matches it; the table gives no pore pressure. Pore pressure helps the wall fail (their Furnas discussion).
     */
    @Test
    void aravenasWallNeedsWhatTheirFigureOneShows() {
        double air = C.atmosphericPressurePa;
        WallStability.Wall dry = WallStability.gradients(air, 26e3, 18e3, 0, 5 * MPA, Math.toRadians(38), 0.25);
        WallStability.Wall wet = WallStability.gradients(air, 26e3, 18e3, 1000 * Magma.GRAVITY, 5 * MPA, Math.toRadians(38), 0.25);
        double at1 = WallStability.collapsePa(dry, 1000), at2 = WallStability.collapsePa(dry, 2000), at3 = WallStability.collapsePa(dry, 3000);
        assertTrue(Math.abs(at1) < 2 * MPA, "about nothing at 1 km: " + at1);
        assertTrue(at2 > 6 * MPA && at2 < 11 * MPA, "about 10 MPa at 2 km: " + at2);
        assertTrue(at3 > 12 * MPA && at3 < 18 * MPA, "about 16 MPa at 3 km: " + at3);
        assertTrue(at3 > at2 && at2 > at1, "it grows with depth");
        for (double d = 500; d <= 5000; d += 500)
            assertTrue(WallStability.collapsePa(wet, d) > WallStability.collapsePa(dry, d), "pore pressure weakens the wall at " + d + " m");
    }

    /**
     * The index is max(P_collapse − P) and the band is where it is positive: over a standing column's level the hole is open at
     * the vent's pressure, so a wall that needs more there collapses down to the level and holds below it, where the magma's
     * weight presses on it.
     */
    @Test
    void anOpenHoleOverTheMagmasLevelCollapsesWhereTheWallNeedsMoreThanTheAir() {
        double air = C.atmosphericPressurePa, length = 3000, rho = 2500, level = 2000;
        double feed = ConduitPressure.standingFeedPa(air, length, rho, null, level);
        ConduitPressure p = ConduitPressure.standing(air, feed, length, rho, null);
        assertEquals(level, p.levelM(), 1e-6);
        WallStability.Wall dry = WallStability.gradients(air, 26e3, 18e3, 0, 5 * MPA, Math.toRadians(38), 0.25);
        double[] band = new double[3];
        double index = WallStability.index(p, length, dry, band);
        double worst = WallStability.collapsePa(dry, level) - air;
        assertTrue(index > 0, "it collapses");
        assertEquals(worst, index, 0.02 * worst, "worst at the level, where the hole is deepest");
        double step = length / WallStability.SAMPLES;
        double starts = 0, ends = 0;
        for (double d = 0; d < level; d += 1) if (WallStability.collapsePa(dry, d) <= air) starts = d;
        for (double d = level; d <= length; d += 1) if (WallStability.collapsePa(dry, d) > p.pressurePa(d)) ends = d;
        assertTrue(ends > level, "the magma's weight takes a while under the level to hold the wall: " + ends);
        assertEquals(starts, band[0], step, "it starts where the wall first needs more than the air");
        assertEquals(ends, band[1], step, "and ends where the magma's weight holds it");
        assertEquals(band[1] - band[0], band[2], 1.5 * step, "its length");

        // the magma standing at the vent holds the wall all the way down
        ConduitPressure full = ConduitPressure.standing(air, ConduitPressure.standingFeedPa(air, length, rho, null, 0), length, rho, null);
        assertTrue(WallStability.index(full, length, dry, band) <= 0);
        assertEquals(0, band[2]);
        assertTrue(band[0] != band[0] && band[1] != band[1], "no band");
    }

    /** A conduit whose wall holds is its own critical radius: nothing is searched. */
    @Test
    void aStableConduitKeepsItsRadius() {
        double length = 5000, crust = 26e3 / Magma.GRAVITY;
        Magma dacite = new Magma(65, 850, 5.5, 0);
        double over = 125 * MPA - C.atmosphericPressurePa - crust * Magma.GRAVITY * length;
        WallStability.Wall dry = WallStability.gradients(C.atmosphericPressurePa, 26e3, 18e3, 0, 5 * MPA, Math.toRadians(38), 0.25);
        ConduitInput in = new ConduitInput(length, 20, crust, C);
        assertTrue(WallStability.index(Conduit.pressure(in, dacite, over, VentEnvironment.DRY), length, dry, null) < 0);
        assertEquals(20, WallStability.criticalRadiusM(in, dacite, over, VentEnvironment.DRY, dry));
    }
}
