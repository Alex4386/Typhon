package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.engine.StepBudget;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The coarse sprint against the exact one on the default site (a 1e10 m³ source at 0.05 m³/s under
 * the default crust), and what it leaves behind: books that close, a stop at the first eruption,
 * and saves that never hold half a sprint.
 */
class CoarseSprintTest {
    /**
     * Years of the comparison: by then the exact model has melted its body over the whole source
     * (before that its bottom heat reaches only the sections something else opened, so it is late).
     */
    private static final double YEARS = 600;

    static PlumbingRig site() {
        return new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
    }

    /** Molten volume, the depth of the highest roof under the surface, and the volume-weighted temperature of the bodies. */
    record Bodies(double volumeM3, double depthM, double temperatureC) {
        static Bodies of(PlumbingRig rig) {
            Plumbing p = rig.plumbing;
            double v = 0, top = Double.NEGATIVE_INFINITY, t = 0;
            for (Reservoir r : p.reservoirs()) {
                v += r.volumeM3;
                t += r.volumeM3 * r.magma.temperatureC();
                top = Math.max(top, r.topM);
            }
            return new Bodies(v, p.site().crust.surfaceM() - top, t / v);
        }
    }

    @Test
    void matchesTheExactModelWithinItsTolerances() {
        PlumbingRig exact = site();
        exact.sprint(YEARS);
        PlumbingRig coarse = site();
        coarse.coarse(YEARS);
        coarse.run(200, 1); // the cells written back are labelled into bodies
        Bodies e = Bodies.of(exact), c = Bodies.of(coarse);
        System.out.printf("exact %s, %d eruptions%ncoarse %s, %d eruptions%n", e, exact.plumbing.agedEruptions().size(), c, coarse.plumbing.agedEruptions().size());
        assertTrue(e.volumeM3() > 0 && c.volumeM3() > 0, "both hold a body");
        double ratio = c.volumeM3() / e.volumeM3();
        assertTrue(ratio <= Plumbing.COARSE_VOLUME_FACTOR && ratio >= 1 / Plumbing.COARSE_VOLUME_FACTOR, "volume: " + ratio);
        double depth = c.depthM() / e.depthM();
        assertTrue(depth <= Plumbing.COARSE_VOLUME_FACTOR && depth >= 1 / Plumbing.COARSE_VOLUME_FACTOR, "depth: " + depth);
        assertEquals(e.temperatureC(), c.temperatureC(), Plumbing.COARSE_TEMPERATURE_K, "mean temperature");
        int ne = exact.plumbing.agedEruptions().size(), nc = coarse.plumbing.agedEruptions().size();
        assertTrue(Math.abs(nc - ne) <= Math.max(1, Plumbing.COARSE_ERUPTION_SHARE * ne), "eruptions: " + nc + " against " + ne);
        assertEquals(YEARS, coarse.plumbing.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(0, coarse.volumeGap(), 1e-6 * coarse.plumbing.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the volume books close");
    }

    /** Not through: it stops where a dike would reach the surface, its source left at its limit, and the live model sends that dike. */
    @Test
    void stopsAtTheFirstEruptionAndTheLiveModelSendsIt() {
        PlumbingRig rig = site();
        Plumbing p = rig.plumbing;
        p.sprint(300, false, false);
        for (int i = 0; i < 1000 && p.sprintStatus() != null; i++) rig.tick(1);
        assertNull(p.sprintStatus());
        List<PlumbingEvent> events = new ArrayList<>();
        p.drainEvents(events::add);
        assertTrue(events.stream().anyMatch(e -> e instanceof PlumbingEvent.SprintEnded s && s.atEruption()), "it ended at an eruption");
        assertTrue(p.ageS / Plumbing.YEAR_S < 299, "it stopped early, at " + p.ageS / Plumbing.YEAR_S + " y");
        assertTrue(p.agedEruptions().isEmpty());
        boolean erupted = false;
        for (int i = 0; i < 20_000 && !erupted; i++) {
            rig.tick(10);
            erupted = !p.conduits().isEmpty();
        }
        assertTrue(erupted, "the dike the sprint stopped for reached the surface live");
        assertEquals(0, rig.volumeGap(), 1e-6 * p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME));
    }

    /**
     * Saved while it runs, the sprint keeps nothing of its column: the save has the bodies' excess where
     * it was, and after a load the sprint starts again. A save while it writes back finishes the write-back first.
     */
    @Test
    void savesNeverHoldHalfASprint() throws IOException {
        PlumbingRig rig = site();
        Plumbing p = rig.plumbing;
        rig.coarse(300);
        rig.run(200, 1);
        Reservoir body = p.reservoirs().getFirst();
        // a body that holds an elastic excess, for the coarse sprint to take (booked as magma put in by hand)
        body.excessM3 += 1e5;
        body.changed();
        p.budget().add(MagmaBudget.MANUAL_IN, 1e5, body.magma);
        double excess = body.excessM3;
        String before = p.toJson().toString();

        p.sprint(100, true, false);
        for (int i = 0; i < 10_000 && (p.coarse == null || p.coarse.doneS == 0); i++) p.step(1, new StepBudget(200_000));
        assertNotNull(p.coarse, "the sprint is under way");
        assertFalse(p.coarse.finished, "and not finished");
        assertEquals(0, body.excessM3, "it took the excess");
        JsonObject saved = p.toJson();
        assertFalse(saved.getAsJsonObject("sprint").get("exact").getAsBoolean());
        assertEquals(excess, saved.getAsJsonArray("reservoirs").get(0).getAsJsonObject().get("excessM3").getAsDouble(), 1e-9, "the save has it where it was");
        p.load(saved);
        assertNull(p.coarse, "nothing of the column is kept");
        assertEquals(100, p.sprintStatus().targetYears());
        assertEquals(0, p.sprintStatus().doneYears(), "it starts again");
        assertEquals(excess, rig.world.reservoir(body.id).excessM3, 1e-9);
        assertEquals(JsonParser.parseString(before).getAsJsonObject().get("budget"), saved.get("budget"), "a sprint under way booked nothing");

        // a save while the column is written back finishes the write-back first
        for (int i = 0; i < 100_000 && (p.coarse == null || !p.coarse.finished || p.coarse.writeLayer == 0); i++) p.step(1, new StepBudget(200_000));
        assertTrue(p.coarse != null && p.coarse.finished && p.coarse.writeLayer > 0, "the write-back is part way");
        rig.world.beforeSave();
        assertNull(p.sprintStatus(), "the sprint ended");
        assertEquals(300 + 100, p.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(0, rig.volumeGap(), 1e-6 * p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the volume books close");
        PlumbingEnergyTest.Books k = PlumbingEnergyTest.books(rig);
        assertEquals(0, k.gap() / k.in(), 1e-5, "the energy books close");
    }
}
