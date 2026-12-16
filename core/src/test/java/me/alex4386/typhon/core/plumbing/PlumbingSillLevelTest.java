package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a sill opens: at the level of neutral buoyancy, and nowhere in rock the magma is buoyant in all the way. */
class PlumbingSillLevelTest {
    /**
     * The neutral-buoyancy sweep in the engine: a blade of magma put across a density step stops with
     * its head in the light rock and opens a sill at the step, the level its overpressure is greatest
     * at, wherever the step is put.
     */
    @Tag("long")
    @Test
    void sillsOpenAtTheLevelOfNeutralBuoyancy() {
        double surface = PlumbingRig.SCALE.elevationM(PlumbingRig.VENT_Y + 1);
        for (double boundary : new double[] {-1900, -1400, -900}) {
            PlumbingRig rig = new PlumbingRig().step(boundary).observe(40);
            Plumbing p = rig.plumbing;
            p.intrude(Plumbing.Intrusion.DIKE, 4e7, surface - (boundary + 50));
            Dike d = p.dikes().get(0);
            assertTrue(d.baseM < boundary - 3050 && d.tipM > boundary, "the blade spans the step: " + d.baseM + " to " + d.tipM);
            for (int i = 0; i < 2000 && d.state == Dike.State.PROPAGATING; i++) rig.tick(600);
            assertTrue(d.tipM < boundary + 2 * DikeMechanics.MIN_HEAD_M + 50, "it did not overshoot the step by more than its head: " + d.tipM);
            assertEquals(1, p.sillsOpened, "with the step at " + boundary + ": " + d.state + "/" + d.arrest + " " + d.baseM + ".." + d.tipM + " buoyancy to the step "
                    + DikeMechanics.buoyancyPa(p.site.crust, d.magma(rig.world.cells), d.baseM, boundary) + " V " + d.volumeM3);
            assertEquals(boundary, p.lastSillM, 1e-6);
            assertEquals(Dike.State.FEEDING_SILL, d.state);
            // the sill takes the dike's magma: the books still close
            rig.run(200, 600);
            assertTrue(p.sills().isEmpty() || p.sills().get(0).volumeM3 > 0);
            assertEquals(4e7, p.heldM3() + p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME) - p.budget().get(MagmaBudget.ASSIMILATED, MagmaBudget.VOLUME), 1);
            assertEquals(0, rig.volumeGap(), 1);
        }
        // the same blade in rock it is buoyant in all the way opens no sill at depth: it goes on up
        PlumbingRig buoyant = new PlumbingRig().uniform(BlockKind.DENSE_ROCK).observe(40);
        buoyant.plumbing.intrude(Plumbing.Intrusion.DIKE, 4e7, surface + 1600);
        double tip = buoyant.plumbing.dikes().get(0).tipM;
        buoyant.run(50, 600);
        assertEquals(0, buoyant.plumbing.sillsOpened);
        assertTrue(buoyant.plumbing.dikes().get(0).tipM > tip, "it rises");

        // no step, no trap: in rock the magma is buoyant in all the way it erupts without a sill at depth
        PlumbingRig dense = new PlumbingRig().uniform(BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
        dense.plumbing.sprint(30, false, true);
        for (int i = 0; i < 20_000 && dense.plumbing.sprintStatus() != null; i++) {
            dense.tick(1);
            assertTrue(dense.plumbing.sills().isEmpty());
        }
        assertNull(dense.plumbing.sprintStatus(), "the sprint ended at the eruption");
        assertEquals(1, dense.plumbing.conduits().size());
        assertTrue(dense.plumbing.conduits().get(0).dikeId > 0, "the conduit is the dike that arrived");
    }
}
