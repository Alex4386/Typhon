package me.alex4386.typhon.core.lava;

import static me.alex4386.typhon.core.lava.LavaFieldTest.BASALT;
import static me.alex4386.typhon.core.lava.LavaFieldTest.MINUTE;
import static me.alex4386.typhon.core.lava.LavaFieldTest.SCALE;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Lava through the world store: the two region layers, the clock, and what happens when the blocks changed meanwhile. */
class LavaStoreTest {
    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    /** Ground falling one block every three blocks towards +x, from Y 100 at the vent, in real blocks. */
    static TestWorld slope() {
        TestWorld world = new TestWorld();
        for (int x = -40; x <= 120; x++) for (int z = -40; z <= 40; z++) world.fill(x, z, 40, 100 - Math.floorDiv(x, 3), BlockKind.ROCK);
        return world;
    }

    /** One opening of the world: its store, its lava and the field of the vent at the origin. */
    private final class Session implements AutoCloseable {
        final TestWorld world;
        final WorldStore store;
        final LavaWorld lava;
        final LavaField field;

        Session(TestWorld world) throws IOException {
            this(world, dir);
        }

        Session(TestWorld world, Path at) throws IOException {
            this.world = world;
            store = WorldStore.open(at, io);
            lava = new LavaWorld(new WorldReads(world), store);
            field = lava.field(7, "main", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 0, 0);
        }

        void run(int seconds) {
            for (int t = 0; t < seconds; t += 10) {
                lava.advance(world, 10);
                field.step(world, 10);
            }
        }

        JsonObject save() {
            JsonObject saved = field.save();
            lava.beforeSave();
            store.save();
            return saved;
        }

        @Override
        public void close() {
            store.close();
        }
    }

    static long count(TestWorld world, BlockKind kind) {
        long n = 0;
        for (int x = -40; x <= 120; x++) for (int z = -40; z <= 40; z++) for (int y = 60; y <= 110; y++) if (world.kind(x, y, z) == kind) n++;
        return n;
    }

    static long molten(TestWorld world) {
        return count(world, BlockKind.LAVA) + count(world, BlockKind.MOLTEN_CRUST);
    }

    static void assertBooks(LavaField.Stats stats) {
        assertEquals(stats.eruptedM3(), stats.pendingM3() + stats.fieldM3() + stats.solidifiedM3() + stats.droppedM3(),
                1e-5 * stats.eruptedM3(), "erupted = waiting at the vent + standing + rock + dropped");
    }

