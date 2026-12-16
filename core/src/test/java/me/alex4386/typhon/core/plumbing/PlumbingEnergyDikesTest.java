package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The energy of the plumbing closes ({@link EnergyBooks}) on the default site: dikes that freeze, and a body melted over the source. */
class PlumbingEnergyDikesTest {
    @Tag("long")
    @Test
    void dikesThatFreezeAndABodyMeltedOverTheSource() {
        PlumbingRig rig = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        for (int i = 0; i < 4; i++) {
            rig.sprint(50);
            EnergyBooks.closes(rig, (i + 1) * 50 + " y", EnergyBooks.TOLERANCE);
        }
    }
}
