package me.alex4386.typhon.core.products.flank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** One spherical trial surface by 3D Bishop (products plan P22a), against Scoops3D's verification cases (TM 14-A1 ch. 6). */
class Bishop3DTest {
    /**
     * A plane slope of the given gradient falling towards azimuth {@code fallDeg}, on a square grid of {@code n}
     * cells of {@code cell} centred on the origin.
     */
    static FlankColumns plane(int n, double cell, double gradient, double fallDeg) {
        double half = n * cell / 2, cos = Math.cos(Math.toRadians(fallDeg)), sin = Math.sin(Math.toRadians(fallDeg));
        FlankColumns g = new FlankColumns(n, n, cell, -half, -half);
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double x = -half + (i + 0.5) * cell, y = -half + (j + 0.5) * cell;
                g.ground[i + j * n] = -gradient * (x * cos + y * sin);
            }
        }
        g.cornersFromGround();
        return g;
    }

    /**
     * Gens et al. (1988) and Hungr et al. (1989), Scoops3D sec. 6.1: a sphere of radius 1 whose centre is 0.5 from a 2:1
     * (26.6°) slope, c 0.1, γ 1, φ 0. F = 1.402; the cap's volume is 0.654.
     */
    static TrialSurface gens(double fallDeg, double cell) {
        FlankColumns g = plane((int) Math.round(2.4 / cell), cell, 0.5, fallDeg);
        g.fill(0.1, 0, 1);
        TrialSurface s = new TrialSurface().sphere(0, 0, 0.5 * Math.sqrt(1.25), 1);
        new Bishop3D().solve(g, s);
        return s;
    }

    @Test
    void gensSphereMatchesTheAnalyticSolution() {
        TrialSurface s = gens(0, 0.01);
        assertTrue(s.converged);
        assertEquals(1.402, s.f, 1.402 * 0.01, "F");
        assertEquals(1.402, s.fOrdinary, 1.402 * 0.01, "Ordinary F (φ 0: the same)");
        double cap = Math.PI * 0.25 * (3 - 0.5) / 3;
        assertEquals(0.654, cap, 5e-4);
        assertEquals(cap, s.volume, cap * 0.01, "volume");
        assertEquals(0, s.slipDirection, 1e-9, "slips down the slope");
        assertTrue(s.partialColumns > 0);
    }

    /** With partial columns a mass of a few hundred columns is already close (Scoops3D sec. 6.6). */
    @Test
    void partialColumnsKeepACoarseGridClose() {
        TrialSurface s = gens(0, 0.08);
        assertTrue(s.columns < 500, "columns " + s.columns);
        assertEquals(1.402, s.f, 1.402 * 0.02, "F on " + s.columns + " columns");
        assertEquals(0.654, s.volume, 0.654 * 0.03, "volume");
    }

    /** Scoops3D sec. 6.7: slip not along the grid gives the same F. */
    @Test
    void aRotatedSlopeGivesTheSameF() {
        TrialSurface along = gens(0, 0.01), turned = gens(30, 0.01);
        assertEquals(along.f, turned.f, along.f * 0.01);
        assertEquals(along.volume, turned.volume, along.volume * 0.01);
        assertEquals(Math.toRadians(30), turned.slipDirection, Math.toRadians(0.5));
    }

    /** A 30° slope of c 20 kPa, φ 30°, γ 20 kN/m³ on 1 m columns. */
    static FlankColumns slope30() {
        FlankColumns g = plane(200, 1, Math.tan(Math.toRadians(30)), 0);
        g.fill(20e3, Math.toRadians(30), 20e3);
        return g;
    }

    @Test
    void ordinaryIsNoHigherThanBishop() {
        FlankColumns g = slope30();
        Bishop3D b = new Bishop3D();
        int checked = 0;
        for (double r = 30; r <= 60; r += 10) {
            for (double h = 0.4 * r; h <= 0.8 * r; h += 0.2 * r) {
                TrialSurface s = new TrialSurface().sphere(-5, 0, h, r);
                b.solve(g, s);
                assertTrue(s.converged, "r " + r + " h " + h);
                assertTrue(s.fOrdinary <= s.f, "Ordinary " + s.fOrdinary + " vs Bishop " + s.f + " (r " + r + ", h " + h + ")");
                checked++;
            }
        }
        assertEquals(12, checked);
    }

    @Test
    void aRaisedWaterTableLowersF() {
        FlankColumns g = slope30();
        Bishop3D b = new Bishop3D();
        TrialSurface dry = new TrialSurface().sphere(-5, 0, 20, 40);
        b.solve(g, dry);
        for (int c = 0; c < g.ground.length; c++) g.piezometric[c] = g.ground[c] - 10;
        TrialSurface deep = new TrialSurface().sphere(-5, 0, 20, 40);
        b.solve(g, deep);
        for (int c = 0; c < g.ground.length; c++) g.piezometric[c] = g.ground[c] - 2;
        TrialSurface high = new TrialSurface().sphere(-5, 0, 20, 40);
        b.solve(g, high);
        assertTrue(dry.converged && deep.converged && high.converged);
        assertTrue(deep.f < dry.f, "water at 10 m: " + deep.f + " vs dry " + dry.f);
        assertTrue(high.f < deep.f, "water at 2 m: " + high.f + " vs 10 m " + deep.f);
        assertEquals(dry.volume, high.volume, 1e-9, "the same mass");
    }

    /** Scoops3D sec. 2.5: pore pressure above the weight takes friction to zero, never below. */
    @Test
    void highPorePressureClipsFrictionAtZero() {
        FlankColumns g = slope30();
        Bishop3D b = new Bishop3D();
        java.util.Arrays.fill(g.cohesion, 0);
        java.util.Arrays.fill(g.extraPore, 1e12);
        TrialSurface s = new TrialSurface().sphere(-5, 0, 20, 40);
        b.solve(g, s);
        assertTrue(s.converged);
        assertEquals(0, s.f, 0, "no cohesion and no friction left");
        assertEquals(0, s.fOrdinary, 0);

        java.util.Arrays.fill(g.cohesion, 20e3);
        b.solve(g, s);
        double f12 = s.f;
        java.util.Arrays.fill(g.extraPore, 1e13);
        b.solve(g, s);
        assertTrue(f12 > 0, "cohesion still holds: " + f12);
        assertEquals(f12, s.f, 0, "friction is already zero; more pressure changes nothing");
    }

    /** No driving moment: Scoops3D's marker F of 100. */
    @Test
    void flatGroundReadsTheCap() {
        FlankColumns g = plane(100, 1, 0, 0);
        g.fill(20e3, Math.toRadians(30), 20e3);
        TrialSurface s = new TrialSurface().sphere(0, 0, 10, 20);
        new Bishop3D().solve(g, s);
        assertEquals(TrialSurface.F_MAX, s.f, 1e-9);
    }

    @Test
    void sideDirectionsNeverRaiseF() {
        FlankColumns g = slope30();
        for (int c = 0; c < g.ground.length; c++) if (g.ground[c] > 5) g.cohesion[c] = 5e3; // weaker upslope
        Bishop3D b = new Bishop3D();
        TrialSurface one = new TrialSurface().sphere(0, 5, 20, 40), many = new TrialSurface().sphere(0, 5, 20, 40);
        many.sideDirections = 3;
        b.solve(g, one);
        b.solve(g, many);
        assertTrue(many.f <= one.f);
    }

    /** A solve allocates nothing once the scratch arrays have grown. */
    @Test
    void aSolveAllocatesNothing() {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        org.junit.jupiter.api.Assumptions.assumeTrue(bean instanceof com.sun.management.ThreadMXBean t && t.isThreadAllocatedMemorySupported());
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) bean;
        threads.setThreadAllocatedMemoryEnabled(true);
        FlankColumns g = slope30();
        Bishop3D b = new Bishop3D();
        TrialSurface s = new TrialSurface().sphere(-5, 0, 20, 40);
        s.sideDirections = 2;
        long id = Thread.currentThread().getId();
        for (int round = 0; round < 3; round++) {
            long bytes = threads.getThreadAllocatedBytes(id);
            for (int k = 0; k < 200; k++) {
                s.sphere(-5 + (k % 7), (k % 5) - 2, 20, 35 + (k % 3));
                b.solve(g, s);
            }
            long allocated = threads.getThreadAllocatedBytes(id) - bytes;
            if (round == 2) assertTrue(allocated < 1024, "allocated " + allocated + " bytes in 200 solves");
        }
    }
}
