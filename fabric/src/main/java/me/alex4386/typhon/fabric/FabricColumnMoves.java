package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.HostWorld;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * {@link HostWorld#shiftColumn} on Fabric (products P20d): a block column rises or sinks as the ground under it
 * deforms. Each block's state is copied, and a block entity's full data is saved before the move and loaded into the
 * block entity at its new place. Rising, the blocks are copied top-down; sinking, bottom-up, so that no block is read
 * after it was written over. The blocks are set without the side effects of a removal (a chest written over does not
 * spill what its copy holds) and without neighbour updates; clients without the mod see ordinary block updates. The
 * record of placed blocks moves with its blocks, and the entities standing in the column move with it. Server thread only.
 */
final class FabricColumnMoves {
    private FabricColumnMoves() {}

    /** How a moved block is set: clients told, no neighbour or shape updates, no onPlace, no removal side effects. */
    static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE
            | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;

    /** Moves made and refused since the server started. */
    static long moves, refused;

    // reused between moves: server thread only
    private static final BlockPos.MutableBlockPos FROM = new BlockPos.MutableBlockPos(), TO = new BlockPos.MutableBlockPos();
    private static final Int2ObjectOpenHashMap<CompoundTag> SAVED = new Int2ObjectOpenHashMap<>();

    /**
     * Moves the column at x, z from {@code fromY} by {@code dy} as {@link HostWorld#shiftColumn} says.
     *
     * @return the Y of the column's top block before the move, or {@link HostWorld#UNKNOWN}: refused and nothing changed
     *         (not the server thread, the chunk not loaded, out of the vertical range, a block the game does not let
     *         anyone break, or a block entity in the blocks a sink removes)
     */
    static int shift(ServerLevel level, int x, int z, int fromY, int dy) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (dy == 0 || chunk == null || !level.getServer().isSameThread()) {
            refused++;
            return HostWorld.UNKNOWN;
        }
        int min = level.getMinY(), max = level.getMinY() + level.getHeight();
        int top = Math.min(max - 1, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15));
        while (top >= fromY && open(chunk.getBlockState(FROM.set(x, top, z)))) top--;
        int high = top + Math.max(0, dy), low = fromY + Math.min(0, dy + 1);
        if (top < fromY || low < min || high >= max || !movable(level, chunk, x, z, fromY, top, dy)) {
            refused++;
            return HostWorld.UNKNOWN;
        }
        // the block entities' data, saved before anything changes
        SAVED.clear();
        for (int y = low; y <= high; y++) {
            BlockEntity entity = chunk.getBlockEntity(FROM.set(x, y, z));
            if (entity != null) SAVED.put(y, entity.saveWithFullMetadata(level.registryAccess()));
        }
        FabricPlacedBlocks.moveBegins();
        TyphonMod.coreWrites = true; // the core follows its moves itself
        try {
            if (dy > 0) {
                for (int y = top; y >= fromY; y--) copy(level, chunk, x, z, y, y + dy);
                for (int y = fromY + 1; y < fromY + dy; y++) copy(level, chunk, x, z, fromY, y);
            } else {
                int d = -dy;
                for (int y = fromY - d + 1; y <= top - d; y++) copy(level, chunk, x, z, y + d, y);
                // what stood over the old top fills what the column left: water under a sea, else air
                BlockState over = chunk.getBlockState(FROM.set(x, top + 1, z)).getFluidState().is(Fluids.WATER)
                        ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
                for (int y = top - d + 1; y <= top; y++) level.setBlock(TO.set(x, y, z), over, FLAGS);
            }
        } finally {
            TyphonMod.coreWrites = false;
            FabricPlacedBlocks.moveEnds();
        }
        SAVED.clear();
        FabricPlacedBlocks.shift(chunk, x, z, fromY, top, dy);
        entities(level, x, z, fromY, top, dy);
        moves++;
        return top;
    }

    /** Air, or water that is no other block (a source, a flowing one, a bubble column): what a column's top is looked for under. */
    static boolean open(BlockState state) {
        return state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.BUBBLE_COLUMN);
    }

    /**
     * Whether every block the move takes along or removes may be moved: none the game lets no one break (bedrock, a
     * portal, an end gateway: destroy speed below 0), and no block entity among those a sink removes.
     */
    private static boolean movable(ServerLevel level, LevelChunk chunk, int x, int z, int fromY, int top, int dy) {
        int removedFrom = dy < 0 ? fromY + dy + 1 : Integer.MAX_VALUE;
        for (int y = Math.min(fromY, removedFrom); y <= top; y++) {
            BlockState state = chunk.getBlockState(FROM.set(x, y, z));
            if (state.getDestroySpeed(level, FROM) < 0) return false;
            if (y >= removedFrom && y < fromY && state.hasBlockEntity()) return false;
        }
        return true;
    }

    /** Sets the block at {@code toY} to what is at {@code fromY}, with its block entity's data. */
    private static void copy(ServerLevel level, LevelChunk chunk, int x, int z, int fromY, int toY) {
        BlockState state = chunk.getBlockState(FROM.set(x, fromY, z));
        level.setBlock(TO.set(x, toY, z), state, FLAGS);
        CompoundTag saved = SAVED.get(fromY);
        if (saved == null) return;
        BlockEntity entity = chunk.getBlockEntity(TO);
        if (entity == null) return;
        try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(entity.problemPath(), TyphonMod.LOGGER)) {
            entity.loadWithComponents(TagValueInput.create(problems, level.registryAccess(), saved));
        }
        entity.setChanged();
    }

    /**
     * Whether an entity moves with the column: its feet are in the column, at or over fromY, and no higher than one
     * block over the top (it stands on it).
     */
    static boolean carried(double feetX, double feetY, double feetZ, int x, int z, int fromY, int top) {
        return (int) Math.floor(feetX) == x && (int) Math.floor(feetZ) == z && feetY >= fromY && feetY < top + 2;
    }

    /**
     * Moves the entities standing in the column by dy with no fall: a rider goes with its mount. A hanging entity (a
     * painting, an item frame) moves only when it hangs from a block of the column (under or over it).
     */
    private static void entities(ServerLevel level, int x, int z, int fromY, int top, int dy) {
        List<Entity> found = level.getEntities((Entity) null, new AABB(x, fromY, z, x + 1, top + 2, z + 1), e -> !e.isPassenger());
        for (Entity entity : found) {
            if (!carried(entity.getX(), entity.getY(), entity.getZ(), x, z, fromY, top)) continue;
            if (entity instanceof HangingEntity hanging && hanging.getDirection() != Direction.UP && hanging.getDirection() != Direction.DOWN)
                continue;
            entity.resetFallDistance();
            entity.teleportTo(entity.getX(), entity.getY() + dy, entity.getZ());
        }
    }
}
