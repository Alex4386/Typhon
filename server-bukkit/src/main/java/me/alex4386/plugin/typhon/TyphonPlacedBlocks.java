package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.PlacedBlocks;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The record of blocks players placed ({@link PlacedBlocks}), kept in each chunk's persistent data
 * container and read through {@code HostWorld.built}. A player's place marks the block; a break, a
 * burn, an explosion, a fade or an entity that takes the block clears it, and a piston moves it.
 * Typhon's own writes clear it in {@link TyphonHost}. Each chunk's record is read from its container
 * once while the chunk is loaded and written back on every change.
 *
 * <p>The top marked block of each column of a loaded chunk is told to the world's bomb targets
 * (products plan P5): as a mark changes, as the chunk loads, and the chunk is forgotten as it unloads.
 * The marked glass, doors and masonry of each column go to the world's windows the same way (products plan P13). As a
 * mark changes, its column and the columns beside it are told again on the next tick (a pane joins its
 * neighbour once the game has updated its shape): gathered by chunk, so that each column is read once
 * a tick however many marks changed in or beside it, as {@code FabricPlacedBlocks.tickEnds} does.
 */
public final class TyphonPlacedBlocks implements Listener {
    private static NamespacedKey KEY;
    private static TyphonPlacedBlocks listener;
    /** The record of each loaded chunk asked so far, by world and Keys.column of the chunk. Empty ones too. */
    private static final Map<UUID, Map<Long, PlacedBlocks>> RECORDS = new ConcurrentHashMap<>();
    /**
     * Columns whose glass is told again on the next tick, by world and Keys.column of their chunk. A chunk's set is made
     * with the one task that empties it, on the thread that owns the chunk.
     */
    private static final Map<UUID, Map<Long, it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet>> REFRESH = new ConcurrentHashMap<>();

    private TyphonPlacedBlocks() {}

    public static void initialize() {
        KEY = new NamespacedKey(TyphonPlugin.plugin, "placed_blocks");
        listener = new TyphonPlacedBlocks();
        Bukkit.getPluginManager().registerEvents(listener, TyphonPlugin.plugin);
    }

    /** Every change is already in the chunks' containers: only the cache and the listener go. */
    public static void shutdown() {
        if (listener != null) org.bukkit.event.HandlerList.unregisterAll(listener);
        listener = null;
        RECORDS.clear();
        REFRESH.clear();
    }

    /** The record of a loaded chunk, read from its container on first ask. The caller owns the chunk. */
    private static PlacedBlocks record(World world, int chunkX, int chunkZ) {
        Map<Long, PlacedBlocks> ofWorld = RECORDS.computeIfAbsent(world.getUID(), k -> new ConcurrentHashMap<>());
        return ofWorld.computeIfAbsent(Keys.column(chunkX, chunkZ), k -> {
            if (KEY == null) return new PlacedBlocks();
            long[] saved = world.getChunkAt(chunkX, chunkZ).getPersistentDataContainer().get(KEY, PersistentDataType.LONG_ARRAY);
            return PlacedBlocks.decode(saved);
        });
    }

    /** Whether a player placed the block. The chunk must be loaded and owned by the calling thread. */
    static boolean get(World world, int x, int y, int z) {
        return record(world, x >> 4, z >> 4).get(x, y, z);
    }

    /** {@link PlacedBlocks#read}. The chunk must be loaded and owned by the calling thread. */
    static boolean read(World world, int chunkX, int sectionY, int chunkZ, long[] mask) {
        return record(world, chunkX, chunkZ).read(sectionY, mask);
    }

    /** Marks or clears one block, and writes the chunk's record back if that changed it. */
    static void set(Block block, boolean placed) {
        if (KEY == null) return;
        World world = block.getWorld();
        int cx = block.getX() >> 4, cz = block.getZ() >> 4;
        PlacedBlocks record = record(world, cx, cz);
        if (!record.set(block.getX(), block.getY(), block.getZ(), placed)) return;
        PersistentDataContainer data = world.getChunkAt(cx, cz).getPersistentDataContainer();
        if (record.isEmpty()) data.remove(KEY);
        else data.set(KEY, PersistentDataType.LONG_ARRAY, record.encode());
        roof(world, record, block.getX(), block.getZ(), false);
        // a pane joins or leaves its neighbours: its faces and theirs change once the game has updated their shapes, after
        // the events this hears of; told on the next tick, by the thread that owns each column's chunk
        int x = block.getX(), z = block.getZ();
        glassLater(world, x, z);
        glassLater(world, x + 1, z);
        glassLater(world, x - 1, z);
        glassLater(world, x, z + 1);
        glassLater(world, x, z - 1);
    }

