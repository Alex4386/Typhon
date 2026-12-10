package me.alex4386.typhon.core.platform;

/**
 * One world (dimension) of the host, as the simulation sees it. Coordinates are blocks.
 * Expected to grow: bulk reads of a height field for the lava rebuild, batched placement, entity heat damage.
 */
public interface HostWorld {
    /** Build limits: blocks exist in [minY, maxY). */
    int minY();

    int maxY();

    /** Y of the highest block that is not air in this column; below {@link #minY()} if the column is empty. */
    int surfaceY(int x, int z);

    BlockKind kind(int x, int y, int z);

    /** Blocks of standing water above the solid block at {@code floor}; 0 if the block above it is not water. */
    int waterDepth(BlockPos floor);

    /** Places a block. Only the kinds not documented as read only have to be supported. */
    void place(int x, int y, int z, BlockKind kind);
}
