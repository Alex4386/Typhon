package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.job.StepBudget;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette;

import java.util.Arrays;
import java.util.function.LongConsumer;

/**
 * Every block the engines of one world write, under one budget ({@code world.blockWrites} per tick).
 * Engines queue writes while they step, which touches no world; the writes of a chunk are made by
 * {@link #flush} on a thread that owns the chunk, and each one is answered through the
 * {@link Receipt} of its class: made, or refused.
 *
 * <p>Nothing is kept for chunks that are not loaded: a write whose block is not open when its
 * chunk is flushed is refused, and its writer finds it again when it next compares what it wants
 * with what it has drawn.
 *
 * <p>Each class has a guaranteed share of the budget; what a class did not ask for goes to the
 * others. Shares are performance constants (flagged in the design's table of chosen constants).
 * Used under the world lock.
 */
public final class BlockWriter {
    /**
     * Write classes. DEPOSIT: what the products leave on the ground ({@code deposit.DepositLedger}).
     * MOVE: block columns the ground's deformation raises or lowers ({@code plumbing.DeformationWriter}).
     */
    public static final int LAVA = 0, MAGMA = 1, FEATURE = 2, ALTER = 3, DEPOSIT = 4, MOVE = 5, CLASSES = 6;
    public static final String[] NAMES = {"lava", "magma", "feature", "alter", "deposit", "move"};
    /**
     * Guaranteed share of {@code world.blockWrites} per class. DEPOSIT's eighth was taken half from
     * LAVA and half from MAGMA (products plan, D11), and MOVE's sixteenth the same way (products P20c);
     * all are estimates to tune against the tick guard.
     */
    public static final double[] SHARE = {0.40625, 0.15625, 0.125, 0.125, 0.125, 0.0625};

    /**
     * Modes beyond those of {@link HostWorld#place}; the host sees {@link HostWorld#MODE_PLACE} for
     * all of them once the writer has checked the block.
     * <ul>
     * <li>{@link #MODE_NATURAL}: only {@link HostWorld#convertible} ground;
     * <li>{@link #MODE_OWN}: only a block that still is lava or molten crust (one the writer drew);
     * <li>{@link #MODE_FILL}: only air;
     * <li>{@link #MODE_DRY}: only water;
     * <li>{@link #MODE_ALTER}: an alteration, the kind byte is the {@code Alteration} ordinal.
     * </ul>
     * {@link HostWorld#MODE_PLACE} is checked for a loaded section only (the lava fields look at
     * protection when they read a column); every other mode also needs {@link HostWorld#open}.
     */
    public static final byte MODE_NATURAL = 16, MODE_OWN = 18, MODE_FILL = 19, MODE_DRY = 20, MODE_ALTER = 21;
    /** Only air standing on sulfur or on a sulfur spike (a spike on its crust, a second segment on the first). */
    public static final byte MODE_SPIKE = 22;
    /** Air or {@link HostWorld#convertible} ground: a block of a pool, dug the first time and refilled after that. */
    public static final byte MODE_POOL = 23;
    /** {@link HostWorld#buriable} over a block that is not air or water: a deposit that settles on the floor, in the open or under standing water, and buries grass or a snow layer. */
    public static final byte MODE_COVER = 24;
    /**
     * A column move ({@link #move}): the host's {@link HostWorld#shiftColumn} from the insertion point
     * the writer finds under the queued Y. The kind byte is the move's dy.
     */
    public static final byte MODE_MOVE = 25;
    /** The most blocks one queued move shifts a column by: what the kind byte of the queue holds (storage limit). */
    public static final int MOVE_MAX = 127;
    /**
     * Blocks under the queued Y that a move looks down for its insertion point, past builds, plants
     * and block entities; a column with none that near is refused (presentation, flagged).
     */
    public static final int MOVE_SEARCH = 64;

    /** What a move must not cut through: a block of a drawn magma body ({@code express.BlockExpression#shown}). */
    public interface MoveGuard {
        boolean body(int x, int y, int z);
    }

    /** Told of every queued write once its chunk was flushed. Called on the flushing thread, under the world lock. */
    public interface Receipt {
        /**
         * @param kind ordinal of the {@code BlockKind} written, or of the {@code Alteration} for {@link #MODE_ALTER}
         * @param done false: the block was not open, or was not what the mode asks for; nothing was changed
         */
        void written(int x, int y, int z, int kind, byte mode, boolean done);
    }

