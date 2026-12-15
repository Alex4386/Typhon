package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The window rule (products plan P13c, Spence et al. 2007 Table 1 and eq. 2) and the record of placed glass. */
class GlassTest {
    @Test
    void aTypicalWindowBreaksAtItsMedianPressureLessTheHeat() {
        // the median on the line through 1.84 kPa (0.029) and 3.04 kPa (0.885)
        assertEquals(2500.3, Glass.BREAK_PA, 0.1);
        assertFalse(Glass.breaks(1840, 20), "1.84 kPa at 20 °C: holds");
        assertTrue(Glass.breaks(3040, 20), "3.04 kPa: breaks");
        assertFalse(Glass.breaks(0, 2000), "no load, no break");
        // a hot flow breaks it at a lower pressure, by c T²
        assertEquals(Glass.BREAK_PA - 4e-5 * 600 * 600, Glass.breakPa(600), 1e-9);
        double p = Glass.BREAK_PA - 10;
        assertFalse(Glass.breaks(p, 20), "10 Pa short at 20 °C: holds");
        assertTrue(Glass.breaks(p, 600), "at 600 °C the shift is 14.4 Pa: breaks");
        assertTrue(Glass.breakPa(400) < Glass.breakPa(200));
    }

    @Test
    void windowsKeepEachColumnsGlassAndItsFaces() {
        assertEquals(Windows.SOUTH | Windows.NORTH, Windows.paneFaces(true, true, false, false), "a pane along x shows its z sides");
        assertEquals(Windows.EAST | Windows.WEST, Windows.paneFaces(false, false, true, false), "a pane along z shows its x sides");
        assertEquals(Windows.ALL, Windows.paneFaces(false, false, false, false), "alone");
        assertEquals(Windows.ALL, Windows.paneFaces(true, false, true, false), "at a corner");
        assertEquals(Windows.WEST, Windows.face(-1, 0));
        int e = Windows.entry(-12, Windows.WEST | Windows.NORTH, true);
        assertEquals(-12, Windows.y(e));
        assertEquals(Windows.WEST | Windows.NORTH, Windows.faces(e));
        assertTrue(Windows.pane(e));
        Windows w = new Windows();
        assertNull(w.at(3, 4));
        w.column(3, 4, new int[] {e});
        assertArrayEquals(new int[] {e}, w.at(3, 4));
        assertEquals(1, w.columns());
        w.chunkUnloaded(0, 0);
        assertNull(w.at(3, 4));
        assertEquals(0, w.columns());
        w.column(-20, 4, new int[] {e});
        w.column(-20, 4, null);
        assertEquals(0, w.columns());
    }
}
