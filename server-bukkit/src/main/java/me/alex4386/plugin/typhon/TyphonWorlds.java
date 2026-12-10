package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.lava.LavaField;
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
 * another region's lava step. shortcut: the fields of one world still share that one lock, and
 * {@link #holds} takes it; shard the lava per region if eruptions in several regions of one world matter.
 */
public final class TyphonWorlds implements Listener {
    /** The settings every world inherits: the {@code settings:} section of config.yml. */
    public static SettingsLayer SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    /** Name of the folder in a volcano's folder that holds what only the plugin understands. */
    public static final String HOST = "paper";

    private static final Map<UUID, WorldRuntime> worlds = new ConcurrentHashMap<>();
    /** Folia: block changes (x, y, z) not yet told to the world's cached reads. */
    private static final Map<UUID, java.util.concurrent.ConcurrentLinkedQueue<int[]>> changes = new ConcurrentHashMap<>();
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
        for (World world : Bukkit.getWorlds()) open(world);
        taskId = TyphonScheduler.registerGlobalTask(TyphonWorlds::tick, 1L);
    }

    /** Saves and closes every world; the plugin is disabled. Volcanoes must be shut down before. */
    public static synchronized void shutdown() {
        if (taskId != -1) TyphonScheduler.unregisterTask(taskId);
        taskId = -1;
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

    /** The runtime of a loaded world. */
    public static WorldRuntime of(World world) {
        WorldRuntime runtime = worlds.get(world.getUID());
        return runtime != null ? runtime : open(world);
    }

    private static synchronized WorldRuntime open(World world) {
        WorldRuntime runtime = worlds.get(world.getUID());
        if (runtime != null) return runtime;
        try {
            runtime = WorldRuntime.open(TyphonHost.world(world), world.getName(), SETTINGS, io);
        } catch (IOException e) {
            throw new IllegalStateException("Typhon cannot read its files of world " + world.getName(), e);
        }
        runtime.inspect.display(TyphonInspect::show);
        worlds.put(world.getUID(), runtime);
        Location spawn = world.getSpawnLocation();
        synchronized (runtime) {
            runtime.observeLavaLevel(spawn.getBlockX(), spawn.getBlockZ());
            for (WorldVolcano core : runtime.volcanoes()) load(core, world);
        }
        return runtime;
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

    /** Folia: chunks of each world with a region task on its way to serve them. At most one per chunk. */
    private static final Map<UUID, java.util.Set<Long>> serving = new ConcurrentHashMap<>();

    /**
     * Each world's clock runs at its time scale, and its subsurface engines step inside its slice of
     * {@code budget.tickMillis}. The step touches no chunk, so on Folia it runs here on the global
     * thread; what the engines asked of the world is then served by the region that owns each chunk.
     * Everywhere else this thread owns every chunk and serves them at once.
     */
    private static void tick() {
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
            synchronized (runtime) {
                applyChanges(id, runtime);
                runtime.tick(1, slices[i]);
                if (!TyphonMultithreading.isPaperMultithread) {
                    runtime.serveAll();
                    continue;
                }
                World world = Bukkit.getWorld(id);
                if (world == null) continue;
                java.util.Set<Long> flying = serving.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());
                runtime.service.pendingChunks(key -> {
                    if (!flying.add(key)) return;
                    int cx = me.alex4386.typhon.core.platform.Keys.columnX(key), cz = me.alex4386.typhon.core.platform.Keys.columnZ(key);
                    Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, cx, cz, task -> {
                        try {
                            synchronized (runtime) {
                                if (!runtime.closed()) runtime.serve(cx, cz);
                            }
                        } finally {
                            flying.remove(key);
                        }
                    });
                });
            }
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
        java.util.concurrent.ConcurrentLinkedQueue<int[]> queue = changes.get(world);
        if (queue == null) return;
        for (int[] at = queue.poll(); at != null; at = queue.poll()) runtime.blockChanged(at[0], at[1], at[2]);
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
            for (Map.Entry<String, Double> entry : SETTINGS.overrides().entrySet())
                TyphonPlugin.plugin.getConfig().set("settings." + entry.getKey(), entry.getValue());
            TyphonPlugin.plugin.saveConfig();
        }
        return result;
    }

    // ---- worlds ----

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        open(event.getWorld());
    }

    /** The server saves the world: so does Typhon, and at no other time. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldSave(WorldSaveEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        synchronized (runtime) {
            saveVolcanoes(runtime);
            runtime.save();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        WorldRuntime runtime = worlds.remove(event.getWorld().getUID());
        changes.remove(event.getWorld().getUID());
        serving.remove(event.getWorld().getUID());
        TyphonHost.forget(event.getWorld());
        if (runtime == null) return;
        for (Volcano volcano : volcanoesOf(runtime)) {
            volcano.shutdown(false);
            volcano.write();
            TyphonPlugin.listVolcanoes.remove(volcano.name);
        }
        synchronized (runtime) {
            runtime.close();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        TyphonInspect.stop(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        synchronized (runtime) {
            runtime.chunkLoaded(event.getChunk().getX(), event.getChunk().getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        WorldRuntime runtime = worlds.get(event.getWorld().getUID());
        if (runtime == null) return;
        synchronized (runtime) {
            runtime.chunkUnloaded(event.getChunk().getX(), event.getChunk().getZ());
        }
    }

    // ---- block changes: the cached reads of the world hear of every one Bukkit reports ----
    // Paper has no single block-change event, so this is a list; the plugin's own writes come in through
    // TyphonBlocks. What neither sees (/fill, /setblock, other plugins) is found by the staggered
    // re-read of LavaWorld.terrainRefreshTicks.

    /**
     * A block changed, by anything but the core's own writes: an event, or the plugin's own engines
     * (bombs, ash, cones and calderas, landslides, succession), which set blocks through the API
     * where no event is fired.
     */
    public static void changed(Block block) {
        UUID id = block.getWorld().getUID();
        WorldRuntime runtime = worlds.get(id);
        if (runtime == null) return;
        if (TyphonMultithreading.isPaperMultithread && !Thread.holdsLock(runtime)) {
            // another region may be stepping its lava under the lock: noted, and told before the next step
            changes.computeIfAbsent(id, k -> new java.util.concurrent.ConcurrentLinkedQueue<>())
                    .add(new int[] {block.getX(), block.getY(), block.getZ()});
            return;
        }
        synchronized (runtime) {
            runtime.blockChanged(block.getX(), block.getY(), block.getZ());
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
        changed(event.getBlock());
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

    /** Whether the block is lava a field of its world put there, molten or frozen and not yet written as rock. */
    public static boolean holds(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        if (runtime == null) return false;
        synchronized (runtime) {
            return runtime.lava.holds(block.getX(), block.getY(), block.getZ());
        }
    }

    /** The vent whose lava field holds the lava on this column, or null. */
    public static VolcanoVent ventAt(Block block) {
        WorldRuntime runtime = worlds.get(block.getWorld().getUID());
        if (runtime == null) return null;
        LavaField field;
        synchronized (runtime) {
            field = runtime.lava.fieldAt(block.getX(), block.getZ());
        }
        if (field == null) return null;
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (volcano.core.uid() != field.volcano || volcano.core.world != runtime) continue;
            return volcano.mainVent.lavaFlow.fieldId().equals(field.id) ? volcano.mainVent : volcano.subVents.get(field.id);
        }
        return null;
    }

    /** The field's lava does not run as a vanilla fluid, and water does not run into its place. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.LAVA && holds(block) || holds(event.getToBlock())) event.setCancelled(true);
    }

    /** Nor does water turn it to cobblestone or obsidian: the field quenches it itself. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        Material formed = event.getNewState().getType();
        if ((formed == Material.COBBLESTONE || formed == Material.STONE || formed == Material.OBSIDIAN)
                && holds(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        Block target = event.getBlockClicked().getRelative(event.getBlockFace());
        if (target.getType() != Material.LAVA || !holds(target)) return;
        // shortcut: a bucket that is allowed takes the block but not the volume, which the field shows
        // again when the column next changes; give LavaField a way to remove volume if that is abused.
        VolcanoVent vent = ventAt(target);
        if (vent != null && vent.lavaFlow.settings.allowPickUp) return;

        TyphonUtils.createRisingSteam(target.getLocation(), 1, 5);
        event.getPlayer().sendMessage(ChatColor.RED + "Volcano is erupting and you can't stop lava! Run!");
        event.setCancelled(true);
    }
}
