package me.alex4386.typhon.core.visual;

import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.RuntimeRig;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

/** What planning the visual feed costs for 100 players with the mod, half of them inspecting. Reports; asserts no timing. */
@Tag("benchmark")
class VisualFeedBenchmark {
    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("visual-feed", "case                                                    value");
        try (RuntimeRig rig = new RuntimeRig(64)) {
            rig.magma(-12, 30, -12, 11, 50, 11, 1, RuntimeRig.BASALT);
            rig.global.set(Settings.VISUAL_BYTES_PER_TICK, 1 << 20);
            rig.tick(20);
            VisualFeed feed = rig.runtime.feed;
            int players = 100;
            UUID[] ids = new UUID[players];
            Viewer[] viewers = new Viewer[players];
            for (int i = 0; i < players; i++) {
                ids[i] = UUID.randomUUID();
                viewers[i] = feed.viewer(ids[i]);
                viewers[i].mod(VisualProtocol.VERSION);
                viewers[i].at(i % 10 * 20 - 100, 101, i / 10 * 20 - 100, 160);
                viewers[i].look(true, i % 10, 100, i / 10);
                if (i % 2 == 0) rig.runtime.inspect.toggle(ids[i], true);
            }
            RuntimeRig.Received sink = new RuntimeRig.Received();
            long total = 0, worst = 0, ticks = 400;
            long start = rig.runtime.tickCount();
            for (long t = 0; t < ticks; t++) {
                for (Viewer v : viewers) feed.seen(v);
                long s = System.nanoTime();
                feed.tick(start + 1 + t);
                long took = System.nanoTime() - s;
                total += took;
                worst = Math.max(worst, took);
                for (UUID id : ids) feed.drain(id, sink);
                sink.messages.clear();
            }
            report.row("plan, 100 players (50 inspecting), mean a tick                %.3f ms", total / 1e6 / ticks);
            report.row("plan, worst tick                                              %.3f ms", worst / 1e6);
            report.row("bytes handed to the hosts a tick, all players                 %.0f", sink.bytes / (double) ticks);
            long state = 0, sub = 0;
            for (Viewer v : viewers) {
                state += v.bytes(VisualProtocol.STATE);
                sub += v.bytes(VisualProtocol.PLUMBING) + v.bytes(VisualProtocol.MAGMA_CELLS) + v.bytes(VisualProtocol.HEAT_SLICE) + v.bytes(VisualProtocol.GAS);
            }
            report.row("of which states / subsurface streams                          %d / %d bytes", state, sub);
            {
                var v = rig.volcano;
                long one = BenchmarkReport.best(50, () -> feed.state(v, 0, 0, 1));
                report.row("one volcano state built                                       %.1f us", one / 1e3);
                long plumbing = BenchmarkReport.best(50, () -> VisualProtocol.encode(feed.plumbing(v)));
                report.row("one plumbing message built and encoded                        %.1f us", plumbing / 1e3);
            }
        }
        report.write();
    }
}
