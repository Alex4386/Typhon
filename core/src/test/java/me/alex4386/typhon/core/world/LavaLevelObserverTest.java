package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LavaLevelObserverTest {
    /** Rock everywhere below sea level, with caves that are flooded with lava up to {@code level}. */
    private static TestWorld caves(int level, int everyNth) {
        TestWorld world = new TestWorld();
        int n = 0;
        for (int x = -128; x < 128; x += LavaLevelObserver.STRIDE) {
            for (int z = -128; z < 128; z += LavaLevelObserver.STRIDE) {
                world.fill(x, z, world.minY, 62, BlockKind.ROCK);
                if (n++ % everyNth != 0) continue;
                world.fill(x, z, world.minY + 4, level, BlockKind.LAVA);
                world.fill(x, z, level + 1, level + 6, BlockKind.AIR);
            }
        }
        return world;
    }

    @Test
    void findsTheLevelCavesAreFloodedTo() {
        TestWorld world = caves(-54, 10);
        // noise: a lava lake near the surface and a lava fall
        world.fill(0, 0, 30, 34, BlockKind.LAVA);
        world.fill(4, 0, 30, 34, BlockKind.LAVA);
        world.fill(8, 0, -20, 10, BlockKind.LAVA);
        // lava above sea level is not looked at
        world.fill(12, 0, 63, 90, BlockKind.LAVA);
        assertEquals(-54, LavaLevelObserver.observe(world, 0, 0));
    }

    @Test
    void tooFewColumnsIsNoObservation() {
        TestWorld world = caves(-54, 1000);
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(world, 0, 0));
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(new TestWorld(), 0, 0));
        TestWorld noSea = caves(-54, 10);
        noSea.seaLevel = HostWorld.UNKNOWN;
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(noSea, 0, 0));
    }

    @Test
    void unloadedSectionsAreNotRead() {
        TestWorld world = caves(-54, 10);
        for (int sx = -8; sx < 8; sx++) for (int sz = -8; sz < 8; sz++) world.unload(sx, -4, sz); // y -64..-49
        world.kindCalls = 0;
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(world, 0, 0));
        // 4096 columns, the 111 loaded blocks below sea level (y -48..62) each, plus the block above each column's start
        assertEquals(4096 * (111 + 1), world.kindCalls);
        // lava whose top is hidden in an unloaded section is not mistaken for a surface
        TestWorld deep = caves(-40, 10); // top at -40, in section -3 (y -48..-33)
        for (int sx = -8; sx < 8; sx++) for (int sz = -8; sz < 8; sz++) deep.unload(sx, -3, sz);
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(deep, 0, 0));
    }

    @Test
    void aWorldWithoutABottomCanStillBeObserved() {
        TestWorld world = caves(-54, 10);
        world.minY = world.maxY = HostWorld.UNKNOWN;
        // a cubic host has only the sections near players loaded: here y -96..95
        for (int sx = -8; sx < 8; sx++) for (int sz = -8; sz < 8; sz++) {
            for (int sy = -260; sy < -6; sy++) world.unload(sx, sy, sz);
        }
        assertEquals(-54, LavaLevelObserver.observe(world, 0, 0));
    }

    @Test
    void theObservationFeedsTheDerivedUndergroundScale(@TempDir Path dir) throws Exception {
        TestWorld world = caves(-54, 10);
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        SettingsLayer layer = new SettingsLayer(SettingsLayer.Level.WORLD, "world", global, LavaLevelObserver.profile(world));
        assertEquals(new WorldProfile(-64, 320, 63, WorldProfile.UNKNOWN), layer.profile());
        // not observed yet: the world's bottom stands in
        assertEquals(5000.0 / (63 - -64), layer.get(Settings.SCALE_UNDERGROUND), 1e-9);

        try (WorldStore store = WorldStore.open(dir, StoreIo.inline())) {
            // no lava around this position: no observation, nothing stored
            assertFalse(LavaLevelObserver.observe(world, 100_000, 0, layer, store.world()));
            assertFalse(store.world().dirty());
            assertTrue(LavaLevelObserver.observe(world, 0, 0, layer, store.world()));
            assertEquals(-54, store.world().lavaLevelY());
            assertEquals(5000.0 / 117, layer.get(Settings.SCALE_UNDERGROUND), 1e-9);
        }
        // the stored level is used without looking at the world again
        try (WorldStore store = WorldStore.open(dir, StoreIo.inline())) {
            SettingsLayer again = new SettingsLayer(SettingsLayer.Level.WORLD, "world", global, LavaLevelObserver.profile(world));
            TestWorld blank = new TestWorld();
            assertTrue(LavaLevelObserver.observe(blank, 0, 0, again, store.world()));
            assertEquals(0, blank.kindCalls);
            assertEquals(-54, again.profile().lavaLevelY());
        }
    }
}
