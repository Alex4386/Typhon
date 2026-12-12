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
        // 4096 columns, the 103 loaded blocks from 8 below sea level down (y -48..54) each, plus the block above each column's start
        assertEquals(4096 * (103 + 1), world.kindCalls);
        // lava whose top is hidden in an unloaded section is not mistaken for a surface
        TestWorld deep = caves(-40, 10); // top at -40, in section -3 (y -48..-33)
        for (int sx = -8; sx < 8; sx++) for (int sz = -8; sz < 8; sz++) deep.unload(sx, -3, sz);
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(deep, 0, 0));
    }

    @Test
    void theWorkIsBoundedAndEndsWhenALevelClearlyLeads() {
        // lava in every tenth column: a few hundred columns are enough, the other thousands are not read
        TestWorld world = caves(-54, 10);
        LavaLevelObserver.Observation seen = LavaLevelObserver.look(world, 0, 0);
        assertEquals(-54, seen.levelY());
        assertTrue(seen.columnsRead() < 2000, seen.toString());
        // a very deep world without any lava: the look stops at its budget instead of reading 16 million blocks
        TestWorld deep = new TestWorld();
        deep.minY = -4032;
        LavaLevelObserver.Observation none = LavaLevelObserver.look(deep, 0, 0);
        assertEquals(HostWorld.UNKNOWN, none.levelY());
        assertTrue(none.reads() <= LavaLevelObserver.MAX_READS + 16, none.toString());
        assertTrue(none.columnsRead() >= 100, none.toString());
        assertTrue(none.nothingThere(), "worth remembering: the next look here would cost the same and find the same");
        assertFalse(LavaLevelObserver.look(new TestWorld() {
            @Override public boolean loaded(int sx, int sy, int sz) { return false; }
        }, 0, 0).nothingThere(), "nothing was loaded: that says nothing about the place");
    }

    @Test
    void lavaJustUnderSeaLevelAndScatteredSpringsAreNotTheBottomLava() {
        // a Nether: sea level 32, an ocean of lava up to Y 31, springs at many heights below
        TestWorld nether = new TestWorld();
        nether.minY = 0;
        nether.maxY = 256;
        nether.seaLevel = 32;
        int n = 0;
        for (int x = -128; x < 128; x += LavaLevelObserver.STRIDE) {
            for (int z = -128; z < 128; z += LavaLevelObserver.STRIDE) {
                nether.fill(x, z, 0, 20, BlockKind.ROCK);
                nether.fill(x, z, 21, 31, BlockKind.LAVA);
                if (n++ % 40 == 0) nether.set(x, 2 + n % 17, z, BlockKind.LAVA);
            }
        }
        assertEquals(HostWorld.UNKNOWN, LavaLevelObserver.observe(nether, 0, 0));
        // so its underground is the whole 32 blocks down to the bottom, the same for every volcano
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        SettingsLayer layer = new SettingsLayer(SettingsLayer.Level.WORLD, "nether", global, LavaLevelObserver.profile(nether));
        assertEquals(40.0 * 32, layer.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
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
        assertEquals(40.0 * (63 - -64), layer.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);

        try (WorldStore store = WorldStore.open(dir, StoreIo.inline())) {
            // no lava around this position: no observation, nothing stored
            assertFalse(LavaLevelObserver.observe(world, 100_000, 0, layer, store.world()));
            assertFalse(store.world().dirty());
            assertTrue(LavaLevelObserver.observe(world, 0, 0, layer, store.world()));
            assertEquals(-54, store.world().lavaLevelY());
            assertEquals(40.0 * 117, layer.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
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

    @Test
    void aScanSteppedInSmallBudgetsFindsWhatOneLookFinds() {
        TestWorld world = caves(-54, 10);
        LavaLevelObserver.Observation once = LavaLevelObserver.look(world, 0, 0);
        LavaLevelObserver.Scan scan = new LavaLevelObserver.Scan(world, 0, 0);
        int steps = 0;
        while (!scan.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(64))) steps++;
        assertTrue(steps > 10, "spread over many steps: " + steps);
        assertEquals(once, scan.result());
    }

    @Test
    void theRuntimeLooksWhileServingAndRepinsVolcanoesMadeMeanwhile() throws Exception {
        TestWorld host = caves(-54, 10);
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        try (WorldRuntime runtime = WorldRuntime.open(host, "world", global, null)) {
            host.kindCalls = 0;
            assertFalse(runtime.observeLavaLevel(0, 0), "only started");
            assertEquals(0, host.kindCalls, "nothing read outside a serve");
            WorldVolcano early = runtime.create("early", 0, 60, 0);
            double fallback = early.settings.get(Settings.SCALE_MELT_SOURCE_DEPTH);
            for (int i = 0; i < 10_000 && runtime.lavaLevelScans() > 0; i++) runtime.serveAll();
            assertEquals(0, runtime.lavaLevelScans());
            assertEquals(-54, runtime.profile().lavaLevelY());
            double now = early.settings.get(Settings.SCALE_MELT_SOURCE_DEPTH);
            assertNotEquals(fallback, now);
            assertEquals(40.0 * 117, now, 1e-9, "re-pinned to the world's geometry");
        }
    }
}
