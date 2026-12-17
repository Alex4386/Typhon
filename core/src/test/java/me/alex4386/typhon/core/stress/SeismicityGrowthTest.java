package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A cone that keeps growing over loose, water-filled ground under the regional stress: the cells the
 * stress engine keeps stay near the cone. Before the ground held the regional term only as far as
 * friction lets it (frictional equilibrium), the loose layer stood past failure everywhere and the
 * first quake under the cone ran out through it without end (products, step bugs).
 */
class SeismicityGrowthTest {
    static final double TOP_M = 20, GRAVEL_M = 50;

    @Test
    void aGrowingConeKeepsTheTrackedCellsNearIt() {
        CrustColumn crust = new CrustColumn(new double[] {TOP_M, TOP_M - GRAVEL_M}, new BlockKind[] {BlockKind.GRAVEL, BlockKind.ROCK});
        // the cone over the 16-block cells around the origin, by ring: its height (m) over the old ground
        double[] cone = new double[3];
        Seismicity s = new Seismicity(new StressCells(null), SeismicityTest.GRID, crust, (x, z) -> TOP_M + coneM(cone, x, z), -64, 0, 0,
                SeismicityTest.MU, SeismicityTest.NU, SeismicityTest.FRICTION, SeismicityTest.RESIDUAL);
        s.field.regional(0.4, 1e6, SeismicityTest.RESIDUAL);
        // the water table at the ground: hydrostatic pores
        s.field.pore((x, elevation, z) -> elevation < TOP_M ? 1000 * 9.81 * (TOP_M - elevation) : 0);
        int cells = 16;
        s.field.surface(-cells / 2, -cells / 2, cells, cells, filled(cells * cells, TOP_M));
        int growth = 60;
        double farthest = 0;
        for (int step = 0; step < growth + 40; step++) {
            if (step < growth) {
                // 5 m a step at the middle, less on the rings around it: 300 m high at the end
                cone[0] += 5;
                cone[1] += 3;
                cone[2] += 1;
                for (int cx = -3; cx < 3; cx++)
                    for (int cz = -3; cz < 3; cz++) s.surfaceChanged(cx * 16 + 8, cz * 16 + 8, TOP_M + coneM(cone, cx * 16 + 8, cz * 16 + 8));
            }
            s.update(List.of(), StepBudget.ofUnits(200_000), r -> {});
            assertTrue(s.trackedCells() < 200_000, "step " + step + ": " + s.trackedCells() + " cells tracked");
        }
        // the cascade under the cone ends: it does not run on through the loose layer
        for (int step = 0; step < 400 && (s.queuedCells() > 0 || s.pendingWalks() > 0); step++)
            s.update(List.of(), StepBudget.ofUnits(200_000), r -> {});
        assertEquals(0, s.queuedCells(), "the cascade ended; " + s.trackedCells() + " cells tracked");
        for (int[] c : s.closest(s.trackedCells())) farthest = Math.max(farthest, Math.hypot(c[0], c[2]));
        // the whole cone's load changes the stress by the 0.01 MPa of triggering out to √(F / 0.01 MPa) (Boussinesq, K_LOAD 1):
        // nothing breaks farther than that
        double cell = 16 * SeismicityTest.SCALE.horizontalMetresPerBlock();
        double newtons = crust.densityAt(TOP_M) * 9.81 * cell * cell * (4 * cone[0] + 12 * cone[1] + 20 * cone[2]);
        double reachBlocks = Math.sqrt(Seismicity.K_LOAD * newtons / Seismicity.TRIGGER_FLOOR_PA) / SeismicityTest.SCALE.horizontalMetresPerBlock();
        System.out.printf("%d cells tracked, %d failures, the farthest %.0f blocks from the cone, its load reaches %.0f%n", s.trackedCells(), s.failures,
                farthest, reachBlocks);
        assertTrue(farthest < reachBlocks, "the farthest tracked cell is " + farthest + " blocks from the cone, its load reaches " + reachBlocks);
        int settled = s.trackedCells();
        for (int step = 0; step < 20; step++) s.update(List.of(), StepBudget.ofUnits(200_000), r -> {});
        assertEquals(settled, s.trackedCells(), "nothing grows once the cone stops");
    }

    private static double coneM(double[] cone, int x, int z) {
        int ring = Math.max(Math.abs(Math.floorDiv(x, 16) * 2 + 1), Math.abs(Math.floorDiv(z, 16) * 2 + 1)) / 2;
        return ring < cone.length ? cone[ring] : 0;
    }

    private static double[] filled(int n, double v) {
        double[] a = new double[n];
        java.util.Arrays.fill(a, v);
        return a;
    }
}
