package me.alex4386.typhon.core.platform;

import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.palette.PaletteWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The record of placed blocks and BUILT as the engines see it (products stage, G6). */
class PlacedBlocksTest {
    @Test
    void marksAndClears() {
        PlacedBlocks r = new PlacedBlocks();
        assertTrue(r.isEmpty());
        assertTrue(r.set(3, -60, 5, true));
        assertFalse(r.set(3, -60, 5, true), "marking twice changes nothing");
        assertTrue(r.get(3, -60, 5));
        assertTrue(r.get(3 + 16, -60, 5 - 32), "only the block within its chunk counts");
        assertFalse(r.get(3, -59, 5));
        assertTrue(r.set(0, 200, 0, true));
        assertEquals(2, r.count());
        long[] mask = new long[PlacedBlocks.WORDS];
        assertTrue(r.read(-60 >> 4, mask));
        int i = Keys.local(3, -60, 5);
        assertNotEquals(0, mask[i >>> 6] & 1L << i);
        assertFalse(r.read(0, mask), "a section without marks reads nothing");
        assertTrue(r.set(3, -60, 5, false));
        assertFalse(r.set(3, -60, 5, false));
        assertFalse(r.read(-60 >> 4, mask), "a section whose last mark went is dropped");
        assertTrue(r.set(0, 200, 0, false));
        assertTrue(r.isEmpty());
    }

    @Test
    void theSavedFormRoundTripsAndIsTheSameWhateverTheOrder() {
        PlacedBlocks a = new PlacedBlocks(), b = new PlacedBlocks();
        int[][] blocks = {{0, -64, 0}, {15, 319, 15}, {7, 70, 9}, {8, 70, 9}, {1, 2, 3}};
        for (int[] p : blocks) a.set(p[0], p[1], p[2], true);
        for (int k = blocks.length - 1; k >= 0; k--) b.set(blocks[k][0], blocks[k][1], blocks[k][2], true);
        b.set(4, 4, 4, true);
        b.set(4, 4, 4, false);
        assertArrayEquals(a.encode(), b.encode(), "bit for bit, whatever the order of placing");
        PlacedBlocks back = PlacedBlocks.decode(a.encode());
        assertEquals(a, back);
        for (int[] p : blocks) assertTrue(back.get(p[0], p[1], p[2]));
        assertEquals(blocks.length, back.count());
        long[] other = a.encode();
        other[0] = PlacedBlocks.VERSION + 1;
        assertTrue(PlacedBlocks.decode(other).isEmpty(), "another version reads as empty: no loader for old data");
        assertTrue(PlacedBlocks.decode(new long[] {PlacedBlocks.VERSION, 1, 2}).isEmpty(), "a broken record reads as empty");
        assertTrue(PlacedBlocks.decode(null).isEmpty());
        assertArrayEquals(new long[] {PlacedBlocks.VERSION}, new PlacedBlocks().encode());
    }

    @Test
    void builtIsSolidGroundOfTheCrustsRow() {
        assertTrue(HostWorld.ground(BlockKind.BUILT));
        assertFalse(RockTable.isVoid(BlockKind.BUILT));
        assertEquals(RockTable.density(BlockKind.ROCK), RockTable.density(BlockKind.BUILT));
        assertTrue(Palette.placed(BlockKind.BUILT) == null, "read only: no palette entry places it");
    }

