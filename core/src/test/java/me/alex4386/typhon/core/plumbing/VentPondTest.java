package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The lava standing over a vent reaches its conduit (products P10, Wilson, Parfitt &amp; Head 1995): a pipe meets the
 * lava over its vent column, a fissure's slots each the mean over their own columns, to the centimetre.
 */
class VentPondTest {
    @Test
    void aPipeMeetsTheLavaOverItsVentColumn() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("crater", 0, 0);
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        assertEquals(0, rig.plumbing.environment(c, rig.domain).pondDepthM(), "no lava, no pond");
        rig.world.standingLava((x, z) -> x == 0 && z == 0 ? 3.004 : 0);
        VentEnvironment env = rig.plumbing.environment(c, rig.domain);
        assertEquals(3.0, env.pondDepthM(), 1e-12, "to the centimetre");
        assertNull(env.slotPondDepthM());
    }

    @Test
    void aFissuresSlotsEachMeetTheLavaOverTheirOwnColumns() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", 60, 0);
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        int n = c.segments().size();
        assertTrue(n > 2);
        // lava 2 m deep over the half of the line at z >= 0 (the strike runs along z)
        rig.world.standingLava((x, z) -> z >= 0 ? 2 : 0);
        VentEnvironment env = rig.plumbing.environment(c, rig.domain);
        assertEquals(0, env.pondDepthM(), "a fissure has no pipe's pond");
        double[] slots = env.slotPondDepthM();
        assertEquals(n, slots.length);
        for (int i = 0; i < n; i++) {
            Segment s = c.segments().get(i);
            if (s.z - s.lengthM / 2 / rig.domain.scale.metresPerBlock() >= 0) assertEquals(2, slots[i], 1e-12, "slot " + i + " under the lava");
            else if (s.z + s.lengthM / 2 / rig.domain.scale.metresPerBlock() < 0) assertEquals(0, slots[i], "slot " + i + " clear of it");
        }
        // the slots under the pond fountain lower
        ConduitInput in = new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, rig.config, c.fissure());
        Magma m = c.feed.magma();
        VentOutput clear = Conduit.solve(in, m, 3e6, env.withPond(0, null)), ponded = Conduit.solve(in, m, 3e6, env);
        assertTrue(clear.fountainKgPerS > 0, "it fountains");
        assertTrue(ponded.pondKgPerS > 0, "the jet takes in pond lava");
        assertEquals(clear.massRateKgPerS, ponded.massRateKgPerS, 1e-9 * clear.massRateKgPerS, "the flow is the same");
        for (int i = 0; i < n; i++) {
            if (slots[i] > 0 && clear.slotFountainHeightM(i) > 0) {
                assertTrue(ponded.slotFountainHeightM(i) < clear.slotFountainHeightM(i), "slot " + i);
            } else if (slots[i] == 0) {
                assertEquals(clear.slotFountainHeightM(i), ponded.slotFountainHeightM(i), 1e-9, "slot " + i + " out of the pond");
            }
        }
    }
}
