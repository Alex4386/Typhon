package me.alex4386.typhon.core.lava;

import static me.alex4386.typhon.core.lava.LavaFieldTest.BASALT;
import static me.alex4386.typhon.core.lava.LavaFieldTest.SCALE;

import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.TerrainWorld;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What a host tick of lava costs by the size of the field and by how much of it moves: a sheet on a
 * plane (its rim moves), a channel on a slope (all of it moves), a ponded lake (none of it moves).
 * The budgets are off: the numbers are the work there is, not what {@link LavaConfig} would let through.
 */
@Tag("benchmark")
class LavaTickBenchmark {
    /** One host tick at the default {@code scale.time}. */
    private static final double TICK_S = 3.6;
    private static final int WARM_UP = 4, MEASURED = 6;

    @Test
    void tickCostBySizeAndMotion() throws IOException {
        BenchmarkReport report = new BenchmarkReport("LavaTickBenchmark",
                String.format("%-28s %9s %9s %9s %12s %14s %12s", "case", "cells", "active", "asleep", "ms/tick", "updates/tick", "ns/update"));
        for (int cells : new int[] {1_000, 10_000, 100_000}) {
            int side = (int) Math.round(Math.sqrt(cells));
            // a square sheet a metre thick on a plane
            measure(report, "sheet on a plane", new TerrainWorld((x, z) -> 100), 1.0, side, side, true);
            // a strip 20 columns wide down a slope of one block in three
            measure(report, "channel on a slope", new TerrainWorld((x, z) -> 2000 - Math.floorDiv(x, 3)), 1.0, cells / 20, 20, true);
            // a basin filled level, three metres deep
            measure(report, "ponded lake", new TerrainWorld((x, z) -> x >= 0 && x < side && z >= 0 && z < side ? 98 : 100), 3.0, side, side, true);
            if (cells == 100_000) {
                measure(report, "ponded lake, sleep off", new TerrainWorld((x, z) -> x >= 0 && x < side && z >= 0 && z < side ? 98 : 100),
                        3.0, side, side, false);
            }
        }
        report.write();
    }

    private static void measure(BenchmarkReport report, String name, TerrainWorld world, double thicknessM, int length, int width, boolean sleep) {
        LavaConfig config = LavaFieldTest.unbounded();
        config.sleep = sleep;
        LavaField field = LavaFieldTest.field(world, config);
        double volume = thicknessM * SCALE.columnAreaM2();
        for (int x = 0; x < length; x++) for (int z = 0; z < width; z++) field.add(x, z, volume, BASALT);
        int measured = length * width >= 50_000 ? MEASURED / 2 : MEASURED;
        for (int i = 0; i < WARM_UP; i++) tick(field, world);
        long updates = 0, start = System.nanoTime();
        for (int i = 0; i < measured; i++) {
            tick(field, world);
            updates += field.stats().cellUpdatesLastStep();
        }
        long nanos = System.nanoTime() - start;
        LavaField.Stats stats = field.stats();
        report.row("%-28s %9d %9d %9d %12.3f %14d %12.1f", name, stats.cells(), stats.activeCells(), stats.sleepingCells(),
                nanos / 1e6 / measured, updates / measured, updates == 0 ? 0 : (double) nanos / updates);
    }

    private static void tick(LavaField field, TerrainWorld world) {
        field.lava.advance(world, TICK_S);
        field.step(world, TICK_S);
    }
}