    private static final class Chunk {
        /** Writes before {@code head} are made; those from it on wait (a flush the budget cut short). */
        int head, n;
        int[] x = new int[16], y = new int[16], z = new int[16];
        byte[] kind = new byte[16], mode = new byte[16], cls = new byte[16], axis = new byte[16], silica = new byte[16];

        void add(int cls, int bx, int by, int bz, int kindOrOp, byte mode, byte axis, byte silica) {
            if (n == x.length) {
                int size = n * 2;
                x = Arrays.copyOf(x, size);
                y = Arrays.copyOf(y, size);
                z = Arrays.copyOf(z, size);
                kind = Arrays.copyOf(kind, size);
                this.mode = Arrays.copyOf(this.mode, size);
                this.cls = Arrays.copyOf(this.cls, size);
                this.axis = Arrays.copyOf(this.axis, size);
                this.silica = Arrays.copyOf(this.silica, size);
            }
            x[n] = bx;
            y[n] = by;
            z[n] = bz;
            kind[n] = (byte) kindOrOp;
            this.mode[n] = mode;
            this.axis[n] = axis;
            this.silica[n] = silica;
            this.cls[n++] = (byte) cls;
        }
    }

    private static final BlockKind[] KINDS = BlockKind.values();
    private static final int LAVA_ORDINAL = BlockKind.LAVA.ordinal(), CRUST_ORDINAL = BlockKind.MOLTEN_CRUST.ordinal();

    private final Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
    private final Receipt[] receipts = new Receipt[CLASSES];
    private MoveGuard guard;
    private int limit = Integer.MAX_VALUE;
    /** Blocks queued this tick, and what each class asked for in the tick before (queued plus what it said it left). */
    private final int[] used = new int[CLASSES], wanted = new int[CLASSES], demand = new int[CLASSES];
    private int usedTotal;
    private final long[] written = new long[CLASSES], refused = new long[CLASSES];
    /** The most blocks any tick queued so far: what tests hold against the limit. */
    public int peakPerTick;

    // scratch of flush
    private int[] px = new int[64], py = new int[64], pz = new int[64], ax = new int[64], ay = new int[64], az = new int[64];
    private BlockKind[] pk = new BlockKind[64];
    private byte[] pm = new byte[64], pa = new byte[64], ps = new byte[64], ao = new byte[64];
    private boolean[] done = new boolean[64];
    private int[] my = new int[64];

    /** A tick begins: {@code limit} blocks ({@code world.blockWrites}) may be queued until the next. */
    public void newTick(int limit) {
        this.limit = Math.max(0, limit);
        peakPerTick = Math.max(peakPerTick, usedTotal);
        for (int c = 0; c < CLASSES; c++) {
            wanted[c] = used[c] + demand[c];
            used[c] = demand[c] = 0;
        }
        usedTotal = 0;
    }

    public int limit() {
        return limit;
    }

    public void receipt(int cls, Receipt receipt) {
        receipts[cls] = receipt;
    }

    /** What moves must not cut through; null: nothing. */
    public void guard(MoveGuard guard) {
        this.guard = guard;
    }

    private int share(int cls) {
        return (int) Math.ceil(limit * SHARE[cls]);
    }

    /**
     * Blocks this class may still queue this tick: the budget less what is queued and less what the
     * other classes are still expected to take of their own shares (what they asked for in the last
     * tick, at most their share). A class that asks for nothing leaves its share to the others; one
     * that starts asking has its share from the next tick on.
     *
     * <p>Alterations are the one class that does not take what the others leave while any of them
     * still wants it: they have their share, and beyond it only what nobody asked for. Rock beside
     * lava can be baked a tick later; lava that is not drawn cannot be seen.
     */
    public int allowance(int cls) {
        if (limit == Integer.MAX_VALUE) return Integer.MAX_VALUE;
        int left = limit - usedTotal;
        if (cls == ALTER) {
            int spare = left;
            for (int o = 0; o < CLASSES; o++) if (o != cls) spare -= Math.max(0, wanted[o] - used[o]);
            return Math.max(0, Math.min(left, Math.max(spare, share(cls) - used[cls])));
        }
        for (int o = 0; o < CLASSES; o++) if (o != cls) left -= Math.max(0, Math.min(share(o), wanted[o]) - used[o]);
        return Math.max(0, left);
    }

