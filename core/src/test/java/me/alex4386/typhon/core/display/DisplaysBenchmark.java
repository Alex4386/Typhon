package me.alex4386.typhon.core.display;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.BenchmarkReport;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

/**
 * What planning the displays costs: 300 bombs in flight (the research's load per vent) for 50 players
 * without the mod around them. Reports; asserts no timing.
 */
@Tag("benchmark")
class DisplaysBenchmark {
    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("displays", "case                                                    value");
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "bench", null, WorldProfile.NONE);
        Displays d = new Displays(settings);
        int players = 50;
        UUID[] ids = new UUID[players];
        for (int i = 0; i < players; i++) {
            ids[i] = new UUID(7, i);
            d.viewer(ids[i]).at(i % 10 * 15 - 75, 70, i / 10 * 15 - 40, i * 37f, 0, 160);
        }
        VirtualDisplay.Out sink = new VirtualDisplay.Out() {
            @Override
            public void spawn(int id, DisplayLook look, double x, double y, double z, int period) {}

            @Override
            public void data(int id, DisplayLook look, int period) {}

            @Override
            public void move(int id, double x, double y, double z) {}

            @Override
            public void remove(int[] ids) {}
        };
        for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) {
            for (UUID id : ids) d.seen(d.viewer(id));
            d.tick(t, StepBudget.unlimited());
        }
        d.test(300, 0, 64, 0, Long.MAX_VALUE);
        long total = 0, worst = 0, ticks = 600, drain = 0;
        for (long t = Displays.JOIN_GRACE_TICKS; t < Displays.JOIN_GRACE_TICKS + ticks; t++) {
            for (UUID id : ids) d.seen(d.viewer(id));
            long s = System.nanoTime();
            d.tick(t, StepBudget.unlimited());
            long took = System.nanoTime() - s;
            total += took;
            worst = Math.max(worst, took);
            s = System.nanoTime();
            for (UUID id : ids) d.drain(id, sink);
            drain += System.nanoTime() - s;
        }
        long bytes = 0;
        for (UUID id : ids) bytes += d.find(id).bytes();
        report.row("plan, 300 displays, 50 players, mean a tick               %.3f ms", total / 1e6 / ticks);
        report.row("plan, worst tick                                          %.3f ms", worst / 1e6);
        report.row("drain, all players, mean a tick                           %.3f ms", drain / 1e6 / ticks);
        report.row("bytes a player a tick, mean                               %.0f", bytes / (double) players / ticks);
        report.row("displays dropped for lack of bandwidth                    %d", d.dropped);
        report.write();
    }
}
