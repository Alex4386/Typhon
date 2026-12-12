package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What the slow system costs and how fast it lives: the numbers the design asks to be measured
 * rather than assumed. The rig is one volcano under a density step with a small source (1e9 m³),
 * so that its cycles are years; a default source (1e10 m³ at 0.05 m³/s) lives hundreds of times slower.
 */
@Tag("benchmark")
class PlumbingBenchmark {
    /** Wall time each sprint is given (s): the benchmark reports how far that gets, it does not wait for the years. */
    private static final double WALL_S = 12;

    @Test
    void slowSystem() throws IOException {
        BenchmarkReport report = new BenchmarkReport("PlumbingBenchmark", String.format("%-44s %s", "measure", "value"));

        // 1. time to the first reservoir, and what a sprint costs on the way
        PlumbingRig rig = new PlumbingRig().step(-2500).observe(40).dynamics(3, 1e9);
        Plumbing p = rig.plumbing;
        double supplySilica = p.site().supply.silicaWt();
        p.sprint(rig.settings.get(Settings.GAIA_SITE_AGE), true, true);
        long t0 = System.nanoTime();
        double firstBodyY = Double.NaN, firstBodyWallS = Double.NaN, paceSum = 0, slowestTickMs = 0;
        int ticks = 0;
        while (p.sprintStatus() != null && (System.nanoTime() - t0) / 1e9 < WALL_S) {
            long tick = System.nanoTime();
            rig.tick(0.05);
            slowestTickMs = Math.max(slowestTickMs, (System.nanoTime() - tick) / 1e6);
            ticks++;
            if (p.sprintStatus() != null) paceSum += p.sprintStatus().pace();
            if (firstBodyY != firstBodyY) {
                for (Reservoir r : p.reservoirs()) {
                    if (r.cells() < 8) continue;
                    firstBodyY = p.ageS / Plumbing.YEAR_S;
                    firstBodyWallS = (System.nanoTime() - t0) / 1e9;
                }
            }
        }
        double wallS = (System.nanoTime() - t0) / 1e9, years = p.ageS / Plumbing.YEAR_S;
        report.row("%-44s %.2f y of volcano time (%.1f s of wall time)", "time to the first reservoir (8 cells)", firstBodyY, firstBodyWallS);

        // 2. silica drift: how far the bodies and what erupts have moved from what is supplied
        double evolved = supplySilica, molten = 0;
        for (Reservoir r : p.reservoirs()) {
            evolved = Math.max(evolved, r.magma.silicaWt());
            molten += r.volumeM3;
        }
        report.row("%-44s %.1f y of gaia.siteAge = %.0f y lived in %.0f s", "history a sprint gets through", years, rig.settings.get(Settings.GAIA_SITE_AGE), wallS);
        report.row("%-44s supply %.1f wt%%, most evolved body %.1f wt%% (%.2e m3 molten, %d bodies)", "silica drift over that history", supplySilica, evolved,
                molten, p.reservoirs().size());
        report.row("%-44s %d recorded, %.3e m3 erupted of %.3e m3 supplied, %.3e m3 frozen", "eruptions inside the sprint", p.agedEruptions().size(),
                p.budget().get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME), p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME),
                p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME));

        // 3. time-scale separation: volcano seconds lived per second of the world's clock (20 ticks a second)
        report.row("%-44s %.3g : 1 (mean pace %.0f, %d ticks of 0.05 s)", "time-scale separation in a sprint", p.ageS / (ticks * 0.05), paceSum / Math.max(1, ticks), ticks);
        report.row("%-44s %.3f ms mean, %.1f ms worst, %.2f s per volcano year", "sprint cost per tick", wallS * 1e3 / ticks, slowestTickMs, wallS / years);
        report.row("%-44s %d magma cells in %d sections, %d heat sections, %d relabels", "state at the end", rig.world.cells.cellsUsed(), rig.world.cells.sectionCount(),
                rig.heat.sectionCount(), rig.world.relabels());
        report.row("%-44s %.3e of what was supplied", "volume the books do not account for", Math.abs(rig.volumeGap()) / p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME));

        // 4. one large sill pulse: 1e9 m³ put in at once, 2 km down, ticked within a server's budget (budget.tickMillis).
        // The crust it breaks is a cascade of about a million cells: unbudgeted, its first tick takes minutes and holds them all
        PlumbingRig pulse = new PlumbingRig().crust(-1500).observe(40);
        long tickNanos = (long) (pulse.settings.get(Settings.BUDGET_TICK_MILLIS) * 1e6);
        long put = System.nanoTime();
        pulse.plumbing.intrude(Plumbing.Intrusion.SILL, 1e9, 2000);
        double worst = 0;
        int handed = -1;
        for (int i = 0; i < 2000; i++) {
            long tick = System.nanoTime();
            pulse.tick(60, tickNanos);
            worst = Math.max(worst, (System.nanoTime() - tick) / 1e6);
            if (handed < 0 && pulse.plumbing.sills().isEmpty()) handed = i;
        }
        report.row("%-44s %.1f ms worst tick (budget %.1f ms), %.0f ms for 2000 ticks, cells after tick %d: %d cells, %d bodies", "one sill pulse of 1e9 m3",
                worst, tickNanos / 1e6, (System.nanoTime() - put) / 1e6, handed, pulse.world.cells.cellsUsed(), pulse.plumbing.reservoirs().size());

        // 5. the same volcano at rest on the world's clock: what a tick costs when nothing is asked of it
        PlumbingRig idle = new PlumbingRig().crust(-1500).observe(40).dynamics(0.05, 1e12);
        idle.run(100, 0.05);
        long idleNs = BenchmarkReport.best(3, () -> idle.run(2000, 0.05));
        report.row("%-44s %.4f ms per tick", "a filling source, nothing else (speed 1)", idleNs / 2000 / 1e6);
        report.write();
    }
}
