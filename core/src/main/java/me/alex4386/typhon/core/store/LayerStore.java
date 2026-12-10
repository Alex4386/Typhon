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
        /** One bit per section that still has to be reconciled; null when none is left (or the region never was on disk). */
        long[] unverified;
        int unverifiedCount;
    }

    public final RegionLayer<R> layer;
    private final Path directory;
    private final StoreIo io;
    private final Long2ObjectOpenHashMap<Entry<R>> regions = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet dirty = new LongOpenHashSet();

    private long lastKey;
    private Entry<R> lastEntry;

    /** Regions read from disk, regions set aside as unreadable, and reconcile calls, since the store was opened. */
    public long regionsRead, regionsSetAside, sectionsReconciled;

    LayerStore(RegionLayer<R> layer, Path directory, StoreIo io) {
        this.layer = layer;
        this.directory = directory;
        this.io = io;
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

    /** The region, read from disk on first use; an empty one if there is no (readable) file. Never null. */
    public R region(long regionKey) {
        return entry(regionKey).region;
    }

    /** The region if it is in memory, else null. Reads nothing. */
    public R ifLoaded(long regionKey) {
        Entry<R> e = lastEntry != null && lastKey == regionKey ? lastEntry : regions.get(regionKey);
        return e == null ? null : e.region;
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
        long regionKey = Keys.regionOfSection(sectionKey);
        Entry<R> e = lastEntry != null && lastKey == regionKey ? lastEntry : regions.get(regionKey);
        if (e != null && e.unverified != null) reconcile(e, sectionKey, world);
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
        if (--e.unverifiedCount == 0) e.unverified = null;
        return true;
    }

    /** Drops regions from memory that are not dirty and were not asked for during the last {@code idleNanos}. */
    public void unloadIdle(long idleNanos) {
        if (io == null) return; // in memory only: there is no file to read it back from
        long now = System.nanoTime();
        if (lastEntry != null) lastEntry.touchedNanos = now; // asked for without a stamp, see entry()
        for (ObjectIterator<Long2ObjectOpenHashMap.Entry<Entry<R>>> it = regions.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Long2ObjectOpenHashMap.Entry<Entry<R>> e = it.next();
            if (now - e.getValue().touchedNanos < idleNanos || dirty.contains(e.getLongKey())
                    || layer.keep(e.getValue().region)) continue;
            it.remove();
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
        if (e == null) regions.put(regionKey, e = load(regionKey));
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
        try {
            byte[] bytes = io.read(file);
            if (bytes != null) {
                byte[] raw = RegionFile.decode(bytes, layer.id(), layer.version(), regionKey);
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw));
                e.region = layer.read(regionKey, in);
                if (in.available() != 0) throw new IOException(in.available() + " bytes left over");
                e.unverified = new long[Keys.REGION_SECTIONS / 64];
                java.util.Arrays.fill(e.unverified, -1L);
                e.unverifiedCount = Keys.REGION_SECTIONS;
                regionsRead++;
            }
        } catch (IOException | RuntimeException failure) {
            // no migration and no partial read: the file is kept for a human, the region starts empty
            io.setAside(file, failure.getMessage() == null ? failure.toString() : failure.getMessage());
            regionsSetAside++;
            e.region = null;
            e.unverified = null;
        }
        if (e.region == null) e.region = layer.empty(regionKey);
        return e;
    }

    /** Queues every dirty region. Serialises on the caller; compression, checksum and the file happen on the writer. */
    void save(long sequence, int[] counts, long[] bytes) {
        if (io == null) {
            dirty.clear();
            return;
        }
        if (dirty.isEmpty()) return;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(1 << 16);
        for (LongIterator it = dirty.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            Entry<R> e = regions.get(key);
            if (e == null) continue;
            layer.beforeSave(e.region);
            Path file = file(key);
            if (layer.isEmpty(e.region)) {
                io.delete(file);
                counts[1]++;
                continue;
            }
            buffer.reset();
            try {
                DataOutputStream out = new DataOutputStream(buffer);
                layer.write(e.region, out);
                out.flush();
            } catch (IOException | RuntimeException failure) {
                io.log(System.Logger.Level.ERROR, "Typhon store: could not serialise " + file + ": " + failure);
                counts[2]++;
                continue;
            }
            byte[] raw = buffer.toByteArray();
            String id = layer.id();
            int version = layer.version();
            io.write(file, () -> RegionFile.encode(id, version, key, sequence, raw, raw.length));
            counts[0]++;
            bytes[0] += raw.length;
        }
        dirty.clear();
    }
}
