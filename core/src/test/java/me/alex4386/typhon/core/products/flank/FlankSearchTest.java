package me.alex4386.typhon.core.products.flank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The coarse-to-fine search (products plan P22b) against Scoops3D's dry cones (TM 14-A1 sec. 6.2.2, table 6.6, read):
 * Baker &amp; Leshchinsky's (1987) 3D chart solutions for a 1000 m cone of γ 20 kN/m³, φ 30°, c 1444 kPa (λ 0.125).
 */
class FlankSearchTest {
    static final double H = 1000, GAMMA = 20e3, PHI = Math.toRadians(30), COHESION = 1444e3;

    /** A cone of height H and the given slope on flat ground at 0, centred on the origin, with a 10-column buffer. */
    static FlankColumns cone(double slopeDeg, double cell) {
        double base = H / Math.tan(Math.toRadians(slopeDeg)), half = base + 10 * cell;
        int n = (int) Math.ceil(2 * half / cell);
        FlankColumns g = new FlankColumns(n, n, cell, -n * cell / 2, -n * cell / 2);
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double x = g.x0 + (i + 0.5) * cell, y = g.y0 + (j + 0.5) * cell;
                g.ground[i + j * n] = Math.max(0, H - Math.hypot(x, y) * Math.tan(Math.toRadians(slopeDeg)));
            }
        }
        g.fill(COHESION, PHI, GAMMA);
        g.cornersFromGround();
        return g;
    }

    static FlankSearch.Result search(double slopeDeg, double cell) {
        double base = H / Math.tan(Math.toRadians(slopeDeg));
        return new FlankSearch().search(cone(slopeDeg, cell), 0, 0, Math.PI * base * base);
    }

    /** Table 6.6, 30°, λ 0.125: chart F 2.329 (Scoops3D's Bishop 2.300). */
    @Test
    void thirtyDegreeConeMatchesTheChart() {
        FlankSearch.Result r = search(30, 40);
        assertNotNull(r.global);
        System.out.printf("30° cone: F %.4f (chart 2.329), V %.3e m³ (chart 5.12e8), %d columns of %.0f m, %d nodes, %d masses, %d levels, %.2f s%n",
                r.global.f(), r.global.volumeM3(), r.global.columns(), r.global.cellM(), r.nodes, r.masses, r.levels, r.nanos / 1e9);
        assertEquals(2.329, r.global.f(), 2.329 * 0.03);
    }

    /** Two runs on the same ground give the same maps, bit for bit: the search's order is fixed. */
    @Test
    void twoRunsGiveTheSameMaps() {
        FlankSearch.Result a = search(50, 40), b = search(50, 40);
        assertNotNull(a.global);
        assertTrue(a.sameAs(b));
        int valid = 0;
        for (float f : a.minF) if (!Float.isNaN(f)) valid++;
        assertTrue(valid > a.minF.length / 4, "columns with an F: " + valid + " of " + a.minF.length);
        for (FlankSearch.Critical[] flank : a.flanks) {
            assertTrue(flank.length > 0, "every flank of a cone has a surface");
            for (int k = 1; k < flank.length; k++) assertTrue(flank[k - 1].f() <= flank[k].f());
        }
    }

    /** Table 6.6, 50°, λ 0.125: chart F 1.564 (Scoops3D's Bishop 1.567). */
    @Test
    void fiftyDegreeConeMatchesTheChart() {
        FlankSearch.Result r = search(50, 20);
        assertNotNull(r.global);
        System.out.printf("50° cone: F %.4f (chart 1.564), V %.3e m³ (chart 1.45e8), %d columns of %.0f m, %d nodes, %d masses, %d levels, %.2f s%n",
                r.global.f(), r.global.volumeM3(), r.global.columns(), r.global.cellM(), r.nodes, r.masses, r.levels, r.nanos / 1e9);
        assertEquals(1.564, r.global.f(), 1.564 * 0.03);
    }
}
