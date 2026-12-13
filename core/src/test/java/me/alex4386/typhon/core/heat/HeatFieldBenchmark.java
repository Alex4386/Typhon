package me.alex4386.typhon.core.heat;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/** What the heat field costs: per cell stepped, per section, with ten thousand sections, and per bulk read. Reports; asserts no timing. */
@Tag("benchmark")
class HeatFieldBenchmark {
    private static HeatField field(GeoScale scale, ScaleDomain[] out) {
        Domains domains = new Domains();
        ScaleDomain domain = domains.create(0, scale);
        domain.conductionSpeed(1000);
        out[0] = domain;
        HeatField field = new HeatField(new SurfaceModel(null), domains, (x, z) -> domain, HeatFieldTest.settings(), null, null);
        field.maxLagS = Double.MAX_VALUE;
        return field;
    }

    /** A block of nx × ny × nz sections under the surface, every cell warm, the middle hot. */
    private static HeatField block(GeoScale scale, int nx, int ny, int nz) {
        ScaleDomain[] domain = new ScaleDomain[1];
        HeatField field = field(scale, domain);
        field.halo = false;
        int step = 1 << domain[0].shift;
        for (int sx = 0; sx < nx; sx++) for (int sy = -ny; sy < 0; sy++) for (int sz = 0; sz < nz; sz++) {
            field.claim(Keys.section(sx, sy, sz), domain[0]);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z += step) for (int x = 0; x < 16; x += step) {
                int bx = (sx << 4) + x, by = (sy << 4) + y, bz = (sz << 4) + z;
                double kelvin = 5 + 200.0 / (1 + Math.abs(bx - nx * 8) + Math.abs(by + ny * 8) + Math.abs(bz - nz * 8));
                field.addJ(bx, by, bz, kelvin * HeatFieldTest.ROCK_RHO_C * domain[0].grid.volumeM3(by));
            }
        }
        return field;
    }

    @Test
    void report() throws IOException {
        BenchmarkReport report = new BenchmarkReport("heat-field", "case                                      sections      cells   section steps   ns/cell step   section steps/ms");
        Object[][] cases = {
                {"active, 10 m cubes (4096 cells/section)", HeatFieldTest.CUBES, 4, 4, 4},
                {"active, vanilla 4x1x4 (256 cells/section)", new GeoScale(10, 5000.0 / 117, 63, 1), 8, 4, 8},
                {"10 000 sections, vanilla 4x1x4", new GeoScale(10, 5000.0 / 117, 63, 1), 25, 16, 25},
        };
        for (Object[] c : cases) {
            int nx = (int) c[2], ny = (int) c[3], nz = (int) c[4];
            // warm up on a copy of the problem, then measure a fresh one over the same span of time
            block((GeoScale) c[1], Math.min(nx, 4), Math.min(ny, 4), Math.min(nz, 4)).step(3e5, StepBudget.unlimited());
            HeatField field = block((GeoScale) c[1], nx, ny, nz);
            long start = System.nanoTime();
            field.step(3e5, StepBudget.unlimited());
            long took = System.nanoTime() - start;
            report.row("%-41s %8d  %9d  %14d  %13.2f  %17.1f", c[0], field.sectionCount(), field.sectionCount() * (long) field.section(Keys.section(0, -1, 0)).cells(),
                    field.steps(), took / (double) field.cellSteps(), field.steps() / (took / 1e6));
        }

        // quiet: sections that hold nothing above their background and a world that holds no section
        ScaleDomain[] domain = new ScaleDomain[1];
        HeatField quiet = field(HeatFieldTest.CUBES, domain);
        quiet.halo = false;
        for (int i = 0; i < 1000; i++) quiet.claim(Keys.section(i % 32, -1 - i / 1024, i / 32), domain[0]);
        double[] clock = {0};
        long perCall = BenchmarkReport.best(20, () -> {
            for (int i = 0; i < 1000; i++) quiet.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("1000 sections at their background, per tick: %.1f ns (%d section steps in all)", perCall / 1000.0, quiet.steps());
        HeatField empty = field(HeatFieldTest.CUBES, domain);
        long none = BenchmarkReport.best(20, () -> {
            for (int i = 0; i < 100_000; i++) empty.step(clock[0] += 3.6, StepBudget.unlimited());
        });
        report.row("a world with no heat section, per tick: %.1f ns", none / 100_000.0);

        // the cost a host pays for one bulk read (the test world's; each host's own is in its game test log), and what the field does with it
        TestWorld world = new TestWorld();
        world.ground(0, 0, 63, 63, -64, 60);
        byte[] kinds = new byte[4096];
        long read = BenchmarkReport.best(20, () -> {
            for (int sx = 0; sx < 4; sx++) for (int sz = 0; sz < 4; sz++) for (int sy = -4; sy < 4; sy++) world.readSection(sx, sy, sz, kinds);
        });
        report.row("readSection, in-memory test world: %.0f ns per section", read / 128.0);
        TerrainWorld terrain = new TerrainWorld((x, z) -> 40 + (int) (12 * Math.sin(x * 0.11) * Math.cos(z * 0.07)));
        long readTerrain = BenchmarkReport.best(10, () -> {
            for (int sx = 0; sx < 4; sx++) for (int sz = 0; sz < 4; sz++) for (int sy = 0; sy < 4; sy++) terrain.readSection(sx, sy, sz, kinds);
        });
        report.row("readSection, generated terrain world: %.0f ns per section", readTerrain / 64.0);
        for (GeoScale scale : new GeoScale[] {HeatFieldTest.CUBES, new GeoScale(10, 5000.0 / 117, 63, 1)}) {
            HeatField observed = field(scale, domain);
            observed.halo = false;
            HeatSection sec = observed.claim(Keys.section(0, 0, 0), domain[0]);
            java.util.Arrays.fill(kinds, (byte) BlockKind.BASALT.ordinal());
            for (int i = 0; i < 4096; i += 7) kinds[i] = (byte) BlockKind.AIR.ordinal();
            long observe = BenchmarkReport.best(50, () -> {
                for (int i = 0; i < 100; i++) observed.sectionObserved(sec.key, kinds);
            });
            report.row("sectionObserved, %d cells per section: %.0f ns per section", sec.cells(), observe / 100.0);
        }
        report.write();
    }
}
