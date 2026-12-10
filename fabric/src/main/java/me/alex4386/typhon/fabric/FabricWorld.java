package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** A dimension of a Fabric server (integrated or dedicated) as the simulation core sees it. */
public record FabricWorld(ServerLevel level) implements HostWorld {
    /** The block each kind is placed as, and read back as. The same choices as the plugin's TyphonHost. */
    private static final Map<BlockKind, Block> PLACED = new EnumMap<>(Map.of(
            BlockKind.AIR, Blocks.AIR,
            BlockKind.WATER, Blocks.WATER,
            BlockKind.LAVA, Blocks.LAVA,
            BlockKind.MOLTEN_CRUST, Blocks.MAGMA_BLOCK,
            BlockKind.BASALT, Blocks.BASALT,
            BlockKind.ANDESITE, Blocks.ANDESITE,
            BlockKind.RHYOLITE, Blocks.GRANITE,
            BlockKind.SCORIA, Blocks.BLACKSTONE,
            BlockKind.ASH, Blocks.TUFF,
            BlockKind.OBSIDIAN, Blocks.OBSIDIAN));

    /** The solid floor of a column: the highest block that is neither air nor fluid. */
    public static me.alex4386.typhon.core.platform.BlockPos floor(ServerLevel level, int x, int z) {
        return new me.alex4386.typhon.core.platform.BlockPos(x, level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1, z);
    }

    @Override
    public int minY() {
        return level.getMinY();
    }

    @Override
    public int maxY() {
        return level.getMinY() + level.getHeight();
    }

    @Override
    public int seaLevel() {
        return level.getSeaLevel();
    }

    /** The folder vanilla keeps this dimension's {@code region} folder in. */
    @Override
    public Path saveDirectory() {
        return DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT));
    }

    /** The kind each placed block is read back as: one identity lookup per block read. */
    private static final Map<Block, BlockKind> READ = new IdentityHashMap<>();

    static {
        for (Map.Entry<BlockKind, Block> entry : PLACED.entrySet()) READ.put(entry.getValue(), entry.getKey());
    }

    /** The position of the block being read. Server thread only, as everything of a HostWorld. */
    private static final BlockPos.MutableBlockPos READ_POS = new BlockPos.MutableBlockPos();

    @Override
    public BlockKind kind(int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? BlockKind.AIR : kind(chunk.getBlockState(READ_POS.set(x, y, z)));
    }

    private static BlockKind kind(BlockState state) {
        if (state.isAir()) return BlockKind.AIR;
        if (state.getFluidState().is(FluidTags.WATER)) return BlockKind.WATER; // waterlogged blocks too
        BlockKind placed = READ.get(state.getBlock());
        if (placed != null) return placed;
        if (state.ignitedByLava()) return BlockKind.VEGETATION;
        return state.isSolid() ? BlockKind.ROCK : BlockKind.OTHER;
    }

    /**
     * A section is loaded while its chunk is loaded in full; nothing is loaded to find out. Not hasChunk: that
     * is true from the ticket on, and reading such a chunk waits on the server thread until it has loaded.
     */
    @Override
    public boolean loaded(int sectionX, int sectionY, int sectionZ) {
        int y = sectionY << 4;
        return y + 15 >= minY() && y < maxY() && level.getChunkSource().getChunkNow(sectionX, sectionZ) != null;
    }

    /** shortcut: no protection mod is asked; every loaded block is open. */
    @Override
    public boolean open(int x, int y, int z) {
        return loaded(x >> 4, y >> 4, z >> 4);
    }

    /** Whether the column's chunk is loaded. */
    public boolean columnLoaded(int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    @Override
    public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        int min = minY(), max = maxY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            int x = xs[i], z = zs[i];
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                state[i] = STATE_CLOSED;
                continue;
            }
            // the whole column is loaded, so what is over the floor is always known: from the heightmap
            // (the highest block that is not air), or from the hint where an engine looks under a roof
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15), bottom = min;
            int hint = hintY == null ? UNKNOWN : hintY[i];
            if (hint != UNKNOWN) {
                top = Math.min(top, Math.min(max - 1, hint + reach));
                bottom = Math.max(min, hint - reach);
            }
            int y = top;
            while (y >= bottom && !HostWorld.ground(kind(chunk.getBlockState(pos.set(x, y, z))))) y--;
            if (y < bottom) {
                state[i] = STATE_UNKNOWN;
                continue;
            }
            int depth = 0;
            while (y + depth + 1 < max && chunk.getBlockState(pos.set(x, y + depth + 1, z)).getFluidState().is(FluidTags.WATER)) depth++;
            floorY[i] = y;
            water[i] = depth;
            state[i] = STATE_OPEN;
        }
    }

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // the core keeps its cached reads up to date for what it writes itself
        TyphonMod.coreWrites = true;
        try {
            for (int i = 0; i < n; i++) {
                pos.set(xs[i], ys[i], zs[i]);
                if (modes[i] == MODE_CONVERT) {
                    BlockState there = level.getBlockState(pos);
                    // natural ground only: nothing a player would miss, nothing that cannot be broken
                    if (!HostWorld.ground(kind(there)) || there.hasBlockEntity() || there.getDestroySpeed(level, pos) < 0) continue;
                }
                set(pos, kinds[i]);
            }
        } finally {
            TyphonMod.coreWrites = false;
        }
    }

    /** Sets one block; for the mod's own code and tests. */
    public void place(int x, int y, int z, BlockKind kind) {
        set(new BlockPos(x, y, z), kind);
    }

    private void set(BlockPos pos, BlockKind kind) {
        Block block = PLACED.get(kind);
        if (block == null) throw new IllegalArgumentException(kind + " is read only");
        // No neighbour or shape updates and no onPlace: a lava block placed here gets no fluid tick, and
        // nothing around it is told to react. Clients are told, light and heightmaps follow as always.
        level.setBlock(pos, block.defaultBlockState(),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }
}
