package me.alex4386.plugin.typhon.volcano.lavaflow;

import me.alex4386.plugin.typhon.TyphonBlockQueue;
import me.alex4386.plugin.typhon.TyphonBlueMapUtils;
import me.alex4386.plugin.typhon.TyphonHost;
import me.alex4386.plugin.typhon.TyphonLava;
import me.alex4386.plugin.typhon.TyphonMultithreading;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.TyphonScheduler;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoComposition;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.visual.VentVisual;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.json.simple.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The lava of one vent on Paper: a thin adapter around the core's {@link LavaField}. The vent's manual
 * settings and the magma system both end up as the same supply (m³/s of a magma at the vent's core
 * blocks); how far the lava goes, how thick it stands and when it stops are the field's physics.
 *
 * In the world a column of the field is whole blocks standing on its floor: LAVA source blocks while the
 * surface glows, MAGMA_BLOCK once it has crusted over or stands under water, and rock when it has
 * frozen. They are written without block physics, and vanilla flow out of them is cancelled, so the
 * lava only moves where the field moves it. The field is one of the world's lava ({@link TyphonLava}),
 * which is in memory only until the world store is wired in: what is molten is frozen when the vent shuts down.
 *
 * Also the block queue the other engines of the vent write through.
 */
public class VolcanoLavaFlow implements Listener, TyphonHost.Writes {
    // Typical effusion rates (m³/s, dense rock) for a manual eruption that sets no supply of its own.
    // The figures are quoted from memory of the papers named, as orders of magnitude; lavaflow:supply overrides them.
    /** Fountain-fed basalt: Mauna Loa 1984 averaged ~100 m³/s (Lipman & Banks 1987), Kīlauea 2018 fissure 8 about the same (Neal et al. 2019). */
    public static final double HAWAIIAN_M3_PER_S = 100;
    /** Effusive phases of Stromboli, 2002-03 and 2007: ~0.3-1 m³/s on average (Calvari et al. 2005; Marsella et al. 2009). */
    public static final double STROMBOLIAN_M3_PER_S = 1;
    /** Andesitic flows between explosions: Arenal 1968-, ~0.3-2 m³/s (Wadge 1983). */
    public static final double VULCANIAN_M3_PER_S = 1;
    /** Dome extrusion: Soufrière Hills 1995- at 2-8 m³/s (Sparks et al. 1998), Unzen 1991-95 up to ~5 (Nakada et al. 1999). */
    public static final double DOME_M3_PER_S = 3;
    /** Lava erupts carrying crystals, some tens of K below its liquidus: Kīlauea ~1150 °C against ~1200 °C. */
    public static final double ERUPTION_UNDERCOOLING_K = 50;

    /** Most columns the supply is spread over; a longer fissure is sampled evenly. */
    private static final int MAX_SOURCES = 32;
    private static final BlockFace[] CONTACT = {
        BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };
    private static final long RERENDER_INTERVAL_MS = 1000 * 60 * 5;

    public VolcanoVent vent;
    public VolcanoLavaFlowSettings settings = new VolcanoLavaFlowSettings();
    /** The material constants of the field; see {@link LavaConfig}. */
    public final LavaConfig config = new LavaConfig();
    public boolean registeredEvent = false;

    /** Lava the vent has supplied to its field, in blocks; bomb splashes are counted with the bombs. */
    public long lavaBlocksPlaced = 0;

    private final TyphonBlockQueue blockQueue = new TyphonBlockQueue();
    private int taskId = -1;
    private long ticks = 0;

    /**
     * Null until lava is supplied. Guarded by this object and, as everything of the world's lava, by
     * the {@link TyphonLava.Here#lava()} it belongs to (taken second): stepped on the vent's thread,
     * read by events, commands and the web.
     */
    private volatile LavaField field;
    private HostWorld world;
    private TyphonLava.Here here;
    private volatile LavaField.Stats stats;

    /** What the magma system supplies while it drives the eruption (m³/s, °C); negative while it does not. */
    private volatile double drivenM3PerS = -1, drivenTemperatureC;
    /** What the field's sources were last set to, or null while there are none. */
    private Supply supply;
    private long[] sourceColumns = {};
    private double suppliedM3 = 0;

