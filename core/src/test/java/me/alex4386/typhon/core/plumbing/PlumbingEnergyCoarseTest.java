package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Test;

/** The energy of the plumbing closes ({@link EnergyBooks}) on a coarse sprint and the exact model after it. */
class PlumbingEnergyCoarseTest {
    @Test
    void aCoarseSprintAndTheExactModelAfterIt() {
        PlumbingRig rig = new PlumbingRig().crust(PlumbingRig.SCALE.elevationM(0)).observe(40).dynamics(0.05, 1e10);
        rig.coarse(300);
        EnergyBooks.closes(rig, "coarse 300 y, " + rig.plumbing.agedEruptions().size() + " eruptions", EnergyBooks.TOLERANCE);
        rig.run(200, 1);
        EnergyBooks.closes(rig, "200 s of the exact model after it", EnergyBooks.TOLERANCE);
        rig.sprint(20);
        EnergyBooks.closes(rig, "20 y of the exact model after it", EnergyBooks.TOLERANCE);
    }
}
