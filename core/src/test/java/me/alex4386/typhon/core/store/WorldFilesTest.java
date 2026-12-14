package me.alex4386.typhon.core.store;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static me.alex4386.typhon.core.store.RegionStoreTest.files;
import static org.junit.jupiter.api.Assertions.*;

/** world.json and volcano.json: strict, the same on both hosts. */
class WorldFilesTest {
    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    // ---- world.json ----

    @Test
    void theWorldFileKeepsOverridesLavaLevelAndClock() throws IOException {
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(WorldProfile.UNKNOWN, store.world().lavaLevelY());
            assertTrue(store.world().settings().isEmpty());
            assertFalse(store.save().wroteAnything(), "a world Typhon does nothing in gets no file");
            assertEquals(List.of(), files(dir));
            store.world().settings(Map.of("scale.time", 0.05));
            store.world().clockS(12345.5);
        }
        assertEquals(List.of("world.json"), files(dir));
        String text = Files.readString(dir.resolve("world.json"));
        assertTrue(text.contains("\"lavaLevelY\": null"), text);
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(Map.of("scale.time", 0.05), store.world().settings());
            assertEquals(12345.5, store.world().clockS());
            assertEquals(WorldProfile.UNKNOWN, store.world().lavaLevelY());
            assertEquals(1, store.world().saveSequence());
            store.world().settings(Map.of("scale.time", 0.05));
            store.world().clockS(12345.5);
            assertFalse(store.world().dirty(), "setting the same values changes nothing");
            store.world().lavaLevelY(-54);
            store.world().settings(Map.of());
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(-54, store.world().lavaLevelY());
            assertTrue(store.world().settings().isEmpty());
            assertEquals(2, store.world().saveSequence());
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aWorldFileOfAnotherShapeIsSetAside() throws IOException {
        String good = "{\"format\":4,\"regionShift\":8,\"saveSequence\":3,\"settings\":{},\"lavaLevelY\":null,\"clockS\":0,"
                + "\"domains\":[],\"heatBudget\":null,\"lavaPockets\":[],\"gasBudgets\":[],\"craters\":[]}";
        String[] bad = {
                good.replace("\"format\":4", "\"format\":3"), // no migration: a file of the format before is set aside
                good.replace(",\"domains\":[]", ""),
                good.replace("\"regionShift\":8", "\"regionShift\":9"),
                good.replace(",\"clockS\":0", ""),
                good.replace("\"clockS\":0", "\"clockS\":0,\"timeScale\":3.6"),
                good.replace("\"settings\":{}", "\"settings\":{\"scale.time\":\"fast\"}"),
                good.replace("\"lavaLevelY\":null", "\"lavaLevelY\":-54.5"),
                good.replace(",\"gasBudgets\":[]", ""),
                good.replace(",\"craters\":[]", ""),
                "{\"format\":4",
                "[]",
        };
        Files.writeString(dir.resolve("world.json"), good);
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(3, store.world().saveSequence());
        }
        assertTrue(log.isEmpty(), log.toString());
        for (String text : bad) {
            assertNotEquals(good, text);
            log.clear();
            Files.writeString(dir.resolve("world.json"), text);
            try (WorldStore store = WorldStore.open(dir, io)) {
                assertEquals(0, store.world().saveSequence(), text);
            }
            assertEquals(1, log.size(), text);
            assertEquals(text, Files.readString(dir.resolve("world.json.unreadable")));
            assertFalse(Files.exists(dir.resolve("world.json")), "nothing is written over it until something changes");
        }
    }

    // ---- volcanoes ----

    private static VolcanoRecord etna() {
        VolcanoRecord record = VolcanoRecord.create("Etna", 100, 80, -200);
        record.settings.put("speed.succession", 20.0);
        record.pins.put("scale.horizontal", 10.0);
        record.pins.put("scale.underground", 5000.0 / 117);
        record.magma.addProperty("overpressurePa", 1.25e7);
        JsonObject field = new JsonObject();
        field.addProperty("id", "main");
        record.lava.add(field);
        record.engines.add("heat", new JsonObject());
        return record;
    }

    @Test
    void aVolcanoIsReadBackAsItWasWritten() throws IOException {
        VolcanoRecord record = etna();
        assertNotEquals(0, record.uid);
        assertNotEquals(record.uid, VolcanoRecord.create("Other", 0, 0, 0).uid);
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(List.of(), store.volcanoes().names());
            store.volcanoes().write(record);
            assertEquals(List.of(), store.volcanoes().names(), "written by the save, not before");
            // the file holds the record as it is when the save happens
            record.enabled = false;
            SaveReport report = store.save();
            assertEquals(2, report.filesWritten());
            assertEquals(0, store.save().filesWritten(), "an unchanged volcano is not written again");
        }
        assertEquals(List.of("volcanoes/Etna/volcano.json", "world.json"), files(dir));
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(List.of("Etna"), store.volcanoes().names());
            VolcanoRecord read = store.volcanoes().read("Etna");
            assertEquals(record.uid, read.uid);
            assertEquals("Etna", read.name);
            assertEquals(100, read.ventX);
            assertEquals(80, read.ventY);
            assertEquals(-200, read.ventZ);
            assertFalse(read.enabled);
            assertEquals(record.settings, read.settings);
            assertEquals(record.pins, read.pins);
            assertEquals(record.toJson(), read.toJson());
            assertEquals(1.25e7, read.magma.get("overpressurePa").getAsDouble());
            assertEquals("main", read.lava.get(0).getAsJsonObject().get("id").getAsString());
            assertTrue(read.engines.has("heat"));
            assertNull(store.volcanoes().read("Vesuvius"));
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aVolcanoFileWithAMissingOrUnknownKeyFailsThatVolcanoOnly() throws IOException {
        try (WorldStore store = WorldStore.open(dir, io)) {
            store.volcanoes().write(etna());
            VolcanoRecord other = etna();
            other.name = "Stromboli";
            store.volcanoes().write(other);
        }
        Path file = dir.resolve("volcanoes/Etna/volcano.json");
        String good = Files.readString(file);
        String[] bad = {
                good.replace("\"format\": " + VolcanoRecord.FORMAT, "\"format\": " + (VolcanoRecord.FORMAT - 1)), // no migration
                good.replace("\"mode\": \"manual\"", "\"mode\": \"auto\""),
                good.replace("\"vents\": {}", "\"vents\": {\"main\": {\"magma.silica\": 55}}"),
                good.replace("\"nodes\": {", "\"nodes\": {\"volcano\": {},"),
                good.replace("\"mode\": \"manual\",", ""),
                good.replace("\"vents\": [", "\"vents\": [{\"name\": \"flank-1\"}"),
                good.replace("\"enabled\": true,", ""),
                good.replace("\"enabled\": true,", "\"enabled\": true, \"autoStart\": true,"),
                good.replace("\"enabled\": true", "\"enabled\": 1"),
                good.replace("\"name\": \"Etna\"", "\"name\": \"Hekla\""),
                good.replace("\"y\": 80,", ""),
                good.replace("\"y\": 80", "\"y\": 80.5"),
                good.replace("\"z\": -200", "\"z\": -200, \"world\": \"world\""),
                good.replace("\"uid\": \"", "\"uid\": \"zz"),
                good.replace("\"engines\": {", "\"engines\": [], \"x\": {"),
                good.substring(0, good.length() / 2),
        };
        for (String text : bad) {
            assertNotEquals(good, text);
            log.clear();
            Files.writeString(file, text);
            try (WorldStore store = WorldStore.open(dir, io)) {
                assertEquals(List.of("Etna", "Stromboli"), store.volcanoes().names());
                assertNull(store.volcanoes().read("Etna"), text);
                assertEquals(1, log.size(), text);
                assertEquals(text, Files.readString(file.resolveSibling("volcano.json.unreadable")));
                assertEquals(List.of("Stromboli"), store.volcanoes().names(), "a volcano set aside is not listed again");
                assertNotNull(store.volcanoes().read("Stromboli"));
            }
        }
    }

    @Test
    void renameAndDeleteMoveTheWholeFolder() throws IOException {
        try (WorldStore store = WorldStore.open(dir, io)) {
            VolcanoFiles volcanoes = store.volcanoes();
            VolcanoRecord record = etna();
            long uid = record.uid;
            volcanoes.write(record);
            VolcanoRecord second = VolcanoRecord.create("Hekla", 0, 0, 0);
            volcanoes.write(second);
            store.save();
            Path paper = volcanoes.hostDirectory("Etna", "paper");
            Files.createDirectories(paper);
            Files.writeString(paper.resolve("succession.json"), "{}");

            assertThrows(IllegalArgumentException.class, () -> volcanoes.rename("Etna", "Hekla"));
            volcanoes.rename("Etna", "Mongibello");
            record.name = "Mongibello";
            volcanoes.write(record);
            store.save();
            assertEquals(List.of("Hekla", "Mongibello"), volcanoes.names());
            assertEquals(uid, volcanoes.read("Mongibello").uid, "the uid survives a rename: region data refers to it");
            assertTrue(Files.exists(volcanoes.hostDirectory("Mongibello", "paper").resolve("succession.json")));

            // renamed before its first save: there is no folder to move yet
            VolcanoRecord fresh = VolcanoRecord.create("New", 1, 2, 3);
            volcanoes.write(fresh);
            volcanoes.rename("New", "Newer");
            fresh.name = "Newer";
            store.save();
            assertEquals(List.of("Hekla", "Mongibello", "Newer"), volcanoes.names());

            volcanoes.write(record);
            volcanoes.delete("Mongibello");
            store.save();
            assertEquals(List.of("Hekla", "Newer"), volcanoes.names());
            assertFalse(Files.exists(volcanoes.directory("Mongibello")));

            // a record renamed behind the store's back would leave a folder holding another volcano's name
            volcanoes.write(second);
            second.name = "Katla";
            assertThrows(IllegalStateException.class, store::save);
            second.name = "Hekla";
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void volcanoNamesMustBeFolderNamesOnEverySystem() throws IOException {
        assertNull(VolcanoFiles.checkName("Etna"));
        assertNull(VolcanoFiles.checkName("Mauna Loa 2"));
        assertNull(VolcanoFiles.checkName("화산"));
        for (String bad : new String[] {"", "a/b", "a\\b", "..", ".hidden", "trailing.", " lead", "a:b", "what?", "CON", "nul.txt",
                "tab\there", "x".repeat(65)})
            assertNotNull(VolcanoFiles.checkName(bad), bad);
        assertNotNull(VolcanoFiles.checkName(null));
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertThrows(IllegalArgumentException.class, () -> store.volcanoes().write(VolcanoRecord.create("../../oops", 0, 0, 0)));
            assertThrows(IllegalArgumentException.class, () -> store.volcanoes().read("a/b"));
        }
    }
}