    private record Supply(double m3PerS, double silicaWt, double temperatureC, Block first, int coreBlocks) {}

    /** Columns that lately showed molten lava, for the geothermal effects along a flow. */
    private final Block[] recent = new Block[256];
    private final Random random = new Random();
    private long written = 0, writtenAtLastRate = 0, lastChunk = Long.MIN_VALUE;
    private volatile long writtenPerSecond = 0;
    private int highestY = Integer.MIN_VALUE;
    private long previousRerender = 0;
    private final Set<Chunk> rerenderTargets = new HashSet<>();

    public VolcanoLavaFlow(VolcanoVent vent) {
        this.vent = vent;
        this.registerEvent();
    }

    public Volcano getVolcano() {
        return vent.getVolcano();
    }

    // --- the block queue of the vent's other engines ---

    public void queueBlockUpdate(Block block, Material material) {
        this.queueBlockUpdate(block, material, null);
    }

    public void queueBlockUpdate(Block block, Material material, Consumer<Block> callback) {
        blockQueue.add(block, material, callback);
    }

    public void queueImmediateBlockUpdate(Block block, Material material) {
        blockQueue.addImmediate(block, material);
    }

    /** Blocks decided but not in the world yet: the queue, and rock the field holds for columns that are closed. */
    public long unprocessedQueueBlocks() {
        LavaField.Stats s = stats;
        return blockQueue.unprocessedCount() + (s == null ? 0 : s.waitingBlocks() + s.waitingCells());
    }

    public long getProcessedBlocksPerSecond() {
        return (long) blockQueue.getProcessedPerSecond() + writtenPerSecond;
    }

    // --- supply ---

    /**
     * The magma system takes over the supply: {@code m3PerS} of lava at {@code temperatureC}, with the
     * vent's silicateLevel. Negative hands the supply back to the manual settings.
     */
    public void setSupply(double m3PerS, double temperatureC) {
        this.drivenTemperatureC = temperatureC;
        this.drivenM3PerS = m3PerS;
    }

    /** What the vent supplies now (m³/s): the magma system's output, else lavaflow:supply, else the style's typical rate. */
    public double getSupplyM3PerS() {
        if (!settings.flowing) return 0;
        if (drivenM3PerS >= 0) return drivenM3PerS;
        if (settings.supplyM3PerS > 0) return settings.supplyM3PerS;
        return switch (vent.erupt.getStyle()) {
            case HAWAIIAN -> HAWAIIAN_M3_PER_S;
            case STROMBOLIAN -> STROMBOLIAN_M3_PER_S;
            case VULCANIAN -> VULCANIAN_M3_PER_S;
            case PELEAN, LAVA_DOME -> DOME_M3_PER_S;
            case PLINIAN -> 0; // no effusive phase
        };
    }

    /** The lava the vent erupts: its silicateLevel, at the magma system's temperature or a typical one for that composition. */
    private Magma magma() {
        double silicaWt = settings.silicateLevel * 100;
        double temperatureC = drivenM3PerS >= 0 ? drivenTemperatureC
                : LavaRheology.liquidusC(silicaWt) - ERUPTION_UNDERCOOLING_K;
        return new Magma(silicaWt, temperatureC, 0, 0);
    }

    private GeoScale scale() {
        return getVolcano().autoStart.getScale();
    }

    /** The volcano's settings: {@code scale.time} and the lava display thickness are read from them live. */
    private SettingsLayer settingsLayer() {
        return getVolcano().autoStart.settings();
    }

    /** What the vents of this world share: its lava above all. */
    private TyphonLava.Here here() {
        if (here == null) here = TyphonLava.of(vent.location.getWorld());
        return here;
    }

    private HostWorld world() {
        if (world == null) world = TyphonHost.world(vent.location.getWorld(), this);
        return world;
    }

    private LavaField field() {
        if (field == null) {
            TyphonLava.Here here = here();
            synchronized (here.lava()) {
                field = here.lava().field(getVolcano().autoStart.uid(), vent.isMainVent() ? "main" : vent.name, config, scale(),
                        settingsLayer(), vent.location.getBlockX(), vent.location.getBlockZ());
            }
        }
        return field;
    }

