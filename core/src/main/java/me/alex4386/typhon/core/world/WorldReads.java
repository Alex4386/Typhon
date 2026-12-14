package me.alex4386.typhon.core.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayDeque;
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
 * {@link #chunkLoaded}/{@link #chunkUnloaded} (or {@link #sectionLoaded}/{@link #sectionUnloaded}
 * where it loads sections one by one), and {@link #refresh} as a safety net where block changes can
 * be missed: tiles are read again a few at a time, and only columns that really changed are
 * reported. What the core writes itself goes in through {@link #update}.
 * Used from one thread at a time.
 */
public final class WorldReads {
    /** Told when cached columns are dropped, so that an engine can look again (the lava field wakes its cells). */
    public interface Listener {
        void columnInvalidated(int x, int z);

        /** Every column of the tile (chunk) {@code cx, cz}. */
        void tileInvalidated(int cx, int cz);
    }

    /** Told every open floor as it is stored, read from the host or written by the core: what outlives this cache (the surface model). */
    public interface FloorObserver {
        /**
         * @param water blocks of water standing on the floor
         * @param surfaceKind {@code BlockKind} ordinal of the floor block
         */
        void floor(int x, int z, int floorY, int water, byte surfaceKind);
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
        final int cx, cz;
        /** What was found, and the hint each column was asked with: a refresh asks the same way. */
        final int[] floorY = new int[256], water = new int[256], hint = new int[256];
        final byte[] state = new byte[256], kind = new byte[256];
        final long[] valid = new long[4];
        int validCount;
        /** The step at which the tile was made or last refreshed. */
        long stamp;
        /** Dropped from the cache; its place in the refresh order is void. */
        boolean dead;
        float[][] channels;

        Tile(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
        }
    }

    private static final BlockKind[] KINDS = BlockKind.values();

    private final HostWorld world;
    private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
    /** Tiles by the step of their last refresh, oldest first. Dead ones are skipped when met. */
    private final ArrayDeque<Tile> order = new ArrayDeque<>();
    private final List<Channel> channels = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private FloorObserver floorObserver;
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
    private final int[] refreshX = new int[256], refreshZ = new int[256], refreshHint = new int[256],
            refreshFloor = new int[256], refreshWater = new int[256];
    private final byte[] refreshState = new byte[256];

    /**
     * Counters since construction: answers from the cache, answers that needed the host, host probe
     * calls, tiles read again by {@link #refresh} and columns it found changed.
     */
    public long hits, misses, probes, tilesRefreshed, columnsChanged;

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

    /**
     * Whether a player placed the block ({@link HostWorld#built}): asked of the world, not cached. Only
     * for loaded sections; anything else answers false and loads nothing.
     */
    public boolean built(int x, int y, int z) {
        return world.built(x, y, z);
    }

    /** Whether the column is cached, so that reading it costs no host call. */
    public boolean cached(int x, int z) {
        Tile t = tile(x >> 4, z >> 4);
        return t != null && valid(t, index(x, z));
    }

    /** Asks for a column to be read by the next {@link #flush}; nothing happens if it is cached. */
    public void request(int x, int z, int hintY) {
        if (cached(x, z)) return;
        // deferred requests wait a tick, and many cells ask for the same column meanwhile: each is read once
        if (deferred && !pendingKeys.add(Keys.column(x, z))) return;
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

    /** Stands in for a column that is not cached while reads are deferred: closed, as any column nobody may read now. */
    private static final Tile DEFERRED = new Tile(0, 0);

    static {
        Arrays.fill(DEFERRED.state, HostWorld.STATE_CLOSED);
    }

    private boolean deferred;
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet pendingKeys = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /**
     * While deferred, nothing here touches the world: a column that is not cached reads as closed
     * and is requested, {@link #flush} does nothing, and the requests wait for {@link #flushNow} or
     * {@link #flushChunk} on a thread that may read them. This is how the simulation step reads
     * terrain on a thread that owns no chunk.
     */
    public void defer(boolean deferred) {
        this.deferred = deferred;
    }

    public boolean deferred() {
        return deferred;
    }

    /** Columns requested and not read yet. */
    public int pendingColumns() {
        return pending;
    }

    /** The chunks of the columns that wait to be read: each once in a row, not necessarily once in all. */
    public void pendingChunks(java.util.function.LongConsumer chunkKeys) {
        long last = Long.MIN_VALUE;
        for (int i = 0; i < pending; i++) {
            long key = Keys.column(pendingX[i] >> 4, pendingZ[i] >> 4);
            if (key != last) chunkKeys.accept(last = key);
        }
    }

    /** Reads everything requested with one {@link HostWorld#probe}; nothing while reads are deferred. */
    public void flush() {
        if (!deferred) flushNow();
    }

    /** Reads the requested columns of one chunk, whether reads are deferred or not: the caller owns that chunk. */
    public void flushChunk(int cx, int cz) {
        int n = pending, mine = 0, kept = 0;
        if (n == 0) return;
        if (outFloor.length < n) {
            outFloor = new int[pendingX.length];
            outWater = new int[pendingX.length];
            outState = new byte[pendingX.length];
        }
        int[] qx = new int[n], qz = new int[n], qh = new int[n];
        for (int i = 0; i < n; i++) {
            if (pendingX[i] >> 4 == cx && pendingZ[i] >> 4 == cz) {
                pendingKeys.remove(Keys.column(pendingX[i], pendingZ[i]));
                qx[mine] = pendingX[i];
                qz[mine] = pendingZ[i];
                qh[mine++] = pendingHint[i];
            } else {
                pendingX[kept] = pendingX[i];
                pendingZ[kept] = pendingZ[i];
                pendingHint[kept++] = pendingHint[i];
            }
        }
        pending = kept;
        if (mine == 0) return;
        probes++;
        misses += mine;
        world.probe(mine, qx, qz, qh, reach, outFloor, outWater, outState);
        for (int i = 0; i < mine; i++) {
            byte kind = outState[i] == HostWorld.STATE_OPEN ? (byte) world.kind(qx[i], outFloor[i], qz[i]).ordinal() : 0;
            store(qx[i], qz[i], outFloor[i], outWater[i], outState[i], kind, qh[i]);
        }
    }

    /** Reads everything requested with one {@link HostWorld#probe}, whether reads are deferred or not. */
    public void flushNow() {
        int n = pending;
        if (n == 0) return;
        pending = 0;
        pendingKeys.clear();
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
            store(x, z, outFloor[i], outWater[i], outState[i], kind, pendingHint[i]);
        }
    }

    /** Columns read with one probe by {@link #flushNow(me.alex4386.typhon.core.job.StepBudget)}: a tile's worth. */
    static final int FLUSH_BATCH = 256;
    private final int[] batchX = new int[FLUSH_BATCH], batchZ = new int[FLUSH_BATCH], batchHint = new int[FLUSH_BATCH];

    /**
     * {@link #flushNow()} within a budget: the requests are read in the order they came, a probe of
     * {@value #FLUSH_BATCH} columns at a time, a batch at least, then while the budget lasts. What is
     * left waits for the next flush.
     */
    public void flushNow(me.alex4386.typhon.core.job.StepBudget budget) {
        while (pending > 0) {
            int m = Math.min(pending, FLUSH_BATCH);
            System.arraycopy(pendingX, 0, batchX, 0, m);
            System.arraycopy(pendingZ, 0, batchZ, 0, m);
            System.arraycopy(pendingHint, 0, batchHint, 0, m);
            // taken out of the queue before anything is stored: a listener may ask for more
            int rest = pending - m;
            System.arraycopy(pendingX, m, pendingX, 0, rest);
            System.arraycopy(pendingZ, m, pendingZ, 0, rest);
            System.arraycopy(pendingHint, m, pendingHint, 0, rest);
            pending = rest;
            for (int i = 0; i < m; i++) pendingKeys.remove(Keys.column(batchX[i], batchZ[i]));
            if (outFloor.length < m) {
                outFloor = new int[Math.max(m, pendingX.length)];
                outWater = new int[outFloor.length];
                outState = new byte[outFloor.length];
            }
            probes++;
            misses += m;
            world.probe(m, batchX, batchZ, batchHint, reach, outFloor, outWater, outState);
            for (int i = 0; i < m; i++) {
                byte kind = outState[i] == HostWorld.STATE_OPEN ? (byte) world.kind(batchX[i], outFloor[i], batchZ[i]).ordinal() : 0;
                store(batchX[i], batchZ[i], outFloor[i], outWater[i], outState[i], kind, batchHint[i]);
            }
            budget.work(m);
            if (budget.spent()) return;
        }
    }

    private Tile read(int x, int z, int hintY) {
        Tile t = tile(x >> 4, z >> 4);
        if (t != null && valid(t, index(x, z))) {
            hits++;
            return t;
        }
        request(x, z, hintY);
        if (deferred) return DEFERRED;
        // a miss outside a batch: flush what is pending together with this column
        flushNow();
        return tile(x >> 4, z >> 4);
    }

    // ---- writing ----

    /** What the core just wrote to this column itself: the column is open with this floor. Listeners are not told. */
    public void update(int x, int z, int floorY, int water, BlockKind surfaceKind) {
        // a refresh looks from the top where the world has one, around the floor where it has not
        store(x, z, floorY, water, HostWorld.STATE_OPEN, (byte) surfaceKind.ordinal(),
                world.maxY() == HostWorld.UNKNOWN ? floorY : HostWorld.UNKNOWN);
    }

    private void store(int x, int z, int floorY, int water, byte state, byte kind, int hint) {
        Tile t = tileOrNew(x >> 4, z >> 4);
        int i = index(x, z);
        t.floorY[i] = floorY;
        t.water[i] = water;
        t.state[i] = state;
        t.kind[i] = kind;
        t.hint[i] = hint;
        if (!valid(t, i)) {
            t.valid[i >> 6] |= 1L << i;
            t.validCount++;
        }
        if (floorObserver != null && state == HostWorld.STATE_OPEN) floorObserver.floor(x, z, floorY, water, kind);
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

    /**
     * One 16³ section became available (hosts that load sections one by one). Only the columns it can
     * change the answer of are dropped: those cached as closed or unknown, and those whose floor is in
     * the section or just under it.
     */
    public void sectionLoaded(int sx, int sy, int sz) {
        dropSection(sx, sy, sz, true);
    }

    /** One 16³ section is gone: the columns whose floor, or the block on it, was in it are dropped. */
    public void sectionUnloaded(int sx, int sy, int sz) {
        dropSection(sx, sy, sz, false);
    }

    private void dropSection(int sx, int sy, int sz, boolean notOpen) {
        Tile t = tile(sx, sz);
        if (t == null) return;
        int bottom = sy << 4, top = bottom + 15;
        for (int i = 0; i < 256; i++) {
            if (!valid(t, i)) continue;
            // the block on the floor is in the section when the floor is, or is the block under it
            if (t.state[i] == HostWorld.STATE_OPEN ? t.floorY[i] < bottom - 1 || t.floorY[i] > top : !notOpen) continue;
            drop(t, i);
            int x = (sx << 4) + (i & 15), z = (sz << 4) + (i >> 4);
            for (int l = 0; l < listeners.size(); l++) listeners.get(l).columnInvalidated(x, z);
        }
        if (t.validCount == 0 && t.channels == null) {
            long key = Keys.column(sx, sz);
            tiles.remove(key);
            t.dead = true;
            if (lastTile == t) lastTile = null;
        }
    }

    private void dropTile(int cx, int cz) {
        long key = Keys.column(cx, cz);
        Tile t = tiles.remove(key);
        if (t == null) return;
        t.dead = true;
        if (lastTile != null && lastKey == key) lastTile = null;
        for (int l = 0; l < listeners.size(); l++) listeners.get(l).tileInvalidated(cx, cz);
    }

    /** Sets the step that tiles are stamped with from now on (the caller's own counter, e.g. host ticks). */
    public void step(long step) {
        this.step = step;
    }

    /**
     * Safety net for hosts that cannot report every block change: reads again at most {@code maxTiles}
     * of the tiles that were made or last refreshed before {@code olderThanStep}, oldest first, each
     * with one {@link HostWorld#probe} asked the way its columns were asked before. A column that
     * still reads the same costs nothing more; one that changed is stored anew and reported to the
     * listeners ({@link Listener#columnInvalidated}), so that only what stands beside a real change
     * looks again. A tile whose chunk this thread may not touch now keeps its turn for a later call.
     *
     * @return tiles read again
     */
    public int refresh(long olderThanStep, int maxTiles) {
        int done = 0;
        for (int looked = 0, n = order.size(); looked < n && done < maxTiles; looked++) {
            Tile t = order.peek();
            if (t.dead) {
                order.poll();
                continue;
            }
            if (t.stamp >= olderThanStep) break;
            order.poll();
            order.add(t);
            if (refresh(t)) {
                t.stamp = step;
                done++;
            }
        }
        tilesRefreshed += done;
        return done;
    }

    private boolean refresh(Tile t) {
        int n = 0, sectionY = HostWorld.UNKNOWN;
        for (int i = 0; i < 256; i++) {
            if (!valid(t, i)) continue;
            if (sectionY == HostWorld.UNKNOWN && t.state[i] == HostWorld.STATE_OPEN) sectionY = t.floorY[i] >> 4;
            refreshX[n] = (t.cx << 4) + (i & 15);
            refreshZ[n] = (t.cz << 4) + (i >> 4);
            refreshHint[n++] = t.hint[i];
        }
        if (n == 0) return true;
        if (sectionY == HostWorld.UNKNOWN) sectionY = world.minY() == HostWorld.UNKNOWN ? 0 : world.minY() >> 4;
        // not loaded, or another thread's (Folia): every answer would be "closed", and wrong for the thread that owns it
        if (!world.loaded(t.cx, sectionY, t.cz)) return false;
        probes++;
        world.probe(n, refreshX, refreshZ, refreshHint, reach, refreshFloor, refreshWater, refreshState);
        for (int j = 0; j < n; j++) {
            int x = refreshX[j], z = refreshZ[j], i = index(x, z);
            byte state = refreshState[j];
            boolean open = state == HostWorld.STATE_OPEN;
            byte kind = open ? (byte) world.kind(x, refreshFloor[j], z).ordinal() : 0;
            if (state == t.state[i] && (!open || refreshFloor[j] == t.floorY[i] && refreshWater[j] == t.water[i] && kind == t.kind[i]))
                continue;
            drop(t, i); // its channels described the column as it was
            store(x, z, refreshFloor[j], refreshWater[j], state, kind, refreshHint[j]);
            columnsChanged++;
            for (int l = 0; l < listeners.size(); l++) listeners.get(l).columnInvalidated(x, z);
        }
        return true;
    }

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    /** Tells the floor observer a column again that is cached and open; false if it is not. Reads nothing from the host. */
    public boolean tell(int x, int z) {
        Tile t = tile(x >> 4, z >> 4);
        int i = index(x, z);
        if (t == null || !valid(t, i) || t.state[i] != HostWorld.STATE_OPEN) return false;
        if (floorObserver != null) floorObserver.floor(x, z, t.floorY[i], t.water[i], t.kind[i]);
        return true;
    }

    /** Sets who is told every open floor this cache stores. */
    public void observe(FloorObserver observer) {
        floorObserver = observer;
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
            tiles.put(key, t = new Tile(cx, cz));
            t.stamp = step;
            // where nothing is ever refreshed the dead are not met at the head: sweep them out now and then
            if (order.size() > 2 * tiles.size() + 64) order.removeIf(tile -> tile.dead);
            order.add(t);
            lastKey = key;
            lastTile = t;
        }
        return t;
    }
}
