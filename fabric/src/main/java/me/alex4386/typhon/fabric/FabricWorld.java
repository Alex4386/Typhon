package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.EnumMap;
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

    @Override
    public int surfaceY(int x, int z) {
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
    }

    @Override
    public BlockKind kind(int x, int y, int z) {
        BlockState state = level.getBlockState(new BlockPos(x, y, z));
        if (state.isAir()) return BlockKind.AIR;
        if (state.getFluidState().is(FluidTags.WATER)) return BlockKind.WATER; // waterlogged blocks too
        for (Map.Entry<BlockKind, Block> entry : PLACED.entrySet()) {
            if (state.is(entry.getValue())) return entry.getKey();
        }
        if (state.ignitedByLava()) return BlockKind.VEGETATION;
        return state.isSolid() ? BlockKind.ROCK : BlockKind.OTHER;
    }

    @Override
    public int waterDepth(me.alex4386.typhon.core.platform.BlockPos floor) {
        // shortcut: a column whose chunk is not loaded counts as dry, because reading it would load the chunk
        // on the server thread; keep the last depth seen once submarine vents matter while nobody is near.
        return open(floor.x(), floor.z()) ? HostWorld.super.waterDepth(floor) : 0;
    }

    @Override
    public void place(int x, int y, int z, BlockKind kind) {
        Block block = PLACED.get(kind);
        if (block == null) throw new IllegalArgumentException(kind + " is read only");
        // No neighbour or shape updates and no onPlace: a lava block placed here gets no fluid tick, and
        // nothing around it is told to react. Clients are told, light and heightmaps follow as always.
        level.setBlock(new BlockPos(x, y, z), block.defaultBlockState(),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }

    /**
     * A column is open while its chunk is loaded in full; nothing is loaded to find out. Not hasChunk: that
     * is true from the ticket on, and reading such a chunk waits on the server thread until it has loaded.
     */
    @Override
    public boolean open(int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }
}
