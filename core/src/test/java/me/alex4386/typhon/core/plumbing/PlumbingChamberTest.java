package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.settings.Settings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A chamber forms under sustained supply and freezes when it stops (the rig of {@link PlumbingFormationTest}). */
class PlumbingChamberTest {
    /** The density step (m over the datum), and the years of supply. */
    static final double STEP_M = -2500;
    static final int YEARS = 8;

    /**
     * Formation in both directions. Under a density step, a supply the source keeps up with builds
     * sills at the step, and once they have warmed the rock there (incubation, Annen &amp; Sparks 2002)
     * one sill-shaped body of molten cells; a supply fifty times weaker over the same time leaves
     * only dikes that froze; and when the supply stops the body freezes to rock.
     */
    @Tag("long")
    @Test
    void aChamberFormsOnlyUnderSustainedSupplyAndFreezesWhenItStops() {
        PlumbingRig strong = new PlumbingRig().step(STEP_M).observe(40).dynamics(3, 1e9);
        double most = 0;
        boolean sills = false;
        for (int year = 1; year <= YEARS; year++) {
            strong.sprint(1);
            most = Math.max(most, strong.moltenM3());
            sills |= !strong.plumbing.sills().isEmpty();
            PlumbingFormationTest.closes(strong, "after " + year + " y of supply");
        }
        Plumbing p = strong.plumbing;
        double molten = strong.moltenM3();
        Reservoir largest = null;
        for (Reservoir r : p.reservoirs()) if (largest == null || r.cells() > largest.cells()) largest = r;
        int cells = largest == null ? 0 : largest.cells();
        System.out.printf("formation: %.3e m3 molten in %d bodies (largest %d cells), most %.3e, frozen %.3e of %.3e supplied, %d eruptions%n", molten,
                p.reservoirs().size(), cells, most, p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME),
                p.budget().get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME), p.agedEruptions().size());
        // the sills at the step freeze at first and warm the rock; about 7 y in, the later ones stay molten and the
        // layer of them becomes one body (2.2e8 m³ in 3500 cells after 8 y). The bodies seen earlier along the dike
        // (2 to 20 of a few cells) came from its cells being sampled twice or not at all (s8-design.md, "Dike cells")
        assertTrue(molten > 3e5 && cells >= 8, "a body formed: " + molten + " m³, " + cells + " cells");
        assertTrue(Math.abs(largest.topM() - STEP_M) <= 2 * 40 && largest.breadthM() > 4 * largest.heightM(),
                "the body is the sills' at the step: top " + largest.topM() + " m, " + largest.breadthM() + " m across, " + largest.heightM() + " m high");
        assertTrue(p.budget().get(MagmaBudget.FROZEN, MagmaBudget.VOLUME) > 0, "part of what came up froze on the way");

        PlumbingRig weak = new PlumbingRig().step(STEP_M).observe(40).dynamics(0.06, 1e9);
        double weakMost = 0;
        for (int year = 1; year <= YEARS; year++) {
            weak.sprint(1);
            weakMost = Math.max(weakMost, weak.moltenM3());
            PlumbingFormationTest.closes(weak, "after " + year + " y of weak supply");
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
        PlumbingFormationTest.closes(strong, "when it froze");
    }
}
