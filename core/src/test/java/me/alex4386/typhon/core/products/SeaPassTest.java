package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

/** The disc a submerged vent lays its beds over (products P15b): walked lazily, so a deep vent's wide run-out costs nothing up front. */
class SeaPassTest {
    static BombField.SeaPass pass(double radiusM, double metresPerBlock) {
        return new BombField.SeaPass(1, radiusM, metresPerBlock, 20, 0, 50, BlockKind.SCORIA, new int[] {0}, new int[] {0}, new double[] {1});
    }

    @Test
    void aWideRunOutIsNotBuiltWhenThePassStarts() {
        // 4 km at a metre a block: 64 million columns in the bounding square, none of them stored
        BombField.SeaPass p = pass(4000, 1);
        assertEquals(8003L * 8003L, p.cells());
        assertEquals(1, p.weight(p.cells() / 2), 1e-12, "the vent's column weighs most");
        assertEquals(0, p.weight(0), 0, "the square's corner lies outside the disc");
    }

    @Test
    void theWeightsAreTheConeOverTheDisc() {
        // a 20 m run-out at 10 m/block: the edge 2.5 blocks out, the cone 1 − r / 2.5 over the columns within it
        BombField.SeaPass p = pass(20, 10);
        double sum = 0;
        int columns = 0;
        for (long e = 0; e < p.cells(); e++) {
            double w = p.weight(e);
            if (w > 0) columns++;
            sum += w;
            assertEquals(Math.max(0, 1 - Math.hypot(p.dx(e), p.dz(e)) / 2.5), w, 1e-12);
        }
        assertEquals(21, columns, "the columns whose middle lies within 2.5 blocks");
        assertTrue(sum > 0);
    }
}
