package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * A lake behind a dam (products P26e, D28): filled to its spill level, it runs over and cuts a dam of loose deposit, the
 * ground following the cut, so the breakout's hydrograph is the solver's own; a dam of lava rock is not cut.
 */
class DammedLakeTest {
    static final int NX = 60, NZ = 9, DAM = 30;
    static final double CELL = 10, DAM_M = 6, NOTCH_M = 1, INFLOW = 20, INFLOW_S = 3 * 3600;

    record Run(LaharLayer.Result r, double lakeBeforeM3, double lakeAfterM3, double damCutM) {}

    /**
     * A valley falling 2 % to the east between walls, a dam {@value #DAM_M} m high across it at x = {@value #DAM} with a notch
     * {@value #NOTCH_M} m deep in the middle, the lake behind it 0.1 m under the notch; a river comes in at the head for three hours.
     */
    static Run run(boolean loose) {
        int n = NX * NZ;
        float[] ground = new float[n], bed = new float[n], lake = new float[n];
        boolean[] water = new boolean[n];
        double crest = 0.02 * (NX - DAM) * CELL + DAM_M - NOTCH_M;
        for (int k = 0; k < NZ; k++)
            for (int i = 0; i < NX; i++) {
                int c = i + k * NX;
                double g = 0.02 * (NX - i) * CELL;
                if (k == 0 || k == NZ - 1) g += 30;
                else if (i == DAM || i == DAM + 1) {
                    // the crest is lower by a notch in the middle, where it runs over first
                    double dam = k == NZ / 2 ? DAM_M - NOTCH_M : DAM_M;
                    g += dam;
                    if (loose) bed[c] = (float) dam;
                }
                ground[c] = (float) g;
                if (i < DAM && k > 0 && k < NZ - 1) lake[c] = (float) Math.max(0, crest - 0.1 - g);
            }
        double before = 0;
        for (float l : lake) before += l * CELL * CELL;
        var in = new LaharLayer.Input(NX, NZ, CELL, 0, 0, ground, water, bed, LaharLayer.PACKING, null, null, 0, lake, 0,
                List.of(LaharLayer.Hydrograph.constant(2 + (NZ / 2) * NX, INFLOW, 0, INFLOW_S)), 2650, LaharLayer.Rheology.DEFAULT,
                LaharLayer.Erosion.DEFAULT, 2.5 * CELL, NZ / 2.0 * CELL, 6 * 3600);
        LaharLayer.Result r = LaharLayer.solve(in);
        double cut = 0;
        for (int k = 1; k < NZ - 1; k++) cut = Math.max(cut, Math.max(r.erodedM()[DAM + k * NX], r.erodedM()[DAM + 1 + k * NX]));
        // the water still held in the valley, at rest or still moving: what came in less what left the grid and fills pores
        LaharLayer.Books b = r.books();
        double after = b.waterInM3() - b.waterLeftM3() - b.poreWaterM3();
        return new Run(r, before, after, cut);
    }

    static void assertBooksClose(LaharLayer.Result r) {
        LaharLayer.Books b = r.books();
        assertEquals(0, b.waterImbalanceM3(), 1e-9 * b.waterInM3(), "water books");
        assertEquals(0, b.solidsImbalanceM3(), 1e-9 * Math.max(1, b.erodedM3()), "solids books");
    }

    @Test
    void aLakeRunsOverItsLooseDamCutsItAndDrains() {
        Run run = run(true);
        LaharLayer.Books b = run.r.books();
        System.out.printf("loose dam: lake %.3g -> %.3g m3, dam cut %.2f m, out %.3g m3 water %.3g solids, peak out %.1f m3/s (in %.0f), %s%n",
                run.lakeBeforeM3, run.lakeAfterM3, run.damCutM, b.waterLeftM3(), b.solidsLeftM3(), run.r.event().peakOutflowM3PerS(), INFLOW,
                run.r.event().flowClass());
        assertBooksClose(run.r);
        assertTrue(run.damCutM > 1, "the dam is cut: " + run.damCutM);
        assertTrue(run.lakeAfterM3 < 0.8 * run.lakeBeforeM3, "the lake drains below its old crest");
        assertTrue(run.r.event().peakOutflowM3PerS() > INFLOW, "the breakout passes the river's own flow");
    }

    @Test
    void aLavaRockDamIsNotCutAndTheLakeStays() {
        Run run = run(false);
        LaharLayer.Books b = run.r.books();
        System.out.printf("lava dam: lake %.3g -> %.3g m3, out %.3g m3, peak out %.1f m3/s%n", run.lakeBeforeM3, run.lakeAfterM3,
                b.waterLeftM3(), run.r.event().peakOutflowM3PerS());
        assertBooksClose(run.r);
        assertEquals(0, b.erodedM3(), 0, "nothing loose to cut");
        assertTrue(run.lakeAfterM3 >= run.lakeBeforeM3, "the lake keeps its water to the crest");
        assertTrue(b.waterLeftM3() <= INFLOW * INFLOW_S, "only the river runs over");
    }
}
