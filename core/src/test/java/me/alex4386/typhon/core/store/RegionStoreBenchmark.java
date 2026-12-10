package me.alex4386.typhon.core.store;

import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What a world save costs: 100 000 cells (a double each) spread over several regions. "Serialise" is
 * what the world thread pays; compression, checksum and the file are the writer thread's.
 */
@Tag("benchmark")
class RegionStoreBenchmark {
    private static final int CELLS = 100_000;

    @Test
    void serialiseWriteRead(@TempDir Path dir) throws IOException {
        BenchmarkReport report = new BenchmarkReport("RegionStoreBenchmark",
                String.format("%-46s %10s %10s %12s", "case", "ms", "regions", "bytes"));
        Random random = new Random(7);
        // a lava field: 100k columns in a 640×640 patch that straddles region borders, a few blocks of relief
        int[] xs = new int[CELLS], ys = new int[CELLS], zs = new int[CELLS];
        for (int i = 0, n = 0; n < CELLS; i++) {
            int x = -200 + i % 640, z = -200 + i / 640;
            if (random.nextInt(4) == 0) continue;
            xs[n] = x;
            zs[n] = z;
            ys[n++] = 250 + random.nextInt(12);
        }

        CellLayer layer = new CellLayer();
        try (StoreIo threaded = StoreIo.threaded("typhon-store-benchmark", null);
             WorldStore store = WorldStore.open(dir.resolve("threaded"), threaded)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            for (int i = 0; i < CELLS; i++) CellLayer.put(cells, xs[i], ys[i], zs[i], random.nextDouble());
            int regions = cells.loaded();

            long start = System.nanoTime();
            SaveReport first = store.save();
            threaded.drain();
            long onDisk = System.nanoTime() - start;
            report.row("%-46s %10.2f %10d %12d", "first save, everything dirty: world thread", first.nanos() / 1e6, first.regionsWritten(), first.bytes());
            report.row("%-46s %10.2f %10d %12d", "  until it is on disk (deflate, fsync, rename)", onDisk / 1e6, first.regionsWritten(), size(dir.resolve("threaded")));
            assertEquals(regions, first.regionsWritten());

            // once the code is warm: what a save of a fully active field costs the world thread
            long[] onThread = {Long.MAX_VALUE}, total = {Long.MAX_VALUE};
            for (int round = 0; round < 8; round++) {
                for (int i = 0; i < CELLS; i += 97) cells.markDirty(Keys.regionOf(xs[i], ys[i], zs[i]));
                long begin = System.nanoTime();
                SaveReport again = store.save();
                threaded.drain();
                total[0] = Math.min(total[0], System.nanoTime() - begin);
                onThread[0] = Math.min(onThread[0], again.nanos());
                assertEquals(regions, again.regionsWritten());
            }
            report.row("%-46s %10.2f %10d %12d", "save, everything dirty: world thread", onThread[0] / 1e6, regions, first.bytes());
            report.row("%-46s %10.2f %10d %12d", "  until it is on disk", total[0] / 1e6, regions, size(dir.resolve("threaded")));

            long nothing = BenchmarkReport.best(20, store::save);
            report.row("%-46s %10.4f %10d %12d", "save, nothing dirty", nothing / 1e6, 0, 0);

            long[] bytes = new long[1];
            long one = BenchmarkReport.best(10, () -> {
                CellLayer.put(cells, xs[0], ys[0], zs[0], random.nextDouble());
                bytes[0] = store.save().bytes();
            });
            report.row("%-46s %10.2f %10d %12d", "save, one cell changed: world thread", one / 1e6, 1, bytes[0]);
            threaded.drain();
            assertEquals(0, threaded.takeFailures());
        }

        // the same through the inline writer: the whole cost on one thread
        try (WorldStore store = WorldStore.open(dir.resolve("inline"), StoreIo.inline())) {
            LayerStore<CellLayer.Region> cells = store.layer(new CellLayer());
            for (int i = 0; i < CELLS; i++) CellLayer.put(cells, xs[i], ys[i], zs[i], random.nextDouble());
            long start = System.nanoTime();
            SaveReport all = store.save();
            report.row("%-46s %10.2f %10d %12d", "save, everything dirty: inline, all of it", (System.nanoTime() - start) / 1e6,
                    all.regionsWritten(), all.bytes());
        }

        int[] count = new int[1];
        int[] regions = new int[1];
        long read = BenchmarkReport.best(5, () -> {
            try (WorldStore store = WorldStore.open(dir.resolve("inline"), StoreIo.inline())) {
                LayerStore<CellLayer.Region> cells = store.layer(new CellLayer());
                int n = 0;
                for (int rx = -1; rx <= 1; rx++) for (int rz = -1; rz <= 2; rz++)
                    n += cells.region(Keys.region(rx, 0, rz)).cells.size() + cells.region(Keys.region(rx, 1, rz)).cells.size();
                count[0] = n;
                regions[0] = (int) cells.regionsRead;
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        report.row("%-46s %10.2f %10d %12d", "open and read every region", read / 1e6, regions[0], size(dir.resolve("inline")));
        report.row("cells: %d", count[0]);
        report.write();
        assertEquals(CELLS, count[0]);
    }

    private static long size(Path directory) throws IOException {
        try (Stream<Path> all = Files.walk(directory)) {
            return all.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
    }
}
