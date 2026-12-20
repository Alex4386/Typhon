package me.alex4386.typhon.core.products.flank;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What a flank search costs (products plan P22b): the search on a worker over the largest grid a volcano gets, and the
 * snapshot on the world's thread per column copied.
 */
@Tag("benchmark")
class FlankStabilityBenchmark {
    @Test
    void searchAndSnapshotCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("FlankStabilityBenchmark", String.format("%-48s %14s", "case", "value"));
        // the search: Scoops3D's 30° dry cone on the largest grid, 128 columns on a side
        double base = FlankSearchTest.H / Math.tan(Math.toRadians(30)), cell = 2 * base / (FlankSnapshot.MAX_CELLS - 2 * FlankSnapshot.BUFFER);
        FlankColumns g = FlankSearchTest.cone(30, cell);
        FlankSearch.Result[] last = new FlankSearch.Result[1];
        long ns = BenchmarkReport.best(3, () -> last[0] = new FlankSearch().search(g, 0, 0, Math.PI * base * base));
        FlankSearch.Result r = last[0];
        report.row("%-48s %14d", "grid columns on a side", g.nx);
        report.row("%-48s %14.3f", "search (s)", ns / 1e9);
        report.row("%-48s %14d", "lattice nodes", r.nodes);
        report.row("%-48s %14d", "spheres", r.spheres);
        report.row("%-48s %14d", "masses solved", r.masses);
        report.row("%-48s %14.1f", "µs per sphere", ns / 1e3 / r.spheres);
        report.row("%-48s %14.4f", "global F (chart 2.329)", r.global.f());
        // searching again (P22c): a 12 × 12 patch of columns on the flank loses a fifth of its cohesion
        long[] again = new long[2];
        long ns2 = BenchmarkReport.best(3, () -> {
            FlankSearch.Result whole = new FlankSearch().search(g.copy(), 0, 0, Math.PI * base * base);
            FlankColumns fine = whole.state.fine;
            int[] changed = new int[144];
            for (int k = 0; k < 144; k++) {
                int i = fine.nx * 3 / 4 + k % 12, j = fine.ny / 2 + k / 12, c = i + j * fine.nx;
                changed[k] = c;
                fine.cohesion[c] *= 0.8;
            }
            long t0 = System.nanoTime();
            FlankSearch.Result u = new FlankSearch().update(whole.state, changed, java.util.List.of());
            again[0] = System.nanoTime() - t0;
            again[1] = u.nodes;
        });
        report.row("%-48s %14.3f", "search again, 144 columns changed (s)", again[0] / 1e9);
        report.row("%-48s %14d", "lattice nodes searched again", again[1]);
        // the snapshot on the world's thread: rays and columns of the 300 m cone, in pieces of 1000 units
        FlankStabilityTest.Cone world = new FlankStabilityTest.Cone();
        long[] columns = {0};
        long snap = BenchmarkReport.best(5, () -> {
            FlankSnapshot s = new FlankSnapshot(1, 0, 0, FlankStabilityTest.SCALE, world);
            while (!s.step(StepBudget.ofUnits(1000))) {}
            columns[0] = (long) s.n * s.n;
        });
        report.row("%-48s %14d", "snapshot columns", columns[0]);
        report.row("%-48s %14.3f", "snapshot, all pieces (ms)", snap / 1e6);
        report.row("%-48s %14.3f", "snapshot µs per column (rays included)", snap / 1e3 / columns[0]);
        report.write();
        assertTrue(ns / 1e9 < 60, "search " + ns / 1e9 + " s");
    }
}
