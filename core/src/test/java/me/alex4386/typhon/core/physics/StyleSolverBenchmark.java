package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What one {@code /typhon … style} costs: the solver runs on the server thread when a user asks. */
@Tag("benchmark")
class StyleSolverBenchmark {
    @Test
    void solveCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("StyleSolverBenchmark",
                String.format("%-14s %-12s %10s %10s %12s %10s", "style", "magma", "ms/solve", "margin", "kg/s", "result"));
        for (boolean fixed : new boolean[] {false, true}) {
            StyleSolver.Conditions at = StyleSolverTest.conditions(fixed);
            for (Style target : Style.values()) {
                StyleSolver.Result[] result = new StyleSolver.Result[1];
                long ns = BenchmarkReport.best(3, () -> result[0] = StyleSolver.solve(target, null, Double.NaN, VentEnvironment.DRY, at, StyleSolverTest.BASALT));
                if (result[0] instanceof StyleSolver.StyleSolution s)
                    report.row("%-14s %-12s %10.2f %10.3f %12.3e %10s", target, fixed ? "kept" : "solved", ns / 1e6, s.margin(), s.predicted().massRateKgPerS, "found");
                else report.row("%-14s %-12s %10.2f %10s %12s %10s", target, fixed ? "kept" : "solved", ns / 1e6, "-", "-", "infeasible");
            }
        }
        report.write();
    }
}
