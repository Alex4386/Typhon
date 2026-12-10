package me.alex4386.typhon.core.platform;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KeysTest {
    @Test
    void sectionKeysRoundTripAtTheEdgesOfTheWorld() {
        int[] horizontal = {0, 1, -1, 15, 16, -16, -17, 29_999_984, -30_000_000, 30_000_000};
        int[] vertical = {0, 1, -1, -64, 319, 4063, -2032, 4_000_000, -4_000_000};
        for (int x : horizontal) for (int y : vertical) for (int z : horizontal) {
            long section = Keys.sectionOf(x, y, z);
            assertEquals(x >> 4, Keys.sectionX(section));
            assertEquals(y >> 4, Keys.sectionY(section));
            assertEquals(z >> 4, Keys.sectionZ(section));
            long region = Keys.regionOf(x, y, z);
            assertEquals(x >> 8, Keys.regionX(region));
            assertEquals(y >> 8, Keys.regionY(region));
            assertEquals(z >> 8, Keys.regionZ(region));
            assertEquals(region, Keys.regionOfSection(section));
            int local = Keys.local(x, y, z);
            assertEquals(x, (Keys.sectionX(section) << 4) + Keys.localX(local));
            assertEquals(y, (Keys.sectionY(section) << 4) + Keys.localY(local));
            assertEquals(z, (Keys.sectionZ(section) << 4) + Keys.localZ(local));
        }
    }

    @Test
    void sectionKeysHoldTheirWholeRange() {
        long low = Keys.section(Keys.MIN_HORIZONTAL, Keys.MIN_VERTICAL, Keys.MIN_HORIZONTAL);
        long high = Keys.section(Keys.MAX_HORIZONTAL, Keys.MAX_VERTICAL, Keys.MAX_HORIZONTAL);
        assertEquals(Keys.MIN_HORIZONTAL, Keys.sectionX(low));
        assertEquals(Keys.MIN_VERTICAL, Keys.sectionY(low));
        assertEquals(Keys.MIN_HORIZONTAL, Keys.sectionZ(low));
        assertEquals(Keys.MAX_HORIZONTAL, Keys.sectionX(high));
        assertEquals(Keys.MAX_VERTICAL, Keys.sectionY(high));
        assertEquals(Keys.MAX_HORIZONTAL, Keys.sectionZ(high));
        // the world border, and far more Y than a 4064-block world
        assertTrue((long) Keys.MAX_HORIZONTAL * 16 >= 30_000_000);
        assertTrue((long) Keys.MAX_VERTICAL * 16 >= 8_000_000);
    }

    @Test
    void neighbouringSectionsNeverCollide() {
        LongOpenHashSet keys = new LongOpenHashSet();
        java.util.Set<String> triples = new java.util.HashSet<>();
        int[] origins = {0, -2, Keys.MAX_HORIZONTAL - 2, Keys.MIN_HORIZONTAL};
        int[] heights = {0, -2, Keys.MAX_VERTICAL - 2, Keys.MIN_VERTICAL};
        for (int ox : origins) for (int oy : heights) for (int oz : origins)
            for (int dx = 0; dx < 3; dx++) for (int dy = 0; dy < 3; dy++) for (int dz = 0; dz < 3; dz++) {
                keys.add(Keys.section(ox + dx, oy + dy, oz + dz));
                triples.add((ox + dx) + "," + (oy + dy) + "," + (oz + dz));
            }
        assertEquals(triples.size(), keys.size());
    }

    @Test
    void columnKeysCoverEveryInt() {
        int[] values = {0, 1, -1, Integer.MAX_VALUE, Integer.MIN_VALUE, 30_000_000, -30_000_000};
        LongOpenHashSet seen = new LongOpenHashSet();
        for (int x : values) for (int z : values) {
            long key = Keys.column(x, z);
            assertEquals(x, Keys.columnX(key));
            assertEquals(z, Keys.columnZ(key));
            assertTrue(seen.add(key));
        }
    }

    @Test
    void sectionInRegionIsADenseIndex() {
        LongOpenHashSet seen = new LongOpenHashSet();
        for (int sx = -32; sx < -16; sx++) for (int sy = 16; sy < 32; sy++) for (int sz = 0; sz < 16; sz++) {
            long section = Keys.section(sx, sy, sz);
            assertEquals(Keys.region(-2, 1, 0), Keys.regionOfSection(section));
            int index = Keys.sectionInRegion(section);
            assertTrue(index >= 0 && index < Keys.REGION_SECTIONS);
            assertTrue(seen.add(index));
        }
        assertEquals(Keys.REGION_SECTIONS, seen.size());
    }
}
