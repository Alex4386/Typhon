package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The energy of the plumbing closes ({@link EnergyBooks}) on a density step: sills, reservoirs and their recharge. */
class PlumbingEnergySillsTest {
    @Tag("long")
    @Test
    void sillsReservoirsAndRecharge() {
        PlumbingRig rig = new PlumbingRig().step(-2500).observe(40).dynamics(3, 1e9);
        for (int i = 0; i < 3; i++) {
            rig.sprint(2);
            EnergyBooks.closes(rig, (i + 1) * 2 + " y", EnergyBooks.TOLERANCE);
        }
    }
}
