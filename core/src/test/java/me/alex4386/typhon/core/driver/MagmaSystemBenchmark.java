package me.alex4386.typhon.core.driver;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What stepping one volcano's magma system costs a host tick: dormant, and while it erupts. */
@Tag("benchmark")
class MagmaSystemBenchmark {
    private static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    private static final BlockPos FLOOR = new BlockPos(0, 64, 0);
    private static final double TICK_S = 3.6;
    private static final int STEPS = 200_000;

    private static final class World implements HostWorld {
        public int minY() { return -64; }
        public int maxY() { return 320; }
        public int surfaceY(int x, int z) { return 64; }
        public BlockKind kind(int x, int y, int z) { return y <= 64 ? BlockKind.ROCK : BlockKind.AIR; }
        public void place(int x, int y, int z, BlockKind kind) { }
    }

    @Test
    void driverStepCost() throws IOException {
        BenchmarkReport report = new BenchmarkReport("MagmaSystemBenchmark",
                String.format("%-36s %12s %16s", "case", "ns/step", "erupting steps"));
        World world = new World();
        long[] erupting = new long[1];

        long dormant = BenchmarkReport.best(5, () -> {
            EruptionDriver driver = new EruptionDriver();
            driver.config.supplyRateM3PerS = 0;
            erupting[0] = 0;
            for (int i = 0; i < STEPS; i++) if (driver.step(TICK_S, SCALE, world, () -> FLOOR).vent().massRateKgPerS > 0) erupting[0]++;
        });
        report.row("%-36s %12.1f %16d", "dormant, no supply", (double) dormant / STEPS, erupting[0]);

        long recharging = BenchmarkReport.best(5, () -> {
            EruptionDriver driver = new EruptionDriver();
            erupting[0] = 0;
            for (int i = 0; i < STEPS; i++) if (driver.step(TICK_S, SCALE, world, () -> FLOOR).vent().massRateKgPerS > 0) erupting[0]++;
        });
        report.row("%-36s %12.1f %16d", "recharging at the default supply", (double) recharging / STEPS, erupting[0]);

        // an eruption every time the last one ended: the wall is failed again
        long active = BenchmarkReport.best(5, () -> {
            EruptionDriver driver = new EruptionDriver();
            erupting[0] = 0;
            for (int i = 0; i < STEPS; i++) {
                if (!driver.system.erupting) driver.system.overpressurePa = driver.system.wallStrengthPa;
                if (driver.step(TICK_S, SCALE, world, () -> FLOOR).vent().massRateKgPerS > 0) erupting[0]++;
            }
        });
        report.row("%-36s %12.1f %16d", "erupting (wall failed when it ends)", (double) active / STEPS, erupting[0]);
        report.write();
    }
}
