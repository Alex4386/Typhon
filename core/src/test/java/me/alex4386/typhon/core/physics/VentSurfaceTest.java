package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.plumbing.Plumbing;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VentSurfaceTest {
    /** Lava standing over the vent has no free surface to the air: no end from the surface there (thresholds table). */
    @Test
    void noSurfaceEndUnderStandingLava() {
        Magma basalt = Plumbing.defaultSupply();
        ConduitInput pipe = new ConduitInput(3000, 8, 2700, new ConduitConfig());
        assertTrue(VentSurface.freezingFluxM3PerS(pipe, basalt, VentEnvironment.DRY) > 0, "an open vent freezes over at a waning flow");
        VentEnvironment ponded = VentEnvironment.DRY.withPond(2, null);
        assertEquals(0, VentSurface.freezingFluxM3PerS(pipe, basalt, ponded), "a pipe under standing lava");

        // a fissure: only the slots with no lava over them have a surface
        Fissure f = new Fissure(new double[] {300, 300}, new double[] {1, 1}, new double[] {1, 1});
        ConduitInput fissure = new ConduitInput(3000, 3, 2700, new ConduitConfig(), f);
        double open = VentSurface.freezingFluxM3PerS(fissure, basalt, VentEnvironment.DRY);
        assertTrue(open > 0);
        double half = VentSurface.freezingFluxM3PerS(fissure, basalt, VentEnvironment.DRY.withPond(0, new double[] {0, 2}));
        assertEquals(open / 2, half, 1e-12 * open, "one slot of two under standing lava");
        assertEquals(0, VentSurface.freezingFluxM3PerS(fissure, basalt, VentEnvironment.DRY.withPond(0, new double[] {1, 2})));
    }
}
