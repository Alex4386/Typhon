package me.alex4386.typhon.core.geo;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.BenchmarkReport;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

/**
 * What the geothermal features cost, and how long the reference scenario ({@link GeoRig}) takes to
 * show its first sulfur block. Reports; asserts no timing.
 */
@Tag("benchmark")
class GeothermalBenchmark {
    @TempDir
    Path dir;

    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("geothermal", "case                                                    value");

        // the reference scenario, day by day, until the first block of sulfur stands
        try (GeoRig rig = new GeoRig(dir.resolve("first"))) {
            rig.heat();
            rig.runtime.settings.set(Settings.SCALE_SULFUR_DISPLAY_THICKNESS, 1e-4);
            int day = 0;
            long start = System.nanoTime();
            while (day < 40 && rig.runtime.geo.sulfurBlocks == 0) {
                rig.day();
                day++;
            }
            long took = System.nanoTime() - start;
            double blockArea = rig.volcano.domain().grid.areaTopM2() / rig.volcano.domain().grid.blocksPerCell();
            report.row("reference scenario: days of the world's clock to the first sulfur block   %d (%s)", day,
                    rig.runtime.geo.sulfurBlocks > 0 ? "at a display thickness of 0.1 mm" : "none in 40 days");
            report.row("    sulfur taken from the gas by then: %.4g kg; one block stands for %.4g kg", rig.runtime.geo.sulfurTakenKg(),
                    Geothermal.sulfurBlockKg(1e-4, blockArea));
            report.row("    at the default 0.02 m one block stands for %.4g kg: %.0f times as much sulfur, so as many times the days",
                    Geothermal.sulfurBlockKg(0.02, blockArea), 0.02 / 1e-4);
            report.row("    wall time per day of the scenario (24 000 ticks, all engines): %.1f ms", took / 1e6 / Math.max(1, day));
        }

        // the whole scenario: forty days
        try (GeoRig rig = new GeoRig(dir.resolve("grow"))) {
            long start = System.nanoTime();
            rig.grow();
            long took = System.nanoTime() - start;
            Geothermal geo = rig.runtime.geo;
            report.row("forty days: features %d, evaluations %d, blocks written %d, effects %d", geo.features(), geo.evaluations,
                    geo.sulfurBlocks + geo.spikeBlocks + geo.potentBlocks + geo.waterBlocks + geo.cinnabarBlocks, rig.effectAt.size());
            report.row("    %s", rig.kinds());
            report.row("    sulfur blocks in the world %d, water blocks (the lake and the pools) %d; wall time %.0f ms", rig.count(BlockKind.SULFUR),
                    rig.count(BlockKind.WATER), took / 1e6);

            // the cost of the engine's own step on the grown scenario, alone
            double[] clock = {rig.runtime.clockS()};
            long step = BenchmarkReport.best(10, () -> {
                for (int i = 0; i < 1000; i++) geo.step(clock[0] += 3.6, StepBudget.unlimited());
            });
            report.row("geothermal step on the grown scenario (%d patches): %.0f ns per tick", geo.patchCount(), step / 1000.0);
        }

        // a world without any warm ground
        try (GeoRig rig = new GeoRig(dir.resolve("cold"))) {
            Geothermal geo = rig.runtime.geo;
            double[] clock = {0};
            long none = BenchmarkReport.best(20, () -> {
                for (int i = 0; i < 100_000; i++) geo.step(clock[0] += 3.6, StepBudget.unlimited());
            });
            report.row("a world without warm ground, per tick: %.1f ns", none / 100_000.0);
        }

        // the classification of one cell
        double[] sink = {0};
        long classify = BenchmarkReport.best(20, () -> {
            int n = 0;
            for (int i = 0; i < 1_000_000; i++) {
                double c = 20 + (i & 255);
                n += Geothermal.classify(c, 15, (i & 7) * 1e-4, 2e-4, (i & 1) == 0, (i & 2) == 0, false, (i & 15) / 15.0, 100, 140,
                        (i & 3) * 1e-4, (i & 4) == 0).ordinal();
            }
            sink[0] += n;
        });
        report.row("classify, per cell: %.1f ns", classify / 1e6);
        if (sink[0] < 0) throw new AssertionError();
        report.write();
    }
}
