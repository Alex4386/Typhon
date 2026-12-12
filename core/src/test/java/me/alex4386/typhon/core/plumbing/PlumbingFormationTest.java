package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What nobody scripts: a reservoir exists only where and while dikes built one. The rig's source is
 * small (1e9 m³) so that its cycles are years, not centuries.
 */
class PlumbingFormationTest {
    private static void closes(PlumbingRig rig, String when) {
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

    /**
     * Formation in both directions. Under a density step, a supply the source keeps up with builds
     * sills and from them a body of molten cells; a supply fifty times weaker over the same time
     * leaves only dikes that froze; and when the supply stops the body freezes to rock.
     */
    @Test
    void aChamberFormsOnlyUnderSustainedSupplyAndFreezesWhenItStops() {
        PlumbingRig strong = new PlumbingRig().step(-2500).observe(40).dynamics(3, 1e9);
        double most = 0;
        boolean sills = false;
        for (int year = 1; year <= 5; year++) {
            strong.sprint(1);
            most = Math.max(most, strong.moltenM3());
            sills |= !strong.plumbing.sills().isEmpty();
            closes(strong, "after " + year + " y of supply");
        }
        Plumbing p = strong.plumbing;
        double molten = strong.moltenM3();
        int cells = 0;
        for (Reservoir r : p.reservoirs()) cells = Math.max(cells, r.cells());
        System.out.printf("formation: %.3e m3 molten in %d bodies (largest %d cells), most %.3e, frozen %.3e of %.3e supplied, %d eruptions%n", molten,
                p.reservoirs().size(), cells, most, p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME),
                p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), p.agedEruptions().size());
        // with the rock mass's strength (RockTable) sills and dikes break more rock around them, and later dikes follow
        // those planes sideways (DikePlane), so less of the supply gathers: 6e5 m³ in 12 cells, against 2.3e6 m³ in 27
        // cells with laboratory strength
        assertTrue(molten > 3e5 && cells >= 8, "a body formed: " + molten + " m³, " + cells + " cells");
        assertTrue(p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME) > 0, "part of what came up froze on the way");

        PlumbingRig weak = new PlumbingRig().step(-2500).observe(40).dynamics(0.06, 1e9);
        double weakMost = 0;
        for (int year = 1; year <= 5; year++) {
            weak.sprint(1);
            weakMost = Math.max(weakMost, weak.moltenM3());
            closes(weak, "after " + year + " y of weak supply");
        }
        System.out.printf("weak supply: most %.3e m3 molten, %.3e supplied%n", weakMost, weak.plumbing.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME));
        assertTrue(weakMost < 0.05 * most, "no body under a weak supply: " + weakMost + " against " + most);

        // the supply stops
        strong.settings.set(Settings.PLUMBING_SUPPLY, 0.0);
        double supplied = p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME);
        strong.sprint(100);
        double after100 = strong.moltenM3();
        strong.sprint(2900);
        System.out.printf("supply off: %.3e m3 molten after 100 y, %.3e after 3000 y, %d cells hold magma%n", after100, strong.moltenM3(), strong.world.cells.cellsUsed());
        assertEquals(supplied, p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), "nothing more came");
        assertTrue(after100 < molten, "it shrinks");
        assertTrue(p.reservoirs().isEmpty() && p.dikes().isEmpty() && p.sills().isEmpty() && p.conduits().isEmpty(), "all of it is rock");
        assertEquals(0, strong.moltenM3());
        closes(strong, "when it froze");
    }

    /**
     * The neutral-buoyancy sweep in the engine: a blade of magma put across a density step stops with
     * its head in the light rock and opens a sill at the step, the level its overpressure is greatest
     * at, wherever the step is put.
     */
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
