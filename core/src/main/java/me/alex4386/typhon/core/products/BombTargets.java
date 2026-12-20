package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.platform.Keys;

import java.util.Arrays;
import java.util.UUID;

/**
 * What bombs can hit in one world besides the ground (products plan P5): the top block a player placed
 * in each column of the loaded chunks, and the players. Hosts report them; the bomb field's event tier
 * reads a copy. Any thread: hosts report roofs from the thread that owns the chunk.
 *
 * <ul>
 * <li>Roofs: the host reports the highest marked block of a column ({@code PlacedBlocks.topY}) whenever
 * a mark changes, every marked column of a chunk as it loads, and forgets a chunk as it unloads. Each
 * comes with its cladding ({@link BombImpact#cladding}) and whether it burns.
 * <li>Players: where each stands and whether something solid is over their head, reported with the
 * viewers.
 * </ul>
 *
 * <p>Roofs are kept by chunk: an unload drops one chunk's columns, and a hit pass copies only the chunks
 * its vents' patterns reach.
 */
public final class BombTargets {
    /** Roofs by chunk, then by column: an unload drops its chunk's columns alone, and a pass copies only the chunks in reach. */
    private final Long2ObjectOpenHashMap<Long2LongOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
    private int roofCount;
    private long version;
    private int players;
    private UUID[] ids = new UUID[0];
    private double[] px = new double[0], py = new double[0], pz = new double[0];
    private boolean[] sheltered = new boolean[0], eligible = new boolean[0];

    /** What {@link #roofAt} answers for a column without a roof. */
    public static final long NO_ROOF = Long.MIN_VALUE;
    private static final long PITCHED = 1L << 16, SPANS = 1L << 17;

    private static long pack(int y, BombImpact.Cladding cladding, boolean burns, boolean pitched, boolean spans) {
        return (long) y << 32 | (spans ? SPANS : 0) | (pitched ? PITCHED : 0) | (long) cladding.ordinal() << 1 | (burns ? 1 : 0);
    }

    /** The top block a player placed in a column: its Y, cladding and whether it burns; flat, and over open space. */
    public void roof(int x, int z, int y, BombImpact.Cladding cladding, boolean burns) {
        roof(x, z, y, cladding, burns, false, true);
    }

    /**
     * The top block a player placed in a column: its Y, cladding, whether it burns, whether it is pitched (stairs:
     * 45°, products plan P7, the shedding of tephra by pitch), and whether it spans open space (the block under it
     * is not ground, so it is a roof that carries what lies on it).
     */
    public synchronized void roof(int x, int z, int y, BombImpact.Cladding cladding, boolean burns, boolean pitched, boolean spans) {
        long chunk = Keys.column(x >> 4, z >> 4), key = Keys.column(x, z), value = pack(y, cladding, burns, pitched, spans);
        Long2LongOpenHashMap columns = chunks.get(chunk);
        if (columns == null) chunks.put(chunk, columns = new Long2LongOpenHashMap());
        if (columns.containsKey(key) && columns.get(key) == value) return;
        if (!columns.containsKey(key)) roofCount++;
        columns.put(key, value);
        version++;
    }

    /** No block a player placed is left in the column. */
    public synchronized void clearRoof(int x, int z) {
        long chunk = Keys.column(x >> 4, z >> 4), key = Keys.column(x, z);
        Long2LongOpenHashMap columns = chunks.get(chunk);
        if (columns == null || !columns.containsKey(key)) return;
        columns.remove(key);
        if (columns.isEmpty()) chunks.remove(chunk);
        roofCount--;
        version++;
    }

