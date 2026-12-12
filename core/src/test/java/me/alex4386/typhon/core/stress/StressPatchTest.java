package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The topographic load patch is sized from the deepest body and coarsens outwards (owner decision of 2026-12-12). */
class StressPatchTest {
    static final int CELL = StressField.CELL_BLOCKS;

    /**
     * The derivation of {@link StressField#PATCH_PER_DEPTH}, on the field's own kernel: a uniform load
     * outside a circle of radius R gives q d³ / (R² + d²)^(3/2) under its centre at depth d, 5 % at R = 2.52 d.
     */
    @Test
    void reliefOutsideThePatchLeavesOutTheStatedShare() {
        double d = 1000, q = 1e6, step = 50;
        for (double rOverD : new double[] {1, StressField.PATCH_PER_DEPTH, 4}) {
            double r0 = rOverD * d, outer = 60 * d;
            StressTensor sum = new StressTensor();
            // rings of point loads, each annulus split finely enough for the kernel
            for (double r = r0 + step / 2; r < outer; r += step) {
                int n = (int) Math.ceil(2 * Math.PI * r / step);
                double f = q * 2 * Math.PI * r * step / n;
                for (int i = 0; i < n; i++) {
                    double a = 2 * Math.PI * (i + 0.5) / n;
                    HalfSpace.pointLoad(r * Math.cos(a), r * Math.sin(a), d, f, 0.25, sum);
                }
            }
            double expected = q * (Math.pow(1 + rOverD * rOverD, -1.5) - Math.pow(1 + 3600, -1.5));
            assertEquals(-expected, sum.uu, 0.01 * expected, "R/d " + rOverD);
        }
        assertEquals(0.05, Math.pow(1 + StressField.PATCH_PER_DEPTH * StressField.PATCH_PER_DEPTH, -1.5), 1e-12);
    }

    @Test
    void ringsReachTheNeededHalfWidth() {
        assertEquals(0, StressField.ringsFor(200, 16, 1));
        assertEquals(1, StressField.ringsFor(300, 16, 1));
        assertEquals(1, StressField.ringsFor(512, 16, 1));
        assertEquals(2, StressField.ringsFor(513, 16, 1));
        // a source 10 km down under 1 m blocks: 25.2 km, seven doublings of 256 m
        int rings = StressField.ringsFor(StressField.PATCH_PER_DEPTH * 10_000, 16, 1);
        assertEquals(7, rings);
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 1);
        f.surface(-16, -16, 32, 32, new double[32 * 32], rings, new double[rings * 256]);
        assertTrue(f.patchHalfWidthM() >= StressField.PATCH_PER_DEPTH * 10_000);
        assertEquals(32 * 32 + 7 * 192, f.loadCells());
    }

    @Test
    void eachRingCellStandsForTheCellsItCovers() {
        int x0 = -16, z0 = -16, half = 16;
        assertNull(StressField.ringCell(x0, z0, half, 1, 5 * 16 + 5), "inside the ring");
        int[] corner = StressField.ringCell(x0, z0, half, 1, 0);
        // ring 1 runs from −32 to 32 cells in cells of 4: its first cell is −32..−29, its middle cell −30
        assertEquals(-30, corner[0]);
        assertEquals(-30, corner[1]);
        int[] far = StressField.ringCell(x0, z0, half, 3, 255);
        // ring 3: from −128 to 128 in cells of 16; the last is 112..127
        assertEquals(120, far[0]);
        assertEquals(120, far[1]);
        // its ground moves its load; any other 16-block cell in it does not
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 1);
        f.surface(x0, z0, 32, 32, new double[32 * 32], 3, new double[3 * 256]);
        assertEquals(0, f.surfaceCell(113 * CELL + 8, 113 * CELL + 8, 100));
        double force = f.surfaceCell(120 * CELL + 8, 120 * CELL + 8, 100);
        double side = 16 * CELL;
        assertEquals(2650 * 9.81 * 100 * side * side, force, 1e-6 * force);
        assertEquals(0, f.surfaceCell(5000 * CELL, 0, 100), "outside the rings");
    }

    /**
     * Coarse ring cells against the same ground in 16-block cells: a broad dome, 600 m high and 1.2 km
     * across, read 1 km and 2 km down. The rings carry the relief within about the (L/R)² of their
     * cells, a few per cent of the topographic term.
     */
    @Test
    void coarseRingsMatchFineCells() {
        int half = 16, rings = 3, wide = half << rings;
        double block = 1;
        StressField coarse = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, block);
        double[] inner = new double[4 * half * half], ring = new double[rings * 256];
        for (int j = 0; j < 2 * half; j++)
            for (int i = 0; i < 2 * half; i++) inner[j * 2 * half + i] = dome(i - half, j - half);
        for (int k = 1; k <= rings; k++)
            for (int i = 0; i < 256; i++) {
                int[] at = StressField.ringCell(-half, -half, half, k, i);
                ring[(k - 1) * 256 + i] = at == null ? Double.NaN : dome(at[0], at[1]);
            }
        coarse.surface(-half, -half, 2 * half, 2 * half, inner, rings, ring);
        StressField fine = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, block);
        double[] all = new double[4 * wide * wide];
        for (int j = 0; j < 2 * wide; j++)
            for (int i = 0; i < 2 * wide; i++) all[j * 2 * wide + i] = dome(i - wide, j - wide);
        fine.surface(-wide, -wide, 2 * wide, 2 * wide, all);
        assertEquals(fine.referenceSurfaceM(), coarse.referenceSurfaceM(), 0.02 * fine.referenceSurfaceM(), "the reference surface");
        for (double[] p : new double[][] {{0, 0}, {300, -200}, {-700, 400}})
            for (double depth : new double[] {1000, 2000}) {
                double e = coarse.referenceSurfaceM() - depth;
                StressTensor a = topographic(coarse, p[0], e, p[1]), b = topographic(fine, p[0], fine.referenceSurfaceM() - depth, p[1]);
                double size = b.deviatoricNorm() + Math.abs(b.uu);
                double[] da = {a.ee, a.nn, a.uu, a.en, a.eu, a.nu}, db = {b.ee, b.nn, b.uu, b.en, b.eu, b.nu};
                for (int c = 0; c < 6; c++) assertEquals(db[c], da[c], 0.06 * size, "component " + c + " at " + p[0] + ", " + p[1] + ", " + depth);
            }
    }

    private static double dome(double cellX, double cellZ) {
        double r = Math.hypot(cellX + 0.5, cellZ + 0.5) * CELL;
        return 600 * Math.exp(-r * r / (2 * 600.0 * 600.0));
    }

    /** The field less its lithostatic term: the load of the relief alone. */
    private static StressTensor topographic(StressField f, double x, double elevationM, double z) {
        StressTensor s = new StressTensor().set(f.at(x, elevationM, z));
        return s.addIsotropic(f.lithostaticPa(elevationM));
    }
}
