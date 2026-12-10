package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.plumbing.ElasticFeed;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What stepping one conduit costs a tick: closed, and while it erupts. */
@Tag("benchmark")
class MagmaSystemBenchmark {
    private static final double TICK_S = 3.6;
    private static final int STEPS = 200_000;

    @Test
    void conduitStepCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("MagmaSystemBenchmark",
                String.format("%-36s %12s %16s", "case", "ns/step", "erupting steps"));
        long[] erupting = new long[1];

        long closed = BenchmarkReport.best(5, () -> {
            MagmaSystem system = new MagmaSystem(new MagmaSystemConfig());
            ElasticFeed feed = MagmaSystemTest.feed(MagmaSystemTest.BASALT, 5, 2e7);
            feed.open = false;
            erupting[0] = 0;
            for (int i = 0; i < STEPS; i++) if (system.step(TICK_S, feed, VentEnvironment.DRY).vent().massRateKgPerS > 0) erupting[0]++;
        });
        report.row("%-36s %12.1f %16d", "no open conduit", (double) closed / STEPS, erupting[0]);

        // an eruption every time the last one ended: the feed is pressurised again
        long active = BenchmarkReport.best(5, () -> {
            MagmaSystem system = new MagmaSystem(new MagmaSystemConfig());
            ElasticFeed feed = MagmaSystemTest.feed(MagmaSystemTest.BASALT, 5, 2e7);
            erupting[0] = 0;
            for (int i = 0; i < STEPS; i++) {
                if (!system.erupting) feed.overpressurePa = 2e7;
                if (system.step(TICK_S, feed, VentEnvironment.DRY).vent().massRateKgPerS > 0) erupting[0]++;
            }
        });
        report.row("%-36s %12.1f %16d", "erupting (pressurised when it ends)", (double) active / STEPS, erupting[0]);
        report.write();
    }
}
