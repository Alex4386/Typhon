package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a world read costs through the cache: a hit, a batched miss, a single miss, and an invalidation. */
@Tag("benchmark")
class WorldReadsBenchmark {
    private static final int SIDE = 256, COLUMNS = SIDE * SIDE;

    @Test
    void hitAndMissCost() throws IOException {
        TestWorld world = new TestWorld();
        world.ground(0, 0, SIDE - 1, SIDE - 1, 60, 70);
        BenchmarkReport report = new BenchmarkReport("WorldReadsBenchmark", String.format("%-44s %12s %14s", "case", "ns/column", "host probes"));
        long[] sum = new long[1];

        // the uncached host, as every engine read it before: one probe call per column
        int[] x1 = new int[1], z1 = new int[1], floor1 = new int[1], water1 = new int[1];
        byte[] state1 = new byte[1];
        long direct = BenchmarkReport.best(5, () -> {
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) {
                x1[0] = x;
                z1[0] = z;
                world.probe(1, x1, z1, null, 32, floor1, water1, state1);
                sum[0] += floor1[0];
            }
        });
        report.row("%-44s %12.1f %14d", "host probe, no cache", (double) direct / COLUMNS, COLUMNS);

        WorldReads[] holder = new WorldReads[1];
        long batched = BenchmarkReport.best(5, () -> {
            WorldReads reads = holder[0] = new WorldReads(world);
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) reads.request(x, z, HostWorld.UNKNOWN);
            reads.flush();
        });
        assertEquals(1, holder[0].probes);
        report.row("%-44s %12.1f %14d", "miss, batched (request + one flush)", (double) batched / COLUMNS, holder[0].probes);

        long single = BenchmarkReport.best(5, () -> {
            WorldReads reads = holder[0] = new WorldReads(world);
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) sum[0] += reads.floorY(x, z, HostWorld.UNKNOWN);
        });
        assertEquals(COLUMNS, holder[0].probes);
        report.row("%-44s %12.1f %14d", "miss, one column at a time", (double) single / COLUMNS, holder[0].probes);

        WorldReads reads = holder[0];
        long probes = reads.probes;
        long hit = BenchmarkReport.best(20, () -> {
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) sum[0] += reads.floorY(x, z, HostWorld.UNKNOWN);
        });
        assertEquals(probes, reads.probes);
        report.row("%-44s %12.1f %14d", "hit, in tile order", (double) hit / COLUMNS, 0);

        // the lava field's pattern: a cell and its eight neighbours, cells in no particular order
        int[] order = new int[COLUMNS];
        for (int i = 0; i < COLUMNS; i++) order[i] = i;
        java.util.Random random = new java.util.Random(1);
        for (int i = COLUMNS - 1; i > 0; i--) {
            int j = random.nextInt(i + 1), t = order[i];
            order[i] = order[j];
            order[j] = t;
        }
        long scattered = BenchmarkReport.best(10, () -> {
            for (int i : order) {
                int x = 1 + i % (SIDE - 2), z = 1 + i / SIDE % (SIDE - 2);
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) sum[0] += reads.floorY(x + dx, z + dz, HostWorld.UNKNOWN);
            }
        });
        assertEquals(probes, reads.probes);
        report.row("%-44s %12.1f %14d", "hit, 3x3 around cells in random order", (double) scattered / (COLUMNS * 9L), 0);

        long invalidate = BenchmarkReport.best(5, () -> {
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) reads.blockChanged(x, 20, z);
        });
        report.row("%-44s %12.1f %14d", "block change far below the floor (kept)", (double) invalidate / COLUMNS, 0);
        long refill = BenchmarkReport.best(5, () -> {
            for (int x = 0; x < SIDE; x++) for (int z = 0; z < SIDE; z++) {
                reads.blockChanged(x, 70, z);
                reads.request(x, z, 70);
            }
            reads.flush();
        });
        report.row("%-44s %12.1f %14d", "block change at the floor + batched re-read", (double) refill / COLUMNS, 1);
        report.row("tiles held: %d for %d columns; checksum %d", reads.tiles(), COLUMNS, sum[0]);
        report.write();

        assertEquals(COLUMNS / 256, reads.tiles());
        assertEquals(70, reads.floorY(SIDE - 1, SIDE - 1, HostWorld.UNKNOWN));
    }
}
