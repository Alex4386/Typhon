package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Resolved magma: volume in is volume held, a full column gives back what it cannot take, and heat only flows downhill. */
class MagmaCellsTest {
    private static final Magma BASALT = new Magma(50, 1200, 0.5, 0, 0, 0);

    @Test
    void whatIsPutInIsHeldAndWhatDoesNotFitComesBack() {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        double cell = rig.domain.grid.volumeM3(y), cold = rig.heat.temperatureC(0, y, 0);
        assertEquals(0, cells.intrude(0, y, 0, 0.25 * cell, BASALT, y + 3));
        assertEquals(0.25 * cell, cells.volumeM3(rig.domain), cell * 1e-6);
        assertEquals(1, cells.cellsUsed());
        double warm = rig.heat.temperatureC(0, y, 0);
        assertTrue(warm > cold + 100 && warm < 1200, "a quarter of the cell is magma: " + warm + " from " + cold);
        // the column up to y + 3 holds four cells: the rest comes back
        double left = cells.intrude(0, y, 0, 5 * cell, BASALT, y + 3);
        assertEquals(5 * cell - 3.75 * cell, left, cell * 1e-5);
        assertEquals(4 * cell, cells.volumeM3(rig.domain), cell * 1e-5);
        assertEquals(4, cells.cellsUsed());
        for (int dy = 0; dy <= 3; dy++) assertTrue(rig.heat.temperatureC(0, y + dy, 0) <= 1200.5, "no cell is hotter than the magma: " + rig.heat.temperatureC(0, y + dy, 0) + " at +" + dy);
        assertEquals(1200, rig.heat.temperatureC(0, y + 2, 0), 1, "a cell that is all magma is at the magma's temperature");

        assertEquals(0.5 * cell, cells.remove(0, y + 1, 0, 0.5 * cell), cell * 1e-6);
        assertEquals(3.5 * cell, cells.volumeM3(rig.domain), cell * 1e-5);
        assertEquals(0.5 * cell, cells.remove(0, y + 1, 0, 9 * cell), cell * 1e-5, "no more than is there");
        assertEquals(3, cells.cellsUsed());
        assertEquals(0, cells.remove(40, y, 40, cell));
    }

    /** Magma left alone in cold rock freezes: its cells empty, and the volume is booked as frozen, to the m³. */
    @Test
    void magmaLeftInColdRockBecomesRock() {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        double cell = rig.domain.grid.volumeM3(-20);
        rig.plumbing.budget().add(MagmaBudget.MANUAL_IN, 2 * cell, BASALT);
        cells.intrude(0, -20, 0, 2 * cell, BASALT, -10);
        rig.settings.set(me.alex4386.typhon.core.settings.Settings.SPEED_PLUMBING, 1e6);
        double hottest = 0;
        for (int i = 0; i < 4000 && cells.cellsUsed() > 0; i++) {
            rig.tick(60);
            hottest = Math.max(hottest, Math.max(rig.heat.temperatureC(0, -20, 0), rig.heat.temperatureC(0, -19, 0)));
        }
        assertEquals(0, cells.cellsUsed(), "frozen through");
        assertTrue(hottest <= 1200.5, "hottest " + hottest);
        assertEquals(0, cells.volumeM3(rig.domain));
        MagmaBudget b = rig.plumbing.budget();
        assertEquals(2 * cell + b.get(MagmaBudget.ASSIMILATED, MagmaBudget.VOLUME), b.get(MagmaBudget.FROZEN, MagmaBudget.VOLUME), cell * 1e-5);
        assertEquals(0, rig.volumeGap(), cell * 1e-5);
    }

    /** A rock cell heated through melt fractions 0.2, 0.4, 0.6 ends 0.6 magma, as the latent heat paid says. */
    @Test
    void assimilationCountsTheMeltOfTheWholeRockPart() {
        double m = 0, melted = 0;
        for (double melt : new double[] {0.2, 0.4, 0.6}) {
            m += PlumbingWorld.assimilated(m, melted, melt);
            melted = melt;
        }
        assertEquals(0.6, m, 1e-12);
        // a cell that was a quarter intruded magma: 0.6 of its three quarters of rock
        m = 0.25;
        melted = 0;
        for (double melt : new double[] {0.3, 0.6}) {
            m += PlumbingWorld.assimilated(m, melted, melt);
            melted = melt;
        }
        assertEquals(0.25 + 0.6 * 0.75, m, 1e-12);
    }

    /** Magma taken out of a cell takes its heat along: the cell does not melt the volume back from nothing. */
    @Test
    void removedMagmaTakesItsHeatAndDoesNotComeBack() {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        double cell = rig.domain.grid.volumeM3(y), background = rig.heat.backgroundC(0, y, 0);
        cells.intrude(0, y, 0, cell, BASALT, y);
        rig.tick(1);
        assertEquals(cell, cells.volumeM3(rig.domain), cell * 1e-5);
        assertEquals(cell, cells.remove(0, y, 0, cell), cell * 1e-5);
        assertTrue(rig.heat.budget.takenJ > 0, "the heat left with the magma");
        assertEquals(background, rig.heat.temperatureC(0, y, 0), 1, "the cell is back at its background");
        rig.run(20, 60);
        assertEquals(0, cells.volumeM3(rig.domain), cell * 1e-6, "nothing melts back");
    }
}
