package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.products.AshRaster;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What tephra fall costs (products plan P6, D12): a phase's sum on a worker, the world thread's share
 * (closing, taking sums up, landing tiles), and the raster's memory, for a sub-Plinian and a Plinian run.
 */
@Tag("benchmark")
class TephraBenchmark {
    @Test
    void sumLandingAndMemory() throws IOException {
        BenchmarkReport report = new BenchmarkReport("TephraBenchmark", String.format("%-10s %8s %8s %10s %12s %10s %12s %10s", "rate kg/s",
                "top km", "sums", "ms/sum", "tiles landed", "µs/tile", "world ms", "raster MB"));
        // the first pass warms the JIT up; the second is measured
        for (int pass = 0; pass < 2; pass++) {
            for (double rate : new double[] {3e6, 3e8}) {
                long[] worldNanos = {0};
                PlumbingTephraTest.Run run = new PlumbingTephraTest.Run(Runnable::run, 15) {
                    @Override
                    void step() {
                        long t0 = System.nanoTime();
                        super.step();
                        // the sums ran on this thread (a direct executor): only the world's share is counted
                        worldNanos[0] += System.nanoTime() - t0;
                    }
                };
                long sumsBefore = 0;
                run.erupt(Style.PLINIAN, rate, 2, () -> {});
                run.settle(() -> {});
                Tephra t = run.tephra;
                double perSum = t.sumNanos / 1e6 / Math.max(1, t.sums - sumsBefore);
                double world = (worldNanos[0] - t.sumNanos) / 1e6;
                double perTile = (worldNanos[0] - t.sumNanos) / 1e3 / Math.max(1, t.tilesLanded);
                long bytes = 0;
                for (int tx = -100; tx <= 100; tx++) {
                    for (int tz = -100; tz <= 100; tz++) {
                        AshRaster.Tile tile = run.ground.tile(tx, tz);
                        if (tile != null) bytes += 48 + 8L * tile.coarse.length + (tile.cells == null ? 0 : 16 + 8L * tile.cells.length);
                    }
                }
                if (pass == 1) {
                    report.row("%-10.0e %8.1f %8d %10.2f %12d %10.2f %12.1f %10.2f", rate, run.topM / 1000, t.sums, perSum, t.tilesLanded, perTile, world,
                            bytes / 1e6);
                    // a sum runs on a worker; the plan's estimate for a VEI-4 phase over 50 km was about 100 ms
                    assertTrue(perSum < 1000, rate + ": " + perSum + " ms a sum");
                }
            }
        }
        report.write();
    }
}