    /**
     * A column moved ({@link TyphonColumnMoves}) from {@code fromY} by {@code dy}, {@code top} its top before: the marks
     * move with their blocks, as {@code HostWorld.shiftColumn} moves the blocks. The record is written back once, and
     * the column's roof and glass are told again. The caller owns the chunk.
     */
    static void shift(World world, int x, int z, int fromY, int top, int dy) {
        if (KEY == null) return;
        int cx = x >> 4, cz = z >> 4;
        PlacedBlocks record = record(world, cx, cz);
        if (record.topY(x, z) == Integer.MIN_VALUE) return; // nothing marked in the column
        boolean changed = false;
        if (dy > 0) {
            for (int y = top; y >= fromY; y--) changed |= record.set(x, y + dy, z, record.get(x, y, z));
            boolean base = record.get(x, fromY, z);
            for (int y = fromY + 1; y < fromY + dy; y++) changed |= record.set(x, y, z, base);
        } else if (dy < 0) {
            int d = -dy;
            for (int y = fromY - d + 1; y <= top - d; y++) changed |= record.set(x, y, z, record.get(x, y + d, z));
            for (int y = top - d + 1; y <= top; y++) changed |= record.set(x, y, z, false);
        }
        if (!changed) return;
        PersistentDataContainer data = world.getChunkAt(cx, cz).getPersistentDataContainer();
        if (record.isEmpty()) data.remove(KEY);
        else data.set(KEY, PersistentDataType.LONG_ARRAY, record.encode());
        roof(world, record, x, z, false);
        glassLater(world, x, z);
    }

    /**
     * The other block of a two-block one, or null: a door's or a tall plant's other half, a bed's other part. The game
     * takes it away with this one, and no event says so.
     */
    static Block partner(Block block) {
        org.bukkit.block.data.BlockData data = block.getBlockData();
        Block other;
        if (data instanceof org.bukkit.block.data.type.Bed bed) {
            other = block.getRelative(bed.getPart() == org.bukkit.block.data.type.Bed.Part.HEAD ? bed.getFacing().getOppositeFace() : bed.getFacing());
            return other.getType() == block.getType() ? other : null;
        }
        // stairs and trapdoors have a half but are one block
        if (!(data instanceof org.bukkit.block.data.Bisected half) || data instanceof org.bukkit.block.data.type.Stairs
                || data instanceof org.bukkit.block.data.type.TrapDoor) return null;
        boolean top = half.getHalf() == org.bukkit.block.data.Bisected.Half.TOP;
        other = block.getRelative(top ? BlockFace.DOWN : BlockFace.UP);
        return other.getType() == block.getType() && other.getBlockData() instanceof org.bukkit.block.data.Bisected o
                && (o.getHalf() == org.bukkit.block.data.Bisected.Half.TOP) != top ? other : null;
    }

    /**
     * After a block broke: its {@link #partner}, if the game took it too, loses its mark and the core is told, as
     * {@code FabricPlacedBlocks.changed} does for every block that changes.
     */
    static void tookWith(Block partner, org.bukkit.Material before) {
        if (partner == null || partner.getType() == before) return;
        set(partner, false);
        TyphonWorlds.changed(partner);
    }