    /** Points the field's sources at the vent's core blocks; returns the rate now supplied (m³/s). */
    private double applySupply() {
        double rate = getSupplyM3PerS();
        if (rate <= 0 && supply == null) return 0;

        Magma magma = magma();
        List<Block> core = vent.getCoreBlocks();
        Supply now = new Supply(rate, magma.silicaWt(), magma.temperatureC(), core.get(0), core.size());
        if (now.equals(supply)) return rate;

        LavaField field = field();
        synchronized (here().lava()) {
            setSources(field, rate, magma, core);
        }
        supply = rate > 0 ? now : null;
        return rate;
    }

    private void setSources(LavaField field, double rate, Magma magma, List<Block> core) {
        // the fissure may have grown or the supply ended: the old sources stop first
        for (long column : sourceColumns) field.source((int) (column >> 32), (int) column, 0, magma);
        Set<Long> columns = new LinkedHashSet<>();
        if (rate > 0) {
            int n = Math.min(core.size(), MAX_SOURCES);
            for (int i = 0; i < n; i++) {
                Block block = core.get((int) ((long) i * core.size() / n));
                columns.add((long) block.getX() << 32 | block.getZ() & 0xffffffffL);
            }
        }
        sourceColumns = columns.stream().mapToLong(Long::longValue).toArray();
        for (long column : sourceColumns) {
            field.source((int) (column >> 32), (int) column, rate / sourceColumns.length, magma);
        }
    }

    // --- stepping ---

