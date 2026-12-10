package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorldReadsTest {
    private static TestWorld plain() {
        TestWorld world = new TestWorld();
        world.ground(-32, -32, 47, 47, 60, 70);
        return world;
    }

    @Test
    void oneBulkProbePerFlush() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        for (int x = 0; x < 40; x++) for (int z = 0; z < 40; z++) reads.request(x, z, HostWorld.UNKNOWN);
        assertEquals(0, world.probeCalls, "request reads nothing");
        reads.flush();
        assertEquals(1, world.probeCalls);
        assertEquals(1600, world.probedColumns);
        for (int x = 0; x < 40; x++) for (int z = 0; z < 40; z++) assertEquals(70, reads.floorY(x, z, HostWorld.UNKNOWN));
        assertEquals(1, world.probeCalls, "everything is served from the cache");
        assertEquals(1600, reads.hits);
        reads.flush();
        reads.request(3, 3, 70);
        reads.flush();
        assertEquals(1, world.probeCalls, "a cached column is not requested again, and an empty flush costs nothing");
    }

    @Test
    void aMissReadsThroughAndIsCached() {
        TestWorld world = plain();
        world.set(5, 71, 5, BlockKind.WATER);
        world.set(5, 72, 5, BlockKind.WATER);
        world.set(6, 70, 6, BlockKind.BASALT);
        WorldReads reads = new WorldReads(world);
        assertFalse(reads.cached(5, 5));
        assertEquals(70, reads.floorY(5, 5, HostWorld.UNKNOWN));
        assertEquals(2, reads.water(5, 5));
        assertEquals(HostWorld.STATE_OPEN, reads.state(5, 5));
        assertEquals(BlockKind.ROCK, reads.surfaceKind(5, 5));
        assertEquals(BlockKind.BASALT, reads.surfaceKind(6, 6));
        assertEquals(2, world.probeCalls);
        assertEquals(2, reads.misses);
        assertTrue(reads.cached(5, 5));
    }

    @Test
    void blockChangesInvalidateAtAndAboveTheFloorOnly() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        List<String> told = new ArrayList<>();
        reads.listen(new WorldReads.Listener() {
            @Override public void columnInvalidated(int x, int z) { told.add(x + "," + z); }
            @Override public void tileInvalidated(int cx, int cz) { told.add("tile " + cx + "," + cz); }
        });
        for (int x = 0; x < 5; x++) reads.floorY(x, 0, HostWorld.UNKNOWN);
        int probes = world.probeCalls;

        // far below the floor: the surface cannot have changed
        world.set(0, 40, 0, BlockKind.AIR);
        reads.blockChanged(0, 40, 0);
        assertTrue(reads.cached(0, 0));
        // at the floor: the floor block was dug away
        world.set(1, 70, 0, BlockKind.AIR);
        reads.blockChanged(1, 70, 0);
        assertFalse(reads.cached(1, 0));
        assertEquals(69, reads.floorY(1, 0, HostWorld.UNKNOWN));
        // above the floor: something was built
        world.set(2, 75, 0, BlockKind.ROCK);
        reads.blockChanged(2, 75, 0);
        assertEquals(75, reads.floorY(2, 0, HostWorld.UNKNOWN));
        // the block under the floor: still close enough to matter (a floor one block thick)
        reads.blockChanged(3, 69, 0);
        assertFalse(reads.cached(3, 0));
        reads.blockChanged(4, 68, 0);
        assertTrue(reads.cached(4, 0));
        // a column nobody read tells nobody
        reads.blockChanged(9, 70, 9);

        assertEquals(List.of("1,0", "2,0", "3,0"), told);
        assertEquals(probes + 2, world.probeCalls);
    }

    @Test
    void chunkUnloadAndLoadDropTheTile() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        List<String> told = new ArrayList<>();
        reads.listen(new WorldReads.Listener() {
            @Override public void columnInvalidated(int x, int z) { told.add(x + "," + z); }
            @Override public void tileInvalidated(int cx, int cz) { told.add("tile " + cx + "," + cz); }
        });
        assertEquals(70, reads.floorY(20, 3, HostWorld.UNKNOWN));
        assertEquals(70, reads.floorY(-1, -1, HostWorld.UNKNOWN));
        assertEquals(2, reads.tiles());

        for (int sy = -4; sy < 20; sy++) world.unload(1, sy, 0);
        reads.chunkUnloaded(1, 0);
        assertEquals(List.of("tile 1,0"), told);
        assertEquals(HostWorld.STATE_CLOSED, reads.state(20, 3));
        assertEquals(HostWorld.UNKNOWN, reads.floorY(20, 3, HostWorld.UNKNOWN));
        assertEquals(0, reads.water(20, 3));
        assertNull(reads.surfaceKind(20, 3));
        assertTrue(reads.cached(-1, -1), "other tiles stay");

        // the closed answer is cached too, and dropped when the chunk comes back
        for (int sy = -4; sy < 20; sy++) world.load(1, sy, 0);
        assertEquals(HostWorld.STATE_CLOSED, reads.state(20, 3));
        reads.chunkLoaded(1, 0);
        assertEquals(70, reads.floorY(20, 3, HostWorld.UNKNOWN));
        reads.chunkLoaded(7, 7);
        assertEquals(List.of("tile 1,0", "tile 1,0"), told, "a tile that holds nothing tells nobody");
    }

    @Test
    void unknownIsAnAnswerAndNeverSky() {
        TestWorld world = plain();
        // the surface is loaded, a section over it is not: from the top, what stands on the floor cannot be told
        world.unload(0, 6, 0); // y 96..111
        WorldReads reads = new WorldReads(world, 8);
        assertEquals(HostWorld.STATE_UNKNOWN, reads.state(1, 1));
        assertEquals(HostWorld.UNKNOWN, reads.floorY(1, 1, HostWorld.UNKNOWN));
        assertEquals(0, reads.water(1, 1));
        assertNull(reads.surfaceKind(1, 1));
        assertEquals(1, world.probeCalls, "the unknown answer is cached like any other");

        reads.invalidate(1, 1);
        assertEquals(70, reads.floorY(1, 1, 70), "a hinted probe only needs the sections around the hint");

        // an empty column: searched, no floor
        TestWorld empty = new TestWorld();
        WorldReads none = new WorldReads(empty);
        assertEquals(HostWorld.STATE_UNKNOWN, none.state(0, 0));
        assertEquals(HostWorld.UNKNOWN, none.floorY(0, 0, HostWorld.UNKNOWN));
        // a block appearing anywhere in a column without a known floor invalidates it
        empty.set(0, -60, 0, BlockKind.ROCK);
        none.blockChanged(0, -60, 0);
        assertEquals(-60, none.floorY(0, 0, HostWorld.UNKNOWN));
    }

    @Test
    void worldsWithoutVerticalLimits() {
        TestWorld world = new TestWorld();
        world.minY = world.maxY = HostWorld.UNKNOWN;
        world.knownTop = 3000;
        world.ground(0, 0, 3, 3, 2890, 2900);
        world.ground(0, 0, 3, 3, -3000, -2990);
        WorldReads reads = new WorldReads(world);
        assertEquals(2900, reads.floorY(1, 1, HostWorld.UNKNOWN));
        reads.invalidate(1, 1);
        assertEquals(-2990, reads.floorY(1, 1, -2985), "the hint picks the level");
    }

    @Test
    void whatTheCoreWritesUpdatesTheCacheWithoutAProbe() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        int[] told = {0};
        reads.listen(new WorldReads.Listener() {
            @Override public void columnInvalidated(int x, int z) { told[0]++; }
            @Override public void tileInvalidated(int cx, int cz) { told[0]++; }
        });
        reads.update(2, 2, 71, 0, BlockKind.BASALT);
        assertEquals(71, reads.floorY(2, 2, HostWorld.UNKNOWN));
        assertEquals(BlockKind.BASALT, reads.surfaceKind(2, 2));
        assertEquals(0, world.probeCalls);
        assertEquals(0, told[0]);
    }

    @Test
    void aRefreshReadsOldTilesAgainAFewAtATimeAndReportsOnlyWhatChanged() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        List<String> told = new ArrayList<>();
        reads.listen(new WorldReads.Listener() {
            @Override public void columnInvalidated(int x, int z) { told.add(x + "," + z); }
            @Override public void tileInvalidated(int cx, int cz) { told.add("tile " + cx + "," + cz); }
        });
        reads.step(10);
        int floor = reads.floorY(0, 0, HostWorld.UNKNOWN);
        reads.floorY(1, 0, HostWorld.UNKNOWN);
        reads.step(20);
        reads.floorY(16, 0, HostWorld.UNKNOWN);
        reads.floorY(32, 0, HostWorld.UNKNOWN);

        // nothing changed: the tiles are read again, nobody is told, everything stays cached
        long probes = reads.probes;
        assertEquals(0, reads.refresh(10, 8), "no tile is older than step 10");
        assertEquals(1, reads.refresh(15, 8), "the tile of step 10");
        assertEquals(probes + 1, reads.probes, "one probe for the whole tile");
        assertEquals(List.of(), told);
        assertTrue(reads.cached(0, 0) && reads.cached(1, 0) && reads.cached(16, 0));

        // a block the host did not report: found by the refresh, and only that column is reported
        world.set(1, floor + 1, 0, BlockKind.ROCK);
        world.set(16, floor + 1, 0, BlockKind.ROCK);
        reads.step(30);
        assertEquals(1, reads.refresh(25, 1), "at most one tile per call, the oldest first");
        assertEquals(List.of("16,0"), told);
        assertEquals(floor + 1, reads.floorY(16, 0, HostWorld.UNKNOWN));
        assertEquals(floor, reads.floorY(1, 0, HostWorld.UNKNOWN), "its tile's turn has not come yet");
        assertEquals(2, reads.refresh(25, 8), "the two others; the one just refreshed is not due");
        assertEquals(List.of("16,0", "1,0"), told);
        reads.step(40);
        assertEquals(3, reads.refresh(35, 8));
        assertEquals(List.of("16,0", "1,0"), told);
        assertEquals(floor + 1, reads.floorY(1, 0, HostWorld.UNKNOWN));
        assertEquals(2, reads.columnsChanged);

        // a tile that was dropped has no turn any more
        reads.chunkUnloaded(0, 0);
        reads.step(50);
        assertEquals(2, reads.refresh(45, 8));
    }

    @Test
    void aSectionOnlyDropsTheColumnsItCanChange() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        int floor = reads.floorY(0, 0, HostWorld.UNKNOWN);
        reads.floorY(1, 0, HostWorld.UNKNOWN);
        // a section far above the floor says nothing new about an open column
        reads.sectionLoaded(0, (floor >> 4) + 3, 0);
        assertTrue(reads.cached(0, 0) && reads.cached(1, 0));
        reads.sectionUnloaded(0, (floor >> 4) + 3, 0);
        assertTrue(reads.cached(0, 0));
        // the floor's own section does
        reads.sectionUnloaded(0, floor >> 4, 0);
        assertFalse(reads.cached(0, 0));
        assertFalse(reads.cached(1, 0));
    }

    @Test
    void channelsLiveAndDieWithTheirColumn() {
        TestWorld world = plain();
        WorldReads reads = new WorldReads(world);
        WorldReads.Channel aquifer = reads.channel("aquiferLevel");
        assertSame(aquifer, reads.channel("aquiferLevel"));
        assertTrue(Float.isNaN(aquifer.get(3, 3)));
        reads.floorY(3, 3, HostWorld.UNKNOWN);
        reads.floorY(4, 3, HostWorld.UNKNOWN);
        aquifer.set(3, 3, 41.5f);
        aquifer.set(4, 3, 40f);
        // a channel registered after the tile got its first one
        WorldReads.Channel heat = reads.channel("heat");
        heat.set(3, 3, 7f);
        assertEquals(41.5f, aquifer.get(3, 3));
        assertEquals(7f, heat.get(3, 3));
        assertTrue(Float.isNaN(heat.get(4, 3)));

        reads.blockChanged(3, 70, 3);
        assertTrue(Float.isNaN(aquifer.get(3, 3)));
        assertTrue(Float.isNaN(heat.get(3, 3)));
        assertEquals(40f, aquifer.get(4, 3));
        reads.chunkUnloaded(0, 0);
        assertTrue(Float.isNaN(aquifer.get(4, 3)));
    }
}