    /** A chunk unloaded: its roofs are forgotten until it loads again. Its own columns only. */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        Long2LongOpenHashMap columns = chunks.remove(Keys.column(chunkX, chunkZ));
        if (columns == null) return;
        roofCount -= columns.size();
        version++;
    }

    public synchronized int roofCount() {
        return roofCount;
    }

    /** The roof of a column as reported ({@link #roofY} and the rest read it), or {@link #NO_ROOF}. */
    public synchronized long roofAt(int x, int z) {
        Long2LongOpenHashMap columns = chunks.get(Keys.column(x >> 4, z >> 4));
        if (columns == null) return NO_ROOF;
        long key = Keys.column(x, z);
        return columns.containsKey(key) ? columns.get(key) : NO_ROOF;
    }

    public static int roofY(long roof) {
        return (int) (roof >> 32);
    }

    public static BombImpact.Cladding cladding(long roof) {
        return BombImpact.Cladding.of((int) (roof >>> 1 & 0x7fff));
    }

    /** Pitch of a roof (°): stairs 45, anything else flat. */
    public static double pitchDeg(long roof) {
        return (roof & PITCHED) != 0 ? 45 : 0;
    }

    public static boolean spans(long roof) {
        return (roof & SPANS) != 0;
    }

    /** Whether a column has a roof now. */
    synchronized boolean hasRoof(int x, int z) {
        Long2LongOpenHashMap columns = chunks.get(Keys.column(x >> 4, z >> 4));
        return columns != null && columns.containsKey(Keys.column(x, z));
    }

    /** Changes to the roofs so far: a pass prunes what its targets owe only when this moved. */
    synchronized long version() {
        return version;
    }

    /** Whether anything can be hit: a roof or a player. */
    synchronized boolean any() {
        return roofCount > 0 || players > 0;
    }

    /**
     * The players of the world now: where they stand (blocks), whether something solid is over their head,
     * and whether the punishing layer may lean toward them (products P27a; the host decides: survival or
     * adventure, not flying or gliding, alive, past {@code punishing.targets.respawnGraceSeconds}). Nothing
     * reads {@code eligible} while {@code punishing.enabled} is off.
     */
    public synchronized void players(int n, UUID[] ids, double[] xs, double[] ys, double[] zs, boolean[] sheltered, boolean[] eligible) {
        this.ids = Arrays.copyOf(ids, n);
        this.px = Arrays.copyOf(xs, n);
        this.py = Arrays.copyOf(ys, n);
        this.pz = Arrays.copyOf(zs, n);
        this.sheltered = Arrays.copyOf(sheltered, n);
        this.eligible = Arrays.copyOf(eligible, n);
        this.players = n;
    }

    /**
     * Whether a player the punishing layer may lean toward stands within {@code reachBlocks} (horizontal) of a
     * point: T of the choice tilt ({@code reward.Tilt}, products P27e). A roof is no shelter from a flow or an
     * avalanche, so {@code sheltered} is not read. No allocation.
     */
    public synchronized boolean eligibleWithin(double x, double z, double reachBlocks) {
        double r2 = reachBlocks * reachBlocks;
        for (int i = 0; i < players; i++) {
            if (!eligible[i]) continue;
            double dx = px[i] - x, dz = pz[i] - z;
            if (dx * dx + dz * dz <= r2) return true;
        }
        return false;
    }

    /** A copy for the event tier, taken for one pass. */
    static final class View {
        int roofs;
        int[] rx = new int[0], ry = new int[0], rz = new int[0], cladding = new int[0];
        boolean[] burns = new boolean[0];
        int players;
        UUID[] ids = new UUID[0];
        double[] px = new double[0], py = new double[0], pz = new double[0];
        boolean[] sheltered = new boolean[0];
        /** Whether the punishing layer may lean toward each player ({@link BombTargets#players}). */
        boolean[] eligible = new boolean[0];
        /** Chunks looked at and roofs copied by the last {@link #copy}: its work. */
        int work;
        private final LongArrayList keys = new LongArrayList();
        private final LongOpenHashSet seen = new LongOpenHashSet();
    }

    /**
     * Fills {@code view} with the roofs in the chunks of the boxes (chunk coordinates, four ints each:
     * min x, min z, max x, max z) and the players. The roofs come in chunk order, then column order: the
     * same on every run. The work is the chunks in reach (or the chunks with roofs, whichever is fewer)
     * and their roofs, never the world's.
     */
    synchronized void copy(View view, int[] boxes, int nBoxes) {
        LongArrayList keys = view.keys;
        LongOpenHashSet seen = view.seen;
        keys.clear();
        seen.clear();
        long area = 0;
        for (int b = 0; b < nBoxes; b++) area += (long) (boxes[4 * b + 2] - boxes[4 * b] + 1) * (boxes[4 * b + 3] - boxes[4 * b + 1] + 1);
        int work = 0;
        if (area <= chunks.size()) {
            for (int b = 0; b < nBoxes; b++) {
                for (int cx = boxes[4 * b]; cx <= boxes[4 * b + 2]; cx++) {
                    for (int cz = boxes[4 * b + 1]; cz <= boxes[4 * b + 3]; cz++) {
                        long chunk = Keys.column(cx, cz);
                        work++;
                        if (chunks.containsKey(chunk) && seen.add(chunk)) keys.add(chunk);
                    }
                }
            }
        } else {
            for (long chunk : chunks.keySet()) {
                work++;
                int cx = Keys.columnX(chunk), cz = Keys.columnZ(chunk);
                for (int b = 0; b < nBoxes; b++) {
                    if (cx >= boxes[4 * b] && cx <= boxes[4 * b + 2] && cz >= boxes[4 * b + 1] && cz <= boxes[4 * b + 3]) {
                        keys.add(chunk);
                        break;
                    }
                }
            }
        }
        keys.sort(null);
        int n = 0;
        for (int i = 0; i < keys.size(); i++) n += chunks.get(keys.getLong(i)).size();
        if (view.rx.length < n) {
            int size = Math.max(n, 2 * view.rx.length);
            view.rx = new int[size];
            view.ry = new int[size];
            view.rz = new int[size];
            view.cladding = new int[size];
            view.burns = new boolean[size];
        }
        int r = 0;
        long[] columns = new long[256];
        for (int i = 0; i < keys.size(); i++) {
            Long2LongOpenHashMap map = chunks.get(keys.getLong(i));
            int m = 0;
            if (columns.length < map.size()) columns = new long[map.size()];
            for (long key : map.keySet()) columns[m++] = key;
            Arrays.sort(columns, 0, m);
            for (int j = 0; j < m; j++, r++) {
                long v = map.get(columns[j]);
                view.rx[r] = Keys.columnX(columns[j]);
                view.rz[r] = Keys.columnZ(columns[j]);
                view.ry[r] = (int) (v >> 32);
                view.cladding[r] = (int) (v >>> 1 & 0x7fff);
                view.burns[r] = (v & 1) != 0;
            }
        }
        view.roofs = n;
        view.work = work + n;
        view.players = players;
        view.ids = ids;
        view.px = px;
        view.py = py;
        view.pz = pz;
        view.sheltered = sheltered;
        view.eligible = eligible;
    }
}
