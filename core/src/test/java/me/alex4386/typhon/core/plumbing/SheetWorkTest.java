package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.Keys;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A sheet's hand-over and a freeze are worked within the step budget, over as many steps as they need. */
class SheetWorkTest {
    private static PlumbingRig sill() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        rig.run(5, 60);
        return rig;
    }

    /** Steps only the plumbing, with a budget of a few work units, until the freeze is done. */
    private static int finishFreeze(PlumbingRig rig) {
        int steps = 0;
        while (rig.plumbing.freezing() || !rig.plumbing.handingOver().isEmpty()) {
            rig.clockS += 1;
            rig.world.step(rig.clockS, StepBudget.ofUnits(64));
            assertTrue(++steps < 1_000_000, "the freeze does not end");
        }
        return steps;
    }

    /** Volume the books took out of the volcano (held out less held in). */
    private static double booked(Plumbing p) {
        return p.budget().get(MagmaBudget.HELD_IN, MagmaBudget.VOLUME) - p.budget().get(MagmaBudget.HELD_OUT, MagmaBudget.VOLUME);
    }

    @Test
    void aFreezeIsWorkedOffInPiecesAndLeavesEveryCellAtItsSolidus() {
        PlumbingRig rig = sill();
        Plumbing p = rig.plumbing;
        double held = p.heldM3() - booked(p);
        p.freeze();
        assertTrue(p.sills().isEmpty() && p.dikes().isEmpty(), "the sheets leave their lists at once");
        assertTrue(p.freezing());
        assertEquals(held, p.heldM3() - booked(p), Math.abs(held) * 1e-9,
                "the magma being handed over is still the volcano's");
        assertTrue(finishFreeze(rig) > 1, "a small budget takes more than one step");
        int hot = 0;
        for (MagmaCells.Section sec : rig.world.cells.sections()) {
            CellGrid grid = sec.domain.grid;
            int n = grid.side, size = 1 << grid.shift;
            for (int i = 0; i < sec.m.length; i++) {
                if (!(sec.m[i] > 0)) continue;
                int x = (Keys.sectionX(sec.key) << 4) + (i % n) * size, y = (Keys.sectionY(sec.key) << 4) + i / grid.layer,
                        z = (Keys.sectionZ(sec.key) << 4) + (i % grid.layer / n) * size;
                if (rig.heat.temperatureC(x, y, z) > PhaseModel.solidusC(sec.silica[i], sec.h2o[i])) hot++;
            }
        }
        assertEquals(0, hot, "every cell is at or under its solidus");
    }

    @Test
    void aFreezeUnderWayIsSavedAndGoesOnAfterALoad() throws IOException {
        PlumbingRig rig = sill();
        Plumbing p = rig.plumbing;
        p.freeze();
        rig.clockS += 1;
        rig.world.step(rig.clockS, StepBudget.ofUnits(64));
        assertTrue(p.freezing() || !p.handingOver().isEmpty(), "one small step does not finish it");
        double held = p.heldM3();
        JsonObject saved = p.toJson();
        assertTrue(saved.has("leftover"));
        p.load(saved);
        assertEquals(held, p.heldM3(), Math.max(1, held) * 1e-9, "what is not handed over yet is kept");
        finishFreeze(rig);
        assertFalse(p.toJson().has("leftover"));
    }
}
