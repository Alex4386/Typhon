package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What nobody scripts: a reservoir exists only where and while dikes built one. The rig's source is
 * small (1e9 m³) so that its cycles are years, not centuries.
 */
class PlumbingFormationTest {
    static void closes(PlumbingRig rig, String when) {
        double supplied = Math.max(1, rig.plumbing.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME));
        assertEquals(0, rig.volumeGap() / supplied, 1e-6, "volume books " + when);
        double hottest = rig.plumbing.site().supply.temperatureC() + 1;
        for (Reservoir r : rig.plumbing.reservoirs())
            assertTrue(r.magma.temperatureC() <= hottest, "a body at " + r.magma.temperatureC() + " °C, hotter than what feeds it, " + when);
    }

    /** A new volcano under dynamics has a source that fills, and nothing else, until the source's wall breaks. */
    @Test
    void aFreshVolcanoIsQuietUntilItsSourceRuptures() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40).dynamics(0.3, 1e9);
        Plumbing p = rig.plumbing;
        rig.settings.set(Settings.SPEED_PLUMBING, 20000.0);
        double limit = p.sourceLimitPa(), before = 0;
        assertTrue(limit > 1e6);
        int ticks = 0;
        for (; p.dikes().isEmpty() && ticks < 100_000; ticks++) {
            before = p.source().overpressurePa();
            assertTrue(before < limit, "no dike below the limit");
            assertTrue(p.reservoirs().isEmpty() && p.sills().isEmpty() && p.conduits().isEmpty());
            assertEquals(0, rig.world.cells.cellsUsed());
            assertEquals(0, p.poll("main").tick().vent().massRateKgPerS);
            assertEquals(p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), p.source().storedM3, 1e-3);
            rig.tick(1);
        }
        assertTrue(ticks > 100, "it took time: " + ticks);
        assertEquals(1, p.dikes().size());
        // the dike left when the source reached its limit, and it starts at the source
        assertTrue(before + 0.3 * 20000 / p.source().capacityM3PerPa() >= limit, "at " + before + " of " + limit);
        assertEquals(p.source().topM(), p.dikes().get(0).baseM, 1e-6);
        assertEquals(0.3 * p.ageS, p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), 1);
        closes(rig, "at the first dike");
    }

    /** Without supply there is no volcano to speak of, however long it is given; and a manual one is never supplied. */
    @Test
    void noSupplyNoPlumbing() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40).dynamics(0, 1e9);
        rig.sprint(5000);
        Plumbing p = rig.plumbing;
        assertEquals(5000, p.ageS / Plumbing.YEAR_S, 1);
        assertEquals(0, p.source().storedM3);
        assertTrue(p.dikes().isEmpty() && p.reservoirs().isEmpty() && p.conduits().isEmpty() && p.agedEruptions().isEmpty());

        PlumbingRig manual = new PlumbingRig().crust(-1500).observe(40);
        manual.settings.set(Settings.PLUMBING_SUPPLY, 5.0);
        assertEquals(ControlMode.MANUAL, manual.plumbing.mode());
        manual.sprint(50);
        assertEquals(0, manual.plumbing.source().storedM3);
        assertEquals(0, manual.plumbing.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME));
        assertTrue(manual.plumbing.dikes().isEmpty());
    }
}
