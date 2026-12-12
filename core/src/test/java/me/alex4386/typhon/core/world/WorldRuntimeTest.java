package me.alex4386.typhon.core.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.GlobalSettingsFile;
import me.alex4386.typhon.core.store.SaveReport;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The runtime both hosts wire: volcanoes, settings and lava of one world through one store. */
class WorldRuntimeTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);

    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    private SettingsLayer global() {
        return new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    }

    /** Flat rock up to Y 100, kept in the test's folder. */
    private TestWorld flat() {
        TestWorld world = new TestWorld();
        world.saveDirectory = dir;
        world.ground(-48, -48, 48, 48, 90, 100);
        return world;
    }

    private static LavaField field(WorldVolcano volcano) {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        return volcano.lava("main", config, volcano.record.ventX, volcano.record.ventZ);
    }

    private static void run(WorldRuntime runtime, LavaField field, int ticks) {
        for (int t = 0; t < ticks; t++) {
            runtime.tick(1);
            runtime.serveAll(); // the lava engine stepped the field in the tick; its blocks are written here
        }
    }

    private static long molten(TestWorld world) {
        long n = 0;
        for (int x = -48; x <= 48; x++) for (int z = -48; z <= 48; z++) for (int y = 101; y <= 110; y++) {
            BlockKind kind = world.kind(x, y, z);
            if (kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST) n++;
        }
        return n;
    }

    private Path volcanoFile(String name) {
        return dir.resolve("typhon").resolve("volcanoes").resolve(name).resolve("volcano.json");
    }

    @Test
    void aWorldWrittenByOneRuntimeIsReadByTheNext() throws IOException {
        TestWorld world = flat();
        long uid;
        LavaField.Stats before;
        double overpressure;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertTrue(runtime.volcanoes().isEmpty());
            assertFalse(runtime.save().wroteAnything(), "nothing to keep");
            assertFalse(Files.exists(dir.resolve("typhon")), "a world Typhon does nothing in gets no folder");

            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            uid = volcano.uid();
            volcano.record.enabled = false;
            volcano.settings.set(Settings.SCALE_TIME, 1.5);
            runtime.settings.set(Settings.SPEED_SUCCESSION, 20);
            volcano.plumbing.source().storedM3 = overpressure = 1.25e6;
            volcano.mode(me.alex4386.typhon.core.plumbing.ControlMode.DYNAMICS);
            JsonObject host = new JsonObject();
            host.addProperty("note", "kept for the host");
            volcano.engine("paper", host);

            LavaField field = field(volcano);
            field.source(0, 0, 40, BASALT);
            run(runtime, field, 400);
            before = field.stats();
            assertTrue(before.cells() > 4 && molten(world) > 0, "a flow to save: " + before);

            SaveReport report = runtime.save();
            assertTrue(report.wroteAnything() && report.regionsWritten() > 0 && report.failures() == 0, report.toString());
            SaveReport again = runtime.save();
            assertFalse(again.wroteAnything(), "nothing changed, nothing is written: " + again);
            assertEquals(report.sequence(), again.sequence());
        }
        assertTrue(Files.isRegularFile(volcanoFile("Etna")));
        assertTrue(log.isEmpty(), log.toString());

        // the same folder, opened by nothing but the core: what the other host does with a copied world
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(20, runtime.settings.get(Settings.SPEED_SUCCESSION));
            assertEquals(1, runtime.volcanoes().size());
            WorldVolcano volcano = runtime.volcano("Etna");
            assertNotNull(volcano);
            assertEquals(uid, volcano.uid());
            assertFalse(volcano.record.enabled);
            assertEquals(1.5, volcano.settings.get(Settings.SCALE_TIME));
            assertTrue(volcano.settings.resolve(Settings.SCALE_HORIZONTAL).pinned());
            assertEquals(10, volcano.scale().metresPerBlock());
            assertEquals(overpressure, volcano.plumbing.source().storedM3);
            assertEquals(me.alex4386.typhon.core.plumbing.ControlMode.DYNAMICS, volcano.mode());
            assertEquals("kept for the host", volcano.engine("paper").get("note").getAsString());

            LavaField field = volcano.lava("main");
            assertNotNull(field, "the field is registered before the first tick, so its cells are not orphans");
            assertSame(field, field(volcano));
            // the stored cells are taken up chunk by chunk, within the serve's budget
            for (int i = 0; i < 1000 && runtime.lava.pendingCells() > 0; i++) runtime.serveAll();
            assertEquals(0, runtime.lava.pendingCells());
            run(runtime, field, 1);
            assertEquals(0, runtime.lava.orphansDropped + runtime.lava.cellsDropped);
            LavaField.Stats after = field.stats();
            // one tick on: the front still creeps (the lava's melt curve is the one phase diagram now, and runnier)
            assertEquals(before.cells(), after.cells(), 0.02 * before.cells());
            // the host that opens the world may not be the one that saved it (a Paper world in singleplayer),
            // and does not know these sources: the supply is ended, until the host says what erupts now
            assertEquals(before.eruptedM3(), after.eruptedM3(), 1e-6, "a restored field erupts nothing by itself");
            field.source(0, 0, 40, BASALT);
            run(runtime, field, 1);
            assertEquals(before.eruptedM3() + 40 * 3.6, field.stats().eruptedM3(), 1e-6, "the host's supply goes on");
            assertTrue(runtime.lava.holds(0, 101, 0), "its lava blocks are held again");
            assertTrue(runtime.save().regionsWritten() > 0, "the adopted cells moved on");
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void tickingAWorldWithoutVolcanoesWritesNothing() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            for (int tick = 0; tick < 200; tick++) runtime.tick(1);
            SaveReport report = runtime.save();
            assertFalse(report.wroteAnything(), "the nether of a server whose volcano is in the overworld: " + report);
        }
        assertFalse(Files.exists(dir.resolve("typhon")), "no folder, however long the server runs");
    }

    @Test
    void followingTheWorldAgainFreezesOnlyWhereThatChangesTheGeometry() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            LavaField field = field(volcano);
            field.source(0, 0, 40, BASALT);
            run(runtime, field, 100);
            int cells = field.stats().cells();
            assertTrue(cells > 4);
            // -1 where the pin already is what the world says: a question, not a re-scale
            assertFalse(volcano.rescales(Settings.SCALE_HORIZONTAL, Settings.INHERIT));
            assertFalse(volcano.rescales(Settings.SCALE_HORIZONTAL, 10));
            assertFalse(volcano.rescales(Settings.SCALE_TIME, 1), "a live setting never is");
            assertFalse(volcano.rescales(Settings.SCALE_HORIZONTAL, -5), "nor a value that is refused");
            assertTrue(volcano.set(Settings.SCALE_HORIZONTAL, Settings.INHERIT).applied());
            assertEquals(cells, field.stats().cells(), 2, "the lava flows on");
            // once the world says something else, -1 is a re-scale like any other value
            runtime.settings.set(Settings.SCALE_HORIZONTAL, 5);
            assertTrue(volcano.rescales(Settings.SCALE_HORIZONTAL, Settings.INHERIT));
            assertTrue(volcano.rescales(Settings.SCALE_HORIZONTAL, 20));
            volcano.set(Settings.SCALE_HORIZONTAL, Settings.INHERIT);
            assertEquals(0, field.stats().cells(), "frozen");
            assertEquals(5, volcano.scale().metresPerBlock());
        }
    }

    @Test
    void lavaWhoseBlocksWereRemovedIsDroppedOnReload() throws IOException {
        TestWorld world = flat();
        int cells;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            LavaField field = field(runtime.create("Etna", 0, 100, 0));
            field.add(0, 0, 4000, BASALT);
            run(runtime, field, 20);
            cells = field.stats().cells();
            assertTrue(cells > 1 && runtime.lava.holds(0, 101, 0), field.stats().toString());
        }
        world.set(0, 101, 0, BlockKind.AIR); // a crash between two saves, an edit while the mod was away
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            LavaField field = runtime.volcano("Etna").lava("main");
            runtime.chunkLoaded(0, 0);
            run(runtime, field, 1);
            assertEquals(1, runtime.lava.cellsDropped, "the block world wins");
            assertFalse(runtime.lava.holds(0, 101, 0));
            assertTrue(field.stats().droppedM3() > 0 && field.stats().cells() >= cells - 2, field.stats().toString());
            assertEquals(BlockKind.AIR, world.kind(0, 101, 0), "nothing is written to repair the world");
        }
    }

    @Test
    void aBlockChangeIsSeenAtOnce() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(100, runtime.reads.floorY(5, 5, HostWorld.UNKNOWN));
            world.set(5, 101, 5, BlockKind.ROCK);
            assertEquals(100, runtime.reads.floorY(5, 5, HostWorld.UNKNOWN), "cached");
            runtime.blockChanged(5, 101, 5);
            assertEquals(101, runtime.reads.floorY(5, 5, HostWorld.UNKNOWN));
            runtime.chunkUnloaded(0, 0);
            assertFalse(runtime.reads.cached(5, 5));
        }
    }

    @Test
    void renameMovesTheFolderAndDeleteRemovesIt() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano etna = runtime.create("Etna", 0, 100, 0);
            WorldVolcano fuji = runtime.create("Fuji", 30, 100, 0);
            assertEquals("a volcano named \"Etna\" exists in this world",
                    assertThrows(IllegalArgumentException.class, () -> runtime.create("ETNA", 1, 100, 1)).getMessage());
            assertThrows(IllegalArgumentException.class, () -> runtime.create("a/b", 1, 100, 1));
            runtime.save();
            Files.createDirectories(volcanoFile("Etna").resolveSibling("paper"));
            Files.writeString(volcanoFile("Etna").resolveSibling("paper").resolve("core.json"), "{}");

            assertThrows(IllegalArgumentException.class, () -> runtime.rename(etna, "fuji"));
            runtime.rename(etna, "Stromboli");
            assertSame(etna, runtime.volcano("Stromboli"));
            assertNull(runtime.volcano("Etna"));
            assertEquals("Stromboli", etna.settings.name());
            assertFalse(Files.exists(volcanoFile("Etna")));
            assertTrue(Files.readString(volcanoFile("Stromboli")).contains("\"name\": \"Stromboli\""), "written at once");
            assertTrue(Files.exists(volcanoFile("Stromboli").resolveSibling("paper").resolve("core.json")), "the host's state moves along");
            runtime.rename(etna, "stromboli");
            assertTrue(Files.readString(volcanoFile("stromboli")).contains("\"name\": \"stromboli\""));

            LavaField field = field(fuji);
            field.add(30, 0, 2000, BASALT);
            run(runtime, field, 5);
            assertTrue(runtime.lava.holds(30, 101, 0));
            field.freezeAll(world);
            // the rock is written within the block budget of the next ticks, as a deleting host waits for
            for (int i = 0; i < 400 && (field.stats().waitingCells() > 0 || molten(world) > 0); i++) run(runtime, field, 1);
            runtime.delete(fuji);
            assertNull(runtime.volcano("Fuji"));
            assertFalse(runtime.lava.holds(30, 101, 0));
            assertTrue(runtime.lava.fields().isEmpty());
            assertFalse(Files.exists(volcanoFile("Fuji").getParent()));
            assertEquals(0, molten(world));
        }
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(1, runtime.volcanoes().size());
            assertNotNull(runtime.volcano("stromboli"));
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aRescaleFreezesTheLavaAndStartsANewField() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            LavaField field = field(volcano);
            field.add(0, 0, 4000, BASALT);
            run(runtime, field, 20);
            assertTrue(molten(world) > 0);

            assertFalse(volcano.set(Settings.SCALE_HORIZONTAL, -5).applied());
            assertTrue(molten(world) > 0, "a refused value freezes nothing");
            SetResult live = volcano.set(Settings.SCALE_TIME, 0.05);
            assertTrue(live.applied() && live.warnings().isEmpty() && molten(world) > 0, "a live setting is no re-scale");

            SetResult result = volcano.set(Settings.SCALE_HORIZONTAL, 5);
            assertTrue(result.applied() && !result.warnings().isEmpty());
            assertEquals(0, field.stats().cells(), "the lava froze where it stood");
            for (int i = 0; i < 400 && (field.stats().waitingCells() > 0 || molten(world) > 0); i++) run(runtime, field, 1);
            assertEquals(0, molten(world), "and is written as rock within the block budget of the next ticks");
            assertEquals(5, volcano.scale().metresPerBlock());
            LavaField next = field(volcano);
            assertNotSame(field, next);
            assertEquals(5, next.scale.metresPerBlock());

            // a world-level change reaches no existing volcano, and says so
            SetResult world10 = runtime.settings.set(Settings.SCALE_HORIZONTAL, 20);
            assertTrue(world10.warnings().get(0).contains("1 existing volcano keeps its value"), world10.toString());
            assertEquals(5, volcano.scale().metresPerBlock());
            assertEquals(20, runtime.create("New", 40, 100, 40).scale().metresPerBlock());
        }
    }

    @Test
    void aVolcanoFileThisVersionCannotReadIsSetAside() throws IOException {
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            runtime.create("Etna", 0, 100, 0);
            runtime.create("Fuji", 30, 100, 0);
        }
        String json = Files.readString(volcanoFile("Etna"));
        Files.writeString(volcanoFile("Etna"), json.replace("\"settings\": {}", "\"settings\": {\"scale.metresPerBlock\": 8}"),
                StandardCharsets.UTF_8);
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertNull(runtime.volcano("Etna"), "no old key is read, guessed or dropped silently");
            assertNotNull(runtime.volcano("Fuji"));
            assertTrue(Files.exists(volcanoFile("Etna").resolveSibling("volcano.json.unreadable")));
            assertEquals(1, log.size(), log.toString());
            assertTrue(log.get(0).contains("scale.metresPerBlock"), log.get(0));
        }
    }

    @Test
    void aWorldWithoutAVerticalRangeNeedsExplicitScales() throws IOException {
        TestWorld world = flat();
        world.minY = world.maxY = HostWorld.UNKNOWN;
        try (WorldRuntime runtime = WorldRuntime.open(world, "cubic", global(), io)) {
            UnresolvedSettingException e = assertThrows(UnresolvedSettingException.class, () -> runtime.create("Etna", 0, 100, 0));
            assertTrue(e.getMessage().contains("scale.underground"), e.getMessage());
            assertTrue(runtime.volcanoes().isEmpty());
            assertTrue(runtime.settings.set(Settings.SCALE_UNDERGROUND, 40).applied());
            assertEquals(40, runtime.create("Etna", 0, 100, 0).scale().undergroundMetresPerBlock());
        }
    }

    @Test
    void theLavaLevelIsObservedOnceAndKept() throws IOException {
        TestWorld world = flat();
        for (int x = -48; x <= 48; x += 4) for (int z = -48; z <= 48; z += 4) {
            world.fill(x, z, -64, -55, BlockKind.LAVA);
            world.fill(x, z, -54, 89, BlockKind.AIR);
        }
        for (int x = -48; x <= 48; x += 4) for (int z = -48; z <= 48; z += 4) world.set(x, -54, z, BlockKind.LAVA);
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertFalse(runtime.profile().lavaLevelObserved());
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            // the look is worked off where the world is served; the volcano made meanwhile takes the level when it is found
            for (int i = 0; i < 10_000 && runtime.lavaLevelScans() > 0; i++) runtime.serveAll();
            assertEquals(-54, runtime.profile().lavaLevelY());
            assertEquals(40, volcano.scale().undergroundMetresPerBlock(), 1e-9);
            assertEquals(40.0 * (63 + 54), volcano.settings.get(Settings.SCALE_MELT_SOURCE_DEPTH), 1e-9);
        }
        world.ground(-48, -48, 48, 48, -64, 89); // the lava is gone; the observation is not made again
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(-54, runtime.profile().lavaLevelY());
        }
    }

    @Test
    void globalOverridesAreKeptInTheirOwnFile() throws IOException {
        Path file = dir.resolve("typhon-server.json");
        SettingsLayer global = global();
        GlobalSettingsFile.load(file, global, io);
        assertTrue(global.overrides().isEmpty());
        global.set(Settings.SCALE_TIME, 0.05);
        GlobalSettingsFile.save(file, global, io);

        SettingsLayer read = global();
        GlobalSettingsFile.load(file, read, io);
        assertEquals(global.overrides(), read.overrides());
        TestWorld world = flat();
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", read, io)) {
            assertEquals(0.05, runtime.create("Etna", 0, 100, 0).settings.get(Settings.SCALE_TIME));
            assertEquals("global", runtime.volcano("Etna").settings.resolve(Settings.SCALE_TIME).sourceName());
        }

        Files.writeString(file, Files.readString(file).replace("scale.time", "scale.secondsPerTick"));
        SettingsLayer strict = global();
        GlobalSettingsFile.load(file, strict, io);
        assertTrue(strict.overrides().isEmpty());
        assertTrue(Files.exists(dir.resolve("typhon-server.json.unreadable")));
    }

    @Test
    void aWorldWithoutASaveDirectoryLivesInMemory() throws IOException {
        TestWorld world = flat();
        world.saveDirectory = null;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            WorldVolcano volcano = runtime.create("Etna", 0, 100, 0);
            LavaField field = field(volcano);
            field.add(0, 0, 2000, BASALT);
            run(runtime, field, 5);
            assertTrue(runtime.lava.holds(0, 101, 0));
            assertNull(runtime.save());
            runtime.rename(volcano, "Fuji");
            runtime.delete(volcano);
        }
        assertFalse(Files.exists(dir.resolve("typhon")));
    }
}
