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
        BenchmarkReport report = new BenchmarkReport("BombBenchmark", String.format("%-24s %10s %12s %14s %14s %12s %12s", "style", "patterns",
                "ms/pattern", "µs/trajectory", "columns", "µs/column", "MB/pattern"));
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
                    report.row("%-24s %10d %12.2f %14.2f %14d %12.3f %12.2f", style, b.patterns, perPattern, perTrajectory, b.columnsBooked, perColumn,
                            b.largestPatternBytes / 1e6);
                    // a pattern is worked out in budgeted pieces; the plan's estimate is about 10 ms for one
                    assertTrue(perPattern < 100, style + ": " + perPattern + " ms a pattern");
                }
            }
        }
        report.write();
    }

    /** What the event tier costs: one target looked up in every pattern of a pass, for a village of roofs and a few players. */
    @Test
    void hitTierCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("BombBenchmark hits", String.format("%-24s %8s %10s %14s %12s %12s", "style", "targets",
                "passes", "µs/target", "owed", "fired"));
        for (int pass = 0; pass < 2; pass++) {
            for (Style style : new Style[] {Style.STROMBOLIAN, Style.PLINIAN}) {
                PlumbingBombsTest.Run run = new PlumbingBombsTest.Run(rig -> {});
                me.alex4386.typhon.core.products.BombTargets t = new me.alex4386.typhon.core.products.BombTargets();
                int roofs = 0;
                for (int x = -60; x <= 60; x += 3) {
                    for (int z = -60; z <= 60; z += 3) {
                        t.roof(x, z, PlumbingBombsTest.TOP - 1, me.alex4386.typhon.core.products.BombImpact.Cladding.TIMBER, true);
                        roofs++;
                    }
                }
                java.util.UUID[] ids = new java.util.UUID[8];
                double[] xs = new double[8], ys = new double[8], zs = new double[8];
                for (int i = 0; i < 8; i++) {
                    ids[i] = new java.util.UUID(0, i);
                    xs[i] = 5.5 + 4 * i;
                    ys[i] = PlumbingBombsTest.TOP;
                }
                t.players(8, ids, xs, ys, zs, new boolean[8], new boolean[8]);
                run.bombs.targets(t);
                run.erupt(style, Double.NaN, 1);
                BombField b = run.bombs;
                int targets = roofs + 8;
                double perTarget = b.hitNanos / 1e3 / Math.max(1, b.hitPasses * targets);
                if (pass == 1) {
                    report.row("%-24s %8d %10d %14.3f %12.4g %12d", style, targets, b.hitPasses, perTarget, b.hitsOwedTotal, b.hitsFired);
                    assertTrue(perTarget < 50, style + ": " + perTarget + " µs a target");
                }
            }
        }
        report.write();
    }

    /** What the display tier costs: one drawn bomb flown to the end and its path sampled at every display tick. */
    @Test
    void drawnBombCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("BombDisplayBenchmark", String.format("%-24s %10s %12s %14s", "style", "drawn",
                "µs/bomb", "µs/tick"));
        for (int pass = 0; pass < 2; pass++) {
            PlumbingBombDisplayTest.Drawn drawn = new PlumbingBombDisplayTest.Drawn();
            PlumbingBombsTest.Run run = PlumbingBombDisplayTest.erupt(drawn, 1);
            BombField b = run.bombs;
            double perBomb = b.drawNanos / 1e3 / Math.max(1, b.drawn);
            double perTick = b.drawNanos / 1e3 / Math.max(1, drawn.tick);
            if (pass == 1) {
                report.row("%-24s %10d %12.2f %14.2f", Style.STROMBOLIAN, b.drawn, perBomb, perTick);
                // a drawn bomb is one trajectory: well under the mass tier's whole pattern
                assertTrue(perBomb < 1000, perBomb + " µs a drawn bomb");
            }
        }
        report.write();
    }
}
