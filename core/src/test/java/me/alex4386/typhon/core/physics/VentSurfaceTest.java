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

    /**
     * The crust over the surface cools as it ages along Hon et al. 1994's line (Harris &amp; Rowland 2001: 800, 550 and 300 °C at
     * 1 s, 1 min and 1 h), and its freezing flux falls with it, from the open surface's (owner decision 12, step pipe-end-2).
     */
    @Test
    void aCrustLosesLessAsItAges() {
        Magma basalt = Plumbing.defaultSupply();
        VentEnvironment dry = VentEnvironment.DRY;
        assertEquals(basalt.temperatureK(), VentSurface.crustSurfaceK(basalt, dry, 0), 1e-12, "no crust: the magma's surface");
        assertEquals(800, VentSurface.crustSurfaceK(basalt, dry, 1) - 273.15, 3, "the paper rounds to 10 °C");
        assertEquals(550, VentSurface.crustSurfaceK(basalt, dry, 60) - 273.15, 3, "the paper rounds to 10 °C");
        assertEquals(303, VentSurface.crustSurfaceK(basalt, dry, 3600) - 273.15, 1);
        assertEquals(dry.air().temperatureK(0), VentSurface.crustSurfaceK(basalt, dry, 1e3 * 3600), 1e-9, "no colder than the air");
        assertEquals(basalt.temperatureK(), VentSurface.crustSurfaceK(basalt, dry, 1e-4), 1e-9, "the line is above the magma there: as hot as it");
        assertEquals(1, VentSurface.skinAgeS(basalt), 1e-12, "a crust counts from where the line is quoted, 1 s");
        ConduitInput pipe = new ConduitInput(3000, 8, 2700, new ConduitConfig());
        double open = VentSurface.freezingFluxM3PerS(pipe, basalt, dry), last = open;
        for (double age : new double[] {1, 60, 3600, 86400}) {
            double crusted = VentSurface.freezingFluxM3PerS(pipe, basalt, dry, age);
            assertTrue(crusted < last, "older, colder: " + age + " s");
            last = crusted;
        }
        assertTrue(VentSurface.freezingFluxM3PerS(pipe, basalt, dry, 3600) < 0.1 * open, "an hour-old crust loses a tenth of the open surface's at most");
    }
}