    /** A class had this many more blocks to write than its allowance let it: counted as asked for. */
    public void unmet(int cls, int blocks) {
        demand[cls] += Math.max(0, blocks);
    }

    /** Queues one block. The allowance is the caller's to respect ({@link #allowance}). */
    public void place(int cls, int x, int y, int z, BlockKind kind, byte mode) {
        add(cls, x, y, z, kind.ordinal(), mode, HostWorld.AXIS_Y, NONE);
    }

    /** {@link #place}, with the block's axis ({@link HostWorld#AXIS_Y} and the others), for a block that has one. */
    public void place(int cls, int x, int y, int z, BlockKind kind, byte mode, byte axis) {
        add(cls, x, y, z, kind.ordinal(), mode, axis, NONE);
    }

    /** {@link #place}, with the block's axis and the silica class of its composition, for a kind whose block depends on it. */
    public void place(int cls, int x, int y, int z, BlockKind kind, byte mode, byte axis, Palette.SilicaClass silica) {
        add(cls, x, y, z, kind.ordinal(), mode, axis, (byte) silica.ordinal());
    }

    private static final byte NONE = (byte) Palette.SilicaClass.NONE.ordinal();

    /** Queues one alteration: {@code op} is the ordinal of an {@code express.Alteration}. */
    public void alter(int cls, int x, int y, int z, int op) {
        add(cls, x, y, z, op, MODE_ALTER, HostWorld.AXIS_Y, NONE);
    }

    /**
     * Queues a column move in the {@link #MOVE} class: the column at x, z rises (dy &gt; 0) or sinks by
     * dy, from the highest block at or under {@code startY} that is natural ground ({@link HostWorld#convertible})
     * and no block of a drawn magma body, looked for over {@link #MOVE_SEARCH} blocks
     * ({@link HostWorld#shiftColumn}). It is charged {@code blocks}, the blocks it is expected to set.
     * The receipt names the insertion point as its Y and dy as its kind; a refused move names startY.
     */
    public void move(int x, int startY, int z, int dy, int blocks) {
        if (dy == 0 || Math.abs(dy) > MOVE_MAX) throw new IllegalArgumentException("a move of " + dy + " blocks");
        add(MOVE, x, startY, z, dy, MODE_MOVE, HostWorld.AXIS_Y, NONE, Math.max(1, blocks));
    }

    private void add(int cls, int x, int y, int z, int kindOrOp, byte mode, byte axis, byte silica) {
        add(cls, x, y, z, kindOrOp, mode, axis, silica, 1);
    }

    private void add(int cls, int x, int y, int z, int kindOrOp, byte mode, byte axis, byte silica, int blocks) {
        long key = Keys.column(x >> 4, z >> 4);
        Chunk chunk = chunks.get(key);
        if (chunk == null) chunks.put(key, chunk = new Chunk());
        chunk.add(cls, x, y, z, kindOrOp, mode, axis, silica);
        used[cls] += blocks;
        usedTotal += blocks;
    }

    /** Blocks queued since the tick began, of all classes and of one. */
    public int queuedThisTick() {
        return usedTotal;
    }

    public int queuedThisTick(int cls) {
        return used[cls];
    }

    /** Chunks with queued writes. */
    public int pending() {
        return chunks.size();
    }

    public boolean pending(long chunkKey) {
        return chunks.containsKey(chunkKey);
    }

    public void pendingChunks(LongConsumer chunkKeys) {
        for (long key : chunks.keySet()) chunkKeys.accept(key);
    }

    /** Blocks written, and writes refused, since the writer was made. */
    public long written() {
        long sum = 0;
        for (long w : written) sum += w;
        return sum;
    }

    public long written(int cls) {
        return written[cls];
    }

    public long refused(int cls) {
        return refused[cls];
    }

