package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.stress.Okada85;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeformationWriterTest {
    private static final double NU = 0.25, SCALE = 10;

    /** Makes every owed move, as the column writer would. */
    private static void writeAll(DeformationWriter w) {
        java.util.ArrayList<int[]> owed = new java.util.ArrayList<>();
        w.forEachOwed((x, z, up, east, north) -> owed.add(new int[]{x, z, up, east, north}));
        for (int[] o : owed) w.wrote(o[0], o[1], o[2], o[3], o[4]);
    }

    /** What is written plus what is left equals the field everywhere, and what is left is under a block once the debts are paid. */
    @Test
    void writtenAndResidualHoldTheField() {
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        Random random = new Random(20);
        double[] wanted = new double[3];
        int[] written = new int[3], owed = new int[3];
        for (int round = 0; round < 6; round++) {
            for (int k = 0; k < 3; k++) {
                double x = random.nextInt(400) - 200, z = random.nextInt(400) - 200;
                switch (random.nextInt(3)) {
                    case 0 -> d.mogi(x, z, 300 + random.nextInt(1500), (random.nextDouble() - 0.4) * 4e8, NU, SCALE);
                    case 1 -> d.dike(x, z, random.nextDouble() * Math.PI, 2000, 100, 3000, (random.nextDouble() - 0.3) * 60, NU, SCALE);
                    default -> d.shear(x, z, 120, random.nextDouble() * Math.PI, Math.toRadians(50 + random.nextInt(40)), -Math.PI / 2,
                            20 + random.nextInt(30), 250, NU, SCALE);
                }
            }
            w.scan(StepBudget.unlimited());
            assertEquals(0, w.pendingQuads());
            for (int x = -320; x < 320; x += 3) {
                for (int z = -320; z < 320; z += 3) {
                    w.wanted(x, z, wanted);
                    w.written(x, z, written);
                    w.owed(x, z, owed);
                    for (int a = 0; a < 3; a++) {
                        double want = wanted[a == 0 ? 2 : a - 1] / SCALE, residual = want - written[a];
                        int min = a == 0 ? Short.MIN_VALUE : Byte.MIN_VALUE, max = a == 0 ? Short.MAX_VALUE : Byte.MAX_VALUE;
                        assertEquals(DeformationWriter.owe(want, written[a], min, max), owed[a], "owed at " + x + ", " + z);
                        assertEquals(want, written[a] + residual, 1e-9);
                    }
                }
            }
            writeAll(w);
            assertEquals(0, w.owedBlocks());
            assertEquals(0, w.owedColumns());
            for (int x = -320; x < 320; x += 3) {
                for (int z = -320; z < 320; z += 3) {
                    w.wanted(x, z, wanted);
                    w.written(x, z, written);
                    assertTrue(Math.abs(wanted[2] / SCALE - written[0]) < 1, "under a block left up at " + x + ", " + z);
                    assertTrue(Math.abs(wanted[0] / SCALE - written[1]) < 1, "under a block left east at " + x + ", " + z);
                    assertTrue(Math.abs(wanted[1] / SCALE - written[2]) < 1, "under a block left north at " + x + ", " + z);
                }
            }
        }
    }

    /** A field that swings by 0.6 of a block writes nothing; by 1.2 it writes, and reverses. */
    @Test
    void aSwingUnderABlockWritesNothing() {
        Deformation d = new Deformation(null);
        double[] metres = {1};
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> metres[0]);
        double v = 1e7, depth = 1000;
        d.mogi(100, 100, depth, v, NU, SCALE);
        double[] wanted = new double[3];
        w.wanted(100, 100, wanted);
        // the block's length such that this source lifts the column by 0.6 of one
        metres[0] = wanted[2] / 0.6;
        int[] written = new int[3];
        for (int swing = 0; swing < 5; swing++) {
            d.mogi(100, 100, depth, -2 * v, NU, SCALE); // -0.6
            w.scan(StepBudget.unlimited());
            assertEquals(0, w.owedBlocks(), "-0.6 writes nothing");
            d.mogi(100, 100, depth, 2 * v, NU, SCALE); // +0.6
            w.scan(StepBudget.unlimited());
            assertEquals(0, w.owedBlocks(), "+0.6 writes nothing");
        }
        d.mogi(100, 100, depth, v, NU, SCALE); // +1.2
        w.scan(StepBudget.unlimited());
        int[] owed = new int[3];
        w.owed(100, 100, owed);
        assertEquals(1, owed[0]);
        writeAll(w);
        w.written(100, 100, written);
        assertEquals(1, written[0]);
        d.mogi(100, 100, depth, -4 * v, NU, SCALE); // -1.2
        w.scan(StepBudget.unlimited());
        w.owed(100, 100, owed);
        assertEquals(-2, owed[0], "from +1 to -1.2: two blocks down");
        writeAll(w);
        w.written(100, 100, written);
        assertEquals(-1, written[0]);
        d.mogi(100, 100, depth, 4 * v, NU, SCALE); // +1.2
        w.scan(StepBudget.unlimited());
        w.owed(100, 100, owed);
        assertEquals(2, owed[0], "and back up");
    }

    /**
     * A normal fault that breaks the surface: across its trace the columns step by the field's own
     * jump there, the dislocation's vertical part (slip × sin dip); far from it nothing is booked.
     */
    @Test
    void aSurfaceBreakingFaultStepsAtItsTrace() {
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        double dip = Math.toRadians(60), slip = 30, depth = 100, radius = 200, x0 = 128.5, z0 = 128.5;
        // strike along +x, dipping to its right (+z); the hanging wall slips down dip
        d.shear(x0, z0, depth, 0, dip, -Math.PI / 2, slip, radius, NU, SCALE);
        // the trace is d cot(dip) from the patch's centre, local y = north: z = z0 - 5.77
        double traceZ = z0 - depth / Math.tan(dip) / SCALE;
        int north = (int) Math.floor(traceZ) - 1, south = (int) Math.floor(traceZ) + 1;
        double[] a = new double[3], b = new double[3];
        w.wanted(128, north, a);
        w.wanted(128, south, b);
        double jump = a[2] - b[2];
        // the field itself (Okada 1985) at the two columns, cut at the surface as Deformation cuts it
        double side = radius * Math.sqrt(Math.PI), sd = Math.sin(dip);
        double[] u = new double[3], v = new double[3];
        Okada85.rectangle(0, -(north + 0.5 - z0) * SCALE, depth, dip, -side / 2, side / 2, -side / 2, depth / sd, 0, -slip, 0, NU, u);
        Okada85.rectangle(0, -(south + 0.5 - z0) * SCALE, depth, dip, -side / 2, side / 2, -side / 2, depth / sd, 0, -slip, 0, NU, v);
        double exact = u[2] - v[2];
        assertEquals(slip * sd, Math.abs(exact), 0.15 * slip * sd, "the field steps by about the vertical slip");
        assertEquals(exact, jump, 0.1 * Math.abs(exact), "the columns step as the field: " + jump + " against " + exact);
        // without the trace's step, the cells alone would smear it over 16 blocks
        double[] sa = new double[3], sb = new double[3];
        w.step(128, north, sa);
        w.step(128, south, sb);
        assertTrue(Math.abs(jump - (sa[2] - sb[2])) < 0.5 * Math.abs(jump), "most of the step is the trace's");

        w.scan(StepBudget.unlimited());
        int[] owedNorth = new int[3], owedSouth = new int[3];
        w.owed(128, north, owedNorth);
        w.owed(128, south, owedSouth);
        // each side keeps under a block of its own: the blocks step by the jump to within two
        int stepped = owedNorth[0] - owedSouth[0];
        assertTrue(stepped != 0 && Math.abs(stepped - jump / SCALE) < 2, "a step of " + jump / SCALE + " blocks: " + stepped);

        // far away: no step booked, nothing owed
        double[] s = new double[3];
        for (int x = -400; x < 700; x += 7) {
            for (int z = -400; z < 700; z += 7) {
                if (Math.abs(z - traceZ) < 3 * 16 + 1 && x > x0 - side / SCALE / 2 - 3 * 16 && x < x0 + side / SCALE / 2 + 3 * 16) continue;
                w.step(x, z, s);
                assertEquals(0, Math.abs(s[0]) + Math.abs(s[1]) + Math.abs(s[2]), 0, "no step at " + x + ", " + z);
            }
        }
        int[] far = new int[3];
        w.owed(128 + 640, 128, far);
        assertEquals(0, Math.abs(far[0]) + Math.abs(far[1]) + Math.abs(far[2]));
        assertEquals(0, w.crackM(128, (int) traceZ), "a shear trace books no crack");
    }

    /** A tensile patch that breaks the surface books its opening on the columns its trace runs through. */
    @Test
    void anOpeningTraceBooksItsCrack() {
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        d.tensile(64.5, 64.5, 100, 0, Math.PI / 2, 4, 200, NU, SCALE);
        assertEquals(4, w.crackM(64, 64), 0.05, "a vertical crack opens by its opening");
        assertEquals(0, w.crackM(64, 64 + 3));
        double[] s = new double[3];
        w.step(64, 63, s);
        double[] t = new double[3];
        w.step(64, 65, t);
        assertTrue(s[1] - t[1] > 1, "the north side moves north: " + s[1] + " / " + t[1]);
    }

    /** The scan looks only at the quads round the changed cells, a row of 16 columns per budget unit. */
    @Test
    void theScanTouchesOnlyChangedCellsWithinItsBudget() {
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        d.mogi(1000, 1000, 2000, 1e8, NU, SCALE);
        long cells = d.cellsTouched;
        StepBudget small = StepBudget.ofUnits(40);
        w.scan(small);
        assertTrue(w.columnsScanned <= 40 * 16, "bounded: " + w.columnsScanned);
        assertTrue(w.pendingQuads() > 0);
        for (int k = 0; k < 10_000 && w.pendingQuads() > 0; k++) w.scan(StepBudget.ofUnits(40));
        assertEquals(0, w.pendingQuads());
        long side = (long) Math.sqrt(cells);
        assertEquals((side + 1) * (side + 1) * 256, w.columnsScanned, "every quad round the source's cells once");

        // a small source far away: only its quads
        long before = w.columnsScanned;
        d.mogi(-3000, 500, 50, 1e5, NU, SCALE); // reach 2 cells: 5 × 5 cells, 6 × 6 quads
        w.scan(StepBudget.unlimited());
        assertEquals(36 * 256, w.columnsScanned - before);
    }

    /** The layer comes back from a save as it went in, byte for byte. */
    @Test
    void theLayerSurvivesASave(@TempDir Path dir) throws IOException {
        StoreIo io = StoreIo.inline((level, message) -> {});
        java.util.TreeMap<Long, byte[]> saved = new java.util.TreeMap<>();
        long owedBlocks, pending;
        int owedColumns;
        try (WorldStore store = WorldStore.open(dir, io)) {
            Deformation d = new Deformation(store);
            DeformationWriter w = new DeformationWriter(d, store, (x, z) -> SCALE);
            d.mogi(40, 40, 600, 3e8, NU, SCALE);
            d.shear(300, -200, 120, 0.4, Math.toRadians(70), -Math.PI / 2, 40, 250, NU, SCALE);
            d.tensile(-300, 100, 100, 1.1, Math.PI / 2, 5, 200, NU, SCALE);
            w.scan(StepBudget.unlimited());
            w.wrote(40, 40, 2, 0, 0);
            d.mogi(500, 500, 900, 2e8, NU, SCALE);
            w.scan(StepBudget.ofUnits(30)); // stops in a quad: it goes back to the queue
            d.beforeSave();
            w.beforeSave();
            owedBlocks = w.owedBlocks();
            owedColumns = w.owedColumns();
            pending = w.pendingQuads();
            assertTrue(pending > 0 && owedBlocks > 0);
            for (long key : w.regionKeys()) saved.put(key, w.encode(key));
            store.save();
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            Deformation d = new Deformation(store);
            DeformationWriter w = new DeformationWriter(d, store, (x, z) -> SCALE);
            assertEquals(owedBlocks, w.owedBlocks());
            assertEquals(owedColumns, w.owedColumns());
            assertEquals(pending, w.pendingQuads());
            java.util.TreeMap<Long, byte[]> read = new java.util.TreeMap<>();
            for (long key : w.regionKeys()) read.put(key, w.encode(key));
            // a region left empty has no file: it is not read again
            saved.values().removeIf(bytes -> {
                for (byte b : bytes) if (b != 0) return false;
                return true;
            });
            assertEquals(saved.keySet(), read.keySet());
            for (long key : saved.keySet()) assertArrayEquals(saved.get(key), read.get(key));
            int[] written = new int[3];
            w.written(40, 40, written);
            assertEquals(2, written[0]);
        }
    }
}
