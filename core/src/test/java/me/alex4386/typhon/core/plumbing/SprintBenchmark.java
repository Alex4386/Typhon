package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the coarse sprint costs: 10 000 years of the default site (a 1e10 m³ source at 0.05 m³/s
 * under the default crust). The plan's target is under 10 s of wall time for the model and its
 * write-back together. It is an acceptance item, and the forecast's horizon rests on it, so when the
 * benchmark runs it asserts the target and that the ticked sprint's books close.
 */
@Tag("benchmark")
class SprintBenchmark {
    private static final double YEARS = 10_000;
    private static final double TARGET_WALL_S = 10;

    @Test
    void tenThousandYearsOfTheDefaultSite() throws IOException {
        BenchmarkReport report = new BenchmarkReport("SprintBenchmark", String.format("%-44s %s", "measure", "value"));
        PlumbingRig rig = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        rig.tick(1);
        Plumbing p = rig.plumbing;

        long t0 = System.nanoTime();
        CoarseSprint c = new CoarseSprint(p, rig.domain, YEARS, true);
        double readS = (System.nanoTime() - t0) / 1e9;
        t0 = System.nanoTime();
        while (!c.finished) c.run(StepBudget.unlimited());
        double modelS = (System.nanoTime() - t0) / 1e9;
        t0 = System.nanoTime();
        while (!c.writeBack(StepBudget.unlimited())) {
            // the unlimited budget writes everything at once
        }
        double writeS = (System.nanoTime() - t0) / 1e9;
        double total = readS + modelS + writeS;

        report.row("%-44s %.0f y lived, %d layers x %d rings (%.0f m wide), %d cell columns", "the column", c.doneS / Plumbing.YEAR_S, c.layers, c.rings, c.width,
                columns(c));
        report.row("%-44s read %.3f s, model %.3f s, write-back %.3f s", "wall time", readS, modelS, writeS);
        report.row("%-44s %.2f s of %.0f s (%s)", "against the target", total, TARGET_WALL_S, total < TARGET_WALL_S ? "met" : "missed");
        report.row("%-44s %d pulses, %d sills, %d eruptions recorded", "events", c.pulses, c.sills, c.eruptions.size());
        report.row("%-44s %.3e m3 supplied, %.3e m3 erupted, %.3e m3 frozen", "books", c.budget.get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME),
                c.budget.get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME), c.budget.get(MagmaBudget.FROZEN, MagmaBudget.VOLUME));
        report.row("%-44s %d magma cells, %d heat sections", "the world after the write-back", rig.world.cells.cellsUsed(), rig.heat.sectionCount());

        // the same sprint through the plumbing, ticked as a server ticks it: what is held where, and whether the books close
        PlumbingRig ticked = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        t0 = System.nanoTime();
        ticked.coarse(YEARS);
        double tickedS = (System.nanoTime() - t0) / 1e9;
        Plumbing q = ticked.plumbing;
        double supplied = q.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME);
        PlumbingEnergyTest.Books books = PlumbingEnergyTest.books(ticked);
        report.row("%-44s %.2f s", "the sprint ticked through the plumbing", tickedS);
        report.row("%-44s %.3e m3 molten in %d bodies, %.3e m3 in the source, %.3e m3 excess", "held", ticked.moltenM3(), q.reservoirs().size(),
                q.source().storedM3, q.coarseExcessM3);
        report.row("%-44s volume %.2e, energy %.2e of what came in", "what the books do not account for", Math.abs(ticked.volumeGap()) / supplied,
                Math.abs(books.gap()) / books.in());
        report.write();
        assertTrue(total < TARGET_WALL_S, String.format("10 000 y took %.2f s, the target is %.0f s", total, TARGET_WALL_S));
        assertEquals(0, ticked.volumeGap(), 1e-6 * supplied, "the volume books close");
        assertEquals(0, books.gap() / books.in(), 1e-5, "the energy books close");
    }

    private static int columns(CoarseSprint c) {
        int n = 0;
        for (int[] ring : c.ringX) n += ring.length;
        return n;
    }
}
