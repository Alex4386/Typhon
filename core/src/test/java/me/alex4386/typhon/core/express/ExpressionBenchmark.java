package me.alex4386.typhon.core.express;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What block expression costs: drawing a body (blocks per millisecond of the engine and of the
 * serve that writes them), a bulk section read, an idle tick beside a drawn body, and the lock-free
 * {@code holds} that every fluid tick of a host asks. Numbers are reported, not asserted. What the
 * lighting of the written lava costs is a host's to measure (the Fabric game test reports it).
 */
@Tag("benchmark")
class ExpressionBenchmark {
    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("ExpressionBenchmark", String.format("%-52s %14s %14s", "case", "value", "unit"));
        try (ExpressRig rig = new ExpressRig()) {
            // no budget: everything the engine can draw in a tick is drawn, so that the cost per block is its own
            rig.runtime.settings.set(Settings.WORLD_BLOCK_WRITES, 1_000_000);
            rig.runtime.settings.set(Settings.WATER_SCAN_SECTIONS_PER_TICK, 4096);
            rig.magma(-32, 8, -32, 31, 39, 31, 1, ExpressRig.BASALT);
            int blocks = 64 * 32 * 64;
            long engine = 0, serve = 0;
            int ticks = 0;
            for (; ticks < 200; ticks++) {
                long start = System.nanoTime();
                rig.runtime.tick(1, ExpressRig.NO_LIMIT);
                long mid = System.nanoTime();
                rig.runtime.serveAll();
                long end = System.nanoTime();
                engine += rig.runtime.engines.stats(rig.runtime.engines.engines().indexOf(rig.express())).lastNanos();
                serve += end - mid;
                if (ticks > 3 && rig.runtime.writes.pending() == 0 && rig.express().stats().activeCells() == 0
                        && rig.count(-32, 8, -32, 31, 39, 31, BlockKind.LAVA) == blocks) break;
            }
            assertEquals(blocks, rig.count(-32, 8, -32, 31, 39, 31, BlockKind.LAVA));
            long written = rig.runtime.writes.written(BlockWriter.MAGMA);
            report.row("%-52s %14d %14s", "body drawn", written, "blocks");
            report.row("%-52s %14d %14s", "ticks it took without a budget", ticks + 1, "ticks");
            report.row("%-52s %14.0f %14s", "expression engine (compare, rank, queue)", written / (engine / 1e6), "blocks/ms");
            report.row("%-52s %14.0f %14s", "serve (flush to the test world, receipts, reads)", written / (serve / 1e6), "blocks/ms");
            report.row("%-52s %14.1f %14s", "bulk section read (test world)", rig.runtime.service.readNanos / 1e3 / rig.runtime.service.sectionsRead, "µs/section");
            report.row("%-52s %14d %14s", "sections read", rig.runtime.service.sectionsRead, "sections");

            // a drawn body that does not change: the engine has nothing queued
            rig.tick(20);
            long idle = BenchmarkReport.best(5, () -> {
                for (int i = 0; i < 100; i++) rig.express().step(rig.runtime.clockS(), me.alex4386.typhon.core.engine.StepBudget.unlimited());
            });
            report.row("%-52s %14.1f %14s", "idle step beside " + rig.express().trackedSections() + " tracked sections", idle / 100.0, "ns");

            // what a host's fluid hook asks, on the thread of the chunk: one lookup in the published snapshot
            rig.tick(2);
            int[] hits = new int[1];
            int n = 64 * 48 * 64;
            long holds = BenchmarkReport.best(10, () -> {
                int h = 0;
                for (int y = 0; y < 48; y++) for (int z = -32; z < 32; z++) for (int x = -32; x < 32; x++) if (rig.runtime.view().holds(x, y, z)) h++;
                hits[0] = h;
            });
            assertEquals(blocks, hits[0]);
            report.row("%-52s %14.1f %14s", "FieldView.holds, in order (two thirds held)", (double) holds / n, "ns");
            long far = BenchmarkReport.best(10, () -> {
                int h = 0;
                for (int y = 200; y < 248; y++) for (int z = 1000; z < 1064; z++) for (int x = 1000; x < 1064; x++) if (rig.runtime.view().holds(x, y, z)) h++;
                hits[0] = h;
            });
            assertEquals(0, hits[0]);
            report.row("%-52s %14.1f %14s", "FieldView.holds, where nothing is held", (double) far / n, "ns");

            // a block change far from any magma: one map lookup
            long change = BenchmarkReport.best(10, () -> {
                for (int i = 0; i < 100_000; i++) rig.express().blockChanged(2000 + (i & 255), 64, 2000 + (i >> 8));
            });
            report.row("%-52s %14.1f %14s", "blockChanged away from magma", change / 100_000.0, "ns");
            assertTrue(rig.express().wallChecks == 0);
        }
        report.write();
    }
}