    /**
     * Tells the windows a column's marked glass on the next tick, on the thread that owns its chunk, if it is loaded then.
     * A column already waiting is not added again, and a chunk has one task a tick whatever number of its columns wait.
     */
    private static void glassLater(World world, int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        long chunk = Keys.column(cx, cz), column = Keys.column(x, z);
        Map<Long, it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet> ofWorld = REFRESH.computeIfAbsent(world.getUID(), k -> new ConcurrentHashMap<>());
        boolean[] first = new boolean[1];
        ofWorld.compute(chunk, (k, waiting) -> {
            if (waiting == null) {
                waiting = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
                first[0] = true;
            }
            waiting.add(column);
            return waiting;
        });
        if (!first[0]) return;
        Runnable task = () -> {
            it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet waiting = ofWorld.remove(chunk);
            if (waiting == null || !world.isChunkLoaded(cx, cz)) return;
            PlacedBlocks record = record(world, cx, cz);
            for (long key : waiting) glass(world, record, Keys.columnX(key), Keys.columnZ(key));
        };
        if (TyphonMultithreading.isPaperMultithread) Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, cx, cz, t -> task.run());
        else Bukkit.getScheduler().runTask(TyphonPlugin.plugin, task);
    }

    /**
     * Tells the world's windows (products plan P13) the marked glass, doors and masonry of a column ({@code Walls.kind}):
     * each block's y, class and the faces it shows to a flow ({@code Windows.paneFaces} by a pane's connections,
     * {@code Walls.doorFaces} by a door's facing and whether it is open). The caller owns the chunk.
     */
    private static void glass(World world, PlacedBlocks record, int x, int z) {
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonWorlds.opened(world);
        if (runtime == null) return;
        int[] ys = record.marksIn(x, z);
        int[] entries = new int[ys.length];
        int n = 0;
        for (int y : ys) {
            Block block = world.getBlockAt(x, y, z);
            int kind = me.alex4386.typhon.core.products.pdc.Walls.kind(block.getType().getKey().getKey());
            if (kind < 0) continue;
            int faces = me.alex4386.typhon.core.products.pdc.Windows.ALL;
            org.bukkit.block.data.BlockData data = block.getBlockData();
            if (kind == me.alex4386.typhon.core.products.pdc.Walls.PANE && data instanceof org.bukkit.block.data.MultipleFacing f) {
                faces = me.alex4386.typhon.core.products.pdc.Windows.paneFaces(f.hasFace(BlockFace.EAST), f.hasFace(BlockFace.WEST),
                        f.hasFace(BlockFace.SOUTH), f.hasFace(BlockFace.NORTH));
            } else if (kind == me.alex4386.typhon.core.products.pdc.Walls.DOOR && data instanceof org.bukkit.block.data.type.Door d) {
                faces = me.alex4386.typhon.core.products.pdc.Walls.doorFaces(d.getFacing().getModX() != 0, d.isOpen());
            }
            entries[n++] = me.alex4386.typhon.core.products.pdc.Windows.entry(y, faces, kind);
        }
        runtime.windows.column(x, z, java.util.Arrays.copyOf(entries, n));
    }

    /**
     * Tells the world's bomb targets the top marked block of a column, or that it has none, and its glass to the windows
     * now where {@code glassNow} (else the caller has it told later). The caller owns the chunk.
     */
    private static void roof(World world, PlacedBlocks record, int x, int z, boolean glassNow) {
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonWorlds.opened(world);
        if (runtime == null) return;
        int top = record.topY(x, z);
        if (top == Integer.MIN_VALUE) {
            runtime.bombTargets.clearRoof(x, z);
            runtime.windows.column(x, z, null);
            return;
        }
        if (glassNow) glass(world, record, x, z);
        org.bukkit.Material type = world.getBlockAt(x, top, z).getType();
        String id = type.getKey().toString();
        // a roof that spans: what is under it is no ground (products plan P7, the load it carries)
        boolean spans = !me.alex4386.typhon.core.platform.HostWorld.ground(TyphonHost.kind(world.getBlockAt(x, top - 1, z).getType()));
        runtime.bombTargets.roof(x, z, top, me.alex4386.typhon.core.products.BombImpact.cladding(id), type.isBurnable(),
                me.alex4386.typhon.core.products.BombImpact.pitched(id), spans);
    }

    /** Tells the bomb targets every marked column of a loaded chunk. The caller owns the chunk. */
    static void roofs(Chunk chunk) {
        if (KEY == null || !chunk.getPersistentDataContainer().has(KEY, PersistentDataType.LONG_ARRAY)) return;
        World world = chunk.getWorld();
        int x0 = chunk.getX() << 4, z0 = chunk.getZ() << 4;
        PlacedBlocks record = record(world, chunk.getX(), chunk.getZ());
        record.forEachColumn((lx, lz) -> roof(world, record, x0 + lx, z0 + lz, true));
    }

    // ---- players' places ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event instanceof BlockMultiPlaceEvent multi) {
            // a bed, a door: every block it set
            for (BlockState state : multi.getReplacedBlockStates()) set(state.getBlock(), true);
        } else {
            set(event.getBlockPlaced(), true);
        }
    }

    // ---- what takes a block away ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        set(event.getBlock(), false);
        // a door's other half goes with it
        Block other = partner(event.getBlock());
        if (other != null) set(other, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        set(event.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        // ice that melts, snow that goes; dead coral stays the block that was placed
        org.bukkit.Material to = event.getNewState().getType();
        if (to.isAir() || to == org.bukkit.Material.WATER || to == org.bukkit.Material.LAVA) set(event.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) set(block, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) set(block, false);
    }

    /** An enderman takes it, a falling block lands, a sheep eats grass: the block is not the one placed. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (event.getBlock().getType() != event.getTo()) set(event.getBlock(), false);
    }

    // ---- pistons move the marks with the blocks ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        move(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        move(event.getBlocks(), event.getDirection());
    }

    private static void move(List<Block> blocks, BlockFace direction) {
        List<Block> marked = new ArrayList<>();
        for (Block block : blocks) {
            if (get(block.getWorld(), block.getX(), block.getY(), block.getZ())) marked.add(block);
        }
        for (Block block : marked) set(block, false);
        for (Block block : marked) set(block.getRelative(direction), true);
    }

    // ---- chunks and worlds go ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        roofs(event.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        Map<Long, PlacedBlocks> ofWorld = RECORDS.get(event.getWorld().getUID());
        Chunk chunk = event.getChunk();
        if (ofWorld != null) ofWorld.remove(Keys.column(chunk.getX(), chunk.getZ()));
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonWorlds.opened(event.getWorld());
        if (runtime != null) runtime.bombTargets.chunkUnloaded(chunk.getX(), chunk.getZ());
        if (runtime != null) runtime.windows.chunkUnloaded(chunk.getX(), chunk.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        RECORDS.remove(event.getWorld().getUID());
        REFRESH.remove(event.getWorld().getUID());
    }
}
