package me.alex4386.plugin.typhon.volcano.lavaflow;

import me.alex4386.plugin.typhon.TyphonBlockQueue;
import me.alex4386.plugin.typhon.TyphonBlueMapUtils;
import me.alex4386.plugin.typhon.TyphonHost;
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
import me.alex4386.typhon.core.physics.VolcanoScale;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
 * lava only moves where the field moves it. The field is kept in the volcano's folder (lava/&lt;vent&gt;.bin),
 * so lava in flight, and rock that could not be written to a closed chunk, are found again after a restart.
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
    /** How much of a flow a crash can lose: the field is written to disk this often while it holds anything. */
    private static final int FIELD_SAVE_SECONDS = 60;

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
     * Null until lava is supplied. Guarded by this object: stepped on the vent's thread, read by events,
     * commands and the web. Volatile for the other vents, which only ask it which columns are taken.
     */
    private volatile LavaField field;
    private HostWorld world;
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
        return blockQueue.unprocessedCount() + (s == null ? 0 : s.waitingBlocks());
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

    private VolcanoScale scale() {
        return getVolcano().autoStart.getScale();
    }

    private HostWorld world() {
        if (world == null) world = TyphonHost.world(vent.location.getWorld(), this);
        return world;
    }

    private LavaField field() {
        if (field == null) {
            field = new LavaField(config, scale(), vent.location.getBlockX(), vent.location.getBlockZ());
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
        supply = rate > 0 ? now : null;
        return rate;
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
            if (field != null && field.stats().cells() > 0) cooldownAll();
            return;
        }
        if (field != null && !field.scale.equals(scale())) {
            // a field cannot change its scale: the lava under the old one freezes, and the old field stays
            // until closed columns have their rock
            if (field.stats().cells() > 0) cooldownAll();
            else field.step(world(), stepTicks, fieldsHere());
            account();
            if (stats.cells() > 0 || stats.waitingBlocks() > 0) return;
            field = null;
            supply = null;
            sourceColumns = new long[0];
        }
        double rate = applySupply();
        if (field == null) return;

        field.step(world(), stepTicks, fieldsHere());
        suppliedM3 += rate * field.scale.ticksToSeconds(stepTicks);
        account();
        if (second) everySecond();
    }

    /** Carries what the field did to the vent's counters, the record and the flow lengths. */
    private void account() {
        LavaField.Stats s = field.stats();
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

    /** The fields of every vent in this world: a column holds the lava of one of them at a time. */
    private List<LavaField> fieldsHere() {
        Set<Volcano> volcanoes = new HashSet<>(TyphonPlugin.listVolcanoes.values());
        volcanoes.add(getVolcano());
        List<LavaField> fields = new ArrayList<>();
        for (Volcano volcano : volcanoes) {
            for (VolcanoVent other : volcano.manager.getVents()) {
                LavaField theirs = other == null || other.lavaFlow == null ? null : other.lavaFlow.field;
                if (theirs != null && vent.location.getWorld().equals(other.location.getWorld())) fields.add(theirs);
            }
        }
        return fields;
    }

    private void everySecond() {
        writtenPerSecond = written - writtenAtLastRate;
        writtenAtLastRate = written;
        if (ticks % (20 * FIELD_SAVE_SECONDS) == 0) saveField();

        World w = vent.location.getWorld();
        if (settings.flowing) vent.erupt.updateVentConfig();
        if (settings.flowing || stats.cells() > 0) {
            // keeps the vent's chunk from unloading under an eruption; it is loaded, or this step would not run
            getVolcano().chunkLoader.add(w.getChunkAt(vent.location.getBlockX() >> 4, vent.location.getBlockZ() >> 4));
        }

        // sea entry: steam, and the hiss where someone can hear it
        for (BlockPos at : field.steam(4)) {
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
        field.add(at.getX(), at.getZ(), field.scale.blocksToCubicMetres(1), magma());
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
        if (!vent.isInVent(target.getLocation()) && (field == null || field.thicknessM(x, z) + field.thicknessM(x + 1, z)
                + field.thicknessM(x - 1, z) + field.thicknessM(x, z + 1) + field.thicknessM(x, z - 1) <= 0)) return false;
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
            if (block != null && field.thicknessM(block.getX(), block.getZ()) > 0) blocks.add(block);
        }
        return blocks;
    }

    /** Whether this block is lava the field put there, molten or frozen and not yet written as rock. */
    private synchronized boolean molten(Block block) {
        return field != null && field.holds(block.getX(), block.getY(), block.getZ());
    }

    /** Lava supplied at the vent (blocks per real second at 20 TPS). */
    public double getFlowedBlocksPerSecond() {
        return scale().dischargeToBlocksPerTick(getSupplyM3PerS()) * 20;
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
        return field == null ? List.of() : field.visual(origin, origin.x(), origin.z(), max);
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
            LavaField.Stats s = field.stats();
            if (s.cells() == 0 && s.waitingBlocks() == 0 && s.pendingM3() <= 0) {
                field = null;
                supply = null;
                sourceColumns = new long[0];
            }
        }
        this.vent.currentNormalLavaFlowLength = 0;
    }

    /**
     * Freezes all lava where it stands, now: quickcool, and shutdown. Rock for columns that are closed
     * (chunk not loaded, protected) stays with the field, on disk too, and is written once they open.
     */
    public synchronized void cooldownAll() {
        if (field == null) return;
        field.freezeAll(world());
        supply = null;
        sourceColumns = new long[0];
        account();
        saveField();
    }

    /** Blocks of frozen lava the field could not write yet, because their columns are closed. */
    public long waitingBlocks() {
        LavaField.Stats s = stats;
        return s == null ? 0 : s.waitingBlocks();
    }

    private Path fieldFile() {
        return getVolcano().basePath.resolve("lava").resolve((vent.isMainVent() ? "main" : vent.name) + ".bin");
    }

    /**
     * Writes the field beside the vent's config, or removes the file once the field holds nothing.
     * shortcut: the whole field, on the calling thread (some tens of bytes a column lava ever froze on);
     * write it off the tick if fields reach many megabytes.
     */
    private synchronized void saveField() {
        Path file = fieldFile();
        try {
            LavaField.Stats s = field == null ? null : field.stats();
            if (s == null || s.cells() == 0 && s.waitingBlocks() == 0 && s.pendingM3() <= 0) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeDouble(field.scale.metresPerBlock());
                out.writeDouble(field.scale.secondsPerTick());
                out.writeDouble(field.scale.cubicMetresPerBlock());
                field.save(out);
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            vent.volcano.logger.error(VolcanoLogClass.LAVA_FLOW, "Could not save the lava field of " + vent.getName() + ": " + e);
        }
    }

    /** Takes up the field a previous run left, with the scale it had; a changed scale freezes it at the first step. */
    private synchronized void loadField() {
        Path file = fieldFile();
        if (field != null || !Files.exists(file)) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            VolcanoScale saved = new VolcanoScale(in.readDouble(), in.readDouble(), in.readDouble());
            LavaField loaded = LavaField.load(in, config, saved);
            loaded.endSupply(); // an eruption that is still on sets its sources again
            field = loaded;
        } catch (IOException | RuntimeException e) {
            vent.volcano.logger.error(VolcanoLogClass.LAVA_FLOW, "Could not read the lava field of " + vent.getName()
                    + " (" + file + "); lava it left in the world is vanilla lava now: " + e);
        }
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
        this.loadField();
        this.registerEvent();
        this.registerTask();
    }

    public void shutdown() {
        this.vent.volcano.logger.log(VolcanoLogClass.LAVA_FLOW, "Shutting down VolcanoLavaFlow for vent " + vent.getName());
        this.saveField();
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