    @Test
    void aSavedFieldGoesOnWhereItWas() throws IOException {
        TestWorld world = slope();
        JsonObject saved;
        LavaField.Stats before;
        double clock, thickness, temperature, crust;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, BASALT);
            s.run(20 * MINUTE);
            saved = s.save();
            before = s.field.stats();
            clock = s.lava.clockS();
            thickness = s.field.thicknessM(3, 0);
            temperature = s.field.temperatureC(3, 0);
            crust = s.field.crustM(3, 0);
            assertTrue(before.cells() > 30 && thickness > 0, "a flow to save: " + before);
            assertTrue(RegionStoreTestFiles.any(dir, "lava.cells"), "the cells are in their region layer");
            assertTrue(RegionStoreTestFiles.any(dir, "deposit.ground"), "and the ground in the deposit ledger");
        }
        assertEquals(clock, 20.0 * MINUTE);

        try (Session s = new Session(world)) {
            assertEquals(clock, s.lava.clockS(), "the world's lava clock is in world.json");
            assertEquals(before.cells(), s.lava.pendingCells() - before.waitingCells(), "every cell waits for its section");
            s.field.restore(saved);
            LavaField.Stats restored = s.field.stats();
            assertEquals(before.eruptedM3(), restored.eruptedM3());
            assertEquals(before.fieldM3(), restored.fieldM3(), 1e-4 * before.fieldM3(), "what waits on disk is already in the books");
            assertEquals(before.solidifiedM3(), restored.solidifiedM3(), 1e-9 * before.eruptedM3());
            assertEquals(before.seconds(), restored.seconds());
            assertBooks(restored);

            s.field.step(world, 0); // nothing simulated: the cells are only taken up
            LavaField.Stats adopted = s.field.stats();
            assertEquals(0, s.lava.pendingCells());
            assertEquals(0, s.lava.cellsDropped + s.lava.orphansDropped, "the blocks still show every cell");
            assertEquals(before.cells(), adopted.cells());
            assertEquals(before.waitingCells(), adopted.waitingCells());
            assertEquals(before.fieldM3(), adopted.fieldM3(), 1e-4 * before.fieldM3());
            assertEquals(thickness, s.field.thicknessM(3, 0), 1e-5);
            assertEquals(temperature, s.field.temperatureC(3, 0), 1e-2);
            assertEquals(crust, s.field.crustM(3, 0), 1e-5);
            assertTrue(s.lava.holds(3, 100, 3 - 3) || s.field.holds(3, 100, 0), "its lava blocks are its own again");

            // the supply was saved too: the flow grows on, then freezes without leaving lava behind
            s.run(10 * MINUTE);
            assertEquals(2.0 * 30 * MINUTE, s.field.stats().eruptedM3(), 1e-6);
            assertTrue(s.field.stats().lengthM() >= before.lengthM());
            s.field.freezeAll(world);
            assertEquals(0, molten(world));
            assertEquals(0, s.field.stats().cells() + s.field.stats().waitingCells());
            assertBooks(s.field.stats());
            s.save();
        }

        // nothing is in flight any more: no cell file is left, the ground stays
        assertFalse(RegionStoreTestFiles.any(dir, "lava.cells"));
        try (Session s = new Session(world)) {
            assertEquals(0, s.lava.pendingCells());
            assertTrue(s.lava.residualM(3, 0) > 0, "what froze thinner than a block is still on its column");
            assertTrue(s.lava.rockTemperatureC(3, 0) > 500, "and still hot");
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void crystalsAndVesiclesOfCellsAndSourcesAreSavedWithThem() throws IOException {
        TestWorld world = slope();
        JsonObject saved;
        double crystals, porosity;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, LavaFieldTest.CRYSTAL_BASALT, 0.3);
            s.run(20 * MINUTE);
            crystals = s.field.carriedCrystals(3, 0);
            porosity = s.field.porosity(3, 0);
            assertEquals(0.45, crystals, 1e-6);
            assertEquals(0.3, porosity, 1e-6);
            saved = s.save();
        }
        try (Session s = new Session(world)) {
            s.field.restore(saved);
            s.field.step(world, 0); // the cells are only taken up
            assertEquals(crystals, s.field.carriedCrystals(3, 0));
            assertEquals(porosity, s.field.porosity(3, 0));
            // the source erupts on with what it brought
            s.run(10 * MINUTE);
            assertEquals(0.45, s.field.carriedCrystals(0, 0), 1e-6);
            assertEquals(0.3, s.field.porosity(0, 0), 1e-6);
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aSavedFieldRefusesWhatIsNotItsOwn() throws IOException {
        try (Session s = new Session(slope())) {
            s.field.source(0, 0, 2, BASALT);
            s.run(MINUTE);
            JsonObject saved = s.save();
            LavaField other = s.lava.field(7, "flank", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 0, 0);
            assertThrows(IOException.class, () -> other.restore(saved), "another field's id");
            LavaField moved = s.lava.field(8, "main", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 5, 0);
            assertThrows(IOException.class, () -> moved.restore(saved), "another origin");
            JsonObject old = saved.deepCopy();
            old.addProperty("format", 0);
            LavaField fresh = s.lava.field(9, "main", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 0, 0);
            assertThrows(IOException.class, () -> fresh.restore(old), "another format");
            JsonObject extra = saved.deepCopy();
            extra.addProperty("cells", "AAAA");
            assertThrows(IOException.class, () -> fresh.restore(extra), "an unknown key");
            assertEquals(0, fresh.stats().eruptedM3(), "and nothing was changed");
            fresh.restore(saved);
            assertThrows(IllegalStateException.class, () -> s.field.restore(saved), "a field in use");
        }
    }

    @Test
    void aRegionTakenInPiecesWritesWhatTheWholeWrites() throws IOException {
        TestWorld world = slope();
        try (Session s = new Session(world)) {
            LavaField flank = s.lava.field(8, "flank", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 30, 10);
            s.field.source(0, 0, 2, BASALT);
            flank.source(30, 10, 2, BASALT);
            for (int t = 0; t < 20 * MINUTE; t += 10) {
                s.lava.advance(world, 10);
                s.field.step(world, 10);
                flank.step(world, 10);
            }
            LavaCells.Region region = s.lava.cellRegion(3, 100, 0);
            // cells read from disk wait in the region beside the fields' own: frozen ones of another volcano stand for them
            // here, out of the order they froze in
            for (int i = 0; i < 40; i++) {
                LavaField.Cell live = region.cells.get(i * 3);
                LavaField.Cell c = new LavaField.Cell(live.x, live.z, live.base, 0, 0.1);
                c.rock = live.base + 1;
                c.seq = (i * 17) % 40;
                c.t = 900 - i;
                region.pending.computeIfAbsent(Keys.sectionOf(c.x, c.base, c.z), k -> new ArrayList<>())
                        .add(new LavaCells.Pending(c, 99 + i % 2, "older", i % 2 == 0));
                region.pendingCount++;
            }
            assertTrue(region.cells.size() > 120, "cells of two fields: " + region.cells.size());
            LavaCells layer = new LavaCells(s.lava);
            me.alex4386.typhon.core.store.ByteSink whole = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
            layer.write(region, whole);

            me.alex4386.typhon.core.store.RegionLayer.SnapshotPieces pieces = layer.snapshotInPieces(region);
            int steps = 0;
            while (!pieces.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(7))) steps++;
            assertTrue(steps > 10, "taken in pieces: " + steps);
            me.alex4386.typhon.core.store.ByteSink out = new me.alex4386.typhon.core.store.ByteSink(1 << 12);
            pieces.payload().write(out);
            assertArrayEquals(whole.toByteArray(), out.toByteArray(), "the same bytes, in the same order");
            region.pending.clear();
            region.pendingCount = 0;
        }
    }

    @Test
    void cellsWhoseBlocksAreGoneAreDroppedAndTheRestKept() throws IOException {
        TestWorld world = slope();
        JsonObject saved;
        LavaField.Stats before;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, BASALT);
            s.run(20 * MINUTE);
            s.field.source(0, 0, 0, BASALT);
            s.run(10);
            saved = s.save();
            before = s.field.stats();
        }
        // while the plugin was away somebody took the lava off the columns of x = 2..4 and dug out the ground under x = 6
        int removed = 0;
        for (int x = 2; x <= 6; x++) {
            for (int z = -40; z <= 40; z++) {
                int floor = 100 - Math.floorDiv(x, 3);
                BlockKind shown = world.kind(x, floor + 1, z);
                if (shown != BlockKind.LAVA && shown != BlockKind.MOLTEN_CRUST) continue;
                if (x == 5) continue;
                removed++;
                world.set(x, floor + 1, z, BlockKind.AIR);
                if (x == 6) world.set(x, floor, z, BlockKind.AIR);
            }
        }
        assertTrue(removed >= 4, "the flow crossed those columns: " + removed);

        try (Session s = new Session(world)) {
            s.field.restore(saved);
            s.field.step(world, 0);
            LavaField.Stats after = s.field.stats();
            assertEquals(removed, s.lava.cellsDropped, "one cell for every column that no longer shows its lava");
            assertEquals(before.cells() - removed, after.cells(), "the others are taken up");
            assertTrue(after.droppedM3() > 0, "what the dropped cells held is in the books as dropped");
            assertEquals(before.fieldM3(), after.fieldM3() + after.droppedM3(), 1e-4 * before.fieldM3());
            assertBooks(after);
            assertEquals(0, s.field.thicknessM(3, 0));
            assertTrue(s.field.thicknessM(5, 0) > 0);
            // the lava that is left flows into the gap again and everything freezes
            s.run(10 * MINUTE);
            s.field.freezeAll(world);
            assertEquals(0, molten(world));
            assertBooks(s.field.stats());
        }
    }

    @Test
    void storedLavaInChunksNobodyVisitsCostsNothingUntilTheyLoad() throws IOException {
        TestWorld world = slope();
        int cells;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, BASALT);
            s.run(5 * MINUTE);
            s.save();
            cells = s.field.stats().cells();
            assertTrue(cells > 0);
        }
        // a restart; the chunks of the flow are not loaded
        for (int sx = -3; sx <= 8; sx++) for (int sz = -3; sz <= 3; sz++) for (int sy = 2; sy <= 7; sy++) world.unload(sx, sy, sz);
        try (Session s = new Session(world)) {
            s.run(10);
            assertEquals(cells, s.lava.pendingCells(), "every cell waits for its chunk");
            world.loadedCalls = 0;
            for (int tick = 0; tick < 100; tick++) {
                s.lava.advance(world, 1);
                s.field.step(world, 1);
            }
            assertTrue(world.loadedCalls <= 20, "nobody said a chunk loaded: the waiting sections are asked about once"
                    + " in a long while, not at every tick: " + world.loadedCalls + " calls in 100 ticks");

            // the host says so: the cells of that chunk are taken up at the next step
            for (int sy = 2; sy <= 7; sy++) world.load(0, sy, 0);
            s.lava.columnLoaded(0, 0);
            s.field.step(world, 0);
            assertTrue(s.lava.pendingCells() < cells && s.field.thicknessM(1, 0) > 0, "the vent's chunk is back: " + s.lava.pendingCells());
            assertEquals(0, s.lava.cellsDropped + s.lava.orphansDropped);

            // and a load nobody reported is found by the slow poll
            for (int sx = -3; sx <= 8; sx++) for (int sz = -3; sz <= 3; sz++) for (int sy = 2; sy <= 7; sy++) world.load(sx, sy, sz);
            for (int tick = 0; tick < 250 && s.lava.pendingCells() > 0; tick++) s.lava.advance(world, 0);
            assertEquals(0, s.lava.pendingCells());
            assertEquals(0, s.lava.cellsDropped + s.lava.orphansDropped);
        }
    }

    @Test
    void whatFreezesAfterARestartSortsAfterTheFrozenLavaThatWasStored() throws IOException {
        TestWorld world = slope();
        long frozen;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, BASALT);
            s.run(5 * MINUTE);
            // frozen, but no column can be written: the rock waits, in the order it froze
            for (int x = -40; x <= 120; x++) for (int z = -40; z <= 40; z++) world.closed.add(me.alex4386.typhon.core.platform.Keys.column(x, z));
            s.field.freezeAll(world);
            frozen = s.field.stats().waitingCells();
            assertTrue(frozen > 10 && s.lava.sequence >= frozen, frozen + " cells froze, the order stands at " + s.lava.sequence);
            s.save();
        }
        try (Session s = new Session(world)) {
            assertTrue(s.lava.sequence >= frozen, "the order goes on after the stored cells, not from 0: " + s.lava.sequence);
        }
    }

    @Test
    void aSleepingCellKeepsTheCoolingItOwesOverARestart() throws IOException {
        // a pond in a pit: it sleeps, and is cooled only at long intervals
        TestWorld world = new TestWorld();
        world.ground(-8, -8, 8, 8, 90, 100);
        world.fill(0, 0, 99, 100, BlockKind.AIR);
        JsonObject saved;
        double owed, clock;
        try (Session s = new Session(world)) {
            s.field.add(0, 0, 0.8 * SCALE.columnAreaM2(), BASALT);
            s.run(3 * 3600 + 20 * MINUTE);
            LavaField.Cell cell = s.lava.columns.get(me.alex4386.typhon.core.platform.Keys.column(0, 0));
            assertTrue(cell != null && cell.asleep, "the pond sleeps");
            owed = s.field.uncooled(cell);
            clock = s.field.stats().seconds();
            assertTrue(owed > MINUTE, "its last turn was a while ago: " + owed + " s");
            saved = s.save();
        }
        try (Session s = new Session(world)) {
            s.field.restore(saved);
            s.field.step(world, 0);
            LavaField.Cell cell = s.lava.columns.get(me.alex4386.typhon.core.platform.Keys.column(0, 0));
            assertTrue(cell != null && cell.field == s.field, "taken up again");
            assertEquals(clock, s.field.stats().seconds());
            assertEquals(owed, s.field.uncooled(cell), 1e-6, "the time it was not cooled over is not forgotten");
        }
    }

    @Test
    void theClockRunsWhetherTheWorldHasLavaOrNot() throws IOException {
        // the clock is the world's, not the lava's: every engine measures time on it, from the world's first tick
        TestWorld world = slope();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            for (int tick = 0; tick < 100; tick++) lava.advance(world, 3.6);
            lava.beforeSave();
            assertEquals(360, lava.clockS(), 1e-9);
            assertTrue(store.save().wroteAnything(), "the clock is always written");
            assertEquals(lava.clockS(), store.world().clockS());
            assertFalse(store.save().wroteAnything(), "and nothing else while nothing changes");
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void cellsOfAVolcanoThatIsGoneAreDropped() throws IOException {
        TestWorld world = slope();
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 2, BASALT);
            s.run(5 * MINUTE);
            s.save();
            assertTrue(s.field.stats().cells() > 0);
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            assertTrue(lava.pendingCells() > 0);
            int pending = lava.pendingCells();
            // nobody registers volcano 7: its cells have no field to go to
            LavaField other = lava.field(8, "main", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 60, 0);
            lava.advance(world, 10);
            other.step(world, 10);
            assertEquals(pending, lava.orphansDropped);
            assertEquals(0, lava.pendingCells());
            assertEquals(0, lava.columns());
            lava.beforeSave();
            store.save();
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(0, new LavaWorld(new WorldReads(world), store).pendingCells(), "and they are off the disk");
        }
    }

    @Test
    void groundIsKeptUntilItsBlockChanges() throws IOException {
        TestWorld world = slope();
        double residual, hot;
        try (Session s = new Session(world)) {
            s.field.add(0, 0, 400, BASALT);
            s.run(5 * MINUTE);
            s.field.freezeAll(world);
            residual = s.lava.residualM(0, 0);
            hot = s.lava.rockTemperatureC(0, 0);
            assertTrue(residual > 0 && s.lava.residualM(1, 0) > 0 && s.lava.residualM(0, 1) > 0, "thin lava froze on the columns round the vent");
            assertEquals(BlockKind.BASALT, world.kind(0, 100, 0));
            s.save();
        }
        // one column is dug out, one is built on; the third is left alone
        world.set(1, 100, 0, BlockKind.AIR);
        world.set(0, 101, 1, BlockKind.ROCK);
        try (Session s = new Session(world)) {
            assertEquals(residual, s.lava.residualM(0, 0), 1e-6, "the ground remembers what froze on it");
            assertEquals(hot, s.lava.rockTemperatureC(0, 0), 1e-3);
            assertEquals(0, s.lava.residualM(1, 0), "dug out: the entry went with the block");
            assertEquals(0, s.lava.residualM(0, 1), "built on: what is the surface now is not lava rock");
            assertEquals(2, s.lava.deposits.droppedEntries());
            s.lava.advance(world, 10 * 86400);
            assertTrue(s.lava.rockTemperatureC(0, 0) < hot, "and cools by the world's lava clock");
            s.save();
        }

        // nothing is pruned before a save: cold lava rock keeps its layers, the stratigraphy the mod draws (owner decision 10)
        try (WorldStore store = WorldStore.open(dir, io)) {
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            DepositGround layer = lava.deposits.layer();
            DepositGround.Region region = layer.empty(Keys.regionOf(0, 100, 0));
            region.columns.put(DepositGround.local(1, 1), ground(100, 0, lava.clockS() - 1e13));
            region.columns.put(DepositGround.local(2, 1), ground(100, 0, lava.clockS() - 60));
            region.columns.put(DepositGround.local(3, 1), ground(100, 0.5f, lava.clockS() - 1e13));
            layer.beforeSave(region);
            assertNotNull(region.columns.get(DepositGround.local(1, 1)), "cold and nothing left: kept, as its layers are");
            assertNotNull(region.columns.get(DepositGround.local(2, 1)), "still warm: kept");
            assertNotNull(region.columns.get(DepositGround.local(3, 1)), "half a metre of rock no block shows: kept for ever");
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    private static Column ground(int topY, float residualM, double frozenAtS) {
        Column g = new Column();
        g.topY = topY;
        g.residualM = residualM;
        g.frozenC = 1000;
        g.slabM = 5;
        g.frozenAtS = frozenAtS;
        g.silica = 50;
        return g;
    }

    /** Region files by layer. */
    static final class RegionStoreTestFiles {
        static boolean any(Path dir, String layer) throws IOException {
            try (java.util.stream.Stream<Path> all = Files.walk(dir)) {
                return all.anyMatch(p -> Files.isRegularFile(p) && dir.relativize(p).toString().contains(layer));
            }
        }
    }

    /** A pit one block across at the origin, its floor at Y 100, walled to Y 130. */
    static TestWorld pit() {
        TestWorld world = new TestWorld();
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) world.fill(x, z, 40, x == 0 && z == 0 ? 100 : 130, BlockKind.ROCK);
        return world;
    }

    /**
     * 3 m of liquidus basalt in the pit, settled for ten minutes; then 0.5 m of its melt is its crust (the volume stays),
     * which spans the pit as a tube roof, and the melt drains back into its vent (products P18c).
     */
    static void drainPit(LavaField field, TestWorld world) {
        field.add(0, 0, 3 * SCALE.columnAreaM2(), LavaTubeTest.HOT);
        for (int t = 0; t < 10 * MINUTE; t += 10) {
            field.lava.advance(world, 10);
            field.step(world, 10);
        }
        field.lava.columns.get(Keys.column(0, 0)).crust = 0.5;
        assertTrue(field.drain(0, 0) > 0);
    }

    static String column(TestWorld world) {
        StringBuilder sb = new StringBuilder();
        for (int y = 98; y <= 103; y++) sb.append(y).append('=').append(world.kind(0, y, 0)).append(' ');
        return sb.toString();
    }

    @Test
    void aDrainedTubesVoidIsSavedAndAClosedColumnGetsItWhenItOpens() throws IOException {
        // written at once, in a world without a store
        TestWorld direct = pit();
        LavaWorld lava = new LavaWorld(new WorldReads(direct));
        LavaField field = lava.field(7, "main", LavaFieldTest.unbounded(), SCALE, LavaFieldTest.settings(), 0, 0);
        drainPit(field, direct);
        for (int t = 0; t < MINUTE; t += 10) {
            lava.advance(direct, 10);
            field.step(direct, 10);
        }
        assertEquals(0, field.stats().cells() + field.stats().waitingCells());
        assertEquals(BlockKind.AIR, direct.kind(0, 100, 0), "a passage in the floor block: " + column(direct));
        Column expected = lava.deposits.at(0, 101, 0);
        assertNotNull(expected);
        assertEquals(100, expected.voidBaseY);
        assertTrue(expected.voidM > 2 && expected.tubeRoofM >= 0.5, expected.voidM + " m void, " + expected.tubeRoofM + " m roof");

        // the same into a column that is closed when the tube freezes: its rock waits, through a restart
        TestWorld world = pit();
        long column = Keys.column(0, 0);
        JsonObject saved;
        try (Session s = new Session(world)) {
            drainPit(s.field, world);
            world.closed.add(column);
            s.run(MINUTE);
            assertEquals(0, s.field.stats().cells());
            assertEquals(1, s.field.stats().waitingCells(), "frozen hollow, waiting for its column");
            assertEquals(BlockKind.ROCK, world.kind(0, 100, 0));
            saved = s.save();
        }
        try (Session s = new Session(world)) {
            s.field.restore(saved);
            world.closed.remove(column);
            s.run(MINUTE);
            assertEquals(0, s.field.stats().waitingCells());
            assertEquals(column(direct), column(world), "the catch-up writes what the direct run wrote");
            Column caught = s.lava.deposits.at(0, 101, 0);
            assertNotNull(caught);
            assertEquals(expected.voidBaseY, caught.voidBaseY);
            assertEquals(expected.voidTopY, caught.voidTopY);
            assertEquals(expected.voidM, caught.voidM);
            assertEquals(expected.tubeRoofM, caught.tubeRoofM);
            assertEquals(expected.residualM, caught.residualM);
            assertEquals(expected.thicknessM(0), caught.thicknessM(0));
            s.save();
        }
        // and the ledger keeps the void through a save
        try (Session s = new Session(world)) {
            Column kept = s.lava.deposits.at(0, 101, 0);
            assertNotNull(kept);
            assertEquals(expected.voidBaseY, kept.voidBaseY);
            assertEquals(expected.voidTopY, kept.voidTopY);
            assertEquals(expected.voidM, kept.voidM);
            assertEquals(expected.tubeRoofM, kept.tubeRoofM);
            double[] tube = new double[2];
            s.lava.reads.floorY(0, 0, me.alex4386.typhon.core.platform.HostWorld.UNKNOWN); // the column read, as a served world has it
            assertTrue(s.lava.tube(0, 0, tube), "the inspect tool finds it");
            assertEquals(expected.voidM, tube[0], 1e-6);
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aLargeStoredFlowIsTakenUpChunkByChunkWithinTheBudget() throws IOException {
        TestWorld world = slope();
        int cells;
        try (Session s = new Session(world)) {
            s.field.source(0, 0, 4, BASALT);
            s.run(10 * MINUTE);
            s.save();
            cells = s.field.stats().cells();
            assertTrue(cells > 50, "a flow of some size: " + cells);
        }
        try (Session s = new Session(world)) {
            assertEquals(cells, s.lava.pendingCells());
            int calls = 0;
            while (s.lava.pendingCells() > 0 && calls < 10_000) {
                s.lava.adopt(world, me.alex4386.typhon.core.job.StepBudget.ofUnits(8));
                calls++;
            }
            assertEquals(0, s.lava.pendingCells());
            assertTrue(calls > 3, "spread over several calls: " + calls);
            assertEquals(0, s.lava.cellsDropped + s.lava.orphansDropped, "nothing lost by the slicing");
            assertEquals(cells, s.field.stats().cells());
        }
    }
}
