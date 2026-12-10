package me.alex4386.typhon.core.platform;

import java.nio.file.Path;

/**
 * One world (dimension) of the host, as the simulation sees it. Coordinates are blocks.
 * Expected to grow: entity heat damage.
 */
public interface HostWorld {
    /** "Not known": a vertical limit a world does not have, a sea level a host does not report, a floor that was not found. */
    int UNKNOWN = Integer.MIN_VALUE;

    /** Answers of {@link #probe} for one column. */
    byte STATE_OPEN = 0, STATE_CLOSED = 1, STATE_UNKNOWN = 2;
    /** Modes of the bulk {@link #place(int, int[], int[], int[], BlockKind[], byte[])}. */
    byte MODE_PLACE = 0, MODE_CONVERT = 1;

    /** Vertical range: blocks exist in [minY, maxY). {@link #UNKNOWN} for a side that has no limit (cubic chunks). */
    int minY();

    int maxY();

    /** Sea level, or {@link #UNKNOWN}. */
    default int seaLevel() {
        return UNKNOWN;
    }

    /**
     * Folder beside this dimension's chunk storage; the store lives in its "typhon" child.
     * Null until the host is moved to the world store (foundation step D).
     */
    default Path saveDirectory() {
        return null;
    }

    /**
     * Whether the 16³ section with these section coordinates is loaded and this thread may touch it.
     * Must not load anything. A section outside a known vertical range is not loaded.
     */
    default boolean loaded(int sectionX, int sectionY, int sectionZ) {
        int y = sectionY << Keys.SECTION_SHIFT;
        if (minY() != UNKNOWN && y + 15 < minY()) return false;
        if (maxY() != UNKNOWN && y >= maxY()) return false;
        return open(sectionX << Keys.SECTION_SHIFT, sectionZ << Keys.SECTION_SHIFT);
    }

    /** Whether the block's section is loaded and no protection forbids changing this block. */
    default boolean open(int x, int y, int z) {
        return open(x, z);
    }

    /**
     * Bulk surface probe. For column i, searches for the floor (the highest block lava cannot push
     * aside: not air, water, lava, vegetation or OTHER) at or below {@code hintY[i] + reach}, down to
     * {@code hintY[i] - reach}; a hint of {@link #UNKNOWN} searches from the top the host knows.
     * {@code state[i]} becomes
     * <ul>
     * <li>{@link #STATE_OPEN}: {@code floorY[i]} and {@code water[i]} (blocks of water standing on the
     * floor) are valid, and nothing solid lies between the floor and what the host knows above it;
     * <li>{@link #STATE_CLOSED}: not loaded, or protected;
     * <li>{@link #STATE_UNKNOWN}: the loaded part was searched and holds no floor, or the sections
     * above are not loaded, so what is over the floor cannot be told.
     * </ul>
     * Nothing may conclude "sky" from an unloaded section. Engines treat CLOSED and UNKNOWN as a wall
     * and ask again later. {@code hintY} may be null (every hint unknown).
     */
    default void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        int min = minY();
        for (int i = 0; i < n; i++) {
            int x = xs[i], z = zs[i];
            if (!open(x, z)) {
                state[i] = STATE_CLOSED;
                continue;
            }
            int y = surfaceY(x, z);
            int bottom = min != UNKNOWN ? min : y - 4096; // a world without a bottom is not searched for ever
            while (y >= bottom && switch (kind(x, y, z)) {
                case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER -> true;
                default -> false;
            }) y--;
            if (y < bottom) {
                state[i] = STATE_UNKNOWN;
                continue;
            }
            floorY[i] = y;
            water[i] = waterDepth(new BlockPos(x, y, z));
            state[i] = STATE_OPEN;
        }
    }

    /**
     * Places n blocks at once. {@link #MODE_PLACE} sets the block; {@link #MODE_CONVERT} turns natural
     * ground into the kind where the host allows it, and silently leaves everything else (nothing solid
     * there, block entities, unbreakable or protected blocks).
     */
    default void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
        for (int i = 0; i < n; i++) {
            if (modes[i] == MODE_CONVERT) {
                switch (kind(xs[i], ys[i], zs[i])) {
                    case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER -> { continue; }
                    default -> { }
                }
            }
            place(xs[i], ys[i], zs[i], kinds[i]);
        }
    }

    // ---- the column API below is replaced by the methods above; it is removed in foundation step D ----

    /** Y of the highest block that is not air in this column; below {@link #minY()} if the column is empty. */
    int surfaceY(int x, int z);

    BlockKind kind(int x, int y, int z);

    /**
     * Blocks of water standing directly on the block at {@code floor}, counted up to the first block that
     * is not water: 0 if the block above it is not water, and whatever stands over the water is not counted.
     */
    default int waterDepth(BlockPos floor) {
        int depth = 0;
        while ((maxY() == UNKNOWN || floor.y() + depth + 1 < maxY()) && kind(floor.x(), floor.y() + depth + 1, floor.z()) == BlockKind.WATER) depth++;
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
}
