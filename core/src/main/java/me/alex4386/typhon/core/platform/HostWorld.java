package me.alex4386.typhon.core.platform;

/**
 * One world (dimension) of the host, as the simulation sees it. Coordinates are blocks.
 * Expected to grow: entity heat damage.
 */
public interface HostWorld {
    /** Build limits: blocks exist in [minY, maxY). */
    int minY();

    int maxY();

    /** Y of the highest block that is not air in this column; below {@link #minY()} if the column is empty. */
    int surfaceY(int x, int z);

    BlockKind kind(int x, int y, int z);

    /**
     * Blocks of water standing directly on the block at {@code floor}, counted up to the first block that
     * is not water: 0 if the block above it is not water, and whatever stands over the water is not counted.
     */
    default int waterDepth(BlockPos floor) {
        int depth = 0;
        while (floor.y() + depth + 1 < maxY() && kind(floor.x(), floor.y() + depth + 1, floor.z()) == BlockKind.WATER) depth++;
        return depth;
    }

    /** Places a block. Only the kinds not documented as read only have to be supported. */
    void place(int x, int y, int z, BlockKind kind);

    /**
     * Whether the simulation may read and change this column now: its chunk is loaded and no protection
     * forbids building there. Must not load anything. The lava field never writes a column that is not open.
     */
    default boolean open(int x, int z) {
        return true;
    }

    /**
     * Bulk read of the columns (xs[i], zs[i]), i &lt; n, for the lava field. For an open column:
     * {@code floorY[i]} is the Y of the highest block lava cannot push aside (not air, water, lava,
     * vegetation or OTHER), below {@link #minY()} if there is none, and {@code water[i]} the blocks of
     * water standing on it. A column that is not {@link #open} gets {@code open[i] = false} and is not read.
     */
    default void columns(int n, int[] xs, int[] zs, int[] floorY, int[] water, boolean[] open) {
        for (int i = 0; i < n; i++) {
            if (!(open[i] = open(xs[i], zs[i]))) continue;
            int y = surfaceY(xs[i], zs[i]);
            while (y >= minY() && switch (kind(xs[i], y, zs[i])) {
                case AIR, WATER, LAVA, VEGETATION, OTHER -> true;
                default -> false;
            }) y--;
            floorY[i] = y;
            water[i] = waterDepth(new BlockPos(xs[i], y, zs[i]));
        }
    }

    /** Places n blocks at once, so a host can queue them, log them and update light once. */
    default void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds) {
        for (int i = 0; i < n; i++) place(xs[i], ys[i], zs[i], kinds[i]);
    }
}
