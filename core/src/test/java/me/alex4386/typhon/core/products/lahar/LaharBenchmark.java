package me.alex4386.typhon.core.products.lahar;

import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What a lahar solve costs (products plan P26a): the valley cone's lahars, per cell worked and step. */
@Tag("benchmark")
class LaharBenchmark {
    @Test
    void costPerCellSubstep() throws IOException {
        BenchmarkReport report = new BenchmarkReport("LaharBenchmark",
                String.format("%-16s %10s %14s %10s %18s", "volume", "substeps", "cell-substeps", "ms", "ns/cell-substep"));
        for (double v : new double[]{1e5, 1e6, 1e7}) {
            LaharLayer.Result[] last = new LaharLayer.Result[1];
            long ns = BenchmarkReport.best(3, () -> last[0] = LaharLayerTest.valley(v, 0.4));
            LaharLayer.Result r = last[0];
            report.row("%-16s %10d %14d %10.1f %18.2f", String.format("%.0e m3", v), r.substeps(), r.cellSteps(), ns / 1e6,
                    (double) ns / r.cellSteps());
        }
        report.write();
    }
}
