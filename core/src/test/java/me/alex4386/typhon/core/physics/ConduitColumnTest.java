package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The conduit hands its jet to the column: mass is kept, and the split is the column's. */
class ConduitColumnTest {
    static final ConduitInput IN = new ConduitInput(5000, 15, 2700, new ConduitConfig());

    @Test
    void everyKilogramGoesSomewhere() {
        // erupted = lava + dome + bombs + ash + pdc; ash + column collapse + what fell back = what went up the column.
        // Under water the submarine fountain is booked with pdc but never went up the column, as the dome's collapse (P15a).
        for (Magma m : new Magma[] {new Magma(50, 1200, 1, 0.2, 0.1, 0), new Magma(70, 850, 5, 0.1, 0.05, 0.2), new Magma(62, 1000, 4, 0.1, 0.1, 0.1)}) {
            for (double pa : new double[] {2e6, 1e7, 5e7}) {
                for (VentEnvironment env : new VentEnvironment[] {VentEnvironment.DRY, new VentEnvironment(0, 2e4), new VentEnvironment(30)}) {
                    VentOutput o = Conduit.solve(IN, m, pa, env);
                    if (!(o.massRateKgPerS > 0)) continue;
                    double sum = o.lavaKgPerS + o.domeKgPerS + o.bombKgPerS + o.ashKgPerS + o.pdcKgPerS;
                    assertEquals(o.massRateKgPerS, sum, 1e-9 * o.massRateKgPerS, m + " " + pa + " " + env);
                    assertEquals(o.columnKgPerS, o.ashKgPerS + o.pdcKgPerS - o.domeCollapseKgPerS - o.submarineFountainKgPerS + o.columnFallKgPerS, 1e-9 * o.massRateKgPerS);
                    if (o.column != null) {
                        assertEquals(o.columnKgPerS * o.column.collapseShare(), o.pdcKgPerS - o.domeCollapseKgPerS - o.submarineFountainKgPerS, 1e-9 * o.massRateKgPerS);
                        assertEquals(o.column.topM(), o.plumeHeightM);
                    }
                }
            }
        }
    }

    @Test
    void solveIsFlowThenColumnAndColumnCanBeTakenAgain() {
        Magma m = new Magma(70, 850, 5, 0.1, 0.05, 0.2);
        VentOutput a = Conduit.solve(IN, m, 2e7, VentEnvironment.DRY);
        VentOutput b = Conduit.column(Conduit.flow(IN, m, 2e7, VentEnvironment.DRY), Column.Air.STANDARD, IN.config());
        assertEquals(a.ashKgPerS, b.ashKgPerS);
        assertEquals(a.pdcKgPerS, b.pdcKgPerS);
        assertEquals(a.plumeHeightM, b.plumeHeightM);
        assertTrue(a.columnKgPerS > 0 && a.plumeHeightM > 0, "a rhyolite jet makes a column");
        double ash = b.ashKgPerS;
        Conduit.column(b, Column.Air.STANDARD, IN.config());
        assertEquals(ash, b.ashKgPerS, "idempotent");
        Conduit.column(b.scaleRates(10), Column.Air.STANDARD, IN.config());
        assertEquals(10 * (a.ashKgPerS + a.pdcKgPerS + a.columnFallKgPerS), b.ashKgPerS + b.pdcKgPerS + b.columnFallKgPerS, 1e-9 * b.massRateKgPerS);
        assertEquals(10 * a.massRateKgPerS, b.lavaKgPerS + b.domeKgPerS + b.bombKgPerS + b.ashKgPerS + b.pdcKgPerS, 1e-9 * b.massRateKgPerS);
        assertTrue(b.plumeHeightM != a.plumeHeightM, "a bigger source makes another column");
    }

    @Test
    void aHighVentHasThinnerAirAndAWindyOneABentColumn() {
        Magma m = new Magma(70, 850, 5, 0.1, 0.05, 0.2);
        VentOutput low = Conduit.solve(IN, m, 2e7, VentEnvironment.DRY);
        VentOutput high = Conduit.solve(IN, m, 2e7, VentEnvironment.dry(Column.Air.standard(4000)));
        assertNotEquals(low.jetSpeedMPerS, high.jetSpeedMPerS, "the jet decompresses to the air at the vent");
        VentOutput windy = Conduit.solve(IN, m, 2e7, VentEnvironment.dry(ColumnTest.windy(25)));
        assertTrue(windy.plumeHeightM < low.plumeHeightM);
    }
}
