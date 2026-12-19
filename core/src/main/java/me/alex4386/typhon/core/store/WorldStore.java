package me.alex4386.typhon.core.store;

import com.google.gson.JsonObject;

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
        // layers no engine reads any more: their folders go, on the writer (no loader is kept for them)
        for (String retired : RETIRED_LAYERS) io.delete(typhonDirectory.resolve("regions").resolve(retired));
        return new WorldStore(typhonDirectory, io, world == null ? new WorldFile() : world);
    }

    /** Region layers that were replaced: {@code lava.ground} by {@code deposit.ground} (products G4). */
    static final String[] RETIRED_LAYERS = {"lava.ground"};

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
        Save save = beginSave();
        saveSome(save, null);
        return finishSave(save);
    }

    /** A save taken in pieces: {@link #beginSave}, {@link #saveSome} until it says done, then {@link #finishSave}. */
    public static final class Save {
        final long sequence, start;
        final int[] counts = new int[3]; // written, deleted, failed to serialise
        final long[] bytes = new long[1];
        int layer;

        Save(long sequence, long start) {
            this.sequence = sequence;
            this.start = start;
        }
    }

    /** Begins a save: the dirty regions of every layer are taken now; what is marked dirty from now on goes with the next save. */
    public Save beginSave() {
        if (closed) throw new IllegalStateException("the store is closed");
        Save save = new Save(world.saveSequence() + 1, System.nanoTime());
        for (LayerStore<?> layer : layers) layer.beginSave();
        return save;
    }

    /**
     * Snapshots the regions the save took, one at a time while the budget lasts (null: all of them),
     * and queues their files on the writer.
     *
     * @return true when every region is done
     */
    public boolean saveSome(Save save, me.alex4386.typhon.core.job.StepBudget budget) {
        while (save.layer < layers.size()) {
            if (!layers.get(save.layer).saveNext(save.sequence, save.counts, save.bytes, budget)) {
                save.layer++;
                continue;
            }
            if (budget == null) continue;
            budget.work(REGION_WORK);
            if (budget.spent()) return save.layer >= layers.size();
        }
        return true;
    }

    /** Work units of a region's snapshot: a copy of its arrays, or a serialisation of a small region. */
    private static final int REGION_WORK = 256;

    /** Ends a save whose regions are done: the changed volcanoes and then world.json are queued. */
    public SaveReport finishSave(Save save) {
        int files = volcanoes.save();
        int[] counts = save.counts;
        long[] bytes = save.bytes;
        long sequence = save.sequence;
        if (counts[0] + counts[1] + files > 0 || world.dirty() || worldFileFailed.getAndSet(false)) {
            // the tree is taken here and written out as text on the writer, as a volcano's file: its parts are made new by
            // each save and not changed after, and encoding them took up to 12 ms of the world's thread at a close
            JsonObject json = world.toJson(sequence);
            io.write(directory.resolve("world.json"), () -> Json.bytes(json), () -> worldFileFailed.set(true));
            world.saved(sequence);
            files++;
        }
        return new SaveReport(world.saveSequence(), counts[0], counts[1], files, bytes[0], System.nanoTime() - save.start,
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
