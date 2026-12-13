package me.alex4386.typhon.core.stress;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the inspect tool's stress layer and the forecast read of a cell: the field's stress, worked out the way the test of a cell does. */
class SeismicityLoadTest {
    @Test
    void anIntactCellReadsTheStressFieldAtItsMiddle() {
        double[] share = {0.4};
        Seismicity s = SeismicityTest.pressurisedZone(new StressCells(null), share);
        SeismicityTest.update(s, SeismicityTest.SMALL_BODY);
        int size = 1 << SeismicityTest.GRID.shift;
        for (int[] at : new int[][] {{3, -20, 5}, {40, -40, -17}, {-60, -10, 0}}) {
            int cx = Math.floorDiv(at[0], size) * size, cz = Math.floorDiv(at[2], size) * size;
            double xc = cx + size / 2.0, zc = cz + size / 2.0, elevation = SeismicityTest.SCALE.elevationM(at[1] + 0.5);
            StressField.Sample sample = new StressField.Sample();
            s.field.at(xc, elevation, zc, sample);
            double tensile = me.alex4386.typhon.core.field.RockTable.tensileStrengthPa(me.alex4386.typhon.core.platform.BlockKind.TUFF);
            double cohesion = me.alex4386.typhon.core.field.RockTable.cohesionPa(me.alex4386.typhon.core.platform.BlockKind.TUFF);
            double expected = Failure.loadRatio(sample.stress, sample.porePa, tensile, cohesion, SeismicityTest.FRICTION);
            Seismicity.Load load = s.load(at[0], at[1], at[2]);
            assertNotNull(load);
            assertEquals(expected, load.ratio(), 1e-12 * Math.max(1, expected), "at " + java.util.Arrays.toString(at));
            Failure.Result r = Failure.test(sample.stress, sample.porePa, tensile, cohesion, SeismicityTest.FRICTION, sample.awayE, sample.awayN);
            assertEquals(r.strikeRad(), load.strikeRad(), 1e-12);
            assertEquals(r.dipRad(), load.dipRad(), 1e-12);
            assertEquals(r.marginPa() < 0, load.ratio() > 1, "past its strength exactly where it fails");
            assertEquals(0, load.damage());
        }
        assertNull(s.load(0, 200, 0), "the air holds no rock");
    }

    @Test
    void aFailedCellReadsItsPlaneAndSlip() {
        StressCells cells = new StressCells(null);
        Seismicity s = SeismicityTest.seismicity(cells, SeismicityTest.FINE_GRID);
        SeismicityTest.update(s, List.of(SeismicityTest.dike(-900)));
        Seismicity.Rupture first = SeismicityTest.update(s, List.of(SeismicityTest.dike(-800))).getFirst();
        int size = 1 << SeismicityTest.FINE_GRID.shift;
        StressCells.Cell c = cells.get(Math.floorDiv(first.x(), size) * size, first.y(), Math.floorDiv(first.z(), size) * size);
        Seismicity.Load load = s.load(first.x(), first.y(), first.z());
        assertNotNull(load);
        assertEquals(c.damage, load.damage());
        assertEquals(c.strikeRad(), load.strikeRad(), 1e-12);
        assertEquals(c.shearSlipM, load.shearSlipM(), 0);
        assertEquals(c.openingM, load.openingM(), 0);
        assertTrue(load.ratio() >= 0);
    }

    @Test
    void theClosestCellsComeFirst() {
        double[] share = {0.4};
        Seismicity s = SeismicityTest.pressurisedZone(new StressCells(null), share);
        SeismicityTest.update(s, SeismicityTest.SMALL_BODY);
        List<int[]> closest = s.closest(10);
        assertEquals(10, closest.size());
        for (int i = 1; i < closest.size(); i++) {
            int[] a = closest.get(i - 1), b = closest.get(i);
            assertTrue(s.marginPa(a[0], a[1], a[2]) <= s.marginPa(b[0], b[1], b[2]), "in order of margin");
        }
    }
}
