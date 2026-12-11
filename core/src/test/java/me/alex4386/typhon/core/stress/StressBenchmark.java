package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What one stress tensor and one failure test cost, by the terms in the field. */
@Tag("benchmark")
class StressBenchmark {
    static final int CELLS = 32;

    /** A cone 600 m high on a 32 × 32 cell patch, a reservoir, a dike and a sill, groundwater. */
    static StressField site() {
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        double[] surface = new double[CELLS * CELLS];
        for (int j = 0; j < CELLS; j++)
            for (int i = 0; i < CELLS; i++) {
                double r = Math.hypot(i - CELLS / 2 + 0.5, j - CELLS / 2 + 0.5) * 160;
                surface[j * CELLS + i] = Math.max(0, 600 - r * 0.3);
            }
        f.surface(-CELLS / 2, -CELLS / 2, CELLS, CELLS, surface);
        f.regional(0.7, 1e6);
        f.reservoir(0, -5000, 0, 1000, 1e7);
        f.dike(20, 10, 0.4, 3000, -4000, -800, 1.5);
        f.sill(-60, -2500, 40, 700, 2);
        f.pore((x, e, z) -> PorePressure.pressurePa(e, 200, 20 + 0.03 * (200 - e)));
        return f;
    }

    @Test
    void costOfOneTensorAndOneTest() throws IOException {
        BenchmarkReport report = new BenchmarkReport("StressBenchmark", String.format("%-34s %12s", "case", "µs/call"));
        int n = 2000;
        StressField.Sample sample = new StressField.Sample();
        StressField full = site();
        StressField bodies = site();
        bodies.surface(0, 0, 0, 0, new double[0]);
        for (int i = 0; i < 20 * n; i++) full.at(37, -1234 + i % 7, -51, sample); // the JIT, before any row
        StressField none = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        row(report, "lithostatic only", n, () -> none.at(37, -1234, -51, sample));
        StressField sphere = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        sphere.reservoir(0, -5000, 0, 1000, 1e7);
        row(report, "one reservoir", n, () -> sphere.at(37, -1234, -51, sample));
        StressField dike = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
        dike.dike(20, 10, 0.4, 3000, -4000, -800, 1.5);
        row(report, "one dike", n, () -> dike.at(37, -1234, -51, sample));
        row(report, "reservoir, dike, sill, pore", n, () -> bodies.at(37, -1234, -51, sample));
        row(report, "the same with 32 x 32 load cells", n, () -> full.at(37, -1234, -51, sample));
        row(report, "the same, inside the cone", n, () -> full.at(37, 300, -51, sample));
        full.at(37, -1234, -51, sample);
        row(report, "one failure test", n * 10, () -> Failure.test(sample, BlockKind.ROCK, 0.6));
        report.write();
    }

    private static void row(BenchmarkReport report, String name, int n, Runnable call) {
        long ns = BenchmarkReport.best(5, () -> {
            for (int i = 0; i < n; i++) call.run();
        });
        report.row("%-34s %12.2f", name, ns / 1e3 / n);
    }
}
