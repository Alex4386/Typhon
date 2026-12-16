package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The energy of the plumbing closes ({@link EnergyBooks}) on dense rock all the way: eruptions. */
class PlumbingEnergyEruptionsTest {
    @Tag("long")
    @Test
    void eruptions() {
        PlumbingRig rig = new PlumbingRig().uniform(BlockKind.DENSE_ROCK).observe(40).dynamics(3, 1e10);
        for (int i = 0; i < 2; i++) {
            rig.sprint(10);
            EnergyBooks.closes(rig, (i + 1) * 10 + " y, " + rig.plumbing.agedEruptions().size() + " eruptions", EnergyBooks.TOLERANCE);
        }
    }
}
