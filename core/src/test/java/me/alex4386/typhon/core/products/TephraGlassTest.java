package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.TephraFall;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A release's Pele's hair and tears are spread over its fine classes, and go into the aggregates with them; none is lost. */
class TephraGlassTest {
    static double[] weighted(double massKg, double phi50) {
        double[] w = new double[Tephra.WEIGHTS];
        w[Tephra.W_PHI50] = massKg * phi50;
        w[Tephra.W_SIGMA] = massKg * 2;
        w[Tephra.W_PHI_MAX] = massKg * Tephra.NO_CUT_PHI;
        w[Tephra.W_HELD] = massKg;
        w[Tephra.W_MELT] = massKg * 2700;
        w[Tephra.W_POROSITY] = massKg * 0.5;
        return w;
    }

    static double glassOf(Tephra.Classes c, double massKg, double[] perKg) {
        double sum = 0;
        for (int k = 0; k < TephraFall.CLASSES; k++) sum += massKg * c.share()[k] * perKg[k];
        return sum;
    }

    @Test
    void theGlassLiesInTheFineBinsAndTheAggregates() {
        double mass = 1e6, glass = 1e3;
        for (double water : new double[] {0, 1e4, 1e5}) {
            Tephra.Classes c = Tephra.classes(mass, weighted(mass, 2), water);
            double[] perKg = Tephra.glassPerKg(c, mass, glass);
            assertEquals(glass, glassOf(c, mass, perKg), 1e-9 * glass, "all of it, with " + water + " kg of water");
            for (int b = 0; b < TephraFall.BINS; b++) {
                if (TephraFall.diameterM(b) >= Conduit.GLASS_MAX_M) assertEquals(0, perKg[b], "no glass coarser than hair: bin " + b);
                assertTrue(perKg[b] >= 0 && perKg[b] <= 1);
            }
            assertTrue(perKg[TephraFall.AGGREGATES] >= 0 && perKg[TephraFall.AGGREGATES] <= 1);
            if (water > 0) assertTrue(c.share()[TephraFall.AGGREGATES] > 0 && perKg[TephraFall.AGGREGATES] > 0, "aggregates took glass");
        }
    }

    @Test
    void moreGlassThanFineAshIsSpreadOverAllOfIt() {
        // a coarse release whose fine bins hold less than its glass (binned apart from the conduit's sizes)
        double mass = 1e6, glass = 0.5 * mass;
        Tephra.Classes c = Tephra.classes(mass, weighted(mass, -3), 0);
        double[] perKg = Tephra.glassPerKg(c, mass, glass);
        assertEquals(glass, glassOf(c, mass, perKg), 1e-9 * glass);
        assertEquals(0, glassOf(c, mass, Tephra.glassPerKg(c, mass, 0)));
    }
}
