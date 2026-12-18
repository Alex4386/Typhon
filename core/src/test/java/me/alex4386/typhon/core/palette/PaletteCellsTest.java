package me.alex4386.typhon.core.palette;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.platform.Palette.SilicaClass;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The store of placed stand-ins: exact read-back, stale entries, and what is saved. */
class PaletteCellsTest {
    @TempDir
    Path dir;

    /** A world that holds block ids, as a vanilla host does: a kind is placed as its palette id and read back by that id. */
    static class VanillaWorld extends TestWorld {
        final Long2ObjectOpenHashMap<String> ids = new Long2ObjectOpenHashMap<>();

        static long pos(int x, int y, int z) {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
        }

        /** Sets a block by id, as anything but core would: a player, another plugin. */
        void setId(int x, int y, int z, String id) {
            ids.put(pos(x, y, z), id);
            BlockKind natural = Palette.natural(id);
            set(x, y, z, natural == null ? BlockKind.ROCK : natural);
        }

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
            for (int i = 0; i < n; i++) setId(xs[i], ys[i], zs[i], Palette.placedId(kinds[i], Palette.silicaClass(silica, i)));
        }

        @Override
        public int paletteId(int x, int y, int z) {
            String id = ids.get(pos(x, y, z));
            return id == null ? -1 : Palette.idNumber(id);
        }

