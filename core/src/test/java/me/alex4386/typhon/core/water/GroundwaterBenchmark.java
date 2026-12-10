package me.alex4386.typhon.core.water;

import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;

/** What the groundwater costs: per column stepped, with a hundred thousand columns, asleep, and per hydrothermal pass. Reports; asserts no timing. */
class GroundwaterBenchmark {
    /** Patches side by side over rolling ground with ponds in the hollows, every floor observed. */
    private static GroundwaterTest.Rig field(GeoScale scale, int patchesPerSide) {
        GroundwaterTest.Rig rig = new GroundwaterTest.Rig(scale);
        for (int px = 0; px < patchesPerSide; px++) for (int pz = 0; pz < patchesPerSide; pz++) rig.water.claim(px << 8, pz << 8);
        int side = patchesPerSide << 8;
        for (int z = 2; z < side; z += 4) {
            for (int x = 2; x < side; x += 4) {
                int floor = 90 + (int) Math.round(12 * Math.sin(x * 0.021) * Math.cos(z * 0.017));
                boolean pond = floor <= 80;
                rig.surface.observe(x, z, floor, pond);
                rig.water.observed(x, z, floor, pond ? 81 - floor : 0, GroundwaterTest.ROCK);
            }
        }
        return rig;
    }

    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("groundwater",
                "case                                         patches    columns   patch steps   ns/column step   patch steps/ms");
        Object[][] cases = {
                {"relaxing, 4-block columns (4096 per patch)", GroundwaterTest.FINE, 5},
                {"relaxing, 1-block columns (65536 per patch)", new GeoScale(10, 10, 63, 1), 2},
                {"relaxing, 16-block columns (256 per patch)", GroundwaterTest.COARSE, 20},
        };
        for (Object[] c : cases) {
            GeoScale scale = (GeoScale) c[1];
            int side = (int) c[2];
            // warm up on a small copy, then measure a fresh field over the same number of looks
            GroundwaterTest.Rig warm = field(scale, 1);
            warm.water.step(1, StepBudget.unlimited());
            for (int i = 0; i < 40; i++) warm.water.step(warm.water.nextDueS(), StepBudget.unlimited());
            GroundwaterTest.Rig rig = field(scale, side);
            long start = System.nanoTime();
            rig.water.step(1, StepBudget.unlimited()); // derives every patch: materials, bodies of water, transmissivities
            long derive = System.nanoTime() - start;
            long steps = rig.water.steps(), cellSteps = rig.water.cellSteps();
            start = System.nanoTime();
            for (int i = 0; i < 40; i++) rig.water.step(rig.water.nextDueS(), StepBudget.unlimited());
            long took = System.nanoTime() - start;
            int columns = 0;
            for (WaterPatch p : rig.water.patches()) columns += p.cells();
            report.row("%-44s %7d  %9d  %12d  %15.2f  %15.2f", c[0], rig.water.patchCount(), columns, rig.water.steps() - steps,
                    took / (double) (rig.water.cellSteps() - cellSteps), (rig.water.steps() - steps) / (took / 1e6));
            report.row("    deriving a patch (once, and when its surface or a setting changes): %.0f ns per column", derive / (double) columns);
            double[] balance = rig.water.balanceKg();
            report.row("    budget: stores %.6g kg, booked %.6g kg, difference %.2g of %.3g moved", balance[0], balance[1], balance[0] - balance[1], balance[2]);
        }

        // asleep: a hundred thousand columns that hardly move, per server tick
        GroundwaterTest.Rig quiet = field(GroundwaterTest.FINE, 5);
        quiet.settings.set(me.alex4386.typhon.core.settings.Settings.WATER_RAIN_MAX, 0);
        quiet.water.farField = false;
        double[] clock = {1};
        quiet.water.step(1, StepBudget.unlimited());
        for (int i = 0; i < 4000 && quiet.water.nextDueS() < 1e12; i++) quiet.water.step(clock[0] = quiet.water.nextDueS(), StepBudget.unlimited());
        long steps = quiet.water.steps();
        long perCall = BenchmarkReport.best(20, () -> {
            for (int i = 0; i < 1000; i++) quiet.water.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("102 400 columns gone quiet, per tick: %.1f ns (%d patch steps in 20 000 ticks, steps of %.3g s)", perCall / 1000.0,
                quiet.water.steps() - steps, quiet.water.patch(0, 0).stepS());
        GroundwaterTest.Rig empty = new GroundwaterTest.Rig(GroundwaterTest.FINE);
        long none = BenchmarkReport.best(20, () -> {
            for (int i = 0; i < 100_000; i++) empty.water.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("a world with no groundwater patch, per tick: %.1f ns", none / 100_000.0);
        long read = BenchmarkReport.best(20, () -> {
            double sum = 0;
            for (int i = 0; i < 100_000; i++) sum += quiet.water.headM(i & 1023, (i >> 3) & 1023);
            if (sum != sum) throw new AssertionError();
        });
        report.row("headM, per read: %.1f ns in a patch", read / 100_000.0);

        // the hydrothermal pass: one chunk of heat cells, six sections deep, boiling in the middle
        for (GeoScale scale : new GeoScale[] {GroundwaterTest.FINE, new GeoScale(10, 10, 63, 1)}) {
            GroundwaterTest.Rig rig = new GroundwaterTest.Rig(scale);
            HeatField heat = new HeatField(rig.surface, rig.domains, (x, z) -> rig.domain, rig.settings, null, null);
            heat.halo = false;
            heat.maxLagS = Double.MAX_VALUE;
            Groundwater water = new Groundwater(rig.surface, rig.domains, (x, z) -> rig.domain, rig.settings, heat, null);
            water.bottomY(() -> -64);
            water.claim(0, 0);
            byte scoria = (byte) BlockKind.SCORIA.ordinal();
            for (int z = 2; z < 256; z += 4) for (int x = 2; x < 256; x += 4) {
                rig.surface.observe(x, z, 66, false);
                water.observed(x, z, 66, 0, scoria);
            }
            byte[] kinds = new byte[4096];
            for (int sy = -1; sy <= 4; sy++) {
                heat.claim(Keys.section(0, sy, 0), rig.domain);
                for (int y = 0; y < 16; y++) Arrays.fill(kinds, y << 8, (y + 1) << 8, (sy << 4) + y <= 66 ? scoria : (byte) BlockKind.AIR.ordinal());
                heat.sectionObserved(Keys.section(0, sy, 0), kinds);
            }
            int step = 1 << rig.domain.shift;
            for (int x = 0; x < 16; x += step) for (int z = 0; z < 16; z += step) for (int y = 40; y < 60; y++)
                heat.addJ(x, y, z, 400 * 1500 * 900.0 * rig.domain.grid.volumeM3(y));
            double[] t = {0};
            for (int i = 0; i < 20; i++) {
                heat.step(t[0] += 512, StepBudget.unlimited());
                water.step(t[0], StepBudget.unlimited());
            }
            long passes = water.hydrothermal.passes;
            long pass = BenchmarkReport.best(10, () -> {
                for (int i = 0; i < 50; i++) water.hydrothermal.chunk(0, 0, 64, water, (x, z, steam, condensed, boiling, topC, topG, area) -> {});
            });
            int columns = (16 >> rig.domain.shift) * (16 >> rig.domain.shift);
            report.row("hydrothermal pass over one chunk, %d columns of 96 cells: %.0f ns per pass, %.1f ns per cell (%d passes in the warm-up)", columns,
                    pass / 50.0, pass / 50.0 / (columns * 96), passes);
        }
        report.write();
    }
}
