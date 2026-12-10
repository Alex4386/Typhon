package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.water.CaveObserver;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SiteSurveyTest {
    /** A site's supply is a function of the world's seed and the column, with no generator behind it. */
    @Test
    void theSupplyOfASiteIsFixedByTheSeedAndTheColumn() {
        Magma a = SiteSurvey.supplyMagma(1234, 100, -700), b = SiteSurvey.supplyMagma(1234, 100, -700);
        assertEquals(a.silicaWt(), b.silicaWt());
        assertEquals(a.waterWt(), b.waterWt());
        assertEquals(SiteSurvey.supplyM3PerS(1234, 100, -700), SiteSurvey.supplyM3PerS(1234, 100, -700));
        assertNotEquals(a.silicaWt(), SiteSurvey.supplyMagma(1234, 101, -700).silicaWt());
        assertNotEquals(a.silicaWt(), SiteSurvey.supplyMagma(1235, 100, -700).silicaWt());
        double low = Double.MAX_VALUE, high = 0, least = 100, most = 0;
        for (int i = 0; i < 2000; i++) {
            Magma m = SiteSurvey.supplyMagma(99, i * 37, -i * 91);
            double q = SiteSurvey.supplyM3PerS(99, i * 37, -i * 91);
            assertTrue(m.silicaWt() >= 48 && m.silicaWt() <= 60, "basalt to andesite");
            assertTrue(m.waterWt() >= 0.3 && m.waterWt() <= 3 && m.co2Wt() >= 0.05 && m.sulfurWt() >= 0.05);
            assertEquals(PhaseModel.liquidusC(m.silicaWt(), m.waterWt()), m.temperatureC(), 1e-9, "at its liquidus");
            assertEquals(0, m.crystalFraction());
            assertTrue(q >= 0.01 && q <= 0.3);
            low = Math.min(low, q);
            high = Math.max(high, q);
            least = Math.min(least, m.silicaWt());
            most = Math.max(most, m.silicaWt());
        }
        // the whole range is used
        assertTrue(low < 0.012 && high > 0.25 && least < 49 && most > 59);
    }

    @Test
    void theBestCandidateIsTheBiggestHighestPocketFarFromOtherSites() {
        List<CaveObserver.LavaPocket> pockets = List.of(new CaveObserver.LavaPocket(10, -20, 10, 400),
                new CaveObserver.LavaPocket(300, -20, 300, 420), new CaveObserver.LavaPocket(5000, 30, 5000, 4000));
        SiteSurvey.Candidate best = SiteSurvey.best(pockets, new int[0], -54, 0, 0, 1000);
        assertEquals(300, best.x(), "the larger pocket inside the square");
        // a site next to it makes the other one better
        best = SiteSurvey.best(pockets, new int[] {310, 290}, -54, 0, 0, 1000);
        assertEquals(10, best.x());
        assertNull(SiteSurvey.best(pockets, new int[0], -54, -4000, -4000, 500));
        // a pocket at the lava level is no elevated cave: only its distance from other sites counts
        SiteSurvey.Candidate flat = SiteSurvey.best(List.of(new CaveObserver.LavaPocket(0, -54, 0, 999)), new int[0], -54, 0, 0, 100);
        assertEquals(SiteSurvey.MAX_DISTANCE_BLOCKS / SiteSurvey.DISTANCE_BLOCKS_PER_POINT, flat.score(), 1e-9);
    }

    /** Gaia's choice: the best pocket anywhere that keeps the spacing from every site; none if no pocket does. */
    @Test
    void gaiaTakesTheBestPocketOutsideTheSpacing() {
        List<CaveObserver.LavaPocket> pockets = List.of(new CaveObserver.LavaPocket(100, 40, 100, 4000),
                new CaveObserver.LavaPocket(9000, -10, 9000, 50));
        assertEquals(100, SiteSurvey.choose(pockets, new int[0], -54, 2000).x(), "the elevated pocket wins");
        assertEquals(9000, SiteSurvey.choose(pockets, new int[] {0, 0}, -54, 2000).x(), "the other is within the spacing of a site");
        assertNull(SiteSurvey.choose(pockets, new int[] {0, 0, 9000, 9100}, -54, 2000));
        assertEquals(SiteSurvey.draw(7, 1, 2, 3), SiteSurvey.draw(7, 1, 2, 3));
    }
}
