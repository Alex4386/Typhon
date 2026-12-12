package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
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
     * it was, and after a load the sprint starts again. A save while it writes back keeps the column and the cursor, and the
     * write-back goes on after a load.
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

        // a save while the column is written back writes nothing more: it keeps the column and the cursor, and the write-back goes
        // on after a load, within the budget
        for (int i = 0; i < 100_000 && (p.coarse == null || !p.coarse.finished || p.coarse.writeLayer == 0); i++) p.step(1, new StepBudget(200_000));
        assertTrue(p.coarse != null && p.coarse.finished && p.coarse.writeLayer > 0, "the write-back is part way");
        int layer = p.coarse.writeLayer, ring = p.coarse.writeRing;
        rig.world.beforeSave();
        assertTrue(p.writingBack(), "the save forced nothing");
        assertEquals(layer, p.coarse.writeLayer);
        assertEquals(ring, p.coarse.writeRing);
        JsonObject writing = p.toJson();
        assertTrue(writing.getAsJsonObject("sprint").get("writing").isJsonObject(), "the save has the column");
        p.load(writing);
        assertTrue(p.writingBack(), "after the load the write-back goes on");
        assertEquals(layer, p.coarse.writeLayer);
        // a cancel does not finish it at once either
        p.cancelSprint();
        assertTrue(p.writingBack(), "a cancel lets the write-back finish within the budget");
        for (int i = 0; i < 100_000 && p.writingBack(); i++) p.step(1, new StepBudget(200_000));
        assertFalse(p.writingBack());
        assertNull(p.sprintStatus(), "the sprint ended");
        assertEquals(300 + 100, p.ageS / Plumbing.YEAR_S, 0.01);
        assertEquals(0, rig.volumeGap(), 1e-6 * p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the volume books close");
        PlumbingEnergyTest.Books k = PlumbingEnergyTest.books(rig);
        assertEquals(0, k.gap() / k.in(), 1e-5, "the energy books close");
    }

    /**
     * The heat field goes on while a coarse sprint runs, and a body can merge or freeze away. The excess
     * the sprint took from it is then the plumbing's own: a save has it, a cancel gives it to the
     * volcano's largest body, and nothing of it is lost.
     */
    @Test
    void excessTakenFromABodyThatIsGoneIsKept() {
        PlumbingRig rig = site();
        Plumbing p = rig.plumbing;
        rig.coarse(300);
        rig.run(200, 1);
        Reservoir body = p.reservoirs().getFirst();
        body.excessM3 += 1e5;
        body.changed();
        p.budget().add(MagmaBudget.MANUAL_IN, 1e5, body.magma);
        double excess = body.excessM3;

        p.sprint(100, true, false);
        for (int i = 0; i < 10_000 && (p.coarse == null || p.coarse.doneS == 0); i++) p.step(1, new StepBudget(200_000));
        assertTrue(p.coarse != null && !p.coarse.finished, "the sprint is under way");
        assertEquals(0, body.excessM3, "it took the excess");
        // the labelling drops the body's object (its cells are labelled again as a new one)
        rig.world.finder.forget(body);
        JsonObject saved = p.toJson();
        assertEquals(excess, saved.getAsJsonObject("state").get("coarseExcessM3").getAsDouble(), 1e-9, "the save has it as the plumbing's");
        p.cancelSprint();
        assertEquals(excess, p.coarseExcessM3, 1e-9, "the cancel keeps it");
        rig.run(200, 1);
        assertEquals(0, p.coarseExcessM3, "placed");
        double held = 0;
        for (Reservoir r : p.reservoirs()) held += r.excessM3;
        // what the wall's creep moved into the cells since is held there
        assertTrue(held >= excess * 0.99, "in a body: " + held);
        assertEquals(0, rig.volumeGap(), 1e-6 * p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "the volume books close");
    }

    /**
     * The write-back carries the column's composition into every cell that holds magma, whether its
     * volume changed or not: a body recharged for a century holds the recharge's mix, and the cells
     * hold what the column held.
     */
    @Test
    void theWriteBackCarriesTheColumnsComposition() {
        PlumbingRig rig = site();
        Plumbing p = rig.plumbing;
        rig.coarse(300);
        rig.run(200, 1);
        assertFalse(p.reservoirs().isEmpty(), "a body to recharge");
        CoarseSprint c = new CoarseSprint(p, rig.domain, 100, true);
        while (!c.finished) c.run(StepBudget.unlimited());
        while (!c.writeBack(StepBudget.unlimited())) {
            // all at once
        }
        MagmaCells cells = rig.world.cells;
        double columnWater = 0, cellWater = 0, columnSulfur = 0, cellSulfur = 0;
        int checked = 0;
        for (int i = 0; i <= c.writtenTop; i++) {
            int y = c.bottomY + i;
            for (int j = 0; j < c.rings; j++) {
                int k = i * c.rings + j;
                double v = (c.m[k] + c.pluton[k]) * c.perArea[i] * c.ringAreaM2[j];
                columnWater += v * c.water[k];
                columnSulfur += v * c.sulfur[k];
                for (int n = 0; n < c.ringX[j].length; n++) {
                    int x = c.ringX[j][n], z = c.ringZ[j][n];
                    MagmaCells.Section sec = cells.sectionAt(x, y, z);
                    if (sec == null) continue;
                    int cell = rig.domain.grid.cell(x, y, z);
                    if (!(sec.m[cell] > 0)) continue;
                    double vol = sec.m[cell] * rig.domain.grid.volumeM3(y);
                    cellWater += vol * sec.h2o[cell];
                    cellSulfur += vol * sec.sulfur[cell];
                    assertEquals(c.silica[k], sec.silica[cell], 1e-4 * c.silica[k], "silica at " + x + " " + y + " " + z);
                    assertEquals(c.water[k], sec.h2o[cell], 1e-4 * Math.max(1e-3, c.water[k]), "water at " + x + " " + y + " " + z);
                    assertEquals(c.sulfur[k], sec.sulfur[cell], 1e-4 * Math.max(1e-6, c.sulfur[k]), "sulfur at " + x + " " + y + " " + z);
                    checked++;
                }
            }
        }
        assertTrue(checked > 0, "cells with magma in the column");
        assertEquals(columnWater, cellWater, 1e-4 * columnWater, "the cells hold the column's water");
        assertEquals(columnSulfur, cellSulfur, 1e-4 * Math.max(1e-9, columnSulfur), "and its sulfur");
    }

    /** The write-back leaves each cell's own material: a column of sediment in the rings stays sediment where no magma became the majority. */
    @Test
    void theWriteBackKeepsEachCellsMaterial() {
        PlumbingRig rig = site();
        rig.tick(1);
        int[][] columns = {{12, 3}, {20, -7}, {30, 10}};
        int set = 0;
        for (int[] col : columns) {
            for (int y = PlumbingRig.BOTTOM_Y; y <= PlumbingRig.VENT_Y; y++) {
                rig.heat.material(col[0], y, col[1], BlockKind.SEDIMENT);
                if (rig.heat.material(col[0], y, col[1]) == BlockKind.SEDIMENT) set++;
            }
        }
        assertTrue(set > 0, "sediment set");
        rig.coarse(100);
        int kept = 0;
        for (int[] col : columns) {
            for (int y = PlumbingRig.BOTTOM_Y; y <= PlumbingRig.VENT_Y; y++) {
                MagmaCells.Section sec = rig.world.cells.sectionAt(col[0], y, col[1]);
                double m = sec == null ? 0 : sec.m[rig.domain.grid.cell(col[0], y, col[1])];
                BlockKind kind = rig.heat.material(col[0], y, col[1]);
                if (kind == null || m >= MagmaCells.MAJORITY) continue;
                assertEquals(BlockKind.SEDIMENT, kind, "at " + col[0] + " " + y + " " + col[1] + ", magma " + m);
                kept++;
            }
        }
        assertTrue(kept > 0, "cells checked");
    }

    /**
     * The column keeps its energy: what it holds over its background changed by what the plumbing gave
     * it and took, what the source's base conducted in, what it lost past its bounds, and where a cell
     * took another law. And the heat field, which books those, closes after the write-back.
     */
    @Test
    void theColumnKeepsItsEnergyAndTheFieldClosesAfterIt() {
        PlumbingRig rig = site();
        Plumbing p = rig.plumbing;
        rig.tick(1);
        CoarseSprint c = new CoarseSprint(p, rig.domain, 300, true);
        while (!c.finished) c.run(StepBudget.unlimited());
        double change = c.columnJ() - c.startJ, booked = c.deliveredJ - c.takenJ + c.bottomInJ - c.lostJ + c.materialJ;
        double flows = Math.abs(c.deliveredJ) + Math.abs(c.takenJ) + Math.abs(c.bottomInJ) + Math.abs(c.lostJ) + Math.abs(c.materialJ);
        System.out.printf("column: change %.6e booked %.6e (delivered %.3e taken %.3e base %.3e lost %.3e material %.3e)%n", change, booked,
                c.deliveredJ, c.takenJ, c.bottomInJ, c.lostJ, c.materialJ);
        assertTrue(c.lostJ > 0, "the column loses heat past its bounds");
        assertEquals(0, (change - booked) / flows, 1e-6, "the column's energy closes");

        PlumbingRig field = site();
        field.coarse(300);
        me.alex4386.typhon.core.heat.HeatBudget b = field.heat.budget;
        double through = Math.abs(b.sourceJ) + Math.abs(b.takenJ) + b.sourceConductedJ + Math.abs(b.deepJ) + Math.abs(b.materialJ);
        assertEquals(0, (field.heat.energyJ() - b.expectedJ()) / through, 1e-6, "the field's books close after the write-back");
    }
}
