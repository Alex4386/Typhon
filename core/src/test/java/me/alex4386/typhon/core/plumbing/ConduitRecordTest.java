package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The eruption record keeps the collapse that collapsed most across a save and a load. */
class ConduitRecordTest {
    private static final class Fixed implements MagmaFeed {
        final Magma magma = Plumbing.defaultSupply();

        @Override public Magma magma() { return magma; }
        @Override public double overpressurePa() { return 1e7; }
        @Override public void overpressurePa(double pa) {}
        @Override public double capacityM3PerPa() { return 1; }
        @Override public double inflowM3PerS() { return 0; }
        @Override public double conduitLengthM() { return 3000; }
        @Override public double conduitRadiusM() { return 1; }
        @Override public double meanCrustDensityKgPerM3() { return 2700; }
        @Override public boolean open() { return true; }
        @Override public void withdraw(double m3, VentOutput out) {}
    }

    private static ConduitState conduit() {
        return new ConduitState("v", 0, 63, 0, ConduitState.SOURCE, new Fixed(), new ConduitConfig());
    }

    private static VentOutput collapsing(double kgPerS) {
        VentOutput out = new VentOutput();
        out.massRateKgPerS = kgPerS;
        out.pdcKgPerS = kgPerS;
        out.domeCollapseKgPerS = kgPerS; // all solid
        return out;
    }

    @Test
    void aSmallerCollapseAfterALoadDoesNotReplaceTheSavedOne() throws Exception {
        ConduitState before = conduit();
        assertTrue(before.record(collapsing(1e6), 10, 10));
        double[] column = {120, 0.4, 900};
        before.recCollapsed = column.clone();

        ConduitState after = conduit();
        after.read(before.toJson());
        assertArrayEquals(column, after.recCollapsed);
        assertFalse(after.record(collapsing(1e3), 10, 10), "a dome collapse a thousandth of the column's is not the largest");
        assertArrayEquals(column, after.recCollapsed);
        assertTrue(after.record(collapsing(2e6), 10, 10), "a collapse larger than the saved one still replaces it");
    }
}
