package me.alex4386.typhon.core.store;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The regions of one layer of one world: loaded from disk on first use, written when dirty, dropped
 * from memory when idle. Vertically sparse: a region exists only where the layer has data.
 *
 * <p>Data read from disk is unverified until {@link RegionLayer#reconcile} ran for its section,
 * which needs that section loaded. An engine treats an unverified section as closed and calls
 * {@link #verify} when it wants to use it.
 */
public final class LayerStore<R> {
    private static final class Entry<R> {
        R region;
        long touchedNanos;
        /** Used by an engine through its own map since the last {@link #unloadIdle} ({@link #touch}). */
        boolean used;
        /** One bit per section that still has to be reconciled; null when none is left (or the region never was on disk). */
        long[] unverified;
        int unverifiedCount;
    }

    public final RegionLayer<R> layer;
    private final Path directory;
    private final StoreIo io;
    private final Long2ObjectOpenHashMap<Entry<R>> regions = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet dirty = new LongOpenHashSet();
    /** Regions whose file could not be written or deleted; added by the writer's thread, taken back into {@link #dirty}. */
    private final ConcurrentLinkedQueue<Long> failed = new ConcurrentLinkedQueue<>();
    /** Regions in memory that still have unverified sections. */
    private int unverifiedRegions;

    private long lastKey;
    private Entry<R> lastEntry;

    /** Regions read from disk, regions set aside as unreadable, and reconcile calls, since the store was opened. */
    public long regionsRead, regionsSetAside, sectionsReconciled;

    LayerStore(RegionLayer<R> layer, Path directory, StoreIo io) {
        this.layer = layer;
        this.directory = directory;
        this.io = io;
        if (io != null) listFiles();
    }

    /**
     * The regions that had a file when the folder was listed, on the store's writer after everything
     * queued before (null if it could not be listed). Most regions an engine asks for have no file, and
     * on some systems asking the disk for a file that is not there takes milliseconds; with the list
     * such a region is made empty at once, without the disk.
     */
    private java.util.concurrent.CompletableFuture<LongOpenHashSet> listed;
    /** Regions whose file this store queued since the folder was listed: the list does not know them. */
    private final LongOpenHashSet writtenSinceListed = new LongOpenHashSet();

    private void listFiles() {
        java.util.concurrent.CompletableFuture<LongOpenHashSet> list = new java.util.concurrent.CompletableFuture<>();
        listed = list;
        Path folder = directory;
        io.executor().execute(() -> {
            // on the writer itself: every file queued before is on disk
            LongOpenHashSet keys = new LongOpenHashSet();
            try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(folder)) {
                files.forEach(file -> {
                    long key = RegionFile.key(file.getFileName().toString());
                    if (key != RegionFile.NO_KEY) keys.add(key);
                });
                list.complete(keys);
            } catch (java.nio.file.NoSuchFileException none) {
                list.complete(keys);
            } catch (Throwable failure) {
                list.complete(null);
            }
        });
    }

    /** Whether the region surely has no file on disk: the folder was listed without it and it was not written since. */
    private boolean surelyNoFile(long regionKey) {
        if (!listed.isDone() || writtenSinceListed.contains(regionKey)) return false;
        LongOpenHashSet keys = listed.getNow(null);
        return keys != null && !keys.contains(regionKey);
    }

    /**
     * A layer that lives in memory only: nothing is read, written or unloaded. For an engine running
     * without a world store (tests, and hosts that are not wired to one yet).
     */
    public static <R> LayerStore<R> inMemory(RegionLayer<R> layer) {
        return new LayerStore<>(layer, null, null);
    }

    /** The keys of the regions that have a file, in no order. Reads no region. */
    public long[] stored() {
        if (io == null) return new long[0];
        it.unimi.dsi.fastutil.longs.LongArrayList keys = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (String name : io.list(directory)) {
            long key = RegionFile.key(name);
            if (key != RegionFile.NO_KEY) keys.add(key);
        }
        return keys.toLongArray();
    }

    /** The index of the regions that were active at the last save, next to the region files. */
    static final String ACTIVE_FILE = "active.keys";
    /** The regions that were active at the last save and have not been read since: still active as far as is known. */
    private LongOpenHashSet activeAway;
    /** What the index file says now, to write it only when it changes. */
    private long[] activeWritten = new long[0];

    /**
     * The regions that were active when the world was saved (a region the layer had to {@link
     * RegionLayer#keep keep} in memory): what an engine reads when the world opens. The others stay
     * on disk until something asks for them. Empty if there is no index.
     */
    public long[] activeStored() {
        if (io == null) return new long[0];
        if (activeAway == null) {
            activeAway = new LongOpenHashSet();
            try {
                byte[] bytes = io.read(directory.resolve(ACTIVE_FILE));
                if (bytes != null) {
                    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
                    int n = in.readInt();
                    if (n < 0 || n * 8L != bytes.length - 4) throw new IOException("an index of " + n + " keys in " + bytes.length + " bytes");
                    for (int i = 0; i < n; i++) activeAway.add(in.readLong());
                }
            } catch (IOException failure) {
                // only an index: without it every region is read when it is first asked for
                io.log(System.Logger.Level.WARNING, "Typhon store: ignoring " + directory.resolve(ACTIVE_FILE) + ": " + failure.getMessage());
                activeAway.clear();
            }
            activeWritten = activeAway.toLongArray();
            java.util.Arrays.sort(activeWritten);
            // those in memory already say by their own keep() whether they are active
            activeAway.removeIf(regions::containsKey);
        }
        return activeAway.toLongArray();
    }

    /** Reads of region files at most under way at once ({@link #request}): each holds its inflated payload until it is taken. */
    static final int READS_IN_FLIGHT = 4;
    /** Regions whose file is being read and inflated on the store's writer (owning thread only). */
    private final Long2ObjectOpenHashMap<java.util.concurrent.CompletableFuture<byte[]>> reading = new Long2ObjectOpenHashMap<>();

    /**
     * Starts reading a region's file off the world's thread, on the store's writer after whatever is
     * queued for the file: the read, the checksum and the inflate happen there, the parse on the
     * caller when it takes the region ({@link #region}). Does nothing for a region in memory, or when
     * {@link #READS_IN_FLIGHT} reads are under way.
     *
     * @return whether the region can be taken now without waiting for the disk (in memory, or read)
     */
    public boolean request(long regionKey) {
        if (io == null || regions.containsKey(regionKey) || parsing.containsKey(regionKey)) return true;
        java.util.concurrent.CompletableFuture<byte[]> f = reading.get(regionKey);
        if (f == null) {
            if (surelyNoFile(regionKey) && !inFlight.containsKey(regionKey)) return true; // made empty when taken, without the disk
            if (reading.size() >= READS_IN_FLIGHT) return false;
            java.util.concurrent.CompletableFuture<byte[]> read = new java.util.concurrent.CompletableFuture<>();
            reading.put(regionKey, f = read);
            Path file = file(regionKey);
            String id = layer.id();
            int version = layer.version();
            io.executor().execute(() -> {
                // on the writer itself: everything queued for the file before is done; nothing of the world is touched
                try {
                    byte[] bytes;
                    try {
                        bytes = java.nio.file.Files.readAllBytes(file);
                    } catch (java.nio.file.NoSuchFileException none) {
                        bytes = null;
                    }
                    read.complete(bytes == null ? null : RegionFile.decode(bytes, id, version, regionKey));
                } catch (Throwable failure) {
                    read.completeExceptionally(failure);
                }
            });
        }
        return f.isDone();
    }

    /**
     * Takes up a region whose {@link #request requested} read is in, parsing it on the caller: for a caller that asks
     * whether a region is on disk but may read it through another way, or not at all. A read nobody takes would keep its
     * place among the {@link #READS_IN_FLIGHT} and its payload for good. Does nothing for a region not read.
     */
    public void takeIfRead(long regionKey) {
        java.util.concurrent.CompletableFuture<byte[]> f = reading.get(regionKey);
        if (f != null && f.isDone()) entry(regionKey);
    }

    /**
     * Works off a queue of regions an engine wants in memory: each is {@link #request requested}, and
     * those read are handed to {@code load} (which takes them up) while the budget lasts. The others
     * go back to the queue, in order, for the next step. One region read is taken up (or a piece of
     * it parsed) in every call, even with a budget spent before it began: an engine whose share of
     * the tick the engines before it took still gets on with its reads, which others may wait for.
     *
     * @param held whether the engine holds the region already (it is skipped)
     */
    public void takeRead(it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue queue, java.util.function.LongPredicate held,
                         java.util.function.LongConsumer load, me.alex4386.typhon.core.job.StepBudget budget) {
        boolean took = false;
        for (int n = queue.size(); n > 0; n--) {
            long key = queue.dequeueLong();
            if (held.test(key)) continue;
            // a budget without a clock waits for the read: such runs take regions up in the same steps on every machine
            if (budget.spent() && took || !request(key) && budget.timed()) {
                queue.enqueue(key);
                continue;
            }
            // a layer that reads in pieces is read within the budget, over as many steps as it takes
            if (budget.timed() && !parsed(key, budget)) {
                queue.enqueueFirst(key);
                return;
            }
            load.accept(key);
            took = true;
            budget.work(me.alex4386.typhon.core.job.StepBudget.SAMPLE);
        }
    }

    /** A region whose file is read and that is being parsed a piece at a time ({@link RegionLayer#readInPieces}). */
    private static final class Parse<R> {
        final ByteSource in;
        RegionLayer.Pieces<R> pieces;
        /** What stopped the read: {@link #load} sets the file aside for it. */
        Exception failure;
        boolean done;

        Parse(ByteSource in) {
            this.in = in;
        }
    }

    /** Regions being parsed in pieces (owning thread only): not in memory until the whole region is read. */
    private final Long2ObjectOpenHashMap<Parse<R>> parsing = new Long2ObjectOpenHashMap<>();

    /**
     * Parses a region whose file is read, as far as the budget lets it, if its layer reads in pieces.
     *
     * @return true when the region can be taken up now ({@link #region} then does the rest at once)
     */
    private boolean parsed(long regionKey, me.alex4386.typhon.core.job.StepBudget budget) {
        Parse<R> parse = parsing.get(regionKey);
        if (parse == null) {
            java.util.concurrent.CompletableFuture<byte[]> read = reading.get(regionKey);
            if (read == null || !read.isDone() || read.isCompletedExceptionally()) return true;
            byte[] raw = read.join();
            if (raw == null) return true;
            parse = new Parse<>(new ByteSource(raw));
            try {
                parse.pieces = layer.readInPieces(regionKey, parse.in);
            } catch (IOException | RuntimeException failure) {
                parse.failure = failure;
            }
            if (parse.pieces == null && parse.failure == null) return true; // the layer reads a region whole
            reading.remove(regionKey);
            parsing.put(regionKey, parse);
        }
        if (parse.done || parse.failure != null) return true;
        try {
            parse.done = parse.pieces.step(budget);
        } catch (IOException | RuntimeException failure) {
            parse.failure = failure;
        }
        return parse.done || parse.failure != null;
    }

    /**
     * Whether {@link #region} would hand the region over now without the disk and without parsing a file: it is in
     * memory, or it surely has no file and is made empty. Reads nothing.
     */
    public boolean inMemoryOrEmpty(long regionKey) {
        return io == null || regions.containsKey(regionKey) || surelyNoFile(regionKey) && !inFlight.containsKey(regionKey)
                && !reading.containsKey(regionKey) && !parsing.containsKey(regionKey);
    }

    /** The region, read from disk on first use; an empty one if there is no (readable) file. Never null. */
    public R region(long regionKey) {
        return entry(regionKey).region;
    }

    /** The region if it is in memory, else null. Reads nothing. */
    public R ifLoaded(long regionKey) {
        Entry<R> e = lastEntry != null && lastKey == regionKey ? lastEntry : regions.get(regionKey);
        return e == null ? null : e.region;
    }

    /**
     * An engine used the region through its own map: it is not idle. Cheap (one lookup, no clock):
     * the use is stamped with the time at the next {@link #unloadIdle}. Reads nothing.
     */
    public void touch(long regionKey) {
        Entry<R> e = lastEntry != null && lastKey == regionKey ? lastEntry : regions.get(regionKey);
        if (e != null) e.used = true;
    }

    /** The region changed and has to be written by the next save. */
    public void markDirty(long regionKey) {
        dirty.add(regionKey);
    }

    public boolean dirty(long regionKey) {
        return dirty.contains(regionKey);
    }

    /** Whether the data of this section may be used: it did not come from disk, or it has been reconciled. */
    public boolean verified(long sectionKey) {
        Entry<R> e = entry(Keys.regionOfSection(sectionKey));
        if (e.unverified == null) return true;
        int i = Keys.sectionInRegion(sectionKey);
        return (e.unverified[i >> 6] & 1L << i) == 0;
    }

    /**
     * Makes the section usable if it can be: reconciles it now if it is loaded in the world.
     *
     * @return {@link #verified} afterwards
     */
    public boolean verify(long sectionKey, HostWorld world) {
        Entry<R> e = entry(Keys.regionOfSection(sectionKey));
        return e.unverified == null || reconcile(e, sectionKey, world);
    }

    /** The host loaded a section: reconciles it if its region is in memory and still unverified there. */
    void sectionLoaded(long sectionKey, HostWorld world) {
        if (unverifiedRegions == 0) return;
        long regionKey = Keys.regionOfSection(sectionKey);
        Entry<R> e = lastEntry != null && lastKey == regionKey ? lastEntry : regions.get(regionKey);
        if (e != null && e.unverified != null) reconcile(e, sectionKey, world);
    }

    /**
     * The host loaded the column of sections {@code sx, sz} from section {@code minSy} to {@code maxSy}
     * (inclusive): one lookup per vertical region, and nothing at all while no region in memory is unverified.
     */
    void columnLoaded(int sx, int sz, int minSy, int maxSy, HostWorld world) {
        if (unverifiedRegions == 0) return;
        int rx = sx >> Keys.REGION_SECTION_SHIFT, rz = sz >> Keys.REGION_SECTION_SHIFT;
        for (int ry = minSy >> Keys.REGION_SECTION_SHIFT; ry <= maxSy >> Keys.REGION_SECTION_SHIFT; ry++) {
            Entry<R> e = regions.get(Keys.region(rx, ry, rz));
            if (e == null || e.unverified == null) continue;
            int from = Math.max(minSy, ry << Keys.REGION_SECTION_SHIFT);
            int to = Math.min(maxSy, (ry + 1 << Keys.REGION_SECTION_SHIFT) - 1);
            for (int sy = from; sy <= to && e.unverified != null; sy++) reconcile(e, Keys.section(sx, sy, sz), world);
        }
    }

    private boolean reconcile(Entry<R> e, long sectionKey, HostWorld world) {
        int i = Keys.sectionInRegion(sectionKey);
        long bit = 1L << i;
        if ((e.unverified[i >> 6] & bit) == 0) return true;
        if (!world.loaded(Keys.sectionX(sectionKey), Keys.sectionY(sectionKey), Keys.sectionZ(sectionKey))) return false;
        // what reconcile dropped must not come back from the file
        if (layer.reconcile(e.region, sectionKey, world)) dirty.add(Keys.regionOfSection(sectionKey));
        sectionsReconciled++;
        e.unverified[i >> 6] &= ~bit;
        if (--e.unverifiedCount == 0) {
            e.unverified = null;
            unverifiedRegions--;
        }
        return true;
    }

    /** Takes the regions whose write failed since the last call back into the dirty set. */
    private void takeFailed() {
        for (Long key = failed.poll(); key != null; key = failed.poll()) dirty.add(key.longValue());
    }

    /** Writes the index of active regions if it changed: those in memory the layer keeps, and those still away. */
    private void saveIndex() {
        activeStored(); // what the file says now, before it is compared
        LongOpenHashSet active = new LongOpenHashSet(activeAway);
        for (ObjectIterator<Long2ObjectOpenHashMap.Entry<Entry<R>>> it = regions.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Long2ObjectOpenHashMap.Entry<Entry<R>> e = it.next();
            if (layer.keep(e.getValue().region) && !layer.isEmpty(e.getValue().region)) active.add(e.getLongKey());
        }
        long[] keys = active.toLongArray();
        java.util.Arrays.sort(keys);
        if (java.util.Arrays.equals(keys, activeWritten)) return;
        activeWritten = keys;
        Path file = directory.resolve(ACTIVE_FILE);
        if (keys.length == 0) {
            io.delete(file);
            return;
        }
        byte[] bytes = new byte[4 + 8 * keys.length];
        java.nio.ByteBuffer.wrap(bytes).putInt(keys.length).asLongBuffer().put(keys);
        io.write(file, () -> bytes);
    }

    /** Drops regions from memory that are not dirty and were not asked for during the last {@code idleNanos}. */
    public void unloadIdle(long idleNanos) {
        if (io == null) return; // in memory only: there is no file to read it back from
        long now = System.nanoTime();
        if (lastEntry != null) lastEntry.touchedNanos = now; // asked for without a stamp, see entry()
        // A region whose file is still being written stays: if that write fails, memory is the only place
        // its data is. Whether it is being written is asked before the failures are taken, so a write
        // that was over by then has already said if it failed.
        LongOpenHashSet idle = new LongOpenHashSet();
        for (ObjectIterator<Long2ObjectOpenHashMap.Entry<Entry<R>>> it = regions.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Long2ObjectOpenHashMap.Entry<Entry<R>> e = it.next();
            if (e.getValue().used) {
                e.getValue().used = false;
                e.getValue().touchedNanos = now;
            }
            if (now - e.getValue().touchedNanos < idleNanos || layer.keep(e.getValue().region)
                    || io.pendingFile(file(e.getLongKey()))) continue;
            idle.add(e.getLongKey());
        }
        takeFailed();
        for (LongIterator it = idle.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (dirty.contains(key)) continue;
            Entry<R> e = regions.remove(key);
            if (e.unverified != null) unverifiedRegions--;
        }
        lastEntry = null;
    }

    /** Regions in memory. */
    public int loaded() {
        return regions.size();
    }

    public Path file(long regionKey) {
        return directory.resolve(RegionFile.name(regionKey));
    }

    private Entry<R> entry(long regionKey) {
        // the region asked last is not stamped again: engines ask in runs, and the clock is not free
        if (lastEntry != null && lastKey == regionKey) return lastEntry;
        Entry<R> e = regions.get(regionKey);
        if (e == null) {
            regions.put(regionKey, e = load(regionKey));
            if (activeAway != null) activeAway.remove(regionKey); // in memory: its own keep() says from now on
        }
        e.touchedNanos = System.nanoTime();
        lastKey = regionKey;
        lastEntry = e;
        return e;
    }

    private Entry<R> load(long regionKey) {
        Entry<R> e = new Entry<>();
        if (io == null) {
            e.region = layer.empty(regionKey);
            return e;
        }
        Path file = file(regionKey);
        Parse<R> parse = parsing.remove(regionKey);
        java.util.concurrent.CompletableFuture<byte[]> read = reading.remove(regionKey);
        // a read the writer has not got to (it is behind the files queued before it) is not waited for: the region is read here
        if (read != null && !read.isDone()) read = null;
        try {
            byte[] raw;
            if (parse != null) {
                raw = null; // parsed below
            } else if (read != null) {
                // read and inflated off this thread already
                try {
                    raw = read.join();
                } catch (java.util.concurrent.CompletionException x) {
                    throw x.getCause() instanceof IOException ioe ? ioe : new IOException(x.getCause());
                }
            } else if (queuedFile(regionKey, file)) {
                // its file is still queued on the writer: what it will hold is here, and the writer is not waited for
                RegionLayer.Payload queued = inFlight.get(regionKey);
                raw = queued == DELETED ? null : bytes(queued);
            } else if (surelyNoFile(regionKey)) {
                raw = null;
            } else {
                byte[] bytes = io.read(file);
                raw = bytes == null ? null : RegionFile.decode(bytes, layer.id(), layer.version(), regionKey);
            }
            if (parse != null || raw != null) {
                ByteSource in;
                if (parse != null) {
                    // begun in pieces: the rest is read now
                    if (parse.failure instanceof IOException x) throw x;
                    if (parse.failure != null) throw (RuntimeException) parse.failure;
                    while (!parse.done) parse.done = parse.pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
                    in = parse.in;
                    e.region = parse.pieces.region();
                } else {
                    in = new ByteSource(raw);
                    e.region = layer.read(regionKey, in);
                }
                if (in.remaining() != 0) throw new IOException(in.remaining() + " bytes left over");
                e.unverified = new long[Keys.REGION_SECTIONS / 64];
                java.util.Arrays.fill(e.unverified, -1L);
                e.unverifiedCount = Keys.REGION_SECTIONS;
                unverifiedRegions++;
                regionsRead++;
            }
        } catch (IOException | RuntimeException failure) {
            // no migration and no partial read: the file is kept for a human, the region starts empty
            io.setAside(file, failure.getMessage() == null ? failure.toString() : failure.getMessage());
            regionsSetAside++;
            e.region = null;
            if (e.unverified != null) unverifiedRegions--;
            e.unverified = null;
        }
        if (e.region == null) e.region = layer.empty(regionKey);
        return e;
    }

    /**
     * Queues every dirty region. Takes each region's payload on the caller ({@link RegionLayer#snapshot}:
     * for the large layers a copy of their arrays); the encoding, compression, checksum and the file
     * happen on the writer. A region is clean once its file is queued; one whose payload could not be
     * taken stays dirty, and one whose file then cannot be written is dirty again by the next save,
     * which retries it.
     */
    /**
     * What the last save queued for each region whose file may not be on disk yet ({@link #DELETED}
     * for a file being deleted): a region asked for again meanwhile is made from it, so that the world's
     * thread never waits for the writer to get to that file. Dropped once the file is settled.
     */
    private final Long2ObjectOpenHashMap<RegionLayer.Payload> inFlight = new Long2ObjectOpenHashMap<>();
    private static final RegionLayer.Payload DELETED = new RegionLayer.Payload() {
        @Override
        public void write(java.io.DataOutput out) {}

        @Override
        public long size() {
            return 0;
        }
    };

    /** Whether the region's file has an operation queued that this layer knows the outcome of. */
    private boolean queuedFile(long regionKey, Path file) {
        if (!inFlight.containsKey(regionKey)) return false;
        if (io.pendingFile(file)) return true;
        inFlight.remove(regionKey);
        return false;
    }

    private static byte[] bytes(RegionLayer.Payload payload) throws IOException {
        ByteSink out = new ByteSink((int) Math.min(1 << 24, Math.max(1 << 12, payload.size())));
        payload.write(out);
        return out.toByteArray();
    }

    void save(long sequence, int[] counts, long[] bytes) {
        beginSave();
        while (saveNext(sequence, counts, bytes, null)) {
            // every region taken, at once
        }
    }

    /** The dirty regions a save in pieces took, and the next of them; null between saves. */
    private long[] saving;
    private int savingAt;

    /**
     * Begins a save of this layer: the dirty regions are taken now, and those marked dirty from now
     * on belong to the next save. {@link #saveNext} then writes them one at a time.
     */
    void beginSave() {
        if (io == null) {
            dirty.clear();
            saving = null;
            return;
        }
        // a region a save left half taken (the world closed meanwhile) goes with this one
        if (pieces != null) {
            dirty.add(piecesKey);
            pieces = null;
        }
        takeFailed();
        saveIndex();
        // files the writer has settled since are read from disk again
        if (!inFlight.isEmpty()) inFlight.long2ObjectEntrySet().removeIf(x -> !io.pendingFile(file(x.getLongKey())));
        saving = dirty.toLongArray();
        savingAt = 0;
        dirty.clear();
    }

    /** Whether a save of this layer has regions left ({@link #saveNext}). */
    boolean saving() {
        return pieces != null || saving != null && savingAt < saving.length;
    }

    /** The region whose snapshot a save takes in pieces ({@link RegionLayer#snapshotInPieces}), and its pieces; null between. */
    private RegionLayer.SnapshotPieces pieces;
    private long piecesKey;

    /**
     * Snapshots the next region the save took and queues its file on the writer; a region whose layer
     * takes it in pieces is taken a piece at a time within {@code budget} (null: whole).
     *
     * @return false when there was none left
     */
    boolean saveNext(long sequence, int[] counts, long[] bytes, me.alex4386.typhon.core.job.StepBudget budget) {
        if (pieces == null) {
            if (!saving()) {
                saving = null;
                return false;
            }
            long key = saving[savingAt++];
            Entry<R> e = regions.get(key);
            if (e == null) return true;
            layer.beforeSave(e.region);
            Path file = file(key);
            Long boxed = key;
            if (layer.isEmpty(e.region)) {
                io.delete(file, () -> failed.add(boxed));
                inFlight.put(key, DELETED);
                counts[1]++;
                return true;
            }
            RegionLayer.Payload payload;
            try {
                RegionLayer.SnapshotPieces p = layer.snapshotInPieces(e.region);
                if (p == null) payload = layer.snapshot(e.region);
                else {
                    pieces = p;
                    piecesKey = key;
                    payload = null;
                }
            } catch (IOException | RuntimeException failure) {
                notSerialised(key, failure, counts);
                return true;
            }
            if (payload != null) {
                queue(key, sequence, payload, counts, bytes);
                return true;
            }
        }
        long key = piecesKey;
        RegionLayer.Payload payload;
        try {
            if (!pieces.step(budget == null ? me.alex4386.typhon.core.job.StepBudget.unlimited() : budget)) return true;
            payload = pieces.payload();
        } catch (IOException | RuntimeException failure) {
            pieces = null;
            notSerialised(key, failure, counts);
            return true;
        }
        pieces = null;
        queue(key, sequence, payload, counts, bytes);
        return true;
    }

    private void notSerialised(long key, Exception failure, int[] counts) {
        io.log(System.Logger.Level.ERROR, "Typhon store: could not serialise " + file(key) + ": " + failure);
        counts[2]++;
        dirty.add(key); // kept for the next save
    }

    /** Queues a region's file on the writer, encoded there from its payload. */
    private void queue(long key, long sequence, RegionLayer.Payload payload, int[] counts, long[] bytes) {
        Path file = file(key);
        Long boxed = key;
        String id = layer.id();
        int version = layer.version();
        writtenSinceListed.add(key);
        io.write(file, () -> {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream((int) Math.min(1 << 24, Math.max(1 << 12, payload.size())));
            DataOutputStream out = new DataOutputStream(buffer);
            payload.write(out);
            out.flush();
            byte[] raw = buffer.toByteArray();
            return RegionFile.encode(id, version, key, sequence, raw, raw.length);
        }, () -> failed.add(boxed));
        inFlight.put(key, payload);
        counts[0]++;
        bytes[0] += payload.size();
    }
}
