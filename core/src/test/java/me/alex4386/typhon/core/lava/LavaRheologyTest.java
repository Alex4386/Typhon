package me.alex4386.typhon.core.lava;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

/**
 * The yield strength of crystal-rich lava (Heymann et al. 2002 as given by Mueller et al. 2010 eq. 4.1)
 * against the interior strengths of active domes that Fink & Griffiths 1998 derive.
 */
class LavaRheologyTest {
    /**
     * Fink & Griffiths give their strengths to one digit, read off their Fig. 4: a model value within this
     * share of a bound counts as on it (flagged).
     */
    static final double READING = 0.05;

    static void assertWithin(double lo, double hi, double value, String what) {
        assertTrue(value >= lo * (1 - READING) && value <= hi * (1 + READING), what + ": " + value + " Pa, " + lo + "–" + hi + " Pa");
    }

    @Test
    void theCrystalFrameIsTauStarAtItsReferenceFractionAndDivergesAtTheCriticalOne() {
        double reference = Magma.CRITICAL_CRYSTALS * (1 - Math.sqrt(2) / 2);
        assertEquals(LavaRheology.CRYSTAL_YIELD_SCALE_PA, LavaRheology.crystalYieldPa(reference), 1e-9 * LavaRheology.CRYSTAL_YIELD_SCALE_PA);
        assertEquals(0, LavaRheology.crystalYieldPa(0));
        assertEquals(LavaRheology.MAX_YIELD_PA, LavaRheology.crystalYieldPa(Magma.CRITICAL_CRYSTALS));
        assertEquals(LavaRheology.MAX_YIELD_PA, LavaRheology.crystalYieldPa(0.9));
        double last = 0;
        for (double phi = 0.01; phi < Magma.CRITICAL_CRYSTALS; phi += 0.01) {
            double yield = LavaRheology.crystalYieldPa(phi);
            assertTrue(yield > last, "rises with the crystals at " + phi);
            last = yield;
        }
    }

    /** The two domes whose crystal content is known: what τ* is calibrated on. */
    @Test
    void domesOfKnownCrystalContentHaveTheirFinkGriffithsStrength() {
        // Soufrière 1979: 45 % phenocrysts (Huppert et al. 1982); 0.6–2.0e5 Pa early, 0.4–1.3e5 late
        assertWithin(0.4e5, 2.0e5, LavaRheology.crystalYieldPa(0.45), "Soufrière");
        // Redoubt 1989–90: crystallinity about 42 %; 1.4–3.0e5 Pa from the mean rate, up to 8.5e5 from the peak rates
        assertWithin(1.4e5, 8.5e5, LavaRheology.crystalYieldPa(0.42), "Redoubt");
    }

    /**
     * Fink & Griffiths 1998 Table 3 (eruption temperature, strength 1.0–3.0e5 Pa) with silica taken for
     * each name (flagged: the table gives none), at 40–45 % crystals brought from the vent; where the
     * lava holds more at its eruption temperature, those.
     */
    @Test
    void tableThreeLavasAtFortyToFortyFivePercentCrystalsAreAsStrongAsActiveDomes() {
        double[][] rows = {{74, 820}, {68, 885}, {65, 950}, {60, 975}, {58, 1000}};
        String[] names = {"rhyolite", "rhyodacite", "dacite", "silicic andesite", "andesite"};
        for (int i = 0; i < rows.length; i++)
            for (double carried : new double[] {0.40, 0.45}) {
                double yield = LavaRheology.yieldStrengthPa(rows[i][1], rows[i][0], carried);
                assertWithin(1.0e5, 3.0e5, yield, names[i] + " at " + carried + " crystals, "
                        + LavaRheology.crystalFraction(rows[i][1], rows[i][0], carried) + " in all");
            }
    }

    @Test
    void lavaStiffensAsItCools() {
        double last = 0;
        for (double t = 1100; t >= 950; t -= 10) {
            double yield = LavaRheology.yieldStrengthPa(t, 55, 0.3);
            assertTrue(yield >= last, "yield at " + t + " °C");
            last = yield;
        }
        assertEquals(LavaRheology.MAX_YIELD_PA, LavaRheology.yieldStrengthPa(LavaRheology.solidusC(55) + 1, 55, 0));
    }
}
