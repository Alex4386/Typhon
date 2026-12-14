package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.products.BombField;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What the bombs' mass tier costs: a landing pattern worked out (all its trajectories), and a column booked. */
@Tag("benchmark")
class BombBenchmark {
    @Test
    void bombPatternAndBookingCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("BombBenchmark", String.format("%-24s %10s %12s %14s %14s %12s", "style", "patterns",
                "ms/pattern", "µs/trajectory", "columns", "µs/column"));
        // the first run warms the JIT up; the second is measured
        for (int pass = 0; pass < 2; pass++) {
            for (Style style : new Style[] {Style.STROMBOLIAN, Style.PLINIAN}) {
                PlumbingBombsTest.Run run = new PlumbingBombsTest.Run(rig -> {});
                run.erupt(style, Double.NaN, 1);
                BombField b = run.bombs;
                double perPattern = b.planNanos / 1e6 / Math.max(1, b.patterns);
                double perTrajectory = b.planNanos / 1e3 / Math.max(1, b.trajectories);
                double perColumn = b.bookNanos / 1e3 / Math.max(1, b.columnsBooked);
                if (pass == 1) {
                    report.row("%-24s %10d %12.2f %14.2f %14d %12.3f", style, b.patterns, perPattern, perTrajectory, b.columnsBooked, perColumn);
                    // a pattern is worked out in budgeted pieces; the plan's estimate is about 10 ms for one
                    assertTrue(perPattern < 100, style + ": " + perPattern + " ms a pattern");
                }
            }
        }
        report.write();
    }
}