    private void grow(int n) {
        if (px.length >= n) return;
        int size = Math.max(n, px.length * 2);
        px = new int[size];
        py = new int[size];
        pz = new int[size];
        ax = new int[size];
        ay = new int[size];
        az = new int[size];
        pk = new BlockKind[size];
        pm = new byte[size];
        pa = new byte[size];
        ps = new byte[size];
        ao = new byte[size];
        done = new boolean[size];
        my = new int[size];
    }

    /**
     * Makes the queued writes of one chunk: one {@link HostWorld#place} and one {@link HostWorld#alter},
     * then the receipts in the order the writes were queued. The caller owns the chunk.
     */
    public void flush(int chunkX, int chunkZ, HostWorld world) {
        flush(chunkX, chunkZ, world, null);
    }

    /** Writes made per batch of a budgeted flush, between looks at the budget. */
    static final int BATCH = 32;
    /** Work units a write is charged: a host's block write with its checks is a few µs. */
    static final int WRITE_UNITS = 4;

    /**
     * {@link #flush(int, int, HostWorld)} within a budget: the writes go in batches of
     * {@value #BATCH} in the order they were queued, and those the budget does not reach stay queued
     * for the next flush.
     *
     * @param budget null for no limit
     * @return true when the chunk has nothing left queued
     */
    public boolean flush(int chunkX, int chunkZ, HostWorld world, StepBudget budget) {
        long key = Keys.column(chunkX, chunkZ);
        Chunk chunk = chunks.get(key);
        if (chunk == null) return true;
        while (chunk.head < chunk.n) {
            if (budget != null && budget.spent()) return false;
            int from = chunk.head, to = budget == null ? chunk.n : Math.min(chunk.n, from + BATCH);
            int moved = flush(chunk, chunkX, chunkZ, world, from, to);
            chunk.head = to;
            if (budget != null) budget.work((to - from + moved) * WRITE_UNITS);
        }
        chunks.remove(key);
        return true;
    }

    /** Writes [from, to) of a chunk's queue, in order; answers the blocks the moves among them set. */
    private int flush(Chunk chunk, int chunkX, int chunkZ, HostWorld world, int from, int to) {
        int places = 0, alters = 0, moved = 0;
        grow(to - from);
        int lastSection = Integer.MIN_VALUE;
        boolean sectionLoaded = false;
        for (int i = from; i < to; i++) {
            int x = chunk.x[i], y = chunk.y[i], z = chunk.z[i];
            byte mode = chunk.mode[i];
            if (mode == MODE_MOVE) {
                // in the order queued: what was queued before goes into the world first, and moves with the column
                if (places > 0) world.place(places, px, py, pz, pk, pm, pa, ps);
                if (alters > 0) world.alter(alters, ax, ay, az, ao);
                places = alters = 0;
                int dy = chunk.kind[i], at = insertion(world, x, y, z);
                int top = at == HostWorld.UNKNOWN ? HostWorld.UNKNOWN : world.shiftColumn(x, z, at, dy);
                done[i - from] = top != HostWorld.UNKNOWN;
                my[i - from] = done[i - from] ? at : y;
                if (done[i - from]) moved += top - at + Math.abs(dy); // the blocks it set
                lastSection = Integer.MIN_VALUE; // the move may have changed what is loaded where it looked
                continue;
            }
            if (y >> 4 != lastSection) {
                lastSection = y >> 4;
                sectionLoaded = world.loaded(chunkX, lastSection, chunkZ);
            }
            boolean ok = sectionLoaded;
            if (ok && mode != HostWorld.MODE_PLACE) {
                ok = world.open(x, y, z);
                if (ok) {
                    switch (mode) {
                        case MODE_NATURAL -> ok = world.convertible(x, y, z);
                        case MODE_OWN -> {
                            int there = world.kind(x, y, z).ordinal();
                            ok = there == LAVA_ORDINAL || there == CRUST_ORDINAL;
                        }
                        case MODE_FILL -> ok = world.kind(x, y, z) == BlockKind.AIR;
                        case MODE_SPIKE -> {
                            BlockKind under = world.kind(x, y - 1, z);
                            ok = world.kind(x, y, z) == BlockKind.AIR && (under == BlockKind.SULFUR || under == BlockKind.SULFUR_SPIKE);
                        }
                        case MODE_DRY -> ok = world.kind(x, y, z) == BlockKind.WATER;
                        case MODE_POOL -> ok = world.kind(x, y, z) == BlockKind.AIR || world.convertible(x, y, z);
                        // tephra and flow deposits bury grass, flowers and a snow layer, not trunks or what a player built; and lie on
                        // something: a block over air or water means the floor the deposit was booked on is gone (dug out under it)
                        case MODE_COVER -> {
                            BlockKind under = world.kind(x, y - 1, z);
                            ok = world.buriable(x, y, z) && under != BlockKind.AIR && under != BlockKind.WATER;
                        }
                        default -> {}
                    }
                }
            }
            done[i - from] = ok;
            if (!ok) continue;
            if (mode == MODE_ALTER) {
                ax[alters] = x;
                ay[alters] = y;
                az[alters] = z;
                ao[alters++] = chunk.kind[i];
            } else {
                px[places] = x;
                py[places] = y;
                pz[places] = z;
                pk[places] = KINDS[chunk.kind[i]];
                pa[places] = chunk.axis[i];
                ps[places] = chunk.silica[i];
                // a feature's blocks are the game's to finish: potent sulfur and sulfur spikes take their state from their neighbours
                pm[places++] = mode == HostWorld.MODE_CONVERT ? HostWorld.MODE_CONVERT
                        : chunk.cls[i] == FEATURE ? HostWorld.MODE_UPDATE : HostWorld.MODE_PLACE;
            }
        }
        if (places > 0) world.place(places, px, py, pz, pk, pm, pa, ps);
        if (alters > 0) world.alter(alters, ax, ay, az, ao);
        for (int i = from; i < to; i++) {
            int cls = chunk.cls[i];
            boolean ok = done[i - from];
            if (ok) written[cls]++;
            else refused[cls]++;
            Receipt receipt = receipts[cls];
            int y = chunk.mode[i] == MODE_MOVE ? my[i - from] : chunk.y[i];
            if (receipt != null) receipt.written(chunk.x[i], y, chunk.z[i], chunk.kind[i], chunk.mode[i], ok);
        }
        return moved;
    }

