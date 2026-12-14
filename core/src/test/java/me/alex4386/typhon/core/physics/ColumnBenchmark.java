package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What solving one eruption column costs, uncached: buoyant columns, a partial collapse, a wet one, in wind. */
@Tag("benchmark")
class ColumnBenchmark {
    private static final int SOLVES = 200;

    @Test
    void columnSolveCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("ColumnBenchmark", String.format("%-40s %12s", "case", "µs/solve"));
        Column.Air windy = ColumnTest.windy(20);
        Object[][] cases = {
                {"buoyant 1e5 kg/s, calm", ColumnTest.source(1e5, 0.03, 0), Column.Air.STANDARD},
                {"Plinian 1e8 kg/s, wind", ColumnTest.source(1e8, 0.04, 0), windy},
                {"partial collapse 1e9 kg/s, 1 % gas", ColumnTest.source(1e9, 0.01, 0), Column.Air.STANDARD},
                {"wet 1e6 kg/s, water ratio 0.5", ColumnTest.source(1e6, 0.03, 0.5e6), Column.Air.STANDARD},
        };
        double worst = 0;
        for (Object[] c : cases) {
            Column.Source s = (Column.Source) c[1];
            Column.Air air = (Column.Air) c[2];
            long ns = BenchmarkReport.best(5, () -> {
                // slightly different sources, so that every solve is a full one
                for (int i = 0; i < SOLVES; i++) Column.uncached(s.scaled(1 + 0.02 * i), air);
            });
            double us = ns / 1e3 / SOLVES;
            worst = Math.max(worst, us);
            report.row("%-40s %12.1f", c[0], us);
        }
        report.write();
        // a solve sits on the conduit's step at a cache miss: it must stay well under the 2 ms tick budget
        assertTrue(worst < 1500, "worst " + worst + " µs a solve");
    }
}
