package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.platform.HostWorld;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.BoundingBox;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/**
 * {@link HostWorld#shiftColumn} on Paper and Folia (products P20d): a block column rises or sinks as the ground under it
 * deforms. Only vanilla state is copied (block data, and a block entity's contents through Paper's state copy): nothing
 * custom is placed. Rising, the blocks are copied top-down; sinking, bottom-up, so that no block is read after it was
 * written over. The record of placed blocks moves with its blocks, and the entities standing in the column move with it.
 *
 * <p>Called by the core's block writer as it flushes one chunk, which on Folia is the task of the region that owns the
 * chunk ({@code TyphonWorlds.serve}): the moves of a region are made by its own thread, a chunk's in one batch. A move
 * asked of a thread that does not own the chunk is refused and stays owed.
 */
final class TyphonColumnMoves {
    private TyphonColumnMoves() {}

    /** Who owns a chunk now: loaded, and on Folia owned by the calling thread. Loads nothing. */
    interface Owner {
        boolean owns(World world, int chunkX, int chunkZ);
    }

    static final Owner BUKKIT = (world, cx, cz) -> world.isChunkLoaded(cx, cz)
            && (!TyphonMultithreading.isPaperMultithread || Bukkit.isOwnedByCurrentRegion(world, cx, cz));

    /** Moves made and refused since the server started: for the inspect readout and the tests. */
    static long moves, refused;

    /** {@link #shift(World, int, int, int, int, Owner)} with Bukkit's owner. */
    static int shift(World world, int x, int z, int fromY, int dy) {
        return shift(world, x, z, fromY, dy, BUKKIT);
    }

