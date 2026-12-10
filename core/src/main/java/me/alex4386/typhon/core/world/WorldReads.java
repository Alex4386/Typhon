package me.alex4386.typhon.core.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The cache of what engines read from a world, one per world and shared by every engine. Tiles of
 * 16×16 columns hold the surface of each column as the last probe found it: floor, water standing
 * on it, state and the kind of the floor block. Later engines add named channels of their own.
 *
 * <p>A column holds one surface. An engine that wants the surface at another level (a cave under
 * the one cached) calls {@link #invalidate} and asks again with its hint.
 *
 * <p>The host invalidates: {@link #blockChanged} for every block change it can see,
 * {@link #chunkLoaded}/{@link #chunkUnloaded}, and {@link #expire} as a safety net where block
 * changes can be missed. What the core writes itself goes in through {@link #update}.
 * Used from one thread at a time.
 */
public final class WorldReads {
    /** Told when cached columns are dropped, so that an engine can look again (the lava field wakes its cells). */
    public interface Listener {
        void columnInvalidated(int x, int z);

        /** Every column of the tile (chunk) {@code cx, cz}. */
        void tileInvalidated(int cx, int cz);
    }

    /** One named value per column, cached with the surface: dropped when the column is. NaN = not set. */
    public final class Channel {
        public final String name;
        private final int index;

        private Channel(String name, int index) {
            this.name = name;
            this.index = index;
        }

        public float get(int x, int z) {
            Tile t = tile(x >> 4, z >> 4);
            if (t == null || t.channels == null || index >= t.channels.length || t.channels[index] == null) return Float.NaN;
            return t.channels[index][index(x, z)];
        }

        public void set(int x, int z, float value) {
            Tile t = tileOrNew(x >> 4, z >> 4);
            if (t.channels == null || index >= t.channels.length)
                t.channels = t.channels == null ? new float[channels.size()][] : Arrays.copyOf(t.channels, channels.size());
            float[] values = t.channels[index];
            if (values == null) Arrays.fill(values = t.channels[index] = new float[256], Float.NaN);
            values[index(x, z)] = value;
        }
    }

    private static final class Tile {
        final int[] floorY = new int[256], water = new int[256];
        final byte[] state = new byte[256], kind = new byte[256];
        final long[] valid = new long[4];
        int validCount;
        /** The step of the oldest read still held. */
        long readStep;
        float[][] channels;
    }

    private static final BlockKind[] KINDS = BlockKind.values();

    private final HostWorld world;
    private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
    private final List<Channel> channels = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    /** How far above and below a hint a probe searches (blocks). */
    private final int reach;

    // the tile asked last: most reads come in runs inside one tile
    private long lastKey;
    private Tile lastTile;

    private long step;

    // requested columns, waiting for flush()
    private int pending;
    private int[] pendingX = new int[64], pendingZ = new int[64], pendingHint = new int[64];
    private int[] outFloor = new int[64], outWater = new int[64];
    private byte[] outState = new byte[64];

    /** Counters since construction: answers from the cache, answers that needed the host, and host probe calls. */
    public long hits, misses, probes;

    public WorldReads(HostWorld world) {
        this(world, 32);
    }

    /** @param reach how far above and below a hinted Y a probe searches (blocks) */
    public WorldReads(HostWorld world, int reach) {
        this.world = world;
        this.reach = reach;
    }

    public HostWorld world() {
        return world;
    }

    // ---- reading ----

    /**
     * Y of the floor of this column, or {@link HostWorld#UNKNOWN} if the column is not open.
     * Asks the host if the column is not cached; {@code hintY} is where to look
     * ({@link HostWorld#UNKNOWN}: from the top the host knows).
     */
    public int floorY(int x, int z, int hintY) {
        Tile t = read(x, z, hintY);
        int i = index(x, z);
        return t.state[i] == HostWorld.STATE_OPEN ? t.floorY[i] : HostWorld.UNKNOWN;
    }

    /** Blocks of water standing on the floor; 0 if the column is not open. */
    public int water(int x, int z) {
        Tile t = read(x, z, HostWorld.UNKNOWN);
        int i = index(x, z);
        return t.state[i] == HostWorld.STATE_OPEN ? t.water[i] : 0;
    }

    /** {@link HostWorld#STATE_OPEN}, {@code STATE_CLOSED} or {@code STATE_UNKNOWN}. */
    public byte state(int x, int z) {
        return read(x, z, HostWorld.UNKNOWN).state[index(x, z)];
    }

    /** Kind of the floor block, or null if the column is not open. */
    public BlockKind surfaceKind(int x, int z) {
        Tile t = read(x, z, HostWorld.UNKNOWN);
        int i = index(x, z);
        return t.state[i] == HostWorld.STATE_OPEN ? KINDS[t.kind[i]] : null;
    }

    /** Whether the column is cached, so that reading it costs no host call. */
    public boolean cached(int x, int z) {
        Tile t = tile(x >> 4, z >> 4);
        return t != null && valid(t, index(x, z));
    }

    /** Asks for a column to be read by the next {@link #flush}; nothing happens if it is cached. */
    public void request(int x, int z, int hintY) {
        if (cached(x, z)) return;
        if (pending == pendingX.length) {
            int size = pending * 2;
            pendingX = Arrays.copyOf(pendingX, size);
            pendingZ = Arrays.copyOf(pendingZ, size);
            pendingHint = Arrays.copyOf(pendingHint, size);
        }
        pendingX[pending] = x;
        pendingZ[pending] = z;
        pendingHint[pending++] = hintY;
    }

    /** Reads everything requested with one {@link HostWorld#probe}. */
    public void flush() {
        int n = pending;
        if (n == 0) return;
        pending = 0;
        if (outFloor.length < n) {
            outFloor = new int[pendingX.length];
            outWater = new int[pendingX.length];
            outState = new byte[pendingX.length];
        }
        probes++;
        misses += n;
        world.probe(n, pendingX, pendingZ, pendingHint, reach, outFloor, outWater, outState);
        for (int i = 0; i < n; i++) {
            int x = pendingX[i], z = pendingZ[i];
            byte kind = outState[i] == HostWorld.STATE_OPEN ? (byte) world.kind(x, outFloor[i], z).ordinal() : 0;
            store(x, z, outFloor[i], outWater[i], outState[i], kind);
        }
    }

    private Tile read(int x, int z, int hintY) {
        Tile t = tile(x >> 4, z >> 4);
        if (t != null && valid(t, index(x, z))) {
            hits++;
            return t;
        }
        // a miss outside a batch: flush what is pending together with this column
        request(x, z, hintY);
        flush();
        return tile(x >> 4, z >> 4);
    }

    // ---- writing ----

    /** What the core just wrote to this column itself: the column is open with this floor. Listeners are not told. */
    public void update(int x, int z, int floorY, int water, BlockKind surfaceKind) {
        store(x, z, floorY, water, HostWorld.STATE_OPEN, (byte) surfaceKind.ordinal());
    }

    private void store(int x, int z, int floorY, int water, byte state, byte kind) {
        Tile t = tileOrNew(x >> 4, z >> 4);
        int i = index(x, z);
        t.floorY[i] = floorY;
        t.water[i] = water;
        t.state[i] = state;
        t.kind[i] = kind;
        if (!valid(t, i)) {
            t.valid[i >> 6] |= 1L << i;
            if (t.validCount++ == 0) t.readStep = step;
        }
    }

    // ---- invalidation ----

    /**
     * A block changed. Drops the column if the change can alter its surface: at or above the block
     * under the floor, or anywhere when no floor is known.
     */
    public void blockChanged(int x, int y, int z) {
        Tile t = tile(x >> 4, z >> 4);
        if (t == null) return;
        int i = index(x, z);
        if (!valid(t, i)) return;
        if (t.state[i] == HostWorld.STATE_OPEN && y < t.floorY[i] - 1) return;
        drop(t, i);
        for (int l = 0; l < listeners.size(); l++) listeners.get(l).columnInvalidated(x, z);
    }

    /** Drops one column, whatever changed. */
    public void invalidate(int x, int z) {
        Tile t = tile(x >> 4, z >> 4);
        if (t == null) return;
        int i = index(x, z);
        if (!valid(t, i)) return;
        drop(t, i);
        for (int l = 0; l < listeners.size(); l++) listeners.get(l).columnInvalidated(x, z);
    }

    private static void drop(Tile t, int i) {
        t.valid[i >> 6] &= ~(1L << i);
        t.validCount--;
        if (t.channels != null) for (float[] values : t.channels) if (values != null) values[i] = Float.NaN;
    }

    /** The chunk became available: columns cached as closed or unknown there may be open now. */
    public void chunkLoaded(int cx, int cz) {
        dropTile(cx, cz);
    }

    public void chunkUnloaded(int cx, int cz) {
        dropTile(cx, cz);
    }

    private void dropTile(int cx, int cz) {
        long key = Keys.column(cx, cz);
        if (tiles.remove(key) == null) return;
        if (lastTile != null && lastKey == key) lastTile = null;
        for (int l = 0; l < listeners.size(); l++) listeners.get(l).tileInvalidated(cx, cz);
    }

    /** Sets the step that reads are stamped with from now on (the caller's own counter). */
    public void step(long step) {
        this.step = step;
    }

    /**
     * Safety net for hosts that cannot report every block change: drops every tile whose oldest read
     * was made before {@code olderThanStep}.
     */
    public void expire(long olderThanStep) {
        for (ObjectIterator<Long2ObjectOpenHashMap.Entry<Tile>> it = tiles.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Long2ObjectOpenHashMap.Entry<Tile> e = it.next();
            if (e.getValue().readStep >= olderThanStep) continue;
            long key = e.getLongKey();
            it.remove();
            if (lastTile != null && lastKey == key) lastTile = null;
            for (int l = 0; l < listeners.size(); l++)
                listeners.get(l).tileInvalidated(Keys.columnX(key), Keys.columnZ(key));
        }
    }

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    /** Tiles held. */
    public int tiles() {
        return tiles.size();
    }

    // ---- channels ----

    /** The channel of that name, created on first use. Extension point for later engines (aquifer level, …). */
    public Channel channel(String name) {
        for (Channel c : channels) if (c.name.equals(name)) return c;
        Channel c = new Channel(name, channels.size());
        channels.add(c);
        return c;
    }

    // ---- tiles ----

    private static int index(int x, int z) {
        return (z & 15) << 4 | (x & 15);
    }

    private static boolean valid(Tile t, int i) {
        return (t.valid[i >> 6] & 1L << i) != 0;
    }

    private Tile tile(int cx, int cz) {
        long key = Keys.column(cx, cz);
        if (lastTile != null && lastKey == key) return lastTile;
        Tile t = tiles.get(key);
        if (t != null) {
            lastKey = key;
            lastTile = t;
        }
        return t;
    }

    private Tile tileOrNew(int cx, int cz) {
        Tile t = tile(cx, cz);
        if (t == null) {
            long key = Keys.column(cx, cz);
            tiles.put(key, t = new Tile());
            lastKey = key;
            lastTile = t;
        }
        return t;
    }
}