    /** Core sees BUILT where a player placed ground; plants and the like keep their kind, the mark still there. */
    @Test
    void coreSeesBuiltGround() {
        TestWorld host = new TestWorld();
        PaletteWorld world = new PaletteWorld(host, new PaletteCells(null));
        host.ground(0, 0, 15, 15, 60, 64);
        host.build(2, 65, 2, BlockKind.ROCK); // a stone wall
        host.build(3, 65, 2, BlockKind.VEGETATION); // planks
        assertEquals(BlockKind.BUILT, world.kind(2, 65, 2));
        assertEquals(BlockKind.VEGETATION, world.kind(3, 65, 2), "what is not ground keeps its kind");
        assertTrue(world.built(3, 65, 2), "and its mark");
        assertEquals(BlockKind.ROCK, world.kind(2, 64, 2), "the world's own ground stays");
        byte[] kinds = new byte[4096];
        assertTrue(world.readSection(0, 4, 0, kinds));
        assertEquals(BlockKind.BUILT.ordinal(), kinds[Keys.local(2, 65, 2)]);
        assertEquals(BlockKind.VEGETATION.ordinal(), kinds[Keys.local(3, 65, 2)]);
        assertEquals(BlockKind.ROCK.ordinal(), kinds[Keys.local(2, 64, 2)]);
        assertTrue(new WorldReads(world).built(2, 65, 2), "the reads ask the mark");
        assertFalse(world.convertible(2, 65, 2), "block expression leaves a player's block");
        assertTrue(world.convertible(2, 64, 2));

        // a break clears the mark; something placed there later is not the player's
        host.breakBlock(2, 65, 2);
        host.set(2, 65, 2, BlockKind.ROCK);
        assertEquals(BlockKind.ROCK, world.kind(2, 65, 2));

        // what core writes over a player's block is no longer the player's
        host.build(4, 65, 4, BlockKind.ROCK);
        world.place(1, new int[] {4}, new int[] {65}, new int[] {4}, new BlockKind[] {BlockKind.BASALT}, new byte[] {HostWorld.MODE_PLACE});
        assertFalse(world.built(4, 65, 4));
        assertEquals(BlockKind.BASALT, world.kind(4, 65, 4));
    }

    @Test
    void unloadAndReloadKeepTheMask() {
        TestWorld host = new TestWorld();
        PaletteWorld world = new PaletteWorld(host, new PaletteCells(null));
        host.ground(16, 0, 31, 15, 60, 64);
        host.build(20, 65, 3, BlockKind.ROCK);
        host.build(21, 66, 3, BlockKind.ROCK);
        host.unloadChunk(1, 0);
        assertFalse(world.built(20, 65, 3), "an unloaded chunk answers nothing and loads nothing");
        assertFalse(world.readBuilt(1, 4, 0, new long[PlacedBlocks.WORDS]));
        assertFalse(world.readSection(1, 4, 0, new byte[4096]));
        host.loadChunk(1, 0);
        assertEquals(BlockKind.BUILT, world.kind(20, 65, 3));
        assertEquals(BlockKind.BUILT, world.kind(21, 66, 3));
        assertEquals(BlockKind.AIR, world.kind(22, 66, 3));
    }

    /** The marks come with the section reads the service already budgets: one record read per section, nothing more. */
    @Test
    void theMarksComeWithTheBudgetedSectionReads() {
        TestWorld host = new TestWorld();
        PaletteWorld world = new PaletteWorld(host, new PaletteCells(null));
        host.ground(0, 0, 15, 15, 60, 64);
        for (int x = 0; x < 16; x++) host.build(x, 65, 7, BlockKind.ROCK);
        int[] built = {0};
        EngineSet engines = new EngineSet();
        engines.add(new Engine() {
            public String id() {
                return "probe";
            }

            public void step(double clockS, StepBudget budget) {}

            public void blockChanged(int x, int y, int z) {}

            public void sectionObserved(long sectionKey, byte[] kinds) {
                for (byte k : kinds) if (k == BlockKind.BUILT.ordinal()) built[0]++;
            }

            public void sectionUnloaded(long sectionKey) {}

            public void beforeSave() {}

            public EngineStats stats() {
                return EngineStats.NONE;
            }
        }, 1);
        WorldService service = new WorldService(new WorldReads(world), new SurfaceModel(null), engines, new BlockWriter());
        for (int sy = 3; sy <= 4; sy++) service.requestSection(Keys.section(0, sy, 0), 1);
        service.newTick(1);
        service.serveAll(world, StepBudget.ofUnits(1 << 20));
        assertEquals(2, service.sectionsRead, "a chunk's asked sections are read together");
        assertEquals(16, built[0], "the engines see the wall as BUILT");
        assertEquals(service.sectionsRead, host.builtReads, "one record read per section read");
    }
}