    private void tick() {
        if (vent.isKillSwitchActive()) {
            vent.kill();
            return;
        }
        World w = vent.location.getWorld();
        int chunkX = vent.location.getBlockX() >> 4, chunkZ = vent.location.getBlockZ() >> 4;
        // With the vent's chunk unloaded the lava waits with it: no supply piles up, nothing is loaded for it.
        if (w == null || !w.isChunkLoaded(chunkX, chunkZ)) return;
        boolean second = ++ticks % 20 == 0;
        if (!TyphonMultithreading.isPaperMultithread || Bukkit.isOwnedByCurrentRegion(w, chunkX, chunkZ)) {
            step(1, second);
        } else {
            // Folia: the region that owns the vent steps its lava; columns of other regions are closed to it
            Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, w, chunkX, chunkZ, task -> step(1, second));
        }
    }

    private synchronized void step(long stepTicks, boolean second) {
        if (vent.caldera.isForming()) {
            // The collapse takes the ground from under the lava: what is out freezes now, nothing new comes out.
            if (field != null && stats().cells() > 0) cooldownAll();
            return;
        }
        double seconds = Clock.seconds(settingsLayer(), stepTicks);
        if (field != null && !field.scale.equals(scale())) {
            // the volcano was re-scaled and a field cannot change its scale: the lava under the old one
            // freezes, and the old field stays until closed columns have their rock
            if (stats().cells() > 0) cooldownAll();
            else stepField(seconds);
            account();
            if (stats.cells() > 0 || stats.waitingCells() > 0) return;
            dropField();
        }
        double rate = applySupply();
        if (field == null) return;

        stepField(seconds);
        suppliedM3 += rate * seconds;
        account();
        if (second) everySecond();
    }

    private void stepField(double seconds) {
        synchronized (here().lava()) {
            field.step(world(), seconds);
        }
    }

    private LavaField.Stats stats() {
        synchronized (here().lava()) {
            return field.stats();
        }
    }

    /** Lets go of a field that holds nothing any more; the next lava starts a new one. */
    private void dropField() {
        synchronized (here().lava()) {
            here().lava().remove(field);
        }
        field = null;
        supply = null;
        sourceColumns = new long[0];
    }

    /** Carries what the field did to the vent's counters, the record and the flow lengths. */
    private void account() {
        LavaField.Stats s = stats();
        stats = s;

        long supplied = (long) field.scale.cubicMetresToBlocks(suppliedM3);
        if (supplied > lavaBlocksPlaced) {
            vent.record.addEjectaVolume((int) (supplied - lavaBlocksPlaced));
            lavaBlocksPlaced = supplied;
        }

        // One length: the field does not tell glowing lava from crusted lava, so "normal" and total are the same.
        double length = field.scale.metresToBlocks(s.lengthM());
        if (length > vent.currentFlowLength) {
            vent.currentFlowLength = vent.currentNormalLavaFlowLength = length;
            vent.longestFlowLength = Math.max(vent.longestFlowLength, length);
            vent.longestNormalLavaFlowLength = Math.max(vent.longestNormalLavaFlowLength, length);
            if (vent.calderaRadius < length) vent.calderaRadius = -1; // lava has run out over the caldera rim
            getVolcano().trySave(false);
        }
    }

    private void everySecond() {
        writtenPerSecond = written - writtenAtLastRate;
        writtenAtLastRate = written;

        World w = vent.location.getWorld();
        if (settings.flowing) vent.erupt.updateVentConfig();
        if (settings.flowing || stats.cells() > 0) {
            // keeps the vent's chunk from unloading under an eruption; it is loaded, or this step would not run
            getVolcano().chunkLoader.add(w.getChunkAt(vent.location.getBlockX() >> 4, vent.location.getBlockZ() >> 4));
        }

        // sea entry: steam, and the hiss where someone can hear it
        List<BlockPos> steam;
        synchronized (here().lava()) {
            steam = field.steam(4);
        }
        for (BlockPos at : steam) {
            Location location = new Location(w, at.x(), at.y(), at.z());
            if (w.getNearbyEntities(location, 16, 16, 16).stream().noneMatch(e -> e instanceof Player)) continue;
            w.playSound(location, Sound.BLOCK_LAVA_EXTINGUISH, SoundCategory.BLOCKS, 1f, 0f);
            TyphonUtils.createRisingSteam(location, 1, 2);
        }

        rerender(Set.of());
    }

    /** Has BlueMap draw the chunks this vent's engines changed again, at most every five minutes. */
    private synchronized void rerender(Set<Chunk> changed) {
        rerenderTargets.addAll(changed);
        if (TyphonBlueMapUtils.isInitialized && !rerenderTargets.isEmpty()
                && System.currentTimeMillis() - previousRerender > RERENDER_INTERVAL_MS) {
            TyphonBlueMapUtils.updateChunks(vent.location.getWorld(), rerenderTargets);
            previousRerender = System.currentTimeMillis();
            rerenderTargets.clear();
        }
    }

    // --- what the field writes ---

    @Override
    public Material material(Block block, BlockKind kind) {
        return switch (kind) {
            // the plugin's rock palette for the vent's composition, the same the cone and the bombs are made of
            case BASALT, ANDESITE, RHYOLITE -> VolcanoComposition.getExtrusiveRock(settings.silicateLevel);
            default -> null;
        };
    }

    @Override
    public void written(Block block, BlockKind kind) {
        written++;
        long chunkKey = (long) (block.getX() >> 4) << 32 | (block.getZ() >> 4) & 0xffffffffL;
        if (chunkKey != lastChunk) {
            lastChunk = chunkKey;
            Chunk chunk = block.getChunk();
            rerenderTargets.add(chunk);
            getVolcano().chunkLoader.add(chunk); // lava that is moving keeps its chunks; it never loads one
        }

        switch (kind) {
            case AIR, WATER -> {}
            case LAVA, MOLTEN_CRUST -> {
                recent[(int) (written % recent.length)] = block;
                if (TyphonPlugin.isShuttingdown) return;
                // contact metamorphism: what the lava touches burns, bakes or falls
                for (BlockFace face : CONTACT) {
                    Block touched = block.getRelative(face);
                    if (!block.getWorld().isChunkLoaded(touched.getX() >> 4, touched.getZ() >> 4)) continue;
                    getVolcano().metamorphism.metamorphoseBlock(vent, touched, true);
                }
            }
            default -> { // rock
                vent.flushSummitCacheByLocation(block);
                if (block.getY() > highestY) {
                    highestY = block.getY();
                    if (TyphonBlueMapUtils.getBlueMapAvailable()) TyphonBlueMapUtils.updateVolcanoVentMarkerHeight(vent);
                }
            }
        }
    }

    // --- lava from elsewhere ---

    /** One block's volume of lava dropped on a column. False if the column is closed or a caldera is forming. */
    private boolean add(Block at) {
        if (vent.caldera.isForming() || !world().open(at.getX(), at.getZ())) return false;
        this.registerTask();
        LavaField field = field();
        synchronized (here().lava()) {
            field.add(at.getX(), at.getZ(), field.scale.blocksToCubicMetres(1), magma());
        }
        return true;
    }

    /** A bomb that lands molten: one block of it joins the field where it fell. */
    public void flowLavaFromBomb(Block bomb) {
        this.flowLavaFromBomb(bomb, -1);
    }

    /** @param recordIdx the eruption record the bomb belongs to, or -1 for the current one */
    public synchronized void flowLavaFromBomb(Block bomb, int recordIdx) {
        if (!add(bomb)) return;
        bomb.getWorld().spawnParticle(org.bukkit.Particle.LAVA, bomb.getLocation(), 10);
        vent.bombs.blocksPlaced++;
        vent.record.addEjectaVolume(1, recordIdx);
    }

    /**
     * A bucket of lava emptied into the vent, or on or beside lava of the field, joins the field as one
     * block of lava. False (and the bucket is vanilla's business) anywhere else, in another world, and
     * under a roof: the field only knows the surface of a column.
     */
    public synchronized boolean pour(Block target) {
        if (!target.getWorld().equals(vent.location.getWorld())) return false;
        if (target.getY() < target.getWorld().getHighestBlockYAt(target.getX(), target.getZ())) return false;
        int x = target.getX(), z = target.getZ();
        if (!vent.isInVent(target.getLocation()) && (field == null || thicknessM(x, z) + thicknessM(x + 1, z)
                + thicknessM(x - 1, z) + thicknessM(x, z + 1) + thicknessM(x, z - 1) <= 0)) return false;
        if (!add(target)) return false;
        suppliedM3 += field.scale.blocksToCubicMetres(1);
        return true;
    }

    // --- what others read ---

    public boolean hasAnyLavaFlowing() {
        LavaField.Stats s = stats;
        return s != null && s.cells() > 0;
    }

    /** Up to {@code count} blocks that hold molten lava now. */
    public synchronized List<Block> getRandomLavaBlocks(int count) {
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < count && field != null; i++) {
            Block block = recent[random.nextInt(recent.length)];
            if (block != null && thicknessM(block.getX(), block.getZ()) > 0) blocks.add(block);
        }
        return blocks;
    }

    private double thicknessM(int x, int z) {
        synchronized (here().lava()) {
            return field.thicknessM(x, z);
        }
    }

    /**
     * Whether this block is lava a field of this world put there, molten or frozen and not yet written
     * as rock. shortcut: every vent's listener asks the world's lava (one lookup each); step D registers
     * one listener per server instead.
     */
    private boolean molten(Block block) {
        if (field == null || !block.getWorld().equals(vent.location.getWorld())) return false;
        synchronized (here().lava()) {
            return here().lava().holds(block.getX(), block.getY(), block.getZ());
        }
    }

    /** Lava supplied at the vent (blocks per real second at 20 TPS). */
    public double getFlowedBlocksPerSecond() {
        return scale().cubicMetresToBlocks(getSupplyM3PerS() * Clock.seconds(settingsLayer(), 20));
    }

    /** Columns holding molten lava. */
    public int getActiveLavaCount() {
        LavaField.Stats s = stats;
        return s == null ? 0 : s.cells();
    }

    /** The field's own numbers, or null before any lava was supplied. */
    public LavaField.Stats getStats() {
        return stats;
    }

    /** The raw field for clients that draw it themselves: the cells nearest the vent first, at most {@code max}. */
    public synchronized List<VentVisual.LavaCell> visual(BlockPos origin, int max) {
        if (field == null) return List.of();
        synchronized (here().lava()) {
            return field.visual(origin, origin.x(), origin.z(), max);
        }
    }

    /** 0 at the vent, 1 at a cone height's distance and beyond: which rock a bomb is. */
    public double getDistanceRatio(Location dest) {
        if (dest == null || this.vent == null) return 1;
        double distance = TyphonUtils.getTwoDimensionalDistance(vent.location, dest);
        double coneHeight = Math.max(1, this.vent.getSummitBlock().getY() - this.vent.bombs.baseY);
        double distanceFromVent = Math.max(0, Math.min(distance - vent.getRadius(), coneHeight));
        return Math.min(distanceFromVent / coneHeight, 1);
    }

    // --- lifecycle ---

    /** A new eruption starts its lengths again; a field with nothing left in it is dropped with them. */
    public synchronized void resetThisFlow() {
        if (field != null) {
            LavaField.Stats s = stats();
            if (s.cells() == 0 && s.waitingCells() == 0 && s.pendingM3() <= 0) dropField();
        }
        this.vent.currentNormalLavaFlowLength = 0;
    }

    /**
     * Freezes all lava where it stands, now: quickcool, and shutdown. Rock for columns that are closed
     * (chunk not loaded, protected) stays with the field and is written once they open.
     */
    public synchronized void cooldownAll() {
        if (field == null) return;
        synchronized (here().lava()) {
            field.freezeAll(world());
        }
        supply = null;
        sourceColumns = new long[0];
        account();
    }

    /**
     * Columns of frozen lava the field could not write yet, because they are closed: their rock, or the
     * surface block a thin flow turns to rock, is still to come.
     */
    public long waitingBlocks() {
        LavaField.Stats s = stats;
        return s == null ? 0 : s.waitingCells();
    }

    public void registerEvent() {
        if (!registeredEvent) {
            Bukkit.getPluginManager().registerEvents(this, TyphonPlugin.plugin);
            registeredEvent = true;
        }
    }

    public void unregisterEvent() {
        if (registeredEvent) {
            BlockFromToEvent.getHandlerList().unregister(this);
            BlockFormEvent.getHandlerList().unregister(this);
            PlayerBucketFillEvent.getHandlerList().unregister(this);
            registeredEvent = false;
        }
    }

    public void registerTask() {
        if (taskId == -1) {
            taskId = TyphonScheduler.registerGlobalTask(this::tick, 1L);
            blockQueue.setDirtyChunkListener(this::rerender);
        }
    }

    public void unregisterTask() {
        if (taskId != -1) {
            TyphonScheduler.unregisterTask(taskId);
            taskId = -1;
        }
        blockQueue.shutdown();
    }

    public void initialize() {
        this.vent.volcano.logger.log(VolcanoLogClass.LAVA_FLOW, "Intializing VolcanoLavaFlow for vent " + vent.getName());
        this.registerEvent();
        this.registerTask();
    }

    public void shutdown() {
        this.vent.volcano.logger.log(VolcanoLogClass.LAVA_FLOW, "Shutting down VolcanoLavaFlow for vent " + vent.getName());
        // shortcut: lava is not saved until the world store is wired in (foundation step D), so what is molten
        // becomes rock where it stands; left as lava blocks it would be vanilla lava after the restart
        this.cooldownAll();
        this.unregisterEvent();
        this.unregisterTask();
    }

    // --- vanilla kept off the field's lava ---

    /** The field's lava does not run as a vanilla fluid, and water does not run into its place. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.LAVA && molten(block) || molten(event.getToBlock())) event.setCancelled(true);
    }

    /** Nor does water turn it to cobblestone or obsidian: the field quenches it itself. */
    @EventHandler(ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        Material formed = event.getNewState().getType();
        if ((formed == Material.COBBLESTONE || formed == Material.STONE || formed == Material.OBSIDIAN)
                && molten(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void lavaFlowPickupEvent(PlayerBucketFillEvent event) {
        Block targetBlock = event.getBlockClicked().getRelative(event.getBlockFace());
        if (targetBlock.getType() != Material.LAVA || !molten(targetBlock)) return;
        // shortcut: a bucket that is allowed takes the block but not the volume, which the field shows
        // again when the column next changes; give LavaField a way to remove volume if that is abused.
        if (settings.allowPickUp) return;

        TyphonUtils.createRisingSteam(targetBlock.getLocation(), 1, 5);
        event.getPlayer().sendMessage(ChatColor.RED + "Volcano is erupting and you can't stop lava! Run!");
        event.setCancelled(true);
    }

    public void importConfig(JSONObject configData) {
        this.settings.importConfig(configData);
    }

    public JSONObject exportConfig() {
        return this.settings.exportConfig();
    }
}
