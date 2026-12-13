package me.alex4386.typhon.core.inspect;

import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.RuntimeRig;
import me.alex4386.typhon.core.visual.VisualProtocol;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

/** What the inspect tool costs: one sample, one update of many players, the overlay square. Reports; asserts no timing. */
@Tag("benchmark")
class InspectBenchmark {
    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("inspect", "case                                                    value");
        try (RuntimeRig rig = new RuntimeRig(48)) {
            rig.magma(-8, 30, -8, 7, 50, 7, 1, RuntimeRig.BASALT);
            rig.tick(20);
            Inspector inspect = rig.runtime.inspect;
            InspectSample out = new InspectSample();
            int n = 100_000;
            long sample = BenchmarkReport.best(5, () -> {
                for (int i = 0; i < n; i++) inspect.sample(i % 64 - 32, 40 + i % 60, i / 64 % 64 - 32, out);
            });
            report.row("one sample (fields, magma, lava, plumbing)               %.0f ns", sample / (double) n);
            long cells = BenchmarkReport.best(20, () -> inspect.cells(InspectLayer.HEAT, 0, 40, 0));
            report.row("one overlay square of %d x %d cells (heat)                 %.3f ms", Inspector.OVERLAY_SIDE, Inspector.OVERLAY_SIDE, cells / 1e6);
            long magma = BenchmarkReport.best(20, () -> inspect.cells(InspectLayer.MAGMA, 0, 40, 0));
            report.row("one overlay square (magma)                                %.3f ms", magma / 1e6);

            UUID one = UUID.randomUUID();
            inspect.toggle(one, true);
            for (int p = 0; p < 4; p++) inspect.pin(one, p * 3, 60, p, null);
            InspectSession session = inspect.find(one);
            inspect.sample(0, 40, 0, session.last);
            int k = 5000; // enough calls for the JIT to compile what is measured
            long view = BenchmarkReport.best(5, () -> {
                for (int i = 0; i < k; i++) inspect.view(session, true);
            });
            report.row("one view built (action bar, bar, panel, 4 pins)           %.1f us", view / 1e3 / k);
            long state = BenchmarkReport.best(5, () -> {
                for (int i = 0; i < k; i++) VisualProtocol.encode(inspect.state(session, true));
            });
            report.row("one INSPECT message built and encoded (4 pins)            %.1f us", state / 1e3 / k);
            inspect.quit(one);

            for (int players : new int[] {1, 10, 100}) {
                UUID[] ids = new UUID[players];
                for (int i = 0; i < players; i++) {
                    ids[i] = UUID.randomUUID();
                    var v = rig.runtime.feed.viewer(ids[i]);
                    v.look(true, i % 32 - 16, 100 - i % 60, i / 32 - 2);
                    if (i % 2 == 0) v.mod(VisualProtocol.VERSION);
                    inspect.toggle(ids[i], true);
                    for (int p = 0; p < 4; p++) inspect.pin(ids[i], p * 3, 60, p, null);
                }
                int every = inspect.updateTicks();
                int rounds = Math.max(20, 2000 / players);
                long update = BenchmarkReport.best(5, () -> {
                    for (int i = 0; i < rounds; i++) inspect.tick((long) every * 20 * 7);
                }) / rounds;
                report.row("one update and pin pass, %3d players (half with the mod)   %.3f ms, %.1f us a player", players, update / 1e6,
                        update / 1e3 / players);
                for (UUID id : ids) {
                    inspect.quit(id);
                    rig.runtime.feed.remove(id);
                }
            }
        }
        report.write();
    }
}
