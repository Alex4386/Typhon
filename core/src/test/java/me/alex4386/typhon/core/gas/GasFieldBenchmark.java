package me.alex4386.typhon.core.gas;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What the gas field costs: per cell of the surface layer, per column of gas rising underground, and when there is no gas. Reports; asserts no timing. */
@Tag("benchmark")
class GasFieldBenchmark {
    private static GasFieldTest.Rig seeping(int patchesPerSide, int every) {
        GasFieldTest.Rig rig = new GasFieldTest.Rig(false, false);
        int side = patchesPerSide << 8;
        for (int z = 2; z < side; z += 4) for (int x = 2; x < side; x += 4)
            rig.surface.observe(x, z, 70 + (int) Math.round(6 * Math.sin(x * 0.03) * Math.cos(z * 0.023)), false);
        for (int z = 2; z < side; z += every) for (int x = 2; x < side; x += every) {
            rig.gas.injectSurface(x, z, GasSpecies.CO2, 800, 0);
            rig.gas.injectSurface(x, z, GasSpecies.SO2, 4, 0);
        }
        return rig;
    }

    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("gas-field", "case                                              patches   layer steps   ns/cell step   layer steps/ms");
        Object[][] cases = {
                {"one patch of gas, 4096 cells of 40 m", 1, 4},
                {"sixteen patches, 65 536 cells", 4, 4},
                {"sixteen patches, a seep every 256 m", 4, 64},
        };
        for (Object[] c : cases) {
            seeping(1, 4).run(30, 1);
            GasFieldTest.Rig rig = seeping((int) c[1], (int) c[2]);
            long start = System.nanoTime();
            rig.run(60, 1);
            long took = System.nanoTime() - start;
            report.row("%-48s %8d  %12d  %13.2f  %15.2f", c[0], rig.gas.patchCount(), rig.gas.steps(), took / (double) rig.gas.cellSteps(),
                    rig.gas.steps() / (took / 1e6));
            report.row("    budget: CO2 held %.6g kg, booked %.6g kg", rig.gas.heldKg(GasSpecies.CO2), rig.gas.totalBudget().expectedHeldKg(GasSpecies.CO2));
        }

        // gas on its way up under ten thousand columns, per tick
        GasFieldTest.Rig rising = new GasFieldTest.Rig(false, false);
        for (int z = 2; z < 400; z += 4) for (int x = 2; x < 400; x += 4) {
            rising.surface.observe(x, z, 70, false);
            rising.gas.injectSubsurface(x, 20, z, GasSpecies.CO2, 1e6, 0);
        }
        double[] clock = {0};
        long perTick = BenchmarkReport.best(10, () -> {
            for (int i = 0; i < 2000; i++) rising.gas.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("10 000 columns of gas rising through rock, per tick: %.0f ns (a look every %.0f s of the clock)", perTick / 2000.0,
                GasField.MAX_RISE_STEP_S);
        rising.domain.transportSpeeds(1, 0); // nothing comes out: the cost of one look at every column
        long perLook = BenchmarkReport.best(10, () -> {
            for (int i = 0; i < 5; i++) rising.gas.step(clock[0] += 2 * GasField.MAX_RISE_STEP_S, StepBudget.unlimited());
        });
        report.row("one look at 10 000 columns of rising gas: %.1f ns per column", perLook / 5.0 / 10_000);

        GasFieldTest.Rig empty = new GasFieldTest.Rig(false, false);
        long none = BenchmarkReport.best(20, () -> {
            for (int i = 0; i < 100_000; i++) empty.gas.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("a world with no gas, per tick: %.1f ns", none / 100_000.0);
        GasFieldTest.Rig read = seeping(1, 4);
        read.run(10, 1);
        long ppm = BenchmarkReport.best(20, () -> {
            double sum = 0;
            for (int i = 0; i < 100_000; i++) sum += read.gas.ppm(GasSpecies.CO2, i & 255, 72, (i >> 4) & 255);
            if (sum != sum) throw new AssertionError();
        });
        report.row("ppm, per read: %.1f ns", ppm / 100_000.0);
        report.write();
    }
}
