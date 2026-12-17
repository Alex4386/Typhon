package me.alex4386.typhon.core.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class LongSetTest {
    @Test
    void membersKeepTheOrderAndIndexTheyWereAddedWithThroughGrowthAndClear() {
        LongSet set = new LongSet();
        SplittableRandom random = new SplittableRandom(7);
        for (int round = 0; round < 3; round++) {
            int n = round == 1 ? 50 : 300_000;
            long[] added = new long[n];
            int count = 0;
            for (int i = 0; i < n; i++) {
                long k = round == 2 ? i - n / 2 : random.nextLong();
                if (k == Long.MIN_VALUE) continue;
                assertTrue(set.add(k));
                added[count++] = k;
            }
            assertFalse(set.add(added[0]), "a member is added once");
            assertEquals(count, set.size());
            for (int i = 0; i < count; i++) {
                assertEquals(added[i], set.get(i));
                assertEquals(i, set.indexOf(added[i]));
            }
            assertFalse(set.contains(Long.MAX_VALUE - 3));
            set.clear();
            assertTrue(set.isEmpty());
            assertFalse(set.contains(added[0]));
        }
        assertTrue(set.add(0));
        assertEquals(0, set.indexOf(0));
    }
}