    /**
     * Where a move starts: the highest block at or under {@code startY} that is natural ground, looked
     * for over {@link #MOVE_SEARCH} blocks; {@link HostWorld#UNKNOWN} where a block on the way is not
     * open or belongs to a drawn magma body, or none is natural ground.
     */
    private int insertion(HostWorld world, int x, int startY, int z) {
        int min = world.minY();
        for (int y = startY; y > startY - MOVE_SEARCH; y--) {
            if (min != HostWorld.UNKNOWN && y < min) return HostWorld.UNKNOWN;
            if (!world.open(x, y, z)) return HostWorld.UNKNOWN;
            if (guard != null && guard.body(x, y, z)) return HostWorld.UNKNOWN;
            if (world.convertible(x, y, z)) return y;
        }
        return HostWorld.UNKNOWN;
    }

    /** {@link #flush} for every chunk with queued writes: for hosts where one thread owns the whole world. */
    public void flushAll(HostWorld world) {
        flushAll(world, null);
    }

    /**
     * {@link #flushAll(HostWorld)} within a budget (null: none): chunk after chunk, a chunk's writes
     * in batches, the rest left queued. The chunk the budget ran out in goes first next time.
     *
     * @return true when nothing is left queued
     */
    public boolean flushAll(HostWorld world, StepBudget budget) {
        if (chunks.isEmpty()) return true;
        long[] keys = chunks.keySet().toLongArray();
        if (budget != null && resumeAt != Long.MIN_VALUE) {
            // the chunk cut short last time first, so that its writes are not passed over
            for (int i = 0; i < keys.length; i++) if (keys[i] == resumeAt) {
                keys[i] = keys[0];
                keys[0] = resumeAt;
                break;
            }
        }
        resumeAt = Long.MIN_VALUE;
        for (long key : keys) {
            if (!flush(Keys.columnX(key), Keys.columnZ(key), world, budget)) {
                resumeAt = key;
                return false;
            }
        }
        return chunks.isEmpty();
    }

    /** The chunk a budgeted {@link #flushAll} stopped in. */
    private long resumeAt = Long.MIN_VALUE;
}
