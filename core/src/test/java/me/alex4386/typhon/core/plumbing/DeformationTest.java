package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.stress.Okada85;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeformationTest {
    private static final double NU = 0.25, DEPTH = 3000, DV = 1e7, SCALE = 10;

    /** Mogi (1958): uz = (1 − ν) ΔV d / (π (d² + r²)^(3/2)), ur = the same with r for d. */
    @Test
    void aPointSourceGivesTheMogiField() {
        Deformation d = new Deformation(null);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        double[] u = new double[3];
        d.vector(8, 8, u);
        double peak = (1 - NU) * DV / (Math.PI * DEPTH * DEPTH);
        assertEquals(peak, u[2], peak * 1e-5);
        assertEquals(0, u[0], peak * 1e-6);
        assertEquals(0, u[1], peak * 1e-6);
        assertEquals(peak, d.upM(3, 12), peak * 1e-5, "one value per column of 16 blocks");

        // 20 cells east: r = 3200 m
        d.vector(8 + 320, 8, u);
        double r = 3200, q = Math.pow(DEPTH * DEPTH + r * r, 1.5), c = (1 - NU) * DV / Math.PI;
        assertEquals(c * DEPTH / q, u[2], peak * 1e-5);
        assertEquals(c * r / q, u[0], peak * 1e-5);
        assertEquals(0, u[1], peak * 1e-6);
        // north is −z
        d.vector(8, 8 + 320, u);
        assertEquals(-c * r / q, u[1], peak * 1e-5);

        // the uplift at the source's depth away is 2^(-3/2) of the peak
        Deformation e = new Deformation(null);
        e.mogi(8, 8, 3200, DV, NU, SCALE);
        assertEquals(Math.pow(2, -1.5), e.upM(8 + 320, 8) / e.upM(8, 8), 1e-5);
    }

    @Test
    void sourcesAddAndAWithdrawalUndoesAnInflation() {
        Deformation d = new Deformation(null);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        d.mogi(8, 8, DEPTH, DV, NU, SCALE);
        double twice = d.upM(8, 8);
        assertEquals(2 * (1 - NU) * DV / (Math.PI * DEPTH * DEPTH), twice, twice * 1e-5);
        d.mogi(8, 8, DEPTH, -2 * DV, NU, SCALE);
        assertEquals(0, d.upM(8, 8), twice * 1e-6);
        assertEquals(0, d.upM(200, -90), twice * 1e-6);
    }

    /** An opening dike pushes its walls apart, lifts the ground beside it and drops it over its top. */
    @Test
    void aDikeSpreadsItsFlanksAndSinksItsCrest() {
        Deformation d = new Deformation(null);
        // strike along x, 4 km long, from 500 m to 4 km down, 2 m open
        d.dike(8, 8, 0, 4000, 500, 4000, 2, NU, SCALE);
        double[] north = new double[3], south = new double[3], over = new double[3];
        d.vector(8, 8 - 160, north);
        d.vector(8, 8 + 160, south);
        d.vector(8, 8, over);
        assertTrue(north[1] > 0 && south[1] < 0, "the flanks move apart");
        assertEquals(north[1], -south[1], Math.abs(north[1]) * 1e-4);
        assertEquals(north[2], south[2], Math.abs(north[2]) * 1e-4);
        assertTrue(north[2] > over[2], "a trough over the dike between two flanks that rose");
        assertTrue(Math.abs(north[0]) < 1e-6 * Math.abs(north[1]), "no motion along the strike at its middle");
        // far beyond its ends there is nothing
        d.vector(8 + 16 * 400, 8 - 160, north);
        assertEquals(0, north[1], 1e-9);
    }
    /**
     * A dike is Okada's (1985) opening rectangle at the surface, the one {@code StressField} takes for
     * it. The s8 check case (2 m open from 0.5 to 4 km down, 200 km long, 320 m away) moves the ground
     * about 0.07 m sideways; the 2D shortcut before it gave 0.31 m.
     */
    @Test
    void aDikeIsTheOpeningRectangle() {
        Deformation d = new Deformation(null);
        double strike = 0.6;
        d.dike(8, 8, strike, 4000, 500, 4000, 2, NU, SCALE);
        double se = Math.cos(strike), sn = -Math.sin(strike);
        double[] got = new double[3], want = new double[3];
        for (int[] cell : new int[][] {{0, 0}, {0, -2}, {3, 5}, {-7, 2}, {12, -9}, {-20, -20}}) {
            int x = cell[0] * 16 + 8, z = cell[1] * 16 + 8;
            d.vector(x, z, got);
            double e = (x - 8) * SCALE, n = -(z - 8) * SCALE;
            Okada85.rectangle(e * se + n * sn, -e * sn + n * se, 4000, Math.PI / 2, -2000, 2000, 0, 3500, 0, 0, 2, NU, want);
            double east = want[0] * se - want[1] * sn, north = want[0] * sn + want[1] * se;
            assertEquals(east, got[0], 1e-6, "east at cell " + cell[0] + ", " + cell[1]);
            assertEquals(north, got[1], 1e-6, "north at cell " + cell[0] + ", " + cell[1]);
            assertEquals(want[2], got[2], 1e-6, "up at cell " + cell[0] + ", " + cell[1]);
        }

        Deformation s8 = new Deformation(null);
        s8.dike(8, 8, 0, 200_000, 500, 4000, 2, NU, SCALE);
        double[] u = new double[3];
        s8.vector(8, 8 - 32, u);
        double horizontal = Math.hypot(u[0], u[1]);
        assertTrue(horizontal > 0.06 && horizontal < 0.08, "about 0.07 m sideways, not 0.31: " + horizontal);
    }

    /**
     * A sill is the opening square of its area that {@code StressField.sill} takes. Small for its depth
     * it lifts the ground nearly as the point crack does, about twice what Mogi gives for its volume.
     */
    @Test
    void aSillIsTheSquareOfItsArea() {
        double radius = 1500, depth = 1200, side = radius * Math.sqrt(Math.PI);
        Deformation d = new Deformation(null);
        d.sill(8, 8, depth, radius, DV, NU, SCALE);
        double[] got = new double[3], want = new double[3];
        for (int[] cell : new int[][] {{0, 0}, {4, 0}, {0, -6}, {9, 11}, {-15, 3}}) {
            int x = cell[0] * 16 + 8, z = cell[1] * 16 + 8;
            d.vector(x, z, got);
            Okada85.rectangle((x - 8) * SCALE, -(z - 8) * SCALE, depth, 0, -side / 2, side / 2, -side / 2, side / 2, 0, 0, DV / (side * side), NU,
                    want);
            for (int i = 0; i < 3; i++) assertEquals(want[i], got[i], 1e-9 + 1e-6 * Math.abs(want[i]), "cell " + cell[0] + ", " + cell[1]);
        }
        Deformation small = new Deformation(null), mogi = new Deformation(null);
        small.sill(8, 8, depth, 200, DV, NU, SCALE);
        mogi.mogi(8, 8, depth, DV, NU, SCALE);
        double ratio = small.upM(8, 8) / mogi.upM(8, 8);
        assertTrue(ratio > 1.9 && ratio < 2, "a flat crack lifts nearly twice what a sphere of the same volume does: " + ratio);
    }

    /**
     * A failure near the surface is its patch as a rectangle, cut at the surface: a normal fault that
     * breaks it leaves a step across its trace. A deep one is the point source of the same potency.
     */
    @Test
    void aShallowFailureIsARectangleAndADeepOneAPoint() {
        double radius = 400, side = radius * Math.sqrt(Math.PI), dip = Math.toRadians(60), rake = -Math.PI / 2, slip = 3;
        Deformation shallow = new Deformation(null);
        shallow.shear(8, 8, 200, 0, dip, rake, slip, radius, NU, SCALE);
        double[] got = new double[3], want = new double[3];
        double top = 200 / Math.sin(dip);
        for (int[] cell : new int[][] {{0, -1}, {0, 1}, {3, -2}, {-2, 4}}) {
            int x = cell[0] * 16 + 8, z = cell[1] * 16 + 8;
            shallow.vector(x, z, got);
            Okada85.rectangle((x - 8) * SCALE, -(z - 8) * SCALE, 200, dip, -side / 2, side / 2, -side / 2, top, 0, slip * Math.sin(rake), 0, NU,
                    want);
            assertEquals(want[2], got[2], 1e-6, "up at cell " + cell[0] + ", " + cell[1]);
        }
        // the trace runs along x where the plane meets the surface, north of the centre (y = d cos δ / sin δ); a normal fault drops its hanging wall (south)
        // the trace is 115 m north of the centre (y = d cos δ / sin δ), between the cells at z −8 and 8; the hanging wall (south) drops
        double[] up = new double[8];
        for (int c = -4; c <= 3; c++) up[c + 4] = shallow.upM(8, 8 + 16 * c);
        double jump = up[3] - up[4], vertical = slip * Math.sin(dip), sameSide = 0;
        for (int i = 0; i + 1 < up.length; i++) if (i != 3) sameSide = Math.max(sameSide, Math.abs(up[i + 1] - up[i]));
        assertTrue(jump > 0.7 * vertical, "a step of most of the vertical slip across the trace: " + jump + " of " + vertical);
        assertTrue(jump > 3 * sameSide, "sharper than anywhere off the trace: " + jump + " against " + sameSide);

        Deformation deep = new Deformation(null);
        double depth = 4000;
        deep.shear(8, 8, depth, 0, dip, rake, slip, radius, NU, SCALE);
        deep.vector(8 + 16 * 5, 8 - 16 * 3, got);
        Okada85.pointShear(80 * SCALE, 48 * SCALE, depth, dip, rake, slip * Math.PI * radius * radius, NU, want);
        assertEquals(want[2], got[2], 1e-9);
    }

    /** Applying a source allocates nothing per cell it reaches: the work is in reused arrays. */
    @Test
    void aSourceAllocatesNothingPerCell() {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.jupiter.api.Assumptions.assumeTrue(bean instanceof com.sun.management.ThreadMXBean t && t.isThreadAllocatedMemorySupported());
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) bean;
        threads.setThreadAllocatedMemoryEnabled(true);
        Deformation d = new Deformation(null);
        long id = Thread.currentThread().getId();
        // the first time makes the patches; the same sources again only add to them
        for (int round = 0; round < 3; round++) {
            long before = d.cellsTouched, bytes = threads.getThreadAllocatedBytes(id);
            for (int i = 0; i < 20; i++) {
                d.dike(8, 8, 0.3, 6000, 300, 6000, 1, NU, SCALE);
                d.sill(8, 8, 2000, 1500, DV, NU, SCALE);
                d.shear(8, 8, 150, 0.2, 1.1, -1.4, 2, 300, NU, SCALE);
            }
            long cells = d.cellsTouched - before, allocated = threads.getThreadAllocatedBytes(id) - bytes;
            if (round == 2) {
                assertTrue(cells > 100_000, "the sources reached many cells: " + cells);
                // an object is at least 16 bytes: less than a byte per cell is a few small objects per source, none per cell
                assertTrue(allocated < cells, "allocated " + allocated + " bytes for " + cells + " cells");
            }
        }
    }
}
