package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What the lightning costs a tick: a conduit step's feed and the column phase's step, per erupting vent, at a Kelud-sized rate. */
@Tag("benchmark")
class LightningBenchmark {
    private static final int VENTS = 64, TICKS = 1000;

    @Test
    void lightningCostPerVentAndTick() throws IOException {
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "bench", null, WorldProfile.NONE);
        VentOutput out = LightningTest.out(1e8, LightningTest.PLINIAN);
        BenchmarkReport report = new BenchmarkReport("LightningBenchmark", String.format("%-40s %12s", "case", "µs/vent/tick"));
        double[] clock = {0};
        Lightning l = new Lightning();
        long ns = BenchmarkReport.best(5, () -> {
            for (int t = 0; t < TICKS; t++) {
                for (int v = 0; v < VENTS; v++) l.step(v, "main", v * 100, 100, 0, out, 20_000, 3.6, LightningTest.SCALE, settings);
                l.step(clock[0] += 3.6, StepBudget.unlimited());
                l.drainEffects((kind, x, y, z, intensity) -> {});
            }
        });
        double us = ns / 1e3 / TICKS / VENTS;
        report.row("%-40s %12.3f", "1e8 kg/s, " + VENTS + " vents", us);
        report.write();
        // O(1) a vent: far under the products engine's column share of a 2 ms tick
        assertTrue(us < 20, us + " µs a vent a tick");
    }
}
