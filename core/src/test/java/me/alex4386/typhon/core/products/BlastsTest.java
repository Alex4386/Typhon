package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.products.pdc.Walls;
import me.alex4386.typhon.core.products.pdc.Windows;
import me.alex4386.typhon.core.settings.GeoScale;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** The world's air blasts (products plan P17d): the windows they break and the blasts handed to the hosts. */
class BlastsTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);

    /** The range (blocks at {@link #SCALE}) at which a blast of {@code tntKg} has side-on overpressure {@code pa}. */
    static double blocksAt(double pa, double tntKg) {
        return BlastHarmTest.zAt(pa) * Math.cbrt(tntKg) / SCALE.metresPerBlock();
    }

    @Test
    void panesFacingTheVentBreakWithinTheirRangeAndTheHostIsTold() {
        double energy = 1e12, tnt = BlastWave.tntKg(energy);
        // a pane facing the vent at 2 kPa side-on, one at 1 kPa, and one at 2 kPa that shows only its edge
        int near = (int) Math.round(blocksAt(2000, tnt)), far = (int) Math.round(blocksAt(1000, tnt));
        Windows windows = new Windows();
        windows.column(near, 0, new int[] {Windows.entry(64, Windows.WEST | Windows.EAST, Walls.PANE)});
        windows.column(far, 0, new int[] {Windows.entry(64, Windows.WEST | Windows.EAST, Walls.PANE)});
        windows.column(0, near, new int[] {Windows.entry(64, Windows.WEST | Windows.EAST, Walls.PANE)});
        BlockWriter writer = new BlockWriter();
        Blasts blasts = new Blasts();
        blasts.writer(writer);
        blasts.windows(windows);
        blasts.blast(0, 64, 0, energy, 0, SCALE, 10, true, true);
        blasts.step(StepBudget.unlimited());
        assertEquals(1, blasts.windowsBroken, "only the facing pane in range");
        assertEquals(1, writer.queuedThisTick(BlockWriter.ALTER));
        assertEquals(0, blasts.pending());
        List<Blasts.Event> told = new ArrayList<>();
        blasts.drain(told::add);
        assertEquals(1, told.size());
        Blasts.Event e = told.get(0);
        assertEquals(tnt, e.tntKg(), 1e-9 * tnt);
        assertEquals(10, e.clockS());
        BlastWave.Wave at = e.at(near, 0, 0);
        assertNotNull(at);
        assertEquals(2000, at.incidentPa(), 2000 * 0.02);
        assertNull(e.at(e.reachBlocks() * 1.01, 0, 0), "nothing past its reach");
    }

    @Test
    void theSwitchesGateTheBodiesAndTheGlass() {
        Windows windows = new Windows();
        windows.column(3, 0, new int[] {Windows.entry(64, Windows.ALL, Walls.GLASS)});
        BlockWriter writer = new BlockWriter();
        Blasts blasts = new Blasts();
        blasts.writer(writer);
        blasts.windows(windows);
        blasts.blast(0, 64, 0, 1e12, 0, SCALE, 0, false, false);
        blasts.step(StepBudget.unlimited());
        assertEquals(0, blasts.told());
        assertEquals(0, blasts.windowsBroken);
        assertEquals(1, blasts.blasts);
    }

    @Test
    void aBuriedBlastIsSmallerAndAContainedOneNone() {
        Blasts blasts = new Blasts();
        double e = 1e12, cube = Math.cbrt(e);
        blasts.blast(0, 64, 0, e, 4e-3 * cube, SCALE, 0, true, false);
        blasts.blast(0, 64, 0, e, 9e-3 * cube, SCALE, 0, true, false);
        List<Blasts.Event> told = new ArrayList<>();
        blasts.drain(told::add);
        assertEquals(1, told.size(), "the contained one has no air blast");
        assertEquals(0.01 * e, told.get(0).energyJ(), 1e-9 * e);
    }

    @Test
    void aWindowScanTakesItsBudgetInPieces() {
        Windows windows = new Windows();
        for (int i = 0; i < 40; i++) windows.column(i * 16, 0, new int[] {Windows.entry(64, Windows.ALL, Walls.GLASS)});
        BlockWriter writer = new BlockWriter();
        Blasts blasts = new Blasts();
        blasts.writer(writer);
        blasts.windows(windows);
        blasts.blast(0, 64, 0, 1e14, 0, SCALE, 0, false, true);
        int steps = 0;
        while (blasts.pending() > 0 && steps < 1000) {
            blasts.step(StepBudget.ofUnits(3));
            steps++;
        }
        assertTrue(steps > 5, "in pieces: " + steps);
        assertTrue(blasts.windowsBroken > 0);
        assertEquals(blasts.windowsBroken, writer.queuedThisTick(BlockWriter.ALTER));
    }
}
