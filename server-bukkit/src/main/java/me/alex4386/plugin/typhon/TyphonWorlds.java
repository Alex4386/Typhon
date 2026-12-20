package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.atmos.AtmosphereInput;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * The core's runtime of each loaded world ({@link WorldRuntime}: settings, cached reads, store, lava,
 * volcanoes), and the one listener that tells them what happens in their worlds.
 *
 * <ul>
 * <li>A runtime is opened when its world loads and closed when it unloads; its volcanoes are read from
 * the world's own {@code typhon} folder and join {@link TyphonPlugin#listVolcanoes}.
 * <li>It is saved when the server saves the world ({@link WorldSaveEvent}), never on a timer.
 * <li>Block and chunk events reach its cached reads; vanilla is kept off lava the fields hold.
 * </ul>
 *
 * A runtime is used by one thread at a time: everything that touches one synchronizes on it (vents of
 * a world may be stepped by different region threads on Folia; events, commands and the web come from others).
 * Block changes do not wait for that lock on Folia: they are noted in a queue that whoever next
 * steps or ticks the world empties first, so a region thread firing block events is not held up by
 * another region's tick. The listeners that keep vanilla off Typhon's lava ({@link #holds}: fluid flow,
 * block form, fire, buckets) read the runtime's published view and take no lock at all.
 */
public final class TyphonWorlds implements Listener {
    /** The settings every world inherits: the {@code settings:} section of config.yml. */
    public static SettingsLayer SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    /** Name of the folder in a volcano's folder that holds what only the plugin understands. */
    public static final String HOST = "paper";

    private static final Map<UUID, WorldRuntime> worlds = new ConcurrentHashMap<>();
    /** Folia: block changes (x, y, z, palette.cells stamp when noted) not yet told to the world's cached reads. */
    private static final Map<UUID, java.util.concurrent.ConcurrentLinkedQueue<long[]>> changes = new ConcurrentHashMap<>();
    private static StoreIo io;
    private static TyphonWorlds listener;
    private static int taskId = -1;

    private TyphonWorlds() {}

    // ---- lifecycle ----

    /** Reads the global settings, opens every loaded world with its volcanoes, and starts listening. */
    public static synchronized void initialize() {
        io = StoreIo.threaded("Typhon store", TyphonHost.INSTANCE::log);
        SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        loadGlobalSettings();
        listener = new TyphonWorlds();
        Bukkit.getPluginManager().registerEvents(listener, TyphonPlugin.plugin);
        TyphonPlacedBlocks.initialize(); // before the worlds open: their engines read the marks
        for (World world : Bukkit.getWorlds()) open(world);
        taskId = TyphonScheduler.registerGlobalTask(TyphonWorlds::tick, 1L);
        TyphonEffects.initialize();
    }

    /** Saves and closes every world; the plugin is disabled. Volcanoes must be shut down before. */
    public static synchronized void shutdown() {
        if (taskId != -1) TyphonScheduler.unregisterTask(taskId);
        taskId = -1;
        TyphonEffects.shutdown();
        TyphonPlacedBlocks.shutdown();
        TyphonTerrain.forget(null);
        if (listener != null) HandlerList.unregisterAll(listener);
        listener = null;
        for (UUID id : new ArrayList<>(worlds.keySet())) {
            WorldRuntime runtime = worlds.remove(id);
            synchronized (runtime) {
                // a volcano whose files cannot be handed over does not keep the world's store from being written
                try {
                    saveVolcanoes(runtime);
                } catch (RuntimeException e) {
                    TyphonHost.INSTANCE.log(System.Logger.Level.ERROR, "Typhon could not save the volcanoes of a world: " + e);
                }
                try {
                    runtime.close();
                } catch (RuntimeException e) {
                    TyphonHost.INSTANCE.log(System.Logger.Level.ERROR, "Typhon could not close the store of a world: " + e);
                }
            }
        }
        if (io != null) io.close();
        io = null;
    }

    /** The runtime of a world if it is open, else null. Opens nothing: for listeners. */
    public static WorldRuntime opened(World world) {
        return worlds.get(world.getUID());
    }

    /** The runtime of a loaded world. */
    public static WorldRuntime of(World world) {
        WorldRuntime runtime = worlds.get(world.getUID());
        return runtime != null ? runtime : open(world);
    }

    private static synchronized WorldRuntime open(World world) {
        WorldRuntime runtime = worlds.get(world.getUID());
        if (runtime != null) return runtime;
        try {
            runtime = WorldRuntime.open(TyphonHost.world(world, new Router(world)), world.getName(), SETTINGS, io);
        } catch (IOException e) {
            throw new IllegalStateException("Typhon cannot read its files of world " + world.getName(), e);
        }
        runtime.feed.extras(TyphonVisualChannel::extras);
        TyphonDisplays.attach(world, runtime);
        atmosphere(world, runtime);
        worlds.put(world.getUID(), runtime);
        // the players' blocks of the chunks already loaded (Folia: each region's chunks tell theirs as they load)
        if (!TyphonMultithreading.isPaperMultithread) for (org.bukkit.Chunk chunk : world.getLoadedChunks()) TyphonPlacedBlocks.roofs(chunk);
        Location spawn = world.getSpawnLocation();
        synchronized (runtime) {
            runtime.observeLavaLevel(spawn.getBlockX(), spawn.getBlockZ());
            for (WorldVolcano core : runtime.volcanoes()) load(core, world);
        }
        return runtime;
    }

    /**
     * What the plugin adds to the blocks the core writes in a world: the bookkeeping of the nearest
     * vent (map, chunk tickets, summit). The blocks are the core's palette; the v0 rock picks of a
     * vent's composition no longer replace them (docs/v1/block-palette.md). Called on the thread that
     * writes, which owns the chunk.
     */
    private record Router(World world) implements TyphonHost.Writes {
        @Override
        public void written(Block block, me.alex4386.typhon.core.platform.BlockKind kind) {
            switch (kind) {
                case LAVA, MOLTEN_CRUST, BASALT, ANDESITE, DACITE, RHYOLITE, OBSIDIAN, SCORIA, RED_SCORIA, PILLOW, HYALOCLASTITE,
                        AMETHYST, QUARTZ, CRYING_OBSIDIAN, QUARTZ_ORE -> {
                    // underground it is the magma's block, not a flow's: nothing of a vent's to keep
                    if (block.getY() < block.getWorld().getHighestBlockYAt(block.getX(), block.getZ()) - 8) return;
                    VolcanoVent vent = nearestVent(block);
                    if (vent != null) vent.lavaFlow.written(block, kind);
                }
                default -> {}
            }
        }
    }

    /** The volcano of the block's world whose main vent is nearest, or null. No lock. */
    public static Volcano nearestVolcano(Block block) {
        Volcano nearest = null;
        double best = Double.MAX_VALUE;
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (volcano.location.getWorld() != block.getWorld()) continue;
            double dx = volcano.location.getX() - block.getX(), dz = volcano.location.getZ() - block.getZ(), d = dx * dx + dz * dz;
            if (d < best) {
                best = d;
                nearest = volcano;
            }
        }
        return nearest;
    }

    /** The nearest vent of the nearest volcano of the block's world, or null. No lock. */
    public static VolcanoVent nearestVent(Block block) {
        Volcano volcano = nearestVolcano(block);
        return volcano == null ? null : volcano.manager.getNearestVent(block);
    }

    /** Attaches the plugin's engines to a volcano read from a world's folder. */
    private static void load(WorldVolcano core, World world) {
        // names are one namespace for the whole server: the commands name a volcano without its world
        Volcano other = find(core.name());
        if (other != null) {
            TyphonPlugin.logger.error(VolcanoLogClass.INIT, "Volcano " + core.name() + " of world " + world.getName()
                    + " is not loaded: world " + other.location.getWorld().getName() + " has a volcano of that name ("
                    + other.name + "). Its files are left alone.");
            return;
        }
        try {
            Volcano volcano = new Volcano(core, world);
            TyphonPlugin.listVolcanoes.put(volcano.name, volcano);
            if (TyphonBlueMapUtils.getBlueMapAvailable()) TyphonBlueMapUtils.addVolcanoOnMap(volcano);
        } catch (Exception e) {
            // not set aside: volcano.json is good, and the other host can still run this volcano
            TyphonPlugin.logger.error(VolcanoLogClass.INIT, "Volcano " + core.name() + " of world " + world.getName()
                    + " is not loaded: its " + HOST + " folder cannot be read (" + e + ")");
            TyphonPlugin.plugin.getLogger().log(Level.SEVERE, "Loading volcano " + core.name(), e);
        }
    }

    /** The volcano whose name differs from {@code name} at most in case (one folder on Windows and macOS), or null. */
    public static Volcano find(String name) {
        Volcano exact = TyphonPlugin.listVolcanoes.get(name);
        if (exact != null) return exact;
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) if (volcano.name.equalsIgnoreCase(name)) return volcano;
        return null;
    }

    private static List<Volcano> volcanoesOf(WorldRuntime runtime) {
        List<Volcano> list = new ArrayList<>();
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) if (volcano.core.world == runtime) list.add(volcano);
        return list;
    }

    /** The plugin's own files of every volcano of a world: queued in the same store as the core's, by the same save. */
    private static void saveVolcanoes(WorldRuntime runtime) {
        for (Volcano volcano : volcanoesOf(runtime)) volcano.write();
    }

    /** The writer every world's store shares; the plugin's own files of a volcano go through it too. */
    public static StoreIo io() {
        StoreIo shared = io;
        return shared != null ? shared : INLINE;
    }

    /** Before the worlds are opened and after they are closed nothing is queued: a write happens where it is asked. */
    private static final StoreIo INLINE = StoreIo.inline(TyphonHost.INSTANCE::log);

    /** Folia: what the region owning the place of a look for the lava level gives it each tick (ns). */
    private static final long LAVA_LEVEL_NANOS = 200_000;

    /** Folia: chunks of each world with a region task on its way to serve them. At most one per chunk. */
    private static final Map<UUID, java.util.Set<Long>> serving = new ConcurrentHashMap<>();

    /**
     * Each world's clock runs at its time scale, and its subsurface engines step inside its slice of
     * {@code budget.tickMillis}. The step touches no chunk, so on Folia it runs here on the global
     * thread; what the engines asked of the world is then served by the region that owns each chunk.
     * Everywhere else this thread owns every chunk and serves them at once.
     */
    private static void tick() {
        long started = System.nanoTime();
        try {
            tickWorlds();
        } finally {
            // the host's own queued work takes what the worlds left of the same budget
            TyphonWork.tick((long) (SETTINGS.get(Settings.BUDGET_TICK_MILLIS) * 1e6), System.nanoTime() - started);
        }
    }

    private static void tickWorlds() {
        tickCount++;
        int n = 0;
        UUID[] ids = new UUID[worlds.size()];
        WorldRuntime[] runtimes = new WorldRuntime[ids.length];
        for (Map.Entry<UUID, WorldRuntime> entry : worlds.entrySet()) {
            if (n == ids.length) break; // a world opened meanwhile takes its first tick next time
            ids[n] = entry.getKey();
            runtimes[n++] = entry.getValue();
        }
        if (n < ids.length) {
            ids = java.util.Arrays.copyOf(ids, n);
            runtimes = java.util.Arrays.copyOf(runtimes, n);
        }
        long[] slices = WorldRuntime.slices(runtimes, (long) (SETTINGS.get(Settings.BUDGET_TICK_MILLIS) * 1e6));
        for (int i = 0; i < n; i++) {
            WorldRuntime runtime = runtimes[i];
            UUID id = ids[i];
            World world = Bukkit.getWorld(id);
            long[] steam = null;
            int effects;
            Gate gate = gate(runtime);
            if (TyphonMultithreading.isPaperMultithread && !gate.enter()) {
                // a region serves this world now: it is not waited for; the world's clock takes this tick with its next
                gate.missed++;
                continue;
            }
            try {
            synchronized (runtime) {
                applyChanges(id, runtime);
                if (world != null && (tickCount & 15) == 0) viewers(world, runtime);
                int ticks = 1 + gate.missed;
                gate.missed = 0;
                runtime.tick(ticks, slices[i]);
                if (!TyphonMultithreading.isPaperMultithread) runtime.serveAll();
                if (!runtime.express.steam.isEmpty()) {
                    steam = runtime.express.steam.toLongArray();
                    runtime.express.steam.clear();
                }
                effects = drainEffects(runtime);
                if (world != null) TyphonBombHits.drain(world, runtime);
                if (world != null) TyphonBlasts.drain(world, runtime);
                if (world != null) TyphonEffects.drainIgnitions(world, runtime);
                runtime.drainProductEvents(TyphonWorlds::logProductEvent);
                if (!TyphonMultithreading.isPaperMultithread || world == null) {
                    if (world != null && steam != null) steam(world, steam);
                    if (world != null) showEffects(world, effects);
                    continue;
                }
                if (steam != null) steam(world, steam);
                showEffects(world, effects);
                java.util.Set<Long> flying = serving.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());
                runtime.pendingChunks(key -> {
                    if (!flying.add(key)) return;
                    int cx = me.alex4386.typhon.core.platform.Keys.columnX(key), cz = me.alex4386.typhon.core.platform.Keys.columnZ(key);
                    Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, cx, cz, task -> serve(world, runtime, cx, cz, key, flying));
                });
                // the look for the lava level reads blocks around its place: the region that owns that place steps it
                int[] lavaAt = runtime.lavaLevelPlace();
                if (lavaAt != null) {
                    int cx = lavaAt[0] >> 4, cz = lavaAt[1] >> 4;
                    long key = me.alex4386.typhon.core.platform.Keys.column(cx, cz);
                    if (flying.add(key))
                        Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, cx, cz, task -> serve(world, runtime, cx, cz, key, flying));
                }
            }
            } finally {
                if (TyphonMultithreading.isPaperMultithread) gate.leave();
            }
        }
    }

    /**
     * Folia: a region serves one chunk of a world. It never waits for the world's tick or another
     * region's serve: while either runs, the serve goes again in the region's next tick.
     */
    private static void serve(World world, WorldRuntime runtime, int cx, int cz, long key, java.util.Set<Long> flying) {
        if (runtime.closed()) {
            flying.remove(key);
            return;
        }
        Gate gate = gate(runtime);
        if (!gate.enter()) {
            Bukkit.getRegionScheduler().runDelayed(TyphonPlugin.plugin, world, cx, cz, task -> serve(world, runtime, cx, cz, key, flying), 1L);
            return;
        }
        try {
            synchronized (runtime) {
                drainChunkEvents(runtime, key);
                if (!runtime.closed()) {
                    runtime.serve(cx, cz);
                    int[] lavaAt = runtime.lavaLevelPlace();
                    if (lavaAt != null && lavaAt[0] >> 4 == cx && lavaAt[1] >> 4 == cz)
                        runtime.stepLavaLevel(new me.alex4386.typhon.core.job.StepBudget(LAVA_LEVEL_NANOS));
                }
            }
        } finally {
            gate.leave();
            flying.remove(key);
        }
    }

    /**
     * Folia: who is in a world's runtime on the hot paths (its tick, a region's serve, chunk loads),
     * taken without waiting; whoever does not get it comes back later instead of blocking its thread.
     * Other paths (commands, tools) still take the runtime's monitor, and those wait only for each other
     * and for the one holder of the gate.
     */
    private static final class Gate {
        private final java.util.concurrent.atomic.AtomicBoolean held = new java.util.concurrent.atomic.AtomicBoolean();
        /** Ticks of the world the global tick did not get the gate for: the next tick takes them. Global thread only. */
        int missed;
        /** Chunk loads and unloads not yet told, by chunk, in the order they came. */
        final Map<Long, java.util.concurrent.ConcurrentLinkedQueue<Boolean>> chunkEvents = new ConcurrentHashMap<>();

        boolean enter() {
            return held.compareAndSet(false, true);
        }

        void leave() {
            held.set(false);
        }
    }

    private static final Map<WorldRuntime, Gate> gates = new ConcurrentHashMap<>();

    private static Gate gate(WorldRuntime runtime) {
        return gates.computeIfAbsent(runtime, k -> new Gate());
    }

    /** Tells the runtime the loads and unloads of one chunk that are waiting, in order. The caller holds the gate. */
    private static void drainChunkEvents(WorldRuntime runtime, long key) {
        java.util.concurrent.ConcurrentLinkedQueue<Boolean> events = gate(runtime).chunkEvents.get(key);
        if (events == null) return;
        int cx = me.alex4386.typhon.core.platform.Keys.columnX(key), cz = me.alex4386.typhon.core.platform.Keys.columnZ(key);
        for (Boolean loaded = events.poll(); loaded != null; loaded = events.poll()) {
            if (runtime.closed()) continue;
            if (loaded) runtime.chunkLoaded(cx, cz);
            else runtime.chunkUnloaded(cx, cz);
        }
        gate(runtime).chunkEvents.remove(key, events);
    }

    /**
     * A chunk loaded or unloaded: told to the runtime now where nothing else is in it, else queued and
     * told by a task of the chunk's region (Folia), in the order they came.
     */
    private static void chunkEvent(World world, WorldRuntime runtime, int cx, int cz, boolean loaded) {
        if (!TyphonMultithreading.isPaperMultithread || Thread.holdsLock(runtime)) {
            synchronized (runtime) {
                if (loaded) runtime.chunkLoaded(cx, cz);
                else runtime.chunkUnloaded(cx, cz);
            }
            return;
        }
        long key = me.alex4386.typhon.core.platform.Keys.column(cx, cz);
        Gate gate = gate(runtime);
        gate.chunkEvents.computeIfAbsent(key, k -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(loaded);
        tellChunk(world, runtime, cx, cz, key);
    }

    private static void tellChunk(World world, WorldRuntime runtime, int cx, int cz, long key) {
        Gate gate = gate(runtime);
        if (!gate.chunkEvents.containsKey(key)) return;
        if (!gate.enter()) {
            Bukkit.getRegionScheduler().runDelayed(TyphonPlugin.plugin, world, cx, cz, task -> tellChunk(world, runtime, cx, cz, key), 1L);
            return;
        }
        try {
            synchronized (runtime) {
                drainChunkEvents(runtime, key);
            }
        } finally {
            gate.leave();
        }
    }

    private static long tickCount;
    private static int[] viewerX = new int[8], viewerY = new int[8], viewerZ = new int[8];

    // the geothermal effects of one world's tick, drained under its lock and shown after it
    private static me.alex4386.typhon.core.geo.WorldEffect[] effectKind = new me.alex4386.typhon.core.geo.WorldEffect[64];
    private static int[] effectX = new int[64], effectY = new int[64], effectZ = new int[64];
    private static float[] effectIntensity = new float[64];

    /** A products event of a world (products P26f, P22e): a lahar, a flood from under the ice or a flank failing, logged. */
    private static void logProductEvent(Object e) {
        if (e instanceof me.alex4386.typhon.core.products.lahar.Lahars.Started l)
            TyphonPlugin.plugin.getLogger().info(String.format("Lahar near %d %d: a %s of %.3g m³ (%.3g m³ taken from the bed), %.0f m runout, "
                    + "%.0f m drop, over %.2f km², peak outflow %.3g m³/s", l.x(), l.z(),
                    me.alex4386.typhon.core.products.lahar.LaharLayer.FlowClass.label(l.flowClass()), l.volumeM3(), l.erodedM3(), l.runoutM(), l.dropM(),
                    l.areaM2() / 1e6, l.peakOutflowM3PerS()));
        else if (e instanceof me.alex4386.typhon.core.products.lahar.Jokulhlaups.Flood f)
            TyphonPlugin.plugin.getLogger().info(String.format("Glacial flood: the ice over the vault at %d %d floated with %.3g m³ of water under it; "
                    + "it comes out near %d %d", f.x(), f.z(), f.lakeM3(), f.marginX(), f.marginZ()));
        else if (e instanceof me.alex4386.typhon.core.products.flank.FlankFailure f)
            TyphonPlugin.plugin.getLogger().info(String.format("Flank failing: the %s near %d %d, factor of safety %.2f, %.3g m³ above the surface "
                    + "(%d columns, slip toward %.0f deg from east)", f.flank(), f.blockX(), f.blockZ(), f.factorOfSafety(), f.volumeM3(), f.columns(),
                    Math.toDegrees(f.slipDirection())));
    }

    private static int drainEffects(WorldRuntime runtime) {
        int[] n = {0};
        runtime.drainEffects((kind, x, y, z, intensity) -> {
            int i = n[0]++;
            if (i == effectX.length) {
                effectKind = java.util.Arrays.copyOf(effectKind, i * 2);
                effectX = java.util.Arrays.copyOf(effectX, i * 2);
                effectY = java.util.Arrays.copyOf(effectY, i * 2);
                effectZ = java.util.Arrays.copyOf(effectZ, i * 2);
                effectIntensity = java.util.Arrays.copyOf(effectIntensity, i * 2);
            }
            effectKind[i] = kind;
            effectX[i] = x;
            effectY[i] = y;
            effectZ[i] = z;
            effectIntensity[i] = intensity;
        });
        return n[0];
    }

    /** Particles, sounds and copper weathering the features made near players: by the thread that owns each place. */
    private static void showEffects(World world, int n) {
        for (int i = 0; i < n; i++) {
            me.alex4386.typhon.core.geo.WorldEffect kind = effectKind[i];
            int x = effectX[i], y = effectY[i], z = effectZ[i];
            float intensity = effectIntensity[i];
            if (!TyphonMultithreading.isPaperMultithread) {
                if (world.isChunkLoaded(x >> 4, z >> 4)) TyphonEffects.show(world, kind, x, y, z, intensity);
            } else {
                // the region's thread may own an unloaded chunk too: nothing is loaded for an effect (a strike reads heightmaps)
                Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, x >> 4, z >> 4, task -> {
                    if (world.isChunkLoaded(x >> 4, z >> 4)) TyphonEffects.show(world, kind, x, y, z, intensity);
                });
            }
        }
    }

    private static UUID[] playerIds = new UUID[0];
    private static double[] playerX = new double[0], playerY = new double[0], playerZ = new double[0];
    private static boolean[] sheltered = new boolean[0], eligible = new boolean[0];

    /**
     * Where the world's players are: block expression writes what is nearest to one first, and bombs aim at those in the open.
     * Also whether the punishing layer may lean toward each (products P27a).
     */
    private static void viewers(World world, WorldRuntime runtime) {
        List<org.bukkit.entity.Player> players = world.getPlayers();
        int n = 0;
        if (viewerX.length < players.size()) {
            viewerX = new int[players.size() * 2];
            viewerY = new int[viewerX.length];
            viewerZ = new int[viewerX.length];
        }
        if (playerIds.length < viewerX.length) {
            playerIds = new UUID[viewerX.length];
            playerX = new double[viewerX.length];
            playerY = new double[viewerX.length];
            playerZ = new double[viewerX.length];
            sheltered = new boolean[viewerX.length];
            eligible = new boolean[viewerX.length];
        }
        double graceS = runtime.settings.get(me.alex4386.typhon.core.settings.Settings.PUNISHING_RESPAWN_GRACE);
        long now = System.nanoTime();
        for (org.bukkit.entity.Player player : players) {
            if (n == viewerX.length) break;
            Location at = player.getLocation();
            viewerX[n] = at.getBlockX();
            viewerY[n] = at.getBlockY();
            viewerZ[n] = at.getBlockZ();
            playerIds[n] = player.getUniqueId();
            playerX[n] = at.getX();
            playerY[n] = at.getY();
            playerZ[n] = at.getZ();
            // something solid over the head: the roof takes the bombs (Folia: as the player's thread last saw it)
            sheltered[n] = TyphonMultithreading.isPaperMultithread ? TyphonBombHits.SHELTERED.getOrDefault(player.getUniqueId(), true)
                    : TyphonBombHits.sheltered(player);
            boolean able = TyphonMultithreading.isPaperMultithread ? TyphonBombHits.ABLE.getOrDefault(player.getUniqueId(), false)
                    : TyphonBombHits.able(player);
            eligible[n] = TyphonBombHits.eligible(player.getUniqueId(), able, graceS, now);
            n++;
        }
        runtime.viewers(n, viewerX, viewerY, viewerZ);
        runtime.bombTargets.players(n, playerIds, playerX, playerY, playerZ, sheltered, eligible);
    }

    /** Water that magma boiled off: a puff of steam where each block was, by the thread that owns the place. */
    private static void steam(World world, long[] blocks) {
        for (long block : blocks) {
            Location at = new Location(world, me.alex4386.typhon.core.plumbing.CavityFlow.x(block) + 0.5,
                    me.alex4386.typhon.core.plumbing.CavityFlow.y(block), me.alex4386.typhon.core.plumbing.CavityFlow.z(block) + 0.5);
            if (!TyphonMultithreading.isPaperMultithread) TyphonUtils.createRisingSteam(at, 1, 5);
            else Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, at, task -> TyphonUtils.createRisingSteam(at, 1, 5));
        }
    }

    /**
     * Tells the world's cached reads the block changes noted since the last call. Call with the
     * runtime's lock held, before stepping anything that reads the terrain.
     */
    public static void applyChanges(World world, WorldRuntime runtime) {
        applyChanges(world.getUID(), runtime);
    }

    private static void applyChanges(UUID world, WorldRuntime runtime) {
        java.util.concurrent.ConcurrentLinkedQueue<long[]> queue = changes.get(world);
        if (queue == null) return;
        for (long[] at = queue.poll(); at != null; at = queue.poll()) runtime.blockChanged((int) at[0], (int) at[1], (int) at[2], at[3]);
    }

    // ---- global settings: config.yml, section "settings" ----

    private static void loadGlobalSettings() {
        ConfigurationSection section = TyphonPlugin.plugin.getConfig().getConfigurationSection("settings");
        if (section == null) return;
        Map<String, Double> overrides = new LinkedHashMap<>();
        // keys have dots, which the configuration reads as nested sections: take the leaves by their full path
        for (Map.Entry<String, Object> entry : section.getValues(true).entrySet()) {
            Object value = entry.getValue();
            if (value instanceof ConfigurationSection) continue;
            if (value instanceof Number number) overrides.put(entry.getKey(), number.doubleValue());
            else if (value instanceof Boolean on) overrides.put(entry.getKey(), on ? 1.0 : 0.0);
            else if (value instanceof String name && Settings.byKey(entry.getKey()) instanceof Setting choice
                    && choice.type == Setting.Type.CHOICE && choice.choiceIndex(name) >= 0)
                overrides.put(entry.getKey(), (double) choice.choiceIndex(name));
            else {
                TyphonHost.INSTANCE.log(System.Logger.Level.ERROR, "config.yml: settings." + entry.getKey()
                        + " is not a number; no global setting is applied");
                return;
            }
        }
        try {
            SETTINGS.load(overrides);
        } catch (IllegalArgumentException e) {
            TyphonHost.INSTANCE.log(System.Logger.Level.ERROR, "config.yml: " + e.getMessage()
                    + "; no global setting is applied. See the settings documentation for the keys.");
        }
    }

    /** Sets a global setting and writes it to config.yml ({@link Settings#INHERIT} removes it). */
    public static SetResult setGlobal(Setting setting, double value) {
        SetResult result = SETTINGS.set(setting, value);
        if (result.applied()) {
            TyphonPlugin.plugin.getConfig().set("settings", null);
            for (Map.Entry<String, Double> entry : SETTINGS.overrides().entrySet()) {
                Setting s = Settings.byKey(entry.getKey());
                // a choice by its name, as an admin writes it
                Object written = s != null && s.type == Setting.Type.CHOICE ? s.text(entry.getValue()) : entry.getValue();
                TyphonPlugin.plugin.getConfig().set("settings." + entry.getKey(), written);
            }
            TyphonPlugin.plugin.saveConfig();
        }
        return result;
    }

    // ---- atmosphere input ----

    /**
     * The atmosphere input of a world: from the {@link AtmosphereInput.Provider} another plugin
     * registered with Bukkit's services manager (the one of highest priority), or none.
     */
    private static void atmosphere(World world, WorldRuntime runtime) {
        org.bukkit.plugin.RegisteredServiceProvider<AtmosphereInput.Provider> registration =
                Bukkit.getServicesManager().getRegistration(AtmosphereInput.Provider.class);
        AtmosphereInput input = registration == null ? null : registration.getProvider().input(world.getName());
        synchronized (runtime) {
            runtime.atmosphere.input(input);
        }
    }

    /** A plugin registered or withdrew an atmosphere provider: every open world asks again. */
    private static void atmosphereChanged(org.bukkit.plugin.RegisteredServiceProvider<?> registration) {
        if (registration.getService() != AtmosphereInput.Provider.class) return;
        for (World world : Bukkit.getWorlds()) {
            WorldRuntime runtime = worlds.get(world.getUID());
            if (runtime != null) atmosphere(world, runtime);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceRegister(org.bukkit.event.server.ServiceRegisterEvent event) {
        atmosphereChanged(event.getProvider());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceUnregister(org.bukkit.event.server.ServiceUnregisterEvent event) {
        atmosphereChanged(event.getProvider());
    }

    // ---- worlds ----

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        open(event.getWorld());
    }

    /**
     * The server saves the world: so does Typhon, and at no other time. The save is taken in pieces
     * over the next ticks, within their budget; a world that goes away is saved at once when it closes.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldSave(WorldSaveEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        synchronized (runtime) {
            saveVolcanoes(runtime);
            runtime.saveInPieces();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        WorldRuntime runtime = worlds.remove(event.getWorld().getUID());
        changes.remove(event.getWorld().getUID());
        serving.remove(event.getWorld().getUID());
        TyphonHost.forget(event.getWorld());
        TyphonInspect.worldUnloaded(event.getWorld().getUID());
        TyphonTerrain.forget(event.getWorld().getUID());
        if (runtime == null) return;
        for (Volcano volcano : volcanoesOf(runtime)) {
            volcano.shutdown(false);
            volcano.write();
            TyphonPlugin.listVolcanoes.remove(volcano.name);
        }
        synchronized (runtime) {
            runtime.close();
        }
        gates.remove(runtime);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        TyphonInspect.stop(event.getPlayer());
        TyphonBombHits.SHELTERED.remove(event.getPlayer().getUniqueId());
        TyphonBombHits.ABLE.remove(event.getPlayer().getUniqueId());
        TyphonBombHits.RESPAWNED.remove(event.getPlayer().getUniqueId());
    }

    /** A respawn after a death starts the punishing layer's grace (products P27a). On the player's thread. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(org.bukkit.event.player.PlayerRespawnEvent event) {
        if (event.getRespawnReason() == org.bukkit.event.player.PlayerRespawnEvent.RespawnReason.DEATH)
            TyphonBombHits.RESPAWNED.put(event.getPlayer().getUniqueId(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        chunkEvent(event.getWorld(), runtime, event.getChunk().getX(), event.getChunk().getZ(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        chunkEvent(event.getWorld(), runtime, event.getChunk().getX(), event.getChunk().getZ(), false);
    }

    // ---- block changes: the cached reads of the world hear of every one Bukkit reports ----
    // Paper has no single block-change event, so this is a list; the plugin's own writes come in through
    // TyphonBlocks. What neither sees (/fill, /setblock, other plugins) is found by the staggered
    // re-read of LavaWorld.terrainRefreshTicks.

    /**
     * A block changed, by anything but the core's own writes: an event, or the plugin's own engines
     * (bombs, ash, cones and calderas, landslides), which set blocks through the API
     * where no event is fired.
     */
    public static void changed(Block block) {
        changed(block, true);
    }

    /**
     * {@link #changed(Block)}; {@code dropEntry} false keeps the block's {@code palette.cells} entry,
     * for a block that falls, whose entry {@link #onBlockFalls} moves itself.
     */
    private static void changed(Block block, boolean dropEntry) {
        UUID id = block.getWorld().getUID();
        WorldRuntime runtime = worlds.get(id);
        if (runtime == null) return;
        // a change noted now drops only an entry booked before it, not one core books before the queue is told
        long since = dropEntry ? me.alex4386.typhon.core.palette.PaletteCells.stamp() : Long.MIN_VALUE;
        if (TyphonMultithreading.isPaperMultithread && !Thread.holdsLock(runtime)) {
            // another region may be stepping its lava under the lock: noted, and told before the next step
            changes.computeIfAbsent(id, k -> new java.util.concurrent.ConcurrentLinkedQueue<>())
                    .add(new long[] {block.getX(), block.getY(), block.getZ(), since});
            return;
        }
        synchronized (runtime) {
            runtime.blockChanged(block.getX(), block.getY(), block.getZ(), since);
        }
    }

    private static void changed(List<Block> blocks) {
        for (Block block : blocks) changed(block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        changed(event.getBlock());
    }

    /** Snow, ice, concrete, and the stone that lava and water form. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFormed(BlockFormEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFlowed(BlockFromToEvent event) {
        changed(event.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        changed(event.getBlock());
        changed(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        changed(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        changed(event.getBlock().getRelative(event.getDirection()));
        for (Block block : event.getBlocks()) {
            changed(block);
            changed(block.getRelative(event.getDirection()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        changed(event.getBlock().getRelative(event.getDirection()));
        for (Block block : event.getBlocks()) {
            changed(block);
            changed(block.getRelative(event.getDirection()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        changed(event.getBlock(), !(event.getEntity() instanceof org.bukkit.entity.FallingBlock));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        changed(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent event) {
        for (BlockState state : event.getBlocks()) changed(state.getBlock());
    }

    // ---- vanilla kept off the lava the fields hold: one lookup per event, whatever the number of vents ----

    /**
     * Whether the block is lava Typhon put there and still moves itself: a flow's, a chamber's, a
     * dike's. The published view of the world's runtime: no lock, at most a tick old.
     */
    public static boolean holds(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        return runtime != null && runtime.view().holds(block.getX(), block.getY(), block.getZ());
    }

    /** Whether the block is held as magma under the ground (a body, a dike, a conduit, a cavity it flowed into), not as a flow's lava. */
    public static boolean holdsMagma(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        return runtime != null && runtime.view().holds(FieldView.HOLD_EXPRESS, block.getX(), block.getY(), block.getZ());
    }

    /** The field's lava does not run as a vanilla fluid, and water does not run into its place. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.LAVA && holds(block) || holds(event.getToBlock())) event.setCancelled(true);
    }

    /**
     * Nor does vanilla turn it into anything (cobblestone, stone or obsidian by water, basalt over
     * soul soil by blue ice): the field turns its own lava to rock. As the Fabric mod does.
     */
    @EventHandler(ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        if (holds(event.getBlock()) || placedHere(event.getBlock())) event.setCancelled(true);
    }

    // ---- palette.cells: what Typhon placed keeps what it is ----

    /**
     * Whether the block is one Typhon placed and the store {@code palette.cells} still has: the same
     * place and the same id. Its ash then stays powder in water instead of setting to concrete (owner
     * decision 7). The published view: no lock, at most a tick old, O(1) for the form events that
     * fire on every neighbour update next to water.
     */
    public static boolean placedHere(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        if (runtime == null) return false;
        int expected = runtime.cells.expectedId(block.getX(), block.getY(), block.getZ());
        return expected >= 0 && expected == TyphonHost.paletteId(block.getType());
    }

    /** Where a falling block keeps the store entry of the block it was. */
    private static org.bukkit.NamespacedKey fallingEntry;

    private static org.bukkit.NamespacedKey fallingEntry() {
        if (fallingEntry == null) fallingEntry = new org.bukkit.NamespacedKey(TyphonPlugin.plugin, "palette_entry");
        return fallingEntry;
    }

    /**
     * A block of the store falls (ash): its entry goes with the falling block, and is booked where it
     * lands, before the block is set there, so the form check on landing finds it. A fall that never
     * lands (it breaks into an item, or the entity is removed) takes the entry with it. The landing is
     * not cancelled: the block would be lost.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFalls(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.FallingBlock falling)) return;
        WorldRuntime runtime = worlds.get(event.getBlock().getWorld().getUID());
        if (runtime == null) return;
        Block block = event.getBlock();
        int x = block.getX(), y = block.getY(), z = block.getZ();
        org.bukkit.persistence.PersistentDataContainer data = falling.getPersistentDataContainer();
        Material falls = falling.getBlockData().getMaterial();
        if (event.getTo() != falls) {
            // it starts to fall: the block becomes air or the fluid it held
            if (runtime.cells.expectedId(x, y, z) < 0) return;
            synchronized (runtime) {
                me.alex4386.typhon.core.palette.PaletteCells.Cell cell = runtime.cells.take(x, y, z);
                runtime.cells.publish();
                if (cell != null && cell.idNumber == TyphonHost.paletteId(block.getType()))
                    data.set(fallingEntry(), org.bukkit.persistence.PersistentDataType.STRING, cell.name());
            }
            return;
        }
        String name = data.get(fallingEntry(), org.bukkit.persistence.PersistentDataType.STRING);
        if (name == null) return;
        me.alex4386.typhon.core.palette.PaletteCells.Cell cell =
                me.alex4386.typhon.core.palette.PaletteCells.Cell.named(name, event.getBlockData().getMaterial().getKey().toString());
        if (cell == null) return;
        synchronized (runtime) {
            runtime.cells.book(x, y, z, cell.kind, cell.silica, cell.vanillaId);
            runtime.cells.publish();
        }
    }

    /** Held lava sets nothing on fire: what a flow burns it burns by contact, and a chamber does not light a cave. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (event.getCause() != BlockIgniteEvent.IgniteCause.LAVA) return;
        Block from = event.getIgnitingBlock();
        if (from != null ? holds(from) : heldNear(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBurnt(BlockBurnEvent event) {
        Block from = event.getIgnitingBlock();
        if (from != null && from.getType() == Material.LAVA && holds(from)) event.setCancelled(true);
    }

    /** Whether held lava is within the reach of vanilla's lava fire (one block around and two up from the lava). */
    private static boolean heldNear(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        if (runtime == null || runtime.view().heldSections() == 0) return false;
        for (int dy = -3; dy <= 0; dy++)
            for (int dz = -2; dz <= 2; dz++)
                for (int dx = -2; dx <= 2; dx++)
                    if (runtime.view().holds(block.getX() + dx, block.getY() + dy, block.getZ() + dz)) return true;
        return false;
    }

    /**
     * A bucket on held lava. Magma under the ground may be taken: the player has a bucket of lava and
     * the body really loses the block's volume and heat (the change is reported like any other).
     * A flow's lava only where its vent allows it.
     */
    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        // the fluid block itself (Paper passes it as both the clicked and the changed block)
        Block target = event.getBlock();
        if (target.getType() != Material.LAVA || !holds(target) || holdsMagma(target)) return;
        // shortcut: a bucket that is allowed takes the block but not the volume, which the field shows
        // again when the column next changes; give LavaField a way to remove volume if that is abused.
        VolcanoVent vent = nearestVent(target);
        if (vent != null && vent.lavaFlow.settings.allowPickUp) return;

        TyphonUtils.createRisingSteam(target.getLocation(), 1, 5);
        event.getPlayer().sendMessage(ChatColor.RED + "Volcano is erupting and you can't stop lava! Run!");
        event.setCancelled(true);
    }

    /**
     * Lava poured from a bucket into a vent or onto its lava becomes lava of the vent's field, where
     * the vent's settings say so, instead of a vanilla source.
     */
    @EventHandler(ignoreCancelled = true)
    public void onLavaPoured(org.bukkit.event.player.PlayerBucketEmptyEvent event) {
        if (event.getBucket() != Material.LAVA_BUCKET) return;
        Block target = event.getBlockClicked().getRelative(event.getBlockFace());
        VolcanoVent vent = nearestVent(target);
        if (vent == null || !vent.lavaFlow.settings.usePouredLava || !vent.lavaFlow.pour(target)) return;
        event.setCancelled(true);
        if (event.getPlayer().getGameMode() != org.bukkit.GameMode.CREATIVE) {
            event.getPlayer().getInventory().setItem(event.getHand(), new org.bukkit.inventory.ItemStack(Material.BUCKET));
        }
    }

    /** What a bucket took or poured is a block change like any other. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFilled(PlayerBucketFillEvent event) {
        changed(event.getBlockClicked().getRelative(event.getBlockFace()));
        changed(event.getBlockClicked());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmptied(org.bukkit.event.player.PlayerBucketEmptyEvent event) {
        changed(event.getBlockClicked().getRelative(event.getBlockFace()));
        changed(event.getBlockClicked());
    }
}
