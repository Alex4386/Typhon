package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.SaveReport;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.VolcanoFiles;
import me.alex4386.typhon.core.store.VolcanoRecord;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Everything Typhon runs in one world (dimension), wired the same way on every host: the world's
 * settings layer, its cached reads, its store, its lava and its volcanoes.
 *
 * <p>The host opens one per loaded world, tells it what happens to the world ({@link #blockChanged},
 * {@link #chunkLoaded} and {@link #chunkUnloaded}, or {@link #sectionLoaded} and
 * {@link #sectionUnloaded} where sections load one by one), calls {@link #tick} once per server tick,
 * {@link #save} whenever the host saves that world and {@link #close} when the world unloads or the
 * server stops. Used from one thread at a time: a host with several world threads (Folia) guards each
 * runtime with one lock.
 */
public final class WorldRuntime implements AutoCloseable {
    /** Regions nobody asked for in this long are dropped from memory by a save. */
    private static final long IDLE_NANOS = 5 * 60 * 1_000_000_000L;

    public final HostWorld world;
    /** The world layer. */
    public final SettingsLayer settings;
    public final WorldReads reads;
    /** Null for a world without a save directory: everything lives in memory. */
    public final WorldStore store;
    public final LavaWorld lava;
    private final StoreIo io;
    private final Map<String, WorldVolcano> volcanoes = new LinkedHashMap<>();
    /** Places (256-block squares) where a look at loaded chunks found no lava level. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet noLavaLevel = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private boolean closed;

    private WorldRuntime(HostWorld world, SettingsLayer settings, WorldStore store, StoreIo io) {
        this.world = world;
        this.settings = settings;
        this.store = store;
        this.io = io;
        this.reads = new WorldReads(world);
        this.lava = store == null ? new LavaWorld(reads) : new LavaWorld(reads, store);
    }

    /**
     * Opens the world: reads {@code <save directory>/typhon} if there is one, and every volcano in it.
     * A file that this version cannot read is set aside and logged ({@code <name>.unreadable}); the
     * world then starts without what it held.
     *
     * @param name what settings listings call the world
     * @param global the layer the world's settings follow
     * @param io the writer every world of the host shares; not closed by the runtime
     */
    public static WorldRuntime open(HostWorld world, String name, SettingsLayer global, StoreIo io) throws IOException {
        Path directory = world.saveDirectory();
        Path typhon = directory == null ? null : directory.resolve("typhon");
        WorldStore store = typhon == null ? null : WorldStore.open(typhon, io);
        SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.WORLD, name, global, LavaLevelObserver.profile(world));
        if (store != null) {
            try {
                settings.load(store.world().settings());
            } catch (IllegalArgumentException e) {
                io.setAside(typhon.resolve("world.json"), e.getMessage());
                store = WorldStore.open(typhon, io);
            }
            if (store.world().lavaLevelY() != WorldProfile.UNKNOWN)
                settings.profile(settings.profile().withLavaLevel(store.world().lavaLevelY()));
        }
        WorldRuntime runtime = new WorldRuntime(world, settings, store, io);
        if (store != null) {
            VolcanoFiles files = store.volcanoes();
            for (String volcano : files.names()) {
                VolcanoRecord record = files.read(volcano);
                if (record == null) continue; // set aside by the store
                try {
                    runtime.volcanoes.put(record.name, new WorldVolcano(runtime, record, true));
                } catch (IOException e) {
                    files.setAside(volcano, e.getMessage());
                }
            }
        }
        return runtime;
    }

    public WorldProfile profile() {
        return settings.profile();
    }

    /**
     * Looks for the world's lava level around a position unless it is known already; the derived
     * underground scale uses the world's bottom until one observation succeeds. Hosts call it around
     * the spawn when the world opens; {@link #create} calls it around the vent.
     *
     * <p>One look reads at most {@link LavaLevelObserver#MAX_READS} blocks. A place where loaded
     * chunks were looked at and showed no lava level is remembered until the world is opened again,
     * and not looked at twice: a world without bottom lava costs one look per place, not one per volcano.
     *
     * @return whether the level is known now
     */
    public boolean observeLavaLevel(int x, int z) {
        if (profile().lavaLevelObserved()) return true;
        int level = store == null ? WorldProfile.UNKNOWN : store.world().lavaLevelY();
        if (level == WorldProfile.UNKNOWN) {
            long place = Keys.column(x >> Keys.REGION_SHIFT, z >> Keys.REGION_SHIFT);
            if (noLavaLevel.contains(place)) return false;
            LavaLevelObserver.Observation seen = LavaLevelObserver.look(world, x, z);
            if (seen.levelY() == HostWorld.UNKNOWN) {
                if (seen.nothingThere()) noLavaLevel.add(place);
                return false;
            }
            level = seen.levelY();
            if (store != null) store.world().lavaLevelY(level);
        }
        settings.profile(profile().withLavaLevel(level));
        return true;
    }

    // ---- volcanoes ----

    public Collection<WorldVolcano> volcanoes() {
        return Collections.unmodifiableCollection(volcanoes.values());
    }

    /** The volcano of that name (as written), or null. */
    public WorldVolcano volcano(String name) {
        return volcanoes.get(name);
    }

    /** The volcano whose name differs from {@code name} at most in case, or null: two such names are one folder on Windows and macOS. */
    public WorldVolcano volcanoIgnoringCase(String name) {
        for (WorldVolcano volcano : volcanoes.values()) if (volcano.record.name.equalsIgnoreCase(name)) return volcano;
        return null;
    }

    /**
     * Creates a volcano with its vent at x, y, z. Its geometry (the pinned settings) is what the
     * world's settings say now, and stays that.
     *
     * @throws IllegalArgumentException if the name cannot be a volcano's, or is taken in this world
     * @throws UnresolvedSettingException if a scale needs an explicit value in this world first
     */
    public WorldVolcano create(String name, int x, int y, int z) {
        String problem = VolcanoFiles.checkName(name);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (volcanoIgnoringCase(name) != null)
            throw new IllegalArgumentException("a volcano named \"" + volcanoIgnoringCase(name).record.name + "\" exists in this world");
        observeLavaLevel(x, z);
        WorldVolcano volcano = new WorldVolcano(this, VolcanoRecord.create(name, x, y, z));
        volcanoes.put(name, volcano);
        return volcano;
    }

    /**
     * Deletes a volcano and its folder (with what the host keeps in it). Freeze its lava first
     * ({@link LavaField#freezeAll}): lava it still holds is let go as it stands, and is vanilla lava
     * from then on. What froze on the ground stays the world's.
     */
    public void delete(WorldVolcano volcano) {
        if (volcanoes.remove(volcano.record.name) != volcano) return;
        volcano.deleted = true;
        for (LavaField field : volcano.lavaFields()) lava.remove(field);
        volcano.settings.detach();
        if (store != null) store.volcanoes().delete(volcano.record.name);
    }

    /**
     * Renames a volcano and moves its folder. Region data names it by uid and is not touched.
     *
     * @throws IllegalArgumentException if the name cannot be a volcano's, or is taken in this world
     */
    public void rename(WorldVolcano volcano, String name) {
        String old = volcano.record.name;
        if (old.equals(name)) return;
        String problem = VolcanoFiles.checkName(name);
        if (problem != null) throw new IllegalArgumentException(problem);
        WorldVolcano other = volcanoIgnoringCase(name);
        if (other != null && other != volcano)
            throw new IllegalArgumentException("a volcano named \"" + other.record.name + "\" exists in this world");
        if (store != null) {
            if (old.equalsIgnoreCase(name)) {
                // only the case changes: on a case-insensitive file system the target "exists", so go through a third name
                String between = old + ".renaming";
                store.volcanoes().rename(old, between);
                store.volcanoes().rename(between, name);
            } else {
                store.volcanoes().rename(old, name);
            }
        }
        volcanoes.remove(old);
        volcano.record.name = name;
        volcano.settings.rename(name);
        volcanoes.put(name, volcano);
        save(); // the folder has moved already: its file must not go on naming the old one
    }

    // ---- what the host reports ----

    /** One or more server ticks passed: the world's lava clock runs at the world's {@code scale.time}. */
    public void tick(long ticks) {
        lava.advance(world, Clock.seconds(settings, ticks));
    }

    /** A block changed by anything but the core's own writes. */
    public void blockChanged(int x, int y, int z) {
        reads.blockChanged(x, y, z);
    }

    /** A column of sections loaded (hosts with column chunks): every section of the vertical range. */
    public void chunkLoaded(int cx, int cz) {
        reads.chunkLoaded(cx, cz);
        int min = world.minY(), max = world.maxY();
        // a host without a vertical range reports sections: sectionLoaded
        if (store != null && min != HostWorld.UNKNOWN && max != HostWorld.UNKNOWN)
            store.columnLoaded(cx, cz, min >> Keys.SECTION_SHIFT, (max - 1) >> Keys.SECTION_SHIFT, world);
        lava.columnLoaded(cx, cz);
    }

    /**
     * One 16³ section loaded (hosts with cubic chunks). Only what that section can change is looked
     * at again: the stored data of that section, and the cached columns whose surface is in it or unknown.
     */
    public void sectionLoaded(int sx, int sy, int sz) {
        reads.sectionLoaded(sx, sy, sz);
        if (store != null) store.sectionLoaded(Keys.section(sx, sy, sz), world);
        lava.columnLoaded(sx, sz);
    }

    public void chunkUnloaded(int cx, int cz) {
        reads.chunkUnloaded(cx, cz);
    }

    /** One 16³ section unloaded (hosts with cubic chunks): the cached columns whose surface was in it are forgotten. */
    public void sectionUnloaded(int sx, int sy, int sz) {
        reads.sectionUnloaded(sx, sy, sz);
    }

    // ---- saving ----

    /**
     * The save hook: call whenever the host saves this world. Writes what changed since the last
     * save (regions, volcanoes, world.json) and nothing else.
     *
     * @return what was written, or null for a world without a save directory
     */
    public SaveReport save() {
        if (store == null || closed) return null;
        lava.beforeSave();
        store.world().settings(settings.overrides());
        // a volcano.json that could not be written is written again, whether the volcano changed since or not
        for (String name : store.volcanoes().takeFailed()) {
            WorldVolcano volcano = volcanoes.get(name);
            if (volcano != null) volcano.unsaved();
        }
        for (WorldVolcano volcano : volcanoes.values()) if (volcano.sync()) store.volcanoes().write(volcano.record);
        SaveReport report = store.save();
        if (report.failures() > 0)
            io.log(Level.ERROR, "Typhon could not write " + report.failures() + " file(s) of world \"" + settings.name()
                    + "\"; the files of the save before are still there");
        store.unloadIdle(IDLE_NANOS);
        return report;
    }

    /** Saves, waits until everything is on disk, and takes the world's layers out of the settings tree. */
    @Override
    public void close() {
        if (closed) return;
        save();
        closed = true;
        if (store != null) store.close();
        for (WorldVolcano volcano : new ArrayList<>(volcanoes.values())) volcano.settings.detach();
        settings.detach();
    }

    public boolean closed() {
        return closed;
    }
}