        @Override
        public boolean readPaletteIds(int sx, int sy, int sz, byte[] out) {
            if (!loaded(sx, sy, sz)) return false;
            for (int i = 0; i < 4096; i++) out[i] = (byte) paletteId((sx << 4) + Keys.localX(i), (sy << 4) + Keys.localY(i), (sz << 4) + Keys.localZ(i));
            return true;
        }
    }

    private static void place(HostWorld world, int x, int y, int z, BlockKind kind) {
        world.place(1, new int[] {x}, new int[] {y}, new int[] {z}, new BlockKind[] {kind}, new byte[] {HostWorld.MODE_PLACE});
    }

    private static BlockKind bulk(HostWorld world, int x, int y, int z) {
        byte[] kinds = new byte[4096];
        assertTrue(world.readSection(x >> 4, y >> 4, z >> 4, kinds));
        return BlockKind.values()[kinds[Keys.local(x, y, z)]];
    }

    /** A host that writes the mod's own blocks books nothing, and clears what a stand-in left at the block. */
    @Test
    void aHostWithTheModsBlocksBooksNothing() {
        boolean[] standIns = {true};
        VanillaWorld host = new VanillaWorld() {
            @Override
            public boolean placesStandIns() {
                return standIns[0];
            }
        };
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        place(world, 0, 70, 0, BlockKind.DACITE);
        assertNotNull(cells.get(0, 70, 0), "a stand-in is booked");
        standIns[0] = false;
        assertFalse(world.placesStandIns());
        place(world, 0, 70, 0, BlockKind.DACITE);
        place(world, 1, 70, 0, BlockKind.GABBRO);
        assertNull(cells.get(0, 70, 0), "the mod's block replaced the stand-in: its entry is gone");
        assertNull(cells.get(1, 70, 0), "the mod's block needs no entry");
    }

    @Test
    void standInsReadBackExactly() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        BlockKind[] kinds = {BlockKind.RHYOLITE, BlockKind.SCORIA, BlockKind.HYALOCLASTITE, BlockKind.GABBRO, BlockKind.BASALT, BlockKind.TUFF};
        for (int i = 0; i < kinds.length; i++) place(world, i, 70, 0, kinds[i]);
        for (int i = 0; i < kinds.length; i++) {
            assertEquals(kinds[i], world.kind(i, 70, 0), "read of " + kinds[i]);
            assertEquals(kinds[i], bulk(world, i, 70, 0), "bulk read of " + kinds[i]);
        }
        // without the store, each id reads as its natural kind
        assertEquals(BlockKind.GRANITE, host.kind(0, 70, 0));
        assertEquals(BlockKind.BASALT, host.kind(1, 70, 0));
        assertEquals(BlockKind.TUFF, host.kind(2, 70, 0));
        assertEquals(BlockKind.BASALT, host.kind(3, 70, 0));
        // what its id says already is not stored
        assertNull(cells.get(4, 70, 0));
        assertNull(cells.get(5, 70, 0));
        assertEquals(BlockKind.RHYOLITE, cells.get(0, 70, 0).kind);
    }

    /** The CONTACT cases of the block palette: stone becomes hornfels, sandstone in the inner aureole quartzite, granite and gabbro stay. */
    @Test
    void contactRockIsPlacedByKindAndReadsBackExactly() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        host.setId(0, 70, 0, "minecraft:stone");
        host.setId(1, 70, 0, "minecraft:sandstone");
        host.setId(2, 70, 0, "minecraft:sandstone");
        host.setId(3, 70, 0, "minecraft:granite");
        place(world, 4, 70, 0, BlockKind.GABBRO);
        place(world, 5, 70, 0, BlockKind.DACITE);
        host.setId(6, 70, 0, "minecraft:deepslate");
        byte inner = (byte) me.alex4386.typhon.core.express.Alteration.CONTACT_INNER.ordinal(),
                aureole = (byte) me.alex4386.typhon.core.express.Alteration.CONTACT_AUREOLE.ordinal();
        world.alter(7, new int[] {0, 1, 2, 3, 4, 5, 6}, new int[] {70, 70, 70, 70, 70, 70, 70}, new int[] {0, 0, 0, 0, 0, 0, 0},
                new byte[] {aureole, inner, aureole, inner, inner, aureole, aureole});
        assertEquals(BlockKind.HORNFELS, world.kind(0, 70, 0));
        assertEquals(Palette.idNumber("minecraft:deepslate"), host.paletteId(0, 70, 0), "hornfels on a vanilla world is deepslate");
        assertEquals(BlockKind.QUARTZITE, world.kind(1, 70, 0));
        assertEquals(BlockKind.SEDIMENT, world.kind(2, 70, 0), "sandstone short of the inner aureole stays");
        assertEquals(BlockKind.GRANITE, world.kind(3, 70, 0));
        assertEquals(BlockKind.GABBRO, world.kind(4, 70, 0));
        assertEquals(BlockKind.HORNFELS, world.kind(5, 70, 0), "a stand-in is altered by its exact kind");
        assertEquals(BlockKind.HORNFELS, world.kind(6, 70, 0), "deepslate stays deepslate and is booked as hornfels");
        assertEquals(BlockKind.HORNFELS, bulk(world, 6, 70, 0));
        // what no kind rule took went to the host's id rules and plant routines
        assertEquals(3, host.alterations.size());
        // without the store, hornfels falls back to the dense crust, quartzite to sediment
        assertEquals(BlockKind.DENSE_ROCK, host.kind(0, 70, 0));
        assertEquals(BlockKind.SEDIMENT, host.kind(1, 70, 0));
    }

    @Test
    void anEntryWhoseBlockWasChangedIsDropped() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        place(world, 0, 70, 0, BlockKind.RHYOLITE);
        place(world, 1, 70, 0, BlockKind.RHYOLITE);
        place(world, 2, 70, 0, BlockKind.HYALOCLASTITE);
        // a player puts stone and tuff there: no core write
        host.setId(0, 70, 0, "minecraft:stone");
        host.setId(1, 70, 0, "minecraft:tuff");
        host.setId(2, 70, 0, "minecraft:granite");
        assertEquals(BlockKind.ROCK, world.kind(0, 70, 0));
        assertNull(cells.get(0, 70, 0), "dropped on read");
        assertEquals(BlockKind.TUFF, bulk(world, 1, 70, 0));
        assertNull(cells.get(1, 70, 0), "dropped on the bulk read");
        assertEquals(BlockKind.GRANITE, world.kind(2, 70, 0));
        assertEquals(3, cells.dropped);
    }

    /** Ash placed by composition: each class is its own block, and reads back as ash with its class, through the writer too. */
    @Test
    void ashOfEachClassReadsBackWithItsClass() {
        VanillaWorld host = new VanillaWorld();
        host.ground(-8, -8, 8, 8, 0, 100);
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        SilicaClass[] classes = {SilicaClass.MAFIC, SilicaClass.INTERMEDIATE, SilicaClass.FELSIC};
        String[] ids = {"minecraft:black_concrete_powder", "minecraft:gray_concrete_powder", "minecraft:light_gray_concrete_powder"};
        for (int i = 0; i < 3; i++) {
            world.place(1, new int[] {i}, new int[] {70}, new int[] {0}, new BlockKind[] {BlockKind.ASH}, new byte[] {HostWorld.MODE_PLACE},
                    null, new byte[] {(byte) classes[i].ordinal()});
            assertEquals(ids[i], host.ids.get(VanillaWorld.pos(i, 70, 0)));
            assertEquals(BlockKind.ASH, world.kind(i, 70, 0));
            assertEquals(BlockKind.ASH, bulk(world, i, 70, 0));
            assertEquals(classes[i], cells.get(i, 70, 0).silica);
        }
        // the same through the block writer, as the engines place
        me.alex4386.typhon.core.engine.BlockWriter writer = new me.alex4386.typhon.core.engine.BlockWriter();
        for (int i = 0; i < 3; i++)
            writer.place(me.alex4386.typhon.core.engine.BlockWriter.FEATURE, i, 71, 0, BlockKind.ASH, HostWorld.MODE_PLACE, HostWorld.AXIS_Y, classes[i]);
        writer.flushAll(world);
        for (int i = 0; i < 3; i++) {
            assertEquals(ids[i], host.ids.get(VanillaWorld.pos(i, 71, 0)));
            assertEquals(classes[i], cells.get(i, 71, 0).silica);
        }
        // a kind with one entry ignores the class it is given and books nothing where its id tells all
        world.place(1, new int[] {5}, new int[] {70}, new int[] {0}, new BlockKind[] {BlockKind.BASALT}, new byte[] {HostWorld.MODE_PLACE},
                null, new byte[] {(byte) SilicaClass.NONE.ordinal()});
        assertNull(cells.get(5, 70, 0));
        // a block placed over the ash takes its entry away
        place(world, 0, 70, 0, BlockKind.BASALT);
        assertNull(cells.get(0, 70, 0));
    }

    /**
     * The deposits' kinds (products G3) read back exactly through the store, and fall back mildly
     * without it. Pumice placed as white powder is booked, the entry both hosts' hardening guards look
     * for, so it stays powder in water as ash does. A class it is placed with is kept, as for any kind.
     */
    @Test
    void depositKindsAreBookedAndReadBackExactly() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        BlockKind[] kinds = {BlockKind.PUMICE, BlockKind.RED_SCORIA, BlockKind.DEBRIS};
        BlockKind[] fallback = {BlockKind.ASH, BlockKind.BASALT, BlockKind.GRAVEL};
        for (int i = 0; i < kinds.length; i++) place(world, i, 70, 0, kinds[i]);
        world.place(1, new int[] {3}, new int[] {70}, new int[] {0}, new BlockKind[] {BlockKind.PUMICE}, new byte[] {HostWorld.MODE_PLACE},
                null, new byte[] {(byte) SilicaClass.FELSIC.ordinal()});
        for (int i = 0; i < kinds.length; i++) {
            assertEquals(kinds[i], world.kind(i, 70, 0), "read of " + kinds[i]);
            assertEquals(kinds[i], bulk(world, i, 70, 0), "bulk read of " + kinds[i]);
            assertEquals(fallback[i], host.kind(i, 70, 0), kinds[i] + " without the store");
        }
        assertEquals("minecraft:white_concrete_powder", host.ids.get(VanillaWorld.pos(0, 70, 0)));
        cells.publish();
        int powder = Palette.idNumber("minecraft:white_concrete_powder");
        assertEquals(powder, cells.expectedId(0, 70, 0), "the guards' check: an entry with the block's id");
        assertEquals(powder, cells.expectedId(3, 70, 0));
        assertEquals(BlockKind.PUMICE, cells.get(3, 70, 0).kind);
        assertEquals(SilicaClass.FELSIC, cells.get(3, 70, 0).silica, "one block for every class, which the store keeps");
        // natural gravel and powder a player sets are no deposit
        host.setId(0, 71, 0, "minecraft:white_concrete_powder");
        host.setId(2, 71, 0, "minecraft:gravel");
        assertEquals(BlockKind.ASH, world.kind(0, 71, 0));
        assertEquals(BlockKind.GRAVEL, world.kind(2, 71, 0));
    }

    /** A block the host leaves (protected, a convert it skipped) is not booked, and keeps the entry it had. */
    @Test
    void aBlockTheHostRefusedKeepsWhatItWas() {
        java.util.Set<Long> protectedAt = new java.util.HashSet<>();
        VanillaWorld host = new VanillaWorld() {
            @Override
            public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica, boolean[] refused) {
                for (int i = 0; i < n; i++) {
                    if (protectedAt.contains(pos(xs[i], ys[i], zs[i]))) refused[i] = true;
                    else setId(xs[i], ys[i], zs[i], Palette.placed(kinds[i]));
                }
            }
        };
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        // a player's andesite wall, protected: dacite's stand-in is andesite too
        host.setId(0, 70, 0, "minecraft:andesite");
        protectedAt.add(VanillaWorld.pos(0, 70, 0));
        place(world, 0, 70, 0, BlockKind.DACITE);
        assertNull(cells.get(0, 70, 0), "nothing booked where nothing was written");
        assertEquals(BlockKind.ANDESITE, world.kind(0, 70, 0));
        // rhyolite Typhon placed, protected afterwards: lava over it is refused, and it stays rhyolite
        place(world, 1, 70, 0, BlockKind.RHYOLITE);
        protectedAt.add(VanillaWorld.pos(1, 70, 0));
        place(world, 1, 70, 0, BlockKind.LAVA);
        assertEquals(BlockKind.RHYOLITE, world.kind(1, 70, 0));
    }

    /** A block changed by anything but core loses its entry, even where the new block has the same id. */
    @Test
    void aBlockChangedByAPlayerLosesItsEntryEvenWithTheSameId() throws IOException {
        VanillaWorld host = new VanillaWorld();
        host.ground(-8, -8, 8, 8, 0, 100);
        try (var runtime = me.alex4386.typhon.core.world.WorldRuntime.open(host, "w",
                new me.alex4386.typhon.core.settings.SettingsLayer(me.alex4386.typhon.core.settings.SettingsLayer.Level.GLOBAL, "global", null,
                        me.alex4386.typhon.core.settings.WorldProfile.NONE), StoreIo.inline((level, message) -> {}))) {
            runtime.world.place(1, new int[] {0}, new int[] {70}, new int[] {0}, new BlockKind[] {BlockKind.RHYOLITE}, new byte[] {HostWorld.MODE_PLACE});
            assertEquals(BlockKind.RHYOLITE, runtime.world.kind(0, 70, 0));
            // a player mines it and puts ordinary granite back: same id, not Typhon's
            host.setId(0, 70, 0, "minecraft:air");
            runtime.blockChanged(0, 70, 0);
            host.setId(0, 70, 0, "minecraft:granite");
            runtime.blockChanged(0, 70, 0);
            assertEquals(BlockKind.GRANITE, runtime.world.kind(0, 70, 0));
            assertNull(runtime.cells.get(0, 70, 0));
        }
    }

    /** A change the host noted before core booked the block again does not take the new booking. */
    @Test
    void aLateChangeLeavesANewerBooking() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        place(world, 0, 70, 0, BlockKind.RHYOLITE);
        long noted = PaletteCells.stamp();
        place(world, 0, 70, 0, BlockKind.DACITE);
        cells.dropUnchangedSince(0, 70, 0, noted);
        assertEquals(BlockKind.DACITE, world.kind(0, 70, 0), "booked after the change was noted");
        cells.dropUnchangedSince(0, 70, 0, PaletteCells.stamp());
        assertNull(cells.get(0, 70, 0));
    }

    @Test
    void aCoreWriteOfAnHonestBlockClearsTheEntry() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        place(world, 0, 70, 0, BlockKind.RHYOLITE);
        place(world, 0, 70, 0, BlockKind.LAVA);
        assertNull(cells.get(0, 70, 0));
        assertEquals(BlockKind.LAVA, world.kind(0, 70, 0));
    }

    @Test
    void theViewTellsTheExpectedIdWithoutALock() {
        VanillaWorld host = new VanillaWorld();
        PaletteCells cells = new PaletteCells(null);
        PaletteWorld world = new PaletteWorld(host, cells);
        place(world, -3, 70, 5, BlockKind.SCORIA);
        assertEquals(-1, cells.expectedId(-3, 70, 5), "not before the publish");
        cells.publish();
        assertEquals(Palette.idNumber("minecraft:blackstone"), cells.expectedId(-3, 70, 5));
        assertEquals(-1, cells.expectedId(-3, 71, 5));
        // ash carries its silica class, which the block does not tell: kept although its id reads as ash
        cells.book(0, 64, 0, BlockKind.ASH, SilicaClass.MAFIC, "minecraft:black_concrete_powder");
        cells.publish();
        assertEquals(Palette.idNumber("minecraft:black_concrete_powder"), cells.expectedId(0, 64, 0));
        // it falls: the entry goes with it, and is booked where it lands
        PaletteCells.Cell fell = cells.take(0, 64, 0);
        assertEquals(SilicaClass.MAFIC, fell.silica);
        cells.book(0, 60, 0, fell.kind, fell.silica, fell.vanillaId);
        cells.publish();
        assertEquals(-1, cells.expectedId(0, 64, 0));
        assertEquals(fell.idNumber, cells.expectedId(0, 60, 0));
        assertSame(fell, PaletteCells.Cell.named(fell.name(), fell.vanillaId));
    }

    /**
     * Sections emptied and filled again, in turn, take each other's arrays: nothing of an emptied section shows in the
     * next, and a section published before and written over in place tells each block's id of the last publish.
     */
    @Test
    void sectionsEmptiedAndFilledAgainKeepNothingOfEachOther() {
        PaletteCells cells = new PaletteCells(null);
        int ash = Palette.idNumber("minecraft:black_concrete_powder"), pumice = Palette.idNumber("minecraft:white_concrete_powder");
        for (int round = 0; round < 40; round++) {
            // twenty sections side by side, more than a region keeps arrays of
            for (int s = 0; s < 20; s++) cells.book(s * 16 + round % 16, 70, 0, BlockKind.ASH, SilicaClass.MAFIC, "minecraft:black_concrete_powder");
            cells.publish();
            for (int s = 0; s < 20; s++) {
                int x = s * 16 + round % 16;
                assertEquals(ash, cells.expectedId(x, 70, 0), "round " + round + ", section " + s);
                if (round > 0) assertEquals(-1, cells.expectedId(s * 16 + (round - 1) % 16, 70, 0), "the block before was cleared");
                cells.drop(x, 70, 0);
            }
            cells.publish();
            for (int s = 0; s < 20; s++) assertEquals(-1, cells.expectedId(s * 16 + round % 16, 70, 0));
            for (int s = 0; s < 20; s++) assertNull(cells.get(s * 16 + round % 16, 70, 0));
        }
        // one section published again and again, its blocks changing: each publish tells the blocks as they are
        for (int round = 0; round < 10; round++) {
            boolean even = round % 2 == 0;
            cells.book(1, 80, 1, BlockKind.ASH, SilicaClass.MAFIC, "minecraft:black_concrete_powder");
            if (even) cells.book(2, 80, 1, BlockKind.PUMICE, SilicaClass.FELSIC, "minecraft:white_concrete_powder");
            else cells.drop(2, 80, 1);
            cells.publish();
            assertEquals(ash, cells.expectedId(1, 80, 1));
            assertEquals(even ? pumice : -1, cells.expectedId(2, 80, 1), "round " + round);
        }
    }

    @Test
    void entriesAreSavedAndReadBack() throws IOException {
        StoreIo io = StoreIo.inline();
        VanillaWorld host = new VanillaWorld();
        host.saveDirectory = dir;
        try (WorldStore store = WorldStore.open(dir, io)) {
            PaletteWorld world = new PaletteWorld(host, new PaletteCells(store));
            // a dense section of mixed entries, a block in a negative region, and one far up
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++)
                    place(world, x, 64, z, (x + z) % 3 == 0 ? BlockKind.RHYOLITE : (x + z) % 3 == 1 ? BlockKind.SCORIA : BlockKind.HYALOCLASTITE);
            place(world, -300, -40, -1, BlockKind.GABBRO);
            place(world, 5, 300, 5, BlockKind.RHYOLITE);
            assertEquals(3, store.save().regionsWritten());
        }
        // changed while Typhon was away
        host.setId(1, 64, 1, "minecraft:stone");

        try (WorldStore store = WorldStore.open(dir, io)) {
            PaletteCells cells = new PaletteCells(store);
            PaletteWorld world = new PaletteWorld(host, cells);
            // the column loads: its region is read and checked against the blocks
            cells.columnLoaded(0, 0, -4, 19);
            store.columnLoaded(0, 0, -4, 19, world);
            assertNull(cells.get(1, 64, 1), "the changed block's entry is dropped when the column loads");
            assertEquals(1, cells.dropped);
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++) {
                    if (x == 1 && z == 1) continue;
                    BlockKind expected = (x + z) % 3 == 0 ? BlockKind.RHYOLITE : (x + z) % 3 == 1 ? BlockKind.SCORIA : BlockKind.HYALOCLASTITE;
                    assertEquals(expected, world.kind(x, 64, z));
                }
            assertEquals(BlockKind.ROCK, world.kind(1, 64, 1));
            assertEquals(BlockKind.RHYOLITE, world.kind(5, 300, 5));
            // a region no column of which was reported loaded is read when a block of it is
            assertEquals(BlockKind.GABBRO, world.kind(-300, -40, -1));
            cells.publish();
            assertEquals(Palette.idNumber("minecraft:smooth_basalt"), cells.expectedId(-300, -40, -1));
            // the region of the loaded column is kept in memory, the other is not
            assertTrue(cells.keep(cells.store().region(Keys.regionOf(0, 64, 0))));
            assertFalse(cells.keep(cells.store().region(Keys.regionOf(-300, -40, -1))));
            cells.columnUnloaded(0, 0);
            assertFalse(cells.keep(cells.store().region(Keys.regionOf(0, 64, 0))));
        }
    }

    @Test
    void anEmptiedRegionLeavesNoFile() throws IOException {
        StoreIo io = StoreIo.inline();
        VanillaWorld host = new VanillaWorld();
        try (WorldStore store = WorldStore.open(dir, io)) {
            PaletteWorld world = new PaletteWorld(host, new PaletteCells(store));
            place(world, 0, 64, 0, BlockKind.RHYOLITE);
            store.save();
            assertTrue(java.nio.file.Files.exists(dir.resolve("regions/palette.cells/r.0.0.0.bin")));
            place(world, 0, 64, 0, BlockKind.BASALT);
            store.save();
            assertFalse(java.nio.file.Files.exists(dir.resolve("regions/palette.cells/r.0.0.0.bin")));
        }
    }
}
