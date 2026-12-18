package me.alex4386.typhon.core.store;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Region files: what is written, when, and what happens to files that cannot be read. */
class RegionStoreTest {
    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    /** The save sequence in a region file's header. */
    static long sequence(Path file) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(file)));
        in.readInt();
        in.readUnsignedShort();
        in.readUTF();
        in.readUnsignedShort();
        in.readInt();
        in.readInt();
        in.readInt();
        in.readUnsignedByte();
        return in.readLong();
    }

    static List<String> files(Path dir) throws IOException {
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(Files::isRegularFile).map(p -> dir.relativize(p).toString().replace('\\', '/')).sorted().toList();
        }
    }

    @Test
    void whatIsWrittenIsReadBack() throws IOException {
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertSame(cells, store.layer(layer));
            // regions far apart, below zero, and high in a tall world
            CellLayer.put(cells, 5, 70, 5, 1.5);
            CellLayer.put(cells, -1, -1, -1, 2.5);
            CellLayer.put(cells, 29_999_000, 4000, -29_999_000, 3.5);
            CellLayer.put(cells, 5, 71, 6, 4.5);
            SaveReport report = store.save();
            assertEquals(3, report.regionsWritten());
            assertEquals(1, report.filesWritten(), "world.json");
            assertEquals(1, report.sequence());
            assertEquals(0, report.failures());
            assertTrue(report.bytes() > 0);
        }
        assertEquals(List.of("regions/test.cells/r.-1.-1.-1.bin", "regions/test.cells/r.0.0.0.bin",
                "regions/test.cells/r.117183.15.-117184.bin", "world.json"), files(dir));

        CellLayer again = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(again);
            assertNull(cells.ifLoaded(Keys.regionOf(5, 70, 5)), "nothing is read before it is asked for");
            assertEquals(1.5, CellLayer.get(cells, 5, 70, 5));
            assertEquals(4.5, CellLayer.get(cells, 5, 71, 6));
            assertEquals(2.5, CellLayer.get(cells, -1, -1, -1));
            assertEquals(3.5, CellLayer.get(cells, 29_999_000, 4000, -29_999_000));
            assertTrue(Double.isNaN(CellLayer.get(cells, 5, 70, 6)));
            assertEquals(3, again.reads);
            assertNotNull(cells.ifLoaded(Keys.regionOf(5, 70, 5)));
            // a region without a file is an empty one
            assertTrue(cells.region(Keys.region(9, 9, 9)).cells.isEmpty());
            assertEquals(3, cells.regionsRead);
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void onlyDirtyRegionsAreRewritten() throws IOException {
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 0, 0, 0, 1);
            CellLayer.put(cells, 300, 0, 0, 2);
            assertEquals(1, store.save().sequence());
            assertEquals(2, layer.writes);

            // nothing changed: nothing is written, not even world.json
            SaveReport idle = store.save();
            assertFalse(idle.wroteAnything());
            assertEquals(1, idle.sequence());
            assertEquals(2, layer.writes);

            CellLayer.put(cells, 300, 1, 0, 3);
            SaveReport report = store.save();
            assertEquals(1, report.regionsWritten());
            assertEquals(2, report.sequence());
            assertEquals(3, layer.writes);
            assertEquals(1, sequence(cells.file(Keys.region(0, 0, 0))), "the untouched region still has its first file");
            assertEquals(2, sequence(cells.file(Keys.region(1, 0, 0))));
            assertTrue(Files.readString(dir.resolve("world.json")).contains("\"saveSequence\": 2"));
        }
    }

    @Test
    void anEmptyRegionDeletesItsFile() throws IOException {
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 0, 0, 0, 1);
            CellLayer.put(cells, 300, 0, 0, 2);
            store.save();
            assertTrue(Files.exists(cells.file(Keys.region(1, 0, 0))));

            cells.region(Keys.region(1, 0, 0)).cells.clear();
            cells.markDirty(Keys.region(1, 0, 0));
            SaveReport report = store.save();
            assertEquals(0, report.regionsWritten());
            assertEquals(1, report.regionsDeleted());
            assertFalse(Files.exists(cells.file(Keys.region(1, 0, 0))));
            assertTrue(Files.exists(cells.file(Keys.region(0, 0, 0))));
            // regions that never were on disk and hold nothing get no file
            cells.markDirty(Keys.region(7, 7, 7));
            cells.region(Keys.region(8, 8, 8));
            cells.markDirty(Keys.region(8, 8, 8));
            assertEquals(0, store.save().regionsWritten());
        }
        assertEquals(List.of("regions/test.cells/r.0.0.0.bin", "world.json"), files(dir));
        assertTrue(log.isEmpty(), log.toString());
    }

    private Path writeOneRegion(CellLayer layer) throws IOException {
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            for (int i = 0; i < 200; i++) CellLayer.put(cells, i, 3, 7, i * 0.37);
            store.save();
            return cells.file(Keys.region(0, 0, 0));
        }
    }

    /** Opens the store with a file that must not be read, and returns the one line logged about it. */
    private String assertSetAside(Path file, CellLayer layer) throws IOException {
        log.clear();
        String logged;
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertTrue(cells.region(Keys.region(0, 0, 0)).cells.isEmpty(), "an unreadable region starts empty");
            assertEquals(1, cells.regionsSetAside);
            assertFalse(Files.exists(file));
            assertTrue(Files.exists(file.resolveSibling(file.getFileName() + ".unreadable")));
            assertEquals(1, log.size(), log.toString());
            logged = log.get(0);
            // new data gets a new file
            CellLayer.put(cells, 1, 1, 1, 9);
            store.save();
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(9, CellLayer.get(store.layer(layer), 1, 1, 1));
        }
        assertEquals(1, log.size(), "the file that was set aside is never looked at again");
        return logged;
    }

    @Test
    void aTruncatedFileIsSetAside() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length - 20));
        String logged = assertSetAside(file, layer);
        assertTrue(logged.contains("truncated") || logged.contains("damaged"), logged);
    }

    @Test
    void aFileCutInsideItsHeaderIsSetAside() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        Files.write(file, Arrays.copyOf(Files.readAllBytes(file), 9));
        assertSetAside(file, layer);
    }

    @Test
    void aFileWithAWrongChecksumIsSetAside() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        byte[] bytes = Files.readAllBytes(file);
        // the CRC is the last header field: magic 4, container 2, id 2 + n, layer version 2, region 12, shift 1,
        // sequence 8 and raw length 4 bytes in
        int crcAt = 4 + 2 + 2 + layer.id.length() + 2 + 12 + 1 + 8 + 4;
        bytes[crcAt] ^= 0x55;
        Files.write(file, bytes);
        String logged = assertSetAside(file, layer);
        assertTrue(logged.contains("checksum"), logged);
    }

    @Test
    void aDamagedPayloadIsSetAside() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        byte[] bytes = Files.readAllBytes(file);
        for (int i = bytes.length - 40; i < bytes.length - 30; i++) bytes[i] ^= 0x5a;
        Files.write(file, bytes);
        assertSetAside(file, layer);
    }

    @Test
    void anUnknownVersionIsNotRead() throws IOException {
        Path file = writeOneRegion(new CellLayer());
        CellLayer newer = new CellLayer();
        newer.version = 2;
        String logged = assertSetAside(file, newer);
        assertTrue(logged.contains("layer version 1 is not 2"), logged);
        assertEquals(1, newer.reads, "the layer was only handed the file written at its own version");
    }

    @Test
    void aFileOfAnotherRegionIsNotRead() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        Path other = file.resolveSibling("r.4.0.0.bin");
        Files.copy(file, other);
        log.clear();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertTrue(cells.region(Keys.region(4, 0, 0)).cells.isEmpty());
            assertEquals(200, cells.region(Keys.region(0, 0, 0)).cells.size());
            assertFalse(Files.exists(other));
            assertTrue(log.get(0).contains("another region"), log.get(0));
        }
    }

    @Test
    void aTemporaryFileLeftByACrashIsIgnored() throws IOException {
        CellLayer layer = new CellLayer();
        Path file = writeOneRegion(layer);
        // the crash happened while the next save was writing: half a file beside the good one
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, new byte[] {'T', 'Y', 'R', 'G', 0, 1, 0});
        Files.write(dir.resolve("world.json.tmp"), "{\"format\":".getBytes(StandardCharsets.UTF_8));
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertEquals(200, cells.region(Keys.region(0, 0, 0)).cells.size());
            assertEquals(1, store.world().saveSequence());
            CellLayer.put(cells, 0, 0, 0, 5);
            store.save();
            assertFalse(Files.exists(tmp), "the next write of that file replaces the leftover");
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void reconcileRunsOncePerSectionAndOnlyWhenItIsLoaded() throws IOException {
        TestWorld world = new TestWorld();
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 1, 70, 1, 1);   // section 0,4,0: lava still there
            CellLayer.put(cells, 2, 70, 1, 2);   // section 0,4,0: block removed while the server was down
            CellLayer.put(cells, 40, 70, 1, 3);  // section 2,4,0: not loaded
            CellLayer.put(cells, 600, 70, 1, 4); // another region
            assertTrue(cells.verified(Keys.sectionOf(1, 70, 1)), "data made in this session needs no reconcile");
            store.sectionLoaded(Keys.sectionOf(1, 70, 1), world);
            assertTrue(layer.reconciled.isEmpty());
        }
        world.set(1, 70, 1, BlockKind.LAVA);
        world.set(40, 70, 1, BlockKind.LAVA);
        world.unload(2, 4, 0);

        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            long here = Keys.sectionOf(1, 70, 1), there = Keys.sectionOf(40, 70, 1);
            // the host reports a section of a region nobody has asked for: nothing is read for it
            store.sectionLoaded(here, world);
            assertEquals(0, layer.reads);
            assertTrue(layer.reconciled.isEmpty());

            assertFalse(cells.verified(here), "read from disk: unverified until reconciled");
            assertEquals(3, cells.region(Keys.region(0, 0, 0)).cells.size(), "nothing is dropped before reconcile");
            assertTrue(cells.verify(here, world));
            assertTrue(cells.verified(here));
            assertEquals(List.of(here), layer.reconciled);
            assertEquals(1, CellLayer.get(cells, 1, 70, 1));
            assertTrue(Double.isNaN(CellLayer.get(cells, 2, 70, 1)), "the block world wins");

            // again, by either path: not reconciled twice
            assertTrue(cells.verify(here, world));
            store.sectionLoaded(here, world);
            assertEquals(1, layer.reconciled.size());

            // not loaded: stays unverified and untouched
            assertFalse(cells.verify(there, world));
            store.sectionLoaded(there, world);
            assertFalse(cells.verified(there));
            assertEquals(3, CellLayer.get(cells, 40, 70, 1));
            assertEquals(1, layer.reconciled.size());

            // the host loads it: the store reconciles without being asked by the engine
            world.load(2, 4, 0);
            store.sectionLoaded(there, world);
            assertTrue(cells.verified(there));
            assertEquals(List.of(here, there), layer.reconciled);
            assertEquals(3, CellLayer.get(cells, 40, 70, 1));

            // what reconcile dropped is written; a region where it dropped nothing is not
            int writes = layer.writes;
            assertEquals(1, store.save().regionsWritten());
            assertEquals(writes + 1, layer.writes);
            assertTrue(cells.verify(Keys.sectionOf(700, 70, 1), world));
            assertFalse(store.save().wroteAnything());
            assertTrue(cells.verify(Keys.sectionOf(600, 70, 1), world));
            assertTrue(Double.isNaN(CellLayer.get(cells, 600, 70, 1)));
            assertEquals(1, store.save().regionsDeleted());
            assertEquals(4, cells.sectionsReconciled);
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertEquals(2, cells.region(Keys.region(0, 0, 0)).cells.size());
            assertFalse(Files.exists(cells.file(Keys.region(2, 0, 0))));
        }
    }

    @Test
    void idleRegionsLeaveMemoryButDirtyOnesStay() throws IOException {
        CellLayer layer = new CellLayer();
        TestWorld world = new TestWorld();
        world.set(0, 0, 0, BlockKind.LAVA);
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 0, 0, 0, 1);
            CellLayer.put(cells, 300, 0, 0, 2);
            store.save();
            CellLayer.put(cells, 300, 0, 0, 3);
            assertEquals(2, cells.loaded());
            store.unloadIdle(Long.MAX_VALUE);
            assertEquals(2, cells.loaded(), "nothing is that idle");
            store.unloadIdle(0);
            assertEquals(1, cells.loaded());
            assertNull(cells.ifLoaded(Keys.region(0, 0, 0)));
            assertNotNull(cells.ifLoaded(Keys.region(1, 0, 0)), "a dirty region is never dropped");
            // it comes back from disk, and what comes from disk is unverified
            assertEquals(1, CellLayer.get(cells, 0, 0, 0));
            assertFalse(cells.verified(Keys.sectionOf(0, 0, 0)));
            assertTrue(cells.verify(Keys.sectionOf(0, 0, 0), world));
            assertEquals(1, CellLayer.get(cells, 0, 0, 0));
            store.save();
            store.unloadIdle(0);
            assertEquals(0, cells.loaded());
        }
    }

    /** A region an engine reads through its own map is not idle; one the layer keeps is read first when the world opens. */
    @Test
    void usedRegionsStayAndActiveOnesAreIndexed() throws IOException {
        CellLayer layer = new CellLayer();
        layer.keep = 7;
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 0, 0, 0, 1);
            CellLayer.put(cells, 600, 0, 0, 2);
            CellLayer.put(cells, 300, 0, 0, 7); // kept: active (and asked last, which the store stamps itself)
            store.save();
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            cells.touch(Keys.region(0, 0, 0)); // used since the last unload: stamped now
            store.unloadIdle(20_000_000L); // idle for 20 ms: all but the one used
            assertNotNull(cells.ifLoaded(Keys.region(0, 0, 0)), "a region in use is not idle");
            assertNotNull(cells.ifLoaded(Keys.region(1, 0, 0)));
            assertNull(cells.ifLoaded(Keys.region(2, 0, 0)));
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertEquals(3, cells.stored().length);
            assertArrayEquals(new long[] {Keys.region(1, 0, 0)}, cells.activeStored(), "only the active region is read at open");
        }
    }

    @Test
    void layersAreKeptApart() throws IOException {
        CellLayer a = new CellLayer(), b = new CellLayer();
        b.id = "test.other";
        try (WorldStore store = WorldStore.open(dir, io)) {
            CellLayer.put(store.layer(a), 0, 0, 0, 1);
            CellLayer.put(store.layer(b), 0, 0, 0, 2);
            assertThrows(IllegalArgumentException.class, () -> store.layer(new CellLayer()), "an id is registered once");
            CellLayer bad = new CellLayer();
            bad.id = "../escape";
            assertThrows(IllegalArgumentException.class, () -> store.layer(bad));
        }
        assertEquals(List.of("regions/test.cells/r.0.0.0.bin", "regions/test.other/r.0.0.0.bin", "world.json"), files(dir));
        try (WorldStore store = WorldStore.open(dir, io)) {
            assertEquals(2, CellLayer.get(store.layer(b), 0, 0, 0));
            assertEquals(1, CellLayer.get(store.layer(a), 0, 0, 0));
        }
    }

    @Test
    void aRegionWhoseFileCouldNotBeWrittenStaysDirtyAndIsWrittenByTheNextSave() throws IOException {
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 1, 1, 1, 1);
            assertEquals(0, store.save().failures());
            // the disk refuses the next write: a folder that is not empty stands where the file has to go
            Path file = cells.file(Keys.region(0, 0, 0));
            Files.delete(file);
            Files.createDirectories(file);
            Files.writeString(file.resolve("in the way"), "x");
            CellLayer.put(cells, 1, 1, 1, 2);
            assertEquals(1, store.save().failures());
            assertFalse(log.isEmpty());
            log.clear();
            // it is not forgotten: not dropped from memory, and written again without having changed again
            store.unloadIdle(0);
            assertEquals(1, cells.loaded());
            Files.delete(file.resolve("in the way"));
            Files.delete(file);
            SaveReport retried = store.save();
            assertEquals(1, retried.regionsWritten());
            assertEquals(0, retried.failures());
            store.unloadIdle(0);
            assertEquals(0, cells.loaded());
            assertEquals(2, CellLayer.get(cells, 1, 1, 1));
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aFailedWriteIsReportedByTheWorldWhoseFileItWas() throws IOException {
        CellLayer layerA = new CellLayer(), layerB = new CellLayer();
        // two worlds on one writer, as on a server
        try (WorldStore a = WorldStore.open(dir.resolve("a"), io); WorldStore b = WorldStore.open(dir.resolve("b"), io)) {
            LayerStore<CellLayer.Region> cellsA = a.layer(layerA), cellsB = b.layer(layerB);
            CellLayer.put(cellsA, 1, 1, 1, 1);
            CellLayer.put(cellsB, 1, 1, 1, 1);
            assertEquals(0, a.save().failures());
            assertEquals(0, b.save().failures());
            Path file = cellsA.file(Keys.region(0, 0, 0));
            Files.delete(file);
            Files.createDirectories(file);
            Files.writeString(file.resolve("in the way"), "x");
            CellLayer.put(cellsA, 1, 1, 1, 2);
            CellLayer.put(cellsB, 1, 1, 1, 2);
            SaveReport ofA = a.save();
            assertEquals(0, b.save().failures(), "the other world's save does not take the failure");
            assertEquals(1, ofA.failures());
            Files.delete(file.resolve("in the way"));
            Files.delete(file);
            assertEquals(0, a.save().failures());
        }
    }

    @Test
    void aReadDoesNotWaitForTheWriter() throws Exception {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1),
                release = new java.util.concurrent.CountDownLatch(1);
        Path slow = dir.resolve("slow.bin"), other = dir.resolve("other.bin");
        Files.writeString(other, "there");
        try (StoreIo threaded = StoreIo.threaded("typhon-store-test", (level, message) -> log.add(message))) {
            threaded.write(slow, () -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return new byte[] {1};
            });
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(threaded.pending(slow));
            assertTrue(threaded.pending(dir), "a folder with a pending file in it");
            assertFalse(threaded.pending(other));
            // the writer is stuck in the other file: these come back at once
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), () -> {
                assertEquals("there", new String(threaded.read(other)));
                assertNull(threaded.read(dir.resolve("regions/none.bin")));
                assertTrue(threaded.exists(other));
            });
            // its own file is answered from the queue: what was queued, built again on this thread
            Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    // released at once
                }
                release.countDown();
            });
            releaser.start();
            assertArrayEquals(new byte[] {1}, threaded.read(slow));
            releaser.join();
            threaded.await(slow);
            assertFalse(threaded.pending(slow));
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aFileIsPendingWhileItOrAFolderItIsInIsQueued() throws Exception {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1),
                release = new java.util.concurrent.CountDownLatch(1);
        Path slow = dir.resolve("slow.bin"), other = dir.resolve("other.bin"), inGone = dir.resolve("gone/r.bin");
        try (StoreIo threaded = StoreIo.threaded("typhon-store-test", (level, message) -> log.add(message))) {
            threaded.write(slow, () -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return new byte[] {1};
            });
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            threaded.delete(dir.resolve("gone"));
            for (Path file : new Path[] {slow, other, inGone}) assertEquals(threaded.pending(file), threaded.pendingFile(file), file.toString());
            assertTrue(threaded.pendingFile(slow));
            assertTrue(threaded.pendingFile(inGone), "a file in a folder whose deletion is queued");
            assertFalse(threaded.pendingFile(other));
            release.countDown();
            threaded.await(dir);
            assertFalse(threaded.pendingFile(slow));
            assertFalse(threaded.pendingFile(inGone));
        }
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void theWriterThreadWritesInOrderAndReadsSeeWhatWasQueued() throws IOException {
        CellLayer layer = new CellLayer();
        try (StoreIo threaded = StoreIo.threaded("typhon-store-test", (level, message) -> log.add(message))) {
            try (WorldStore store = WorldStore.open(dir, threaded)) {
                LayerStore<CellLayer.Region> cells = store.layer(layer);
                for (int round = 1; round <= 20; round++) {
                    for (int r = 0; r < 8; r++) CellLayer.put(cells, r * 256, 0, 0, round);
                    assertEquals(round, store.save().sequence());
                }
                // a region whose file is still being written stays in memory: were the write to fail, that is the only copy
                store.unloadIdle(0);
                threaded.drain();
                store.unloadIdle(0);
                assertEquals(0, cells.loaded());
                for (int r = 0; r < 8; r++) assertEquals(20, CellLayer.get(cells, r * 256, 0, 0));
                store.world().clockS(77);
            }
            // close() only queues (a world's close never waits on the server thread); once the writer is through, everything is on disk
            threaded.drain();
            try (WorldStore store = WorldStore.open(dir, StoreIo.inline())) {
                assertEquals(21, store.world().saveSequence());
                assertEquals(77, store.world().clockS());
                LayerStore<CellLayer.Region> cells = store.layer(new CellLayer());
                for (int r = 0; r < 8; r++) {
                    assertEquals(20, CellLayer.get(cells, r * 256, 0, 0));
                    assertEquals(20, sequence(cells.file(Keys.region(r, 0, 0))));
                }
            }
            assertEquals(0, threaded.takeFailures());
        }
        assertFalse(files(dir).stream().anyMatch(name -> name.endsWith(".tmp")), files(dir).toString());
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void aFailedWriteIsReportedAndLeavesTheOldFile() throws IOException {
        CellLayer layer = new CellLayer();
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            CellLayer.put(cells, 0, 0, 0, 1);
            store.save();
            // a folder where the temporary file has to go: the write cannot happen
            Path file = cells.file(Keys.region(0, 0, 0));
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.createDirectory(tmp);
            CellLayer.put(cells, 0, 0, 0, 2);
            SaveReport report = store.save();
            assertEquals(1, report.failures());
            assertEquals(1, log.size(), log.toString());
            assertEquals(1, sequence(file), "the old file is intact");
            Files.delete(tmp);
        }
    }

    @Test
    void aLayerCanKeepARegionInMemoryAndListWhatIsOnDisk() throws IOException {
        CellLayer layer = new CellLayer();
        layer.keep = 5;
        try (WorldStore store = WorldStore.open(dir, io)) {
            LayerStore<CellLayer.Region> cells = store.layer(layer);
            assertEquals(0, cells.stored().length, "nothing saved yet");
            CellLayer.put(cells, 0, 0, 0, 5);
            CellLayer.put(cells, 300, 0, 0, 1);
            CellLayer.put(cells, -1, 700, -1, 2);
            store.save();
            long[] stored = cells.stored();
            java.util.Arrays.sort(stored);
            long[] expected = {Keys.region(0, 0, 0), Keys.region(1, 0, 0), Keys.region(-1, 2, -1)};
            java.util.Arrays.sort(expected);
            assertArrayEquals(expected, stored);
            store.unloadIdle(0);
            assertEquals(1, cells.loaded());
            assertNotNull(cells.ifLoaded(Keys.region(0, 0, 0)), "the layer said to keep it");
        }
    }

    @Test
    void aLayerInMemoryHasNoFiles() throws IOException {
        TestWorld world = new TestWorld();
        CellLayer layer = new CellLayer();
        LayerStore<CellLayer.Region> cells = LayerStore.inMemory(layer);
        CellLayer.put(cells, 0, 0, 0, 1);
        assertEquals(1, CellLayer.get(cells, 0, 0, 0));
        assertEquals(0, cells.stored().length);
        assertTrue(cells.verify(Keys.sectionOf(0, 0, 0), world), "nothing came from disk: nothing to reconcile");
        assertTrue(layer.reconciled.isEmpty());
        cells.unloadIdle(0);
        assertEquals(1, CellLayer.get(cells, 0, 0, 0), "and nothing is ever dropped");
        assertEquals(0, layer.writes + layer.reads);
        assertTrue(files(dir).isEmpty());
    }
}