    /**
     * Moves the column at x, z from {@code fromY} by {@code dy} as {@link HostWorld#shiftColumn} says.
     *
     * @return the Y of the column's top block before the move, or {@link HostWorld#UNKNOWN}: refused and nothing changed
     *         (the chunk is not loaded or not this thread's, out of the vertical range, a block the game does not let
     *         anyone break, a block entity in the blocks a sink removes, or a protected block)
     */
    static int shift(World world, int x, int z, int fromY, int dy, Owner owner) {
        int cx = x >> 4, cz = z >> 4;
        // the guard: a move from a thread that does not own the chunk changes nothing
        if (dy == 0 || TyphonPlugin.isShuttingdown || !owner.owns(world, cx, cz)) {
            refused++;
            return HostWorld.UNKNOWN;
        }
        int min = world.getMinHeight(), max = world.getMaxHeight();
        int top = Math.min(max - 1, world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE));
        while (top >= fromY && open(world.getBlockAt(x, top, z).getType())) top--;
        int high = top + Math.max(0, dy), low = fromY + Math.min(0, dy + 1);
        if (top < fromY || low < min || high >= max || !movable(world, x, z, fromY, top, dy)) {
            refused++;
            return HostWorld.UNKNOWN;
        }
        Chunk chunk = world.getChunkAt(cx, cz);
        // the block entities of the column, copied before anything changes; the Ys that hold one now
        Int2ObjectOpenHashMap<BlockState> entities = new Int2ObjectOpenHashMap<>();
        for (BlockState state : chunk.getTileEntities(b -> b.getX() == x && b.getZ() == z && b.getY() >= low && b.getY() <= high, true))
            entities.put(state.getY(), state);
        IntOpenHashSet live = new IntOpenHashSet(entities.keySet());
        if (dy > 0) {
            for (int y = top; y >= fromY; y--) copy(world, x, z, y, y + dy, entities, live);
            for (int y = fromY + 1; y < fromY + dy; y++) copy(world, x, z, fromY, y, entities, live);
        } else {
            int d = -dy;
            for (int y = fromY - d + 1; y <= top - d; y++) copy(world, x, z, y + d, y, entities, live);
            // what stood over the old top fills what the column left: water under a sea, else air
            BlockData over = world.getBlockAt(x, top + 1, z).getType() == Material.WATER ? Material.WATER.createBlockData()
                    : Material.AIR.createBlockData();
            for (int y = top - d + 1; y <= top; y++) {
                Block block = world.getBlockAt(x, y, z);
                if (live.remove(y)) emptied(block);
                block.setBlockData(over, false);
            }
        }
        TyphonPlacedBlocks.shift(world, x, z, fromY, top, dy);
        entities(world, x, z, fromY, top, dy);
        moves++;
        return top;
    }

    /** Air, or water that is no block (a source or a flowing one): what a column's top is looked for under. */
    static boolean open(Material type) {
        return type.isAir() || type == Material.WATER || type == Material.BUBBLE_COLUMN;
    }

    /**
     * Whether every block the move takes along or removes may be moved: none the game lets no one break (bedrock, a
     * portal, an end gateway: hardness below 0), no block entity among those a sink removes (a buried chest would be
     * lost), and, with WorldGuard, none protected.
     */
    private static boolean movable(World world, int x, int z, int fromY, int top, int dy) {
        int removedFrom = dy < 0 ? fromY + dy + 1 : Integer.MAX_VALUE;
        for (int y = Math.min(fromY, removedFrom); y <= top; y++) {
            Block block = world.getBlockAt(x, y, z);
            Material type = block.getType();
            if (type.getHardness() < 0) return false;
            if (y >= removedFrom && y < fromY && block.getState(false) instanceof org.bukkit.block.TileState) return false;
        }
        if (TyphonPlugin.worldGuard == null) return true;
        int low = fromY + Math.min(0, dy + 1), high = top + Math.max(0, dy);
        for (int y = low; y <= high; y++) if (!TyphonBlocks.canModifyBlock(new Location(world, x, y, z))) return false;
        return true;
    }

    /**
     * Sets the block at {@code toY} to what is at {@code fromY}: a block entity through its copy, which carries its
     * contents. A block entity that is written over is emptied first: the game would drop its items (it has been copied
     * already, so they would be there twice).
     */
    private static void copy(World world, int x, int z, int fromY, int toY, Int2ObjectOpenHashMap<BlockState> entities, IntOpenHashSet live) {
        Block to = world.getBlockAt(x, toY, z);
        if (live.remove(toY)) emptied(to);
        BlockState entity = entities.get(fromY);
        if (entity != null) {
            entity.copy(to.getLocation()).update(true, false);
            live.add(toY);
        } else {
            to.setBlockData(world.getBlockAt(x, fromY, z).getBlockData(), false);
        }
    }

    /** Takes the items out of a block entity that is about to be written over; they live on in its copy. */
    private static void emptied(Block block) {
        BlockState state = block.getState(false);
        if (state instanceof org.bukkit.inventory.InventoryHolder holder) holder.getInventory().clear();
        else if (state instanceof org.bukkit.block.Campfire campfire)
            for (int i = 0; i < campfire.getSize(); i++) campfire.setItem(i, null);
    }

    /**
     * Whether an entity moves with the column: its feet are in the column, at or over fromY, and no higher than one
     * block over the top (it stands on it). A hanging entity (a painting, an item frame) moves only when it hangs from a
     * block of the column (under or over it); one on a wall beside stays with its wall.
     */
    static boolean carried(double feetX, double feetY, double feetZ, int x, int z, int fromY, int top) {
        return (int) Math.floor(feetX) == x && (int) Math.floor(feetZ) == z && feetY >= fromY && feetY < top + 2;
    }

    /**
     * Moves the entities standing in the column by dy with no fall: a rider goes with its mount. On Folia an entity the
     * region owns is moved now, and one it does not on its own scheduler.
     */
    private static void entities(World world, int x, int z, int fromY, int top, int dy) {
        BoundingBox box = new BoundingBox(x, fromY, z, x + 1, top + 2, z + 1);
        for (Entity entity : world.getNearbyEntities(box)) {
            if (entity.isInsideVehicle()) continue;
            Location at = entity.getLocation();
            if (!carried(at.getX(), at.getY(), at.getZ(), x, z, fromY, top)) continue;
            if (entity instanceof Hanging hanging && hanging.getAttachedFace() != BlockFace.DOWN && hanging.getAttachedFace() != BlockFace.UP)
                continue;
            Location to = at.add(0, dy, 0);
            if (!TyphonMultithreading.isPaperMultithread) {
                entity.teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
                entity.setFallDistance(0);
            } else if (Bukkit.isOwnedByCurrentRegion(entity)) {
                teleport(entity, to);
            } else {
                entity.getScheduler().run(TyphonPlugin.plugin, t -> teleport(entity, to), null);
            }
        }
    }

    private static void teleport(Entity entity, Location to) {
        entity.setFallDistance(0);
        entity.teleportAsync(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }
}
