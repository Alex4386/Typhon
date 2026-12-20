package me.alex4386.typhon.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.products.BombTargets;
import org.junit.jupiter.api.Test;

import java.util.UUID;

/** The punishing layer's choice tilt (P27e): exact rejection over a discrete candidate set, bit-identical where it cannot act. */
class TiltTest {
    static final int KEYS = 200_000;

    static long key(int i) {
        return 0x9E37_79B9L * i + 17;
    }

    @Test
    void kZeroAlwaysTakesTheNaturalDraw() {
        boolean[] leans = {false, true, false, true, false};
        double[] p = {0.1, 0.4, 0.2, 0.2, 0.1};
        for (int i = 0; i < 20_000; i++) {
            long key = key(i);
            assertEquals(Tilt.natural(key, null, 5), Tilt.pick(key, null, leans, 5, 0));
            assertEquals(Tilt.natural(key, p, 5), Tilt.pick(key, p, leans, 5, 0));
            assertEquals(Tilt.natural(key, p, 5), Tilt.pick(key, p, leans, 5, -1));
        }
    }

    @Test
    void aSingleCandidateIsNeverChanged() {
        for (int i = 0; i < 10_000; i++) {
            assertEquals(0, Tilt.pick(key(i), null, new boolean[]{true}, 1, 3));
            assertEquals(0, Tilt.pick(key(i), null, new boolean[]{false}, 1, 3));
        }
    }

    @Test
    void allOrNoneLeaningKeepsTheNaturalDraw() {
        for (int i = 0; i < 20_000; i++) {
            long key = key(i);
            assertEquals(Tilt.natural(key, null, 3), Tilt.pick(key, null, new boolean[]{true, true, true}, 3, 3));
            assertEquals(Tilt.natural(key, null, 3), Tilt.pick(key, null, new boolean[]{false, false, false}, 3, 3));
        }
    }

    @Test
    void theNaturalDrawFollowsTheWeights() {
        double[] p = {0.5, 0.3, 0, 0.2};
        int[] count = new int[4];
        for (int i = 0; i < KEYS; i++) count[Tilt.natural(key(i), p, 4)]++;
        for (int c = 0; c < 4; c++) assertEquals(p[c], count[c] / (double) KEYS, 0.005, "candidate " + c);
    }

    @Test
    void theChoiceFrequencyIsProportionalToW() {
        for (double k : new double[]{0.1, 1, 3}) {
            double[] p = {0.4, 0.3, 0.2, 0.1};
            boolean[] leans = {false, true, false, true};
            double pLean = p[1] + p[3], mean = 1 + k * pLean;
            int[] count = new int[4];
            for (int i = 0; i < KEYS; i++) count[Tilt.pick(key(i), p, leans, 4, k)]++;
            for (int c = 0; c < 4; c++) {
                double want = p[c] * (leans[c] ? 1 + k : 1) / mean, got = count[c] / (double) KEYS;
                assertEquals(want, got, 0.005, "k " + k + ", candidate " + c);
            }
        }
    }

    @Test
    void twoFailingSectorsWithAPlayerInOneStayWithinTheBound() {
        double k = 0.1;
        boolean[] leans = {false, true};
        int toPlayer = 0;
        for (int i = 0; i < KEYS; i++) if (Tilt.pick(key(i), null, leans, 2, k) == 1) toPlayer++;
        double natural = 0.5, got = toPlayer / (double) KEYS, bound = (1 + k) / (1 + k * natural);
        assertTrue(got / natural <= bound + 0.02, "ratio " + got / natural + " over " + bound);
        assertEquals(natural * bound, got, 0.005);
    }

    @Test
    void aCandidatePhysicsNeverGivesIsNeverChosen() {
        double[] p = {0.7, 0.3, 0};
        boolean[] leans = {false, false, true};
        for (int i = 0; i < 50_000; i++) assertTrue(Tilt.pick(key(i), p, leans, 3, 3) != 2);
        double[] only = {0, 1, 0};
        for (int i = 0; i < 10_000; i++) assertEquals(1, Tilt.pick(key(i), only, new boolean[]{true, false, true}, 3, 3));
    }

    @Test
    void theSameKeyChoosesAlike() {
        boolean[] leans = {true, false, false};
        for (int i = 0; i < 10_000; i++) assertEquals(Tilt.pick(key(i), null, leans, 3, 2), Tilt.pick(key(i), null, leans, 3, 2));
    }

    @Test
    void onlyEligiblePlayersWithinReachLean() {
        BombTargets t = new BombTargets();
        assertFalse(t.eligibleWithin(0, 0, 1000));
        t.players(2, new UUID[]{new UUID(0, 1), new UUID(0, 2)}, new double[]{100, 10}, new double[]{64, 64},
                new double[]{0, 0}, new boolean[]{true, true}, new boolean[]{true, false});
        assertTrue(t.eligibleWithin(0, 0, 100), "sheltered still leans: a roof is no shelter from a flow");
        assertFalse(t.eligibleWithin(0, 0, 99), "out of reach");
        assertFalse(t.eligibleWithin(10, 0, 5), "the player there is not eligible");
    }
}
