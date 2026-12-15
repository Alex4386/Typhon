package me.alex4386.typhon.core.products.pdc;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

/**
 * The glass players placed in one world (products plan P13c): per column, each glass block or pane with the faces it
 * shows. Hosts report a column whenever a placed block in it or beside it changes, and every marked column of a chunk as
 * it loads; a chunk is forgotten as it unloads. The density currents read it as they book a column ({@link Pdc}). Any
 * thread: hosts report from the thread that owns the chunk.
 *
 * <p>A face is shown where the block can take the flow on it: every side of a glass block, the two broad sides of a pane
 * that runs along one axis, every side of a pane standing alone or at a corner. Whether something stands in front of a
 * face is not kept here: {@link Pdc} looks at the floor of the column in front.
 */
public final class Windows {
    /** Faces, as bits of an entry: toward +x, −x, +z, −z. */
    public static final int EAST = 1, WEST = 2, SOUTH = 4, NORTH = 8, ALL = EAST | WEST | SOUTH | NORTH;

    /** An entry: the block's y, its faces, whether it is a pane. */
    public static int entry(int y, int faces, boolean pane) {
        return y << 5 | (faces & ALL) << 1 | (pane ? 1 : 0);
    }

    public static int y(int entry) {
        return entry >> 5;
    }

    public static int faces(int entry) {
        return entry >> 1 & ALL;
    }

    public static boolean pane(int entry) {
        return (entry & 1) != 0;
    }

    /** The face of a block that looks toward (stepX, stepZ), one of them ±1 and the other 0. */
    public static int face(int stepX, int stepZ) {
        if (stepX > 0) return EAST;
        if (stepX < 0) return WEST;
        if (stepZ > 0) return SOUTH;
        return NORTH;
    }

    /** The faces a pane shows: its broad sides where it runs along one axis, every side where it stands alone or turns a corner. */
    public static int paneFaces(boolean east, boolean west, boolean south, boolean north) {
        boolean alongX = east || west, alongZ = south || north;
        if (alongX && !alongZ) return SOUTH | NORTH;
        if (alongZ && !alongX) return EAST | WEST;
        return ALL;
    }

    /** Columns by chunk: an unload drops its chunk's columns alone. */
    private final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<int[]>> chunks = new Long2ObjectOpenHashMap<>();
    private volatile int columns;

    /** The glass of a column, as {@link #entry} values; empty or null: none is left. */
    public synchronized void column(int x, int z, int[] entries) {
        long chunk = Keys.column(x >> 4, z >> 4), key = Keys.column(x, z);
        Long2ObjectOpenHashMap<int[]> of = chunks.get(chunk);
        if (entries == null || entries.length == 0) {
            if (of == null || of.remove(key) == null) return;
            if (of.isEmpty()) chunks.remove(chunk);
            columns--;
            return;
        }
        if (of == null) chunks.put(chunk, of = new Long2ObjectOpenHashMap<>());
        if (of.put(key, entries.clone()) == null) columns++;
    }

    /** A chunk unloaded: its glass is forgotten until it loads again. */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        Long2ObjectOpenHashMap<int[]> of = chunks.remove(Keys.column(chunkX, chunkZ));
        if (of != null) columns -= of.size();
    }

    /** The glass of a column, or null where it has none. The array is the registry's own: read it, do not change it. */
    public int[] at(int x, int z) {
        if (columns == 0) return null; // a world without glass takes no lock
        synchronized (this) {
            Long2ObjectOpenHashMap<int[]> of = chunks.get(Keys.column(x >> 4, z >> 4));
            return of == null ? null : of.get(Keys.column(x, z));
        }
    }

    /** Columns with glass known now. */
    public int columns() {
        return columns;
    }
}
