package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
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
 */
public final class BombTargets {
    private final Long2LongOpenHashMap roofs = new Long2LongOpenHashMap();
    private long version;
    private int players;
    private UUID[] ids = new UUID[0];
    private double[] px = new double[0], py = new double[0], pz = new double[0];
    private boolean[] sheltered = new boolean[0];

    private static long pack(int y, BombImpact.Cladding cladding, boolean burns) {
        return (long) y << 32 | (long) cladding.ordinal() << 1 | (burns ? 1 : 0);
    }

    /** The top block a player placed in a column: its Y, cladding and whether it burns. */
    public synchronized void roof(int x, int z, int y, BombImpact.Cladding cladding, boolean burns) {
        long key = Keys.column(x, z), value = pack(y, cladding, burns);
        if (roofs.containsKey(key) && roofs.get(key) == value) return;
        roofs.put(key, value);
        version++;
    }

    /** No block a player placed is left in the column. */
    public synchronized void clearRoof(int x, int z) {
        if (roofs.containsKey(Keys.column(x, z))) {
            roofs.remove(Keys.column(x, z));
            version++;
        }
    }

    /** A chunk unloaded: its roofs are forgotten until it loads again. */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        boolean any = roofs.long2LongEntrySet().removeIf(e -> Keys.columnX(e.getLongKey()) >> 4 == chunkX
                && Keys.columnZ(e.getLongKey()) >> 4 == chunkZ);
        if (any) version++;
    }

    public synchronized int roofCount() {
        return roofs.size();
    }

    /** The players of the world now: where they stand (blocks) and whether something solid is over their head. */
    public synchronized void players(int n, UUID[] ids, double[] xs, double[] ys, double[] zs, boolean[] sheltered) {
        this.ids = Arrays.copyOf(ids, n);
        this.px = Arrays.copyOf(xs, n);
        this.py = Arrays.copyOf(ys, n);
        this.pz = Arrays.copyOf(zs, n);
        this.sheltered = Arrays.copyOf(sheltered, n);
        this.players = n;
    }

    /** A copy for the event tier: taken again only when something changed. */
    static final class View {
        long version = -1;
        int roofs;
        int[] rx = new int[0], ry = new int[0], rz = new int[0], cladding = new int[0];
        boolean[] burns = new boolean[0];
        int players;
        UUID[] ids = new UUID[0];
        double[] px = new double[0], py = new double[0], pz = new double[0];
        boolean[] sheltered = new boolean[0];
    }

    /** Fills {@code view} with the roofs (when they changed, in column order: the same on every run) and the players. */
    synchronized void copy(View view) {
        if (view.version != version) {
            long[] keys = roofs.keySet().toLongArray();
            Arrays.sort(keys);
            int n = keys.length;
            if (view.rx.length < n) {
                view.rx = new int[n];
                view.ry = new int[n];
                view.rz = new int[n];
                view.cladding = new int[n];
                view.burns = new boolean[n];
            }
            for (int i = 0; i < n; i++) {
                long v = roofs.get(keys[i]);
                view.rx[i] = Keys.columnX(keys[i]);
                view.rz[i] = Keys.columnZ(keys[i]);
                view.ry[i] = (int) (v >> 32);
                view.cladding[i] = (int) (v >>> 1 & 0x7fff);
                view.burns[i] = (v & 1) != 0;
            }
            view.roofs = n;
            view.version = version;
        }
        view.players = players;
        view.ids = ids;
        view.px = px;
        view.py = py;
        view.pz = pz;
        view.sheltered = sheltered;
    }
}
