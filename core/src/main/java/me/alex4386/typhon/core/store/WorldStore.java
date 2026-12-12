package me.alex4386.typhon.core.store;

import me.alex4386.typhon.core.platform.HostWorld;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Everything Typhon keeps on disk for one world, in one format on every host, in the folder
 * {@code typhon} beside the dimension's chunk storage:
 *
 * <pre>
 * world.json                               settings overrides, observed lava level, clock, save sequence
 * volcanoes/&lt;name&gt;/volcano.json           one volcano
 * volcanoes/&lt;name&gt;/&lt;host&gt;/…               state only one host understands
 * regions/&lt;layer&gt;/r.&lt;rx&gt;.&lt;ry&gt;.&lt;rz&gt;.bin    one file per layer and 256³ region
 * </pre>
 *
 * The host calls {@link #save()} on the world's thread whenever it saves that world, and
 * {@link #close()} when the world unloads or the server stops. There is no timer. Only what
 * changed is written. Used from one thread at a time.
 */
public final class WorldStore implements AutoCloseable {
    private static final Pattern LAYER_ID = Pattern.compile("[a-z0-9][a-z0-9._-]*");

    private final Path directory;
    private final StoreIo io;
    private final WorldFile world;
    private final VolcanoFiles volcanoes;
    private final List<LayerStore<?>> layers = new ArrayList<>();
    private boolean closed;
    /** Set by the writer's thread when world.json could not be written: the next save writes it again. */
    private final java.util.concurrent.atomic.AtomicBoolean worldFileFailed = new java.util.concurrent.atomic.AtomicBoolean();

    private WorldStore(Path directory, StoreIo io, WorldFile world) {
        this.directory = directory;
        this.io = io;
        this.world = world;
        this.volcanoes = new VolcanoFiles(directory.resolve("volcanoes"), io);
    }

    /**
     * Opens the store in {@code typhonDirectory} (created by the first save that writes something).
     * A world.json that cannot be read, or is of another format, is set aside and the world starts
     * without overrides. The store does not own {@code io}: several worlds share one writer.
     */
    public static WorldStore open(Path typhonDirectory, StoreIo io) throws IOException {
        Path file = typhonDirectory.resolve("world.json");
        WorldFile world = null;
        byte[] bytes = io.read(file);
        if (bytes != null) {
            try {
                world = WorldFile.fromJson(Json.parse(bytes));
            } catch (IOException | RuntimeException e) {
                io.setAside(file, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
        return new WorldStore(typhonDirectory, io, world == null ? new WorldFile() : world);
    }

    public Path directory() {
        return directory;
    }

    /** The store of a layer; the same one every time it is asked for with the same layer object. */
    @SuppressWarnings("unchecked")
    public <R> LayerStore<R> layer(RegionLayer<R> layer) {
        for (LayerStore<?> store : layers) {
            if (store.layer == layer) return (LayerStore<R>) store;
            if (store.layer.id().equals(layer.id()))
                throw new IllegalArgumentException("layer \"" + layer.id() + "\" is registered already");
        }
        if (!LAYER_ID.matcher(layer.id()).matches() || layer.id().endsWith("."))
            throw new IllegalArgumentException("\"" + layer.id() + "\" cannot be a layer id");
        if (layer.version() < 0 || layer.version() > 0xFFFF) throw new IllegalArgumentException("layer version out of range");
        LayerStore<R> store = new LayerStore<>(layer, directory.resolve("regions").resolve(layer.id()), io);
        layers.add(store);
        return store;
    }

    public WorldFile world() {
        return world;
    }

    public VolcanoFiles volcanoes() {
        return volcanoes;
    }

    /**
     * The save hook: queues every dirty region, every changed volcano and then world.json, which
     * carries the save sequence and is written last. Costs nothing when nothing changed.
     */
    public SaveReport save() {
        if (closed) throw new IllegalStateException("the store is closed");
        long start = System.nanoTime();
        long sequence = world.saveSequence() + 1;
        int[] counts = new int[3]; // written, deleted, failed to serialise
        long[] bytes = new long[1];
        for (LayerStore<?> layer : layers) layer.save(sequence, counts, bytes);
        int files = volcanoes.save();
        if (counts[0] + counts[1] + files > 0 || world.dirty() || worldFileFailed.getAndSet(false)) {
            byte[] json = Json.bytes(world.toJson(sequence));
            io.write(directory.resolve("world.json"), () -> json, () -> worldFileFailed.set(true));
            world.saved(sequence);
            files++;
            bytes[0] += json.length;
        }
        return new SaveReport(world.saveSequence(), counts[0], counts[1], files, bytes[0], System.nanoTime() - start,
                counts[2] + io.takeFailures(directory));
    }

    /**
     * The host loaded a section: every layer whose region is in memory and unverified there
     * reconciles it. Regions read later reconcile through {@link LayerStore#verify}.
     */
    public void sectionLoaded(long sectionKey, HostWorld world) {
        for (int i = 0; i < layers.size(); i++) layers.get(i).sectionLoaded(sectionKey, world);
    }

    /**
     * The host loaded a whole column of sections, {@code minSy} to {@code maxSy} inclusive: as
     * {@link #sectionLoaded} for each, at one lookup per layer and vertical region.
     */
    public void columnLoaded(int sx, int sz, int minSy, int maxSy, HostWorld world) {
        for (int i = 0; i < layers.size(); i++) layers.get(i).columnLoaded(sx, sz, minSy, maxSy, world);
    }

    /** Drops clean regions nobody asked for during the last {@code idleNanos} from memory, in every layer. */
    public void unloadIdle(long idleNanos) {
        for (LayerStore<?> layer : layers) layer.unloadIdle(idleNanos);
    }

    /**
     * Saves and closes without waiting for the disk: the writer writes what is queued in order, and a
     * store opened again on the same folder reads each file only after the writes queued for it. Only
     * stopping the server waits for the writer ({@link StoreIo#close}).
     */
    @Override
    public void close() {
        if (closed) return;
        save();
        closed = true;
    }

    /** {@link #close}, then waits until everything queued so far is on disk: for tools and tests that read the files themselves. */
    public void closeAndWait() {
        close();
        io.drain();
    }
}
