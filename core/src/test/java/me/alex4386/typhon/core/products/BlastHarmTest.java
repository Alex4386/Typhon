package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.products.pdc.Glass;
import me.alex4386.typhon.core.products.pdc.Walls;
import org.junit.jupiter.api.Test;

/** What a blast does to bodies and windows (products plan P17d), at Glasstone &amp; Dolan's table values. */
class BlastHarmTest {
    /** The scaled range at which the incident overpressure is {@code pa}, by bisection. */
    static double zAt(double pa) {
        double lo = BlastWave.Z_MIN, hi = BlastWave.Z_MAX;
        for (int i = 0; i < 200; i++) {
            double mid = Math.sqrt(lo * hi);
            if (BlastWave.incidentPa(mid) > pa) lo = mid;
            else hi = mid;
        }
        return Math.sqrt(lo * hi);
    }

    @Test
    void overpressureKillsAtTable1238() {
        assertEquals(0, BlastHarm.direct(39.9 * BlastHarm.PSI));
        assertEquals(0, BlastHarm.direct(BlastHarm.LETHAL_PSI * BlastHarm.PSI));
        assertEquals(0.5, BlastHarm.direct(BlastHarm.HALF_PSI * BlastHarm.PSI), 1e-12);
        assertEquals(1, BlastHarm.direct(BlastHarm.ALL_PSI * BlastHarm.PSI), 1e-12);
        assertEquals(0.25, BlastHarm.direct(51 * BlastHarm.PSI), 1e-12);
    }

    @Test
    void impactKillsAtTable1249() {
        assertEquals(0, BlastHarm.impact(BlastHarm.SAFE_FT_S * BlastHarm.FT_PER_S));
        assertEquals(0, BlastHarm.impact(BlastHarm.IMPACT_LETHAL_FT_S * BlastHarm.FT_PER_S));
        assertEquals(0.5, BlastHarm.impact(16.5), 0.01);
        assertEquals(1, BlastHarm.impact(BlastHarm.IMPACT_ALL_FT_S * BlastHarm.FT_PER_S), 1e-12);
        assertEquals(0.75, BlastHarm.combined(0.5, 0.5), 1e-12);
    }

    @Test
    void theWindPushesAwayAndNeverFasterThanItself() {
        // a 2.4 kt blast (1e13 J) at Z 10: 15 kPa side-on, a push of a few m/s
        double w = BlastWave.tntKg(1e13);
        BlastWave.Wave at = BlastWave.at(10 * Math.cbrt(w), w);
        double push = BlastHarm.pushMPerS(at);
        double expected = 1.2 * 0.7 / 70 * at.impulsePaS() * at.dynamicPa() / at.incidentPa();
        assertEquals(expected, push, 1e-12);
        assertTrue(push > 1 && push < at.windMPerS(), "a few m/s, under the wind: " + push);
        // close in the wind caps it
        BlastWave.Wave near = BlastWave.at(0.3 * Math.cbrt(w), w);
        assertTrue(BlastHarm.pushMPerS(near) <= near.windMPerS());
        // the push grows toward the blast
        double last = 0;
        for (double z = 150; z > 1; z /= 1.2) {
            double p = BlastHarm.pushMPerS(BlastWave.at(z * Math.cbrt(w), w));
            assertTrue(p >= last, "push grows toward the blast at Z " + z);
            last = p;
        }
        // thrown against a wall it harms where in the open it does not
        BlastWave.Wave hard = BlastWave.at(3 * Math.cbrt(w), w);
        BlastHarm.Result open = BlastHarm.body(hard, false), wall = BlastHarm.body(hard, true);
        assertTrue(wall.harm() > open.harm(), "the wall is what kills: " + open + " " + wall);
    }

    @Test
    void aPaneFacingTheBlastBreaksAtTwoKilopascalsSideOnNotAtOne() {
        double w = 1000;
        BlastWave.Wave two = BlastWave.at(zAt(2000) * Math.cbrt(w), w), one = BlastWave.at(zAt(1000) * Math.cbrt(w), w);
        assertEquals(2000, two.incidentPa(), 1);
        assertEquals(4000, two.reflectedPa(), 100, "about twice the side-on");
        assertTrue(two.reflectedPa() > Glass.BREAK_PA);
        assertTrue(BlastHarm.breaks(Walls.PANE, two, true), "a facing pane breaks at 2 kPa side-on");
        assertFalse(BlastHarm.breaks(Walls.PANE, two, false), "one edge-on does not: 2 kPa < 2.5");
        assertFalse(BlastHarm.breaks(Walls.PANE, one, true), "nor a facing one at 1 kPa side-on");
        // Glasstone's 0.5-1 psi side-on for windows: a pane facing 1 psi breaks
        BlastWave.Wave psi = BlastWave.at(zAt(BlastHarm.PSI) * Math.cbrt(w), w);
        assertTrue(BlastHarm.breaks(Walls.GLASS, psi, true));
        // a tuff wall needs 11.5 kPa on its face
        BlastWave.Wave five = BlastWave.at(zAt(5000) * Math.cbrt(w), w), seven = BlastWave.at(zAt(7000) * Math.cbrt(w), w);
        assertFalse(BlastHarm.breaks(Walls.TUFF, five, true));
        assertTrue(BlastHarm.breaks(Walls.TUFF, seven, true));
    }
}
