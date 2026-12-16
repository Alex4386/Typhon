package me.alex4386.typhon.core.display;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.ArrayList;
import java.util.UUID;

/**
 * One player as the virtual displays see them. The host writes the snapshot (where the player is,
 * where they look, whether their client has the mod) on a thread that owns the player; the planner
 * reads it under the world lock. What the planner queued waits in the outbox until the host drains it
 * ({@link Displays#drain}), again on the player's thread.
 *
 * <p>The outbox holds at most one record per display: a newer keyframe replaces the waiting one, and
 * a removal of a display whose spawn never went cancels both. So a player who cannot take what is
 * planned for them falls behind in detail, never in a growing queue.
 */
public final class DisplayViewer {
    public final UUID id;
    /** The order players were first seen in: the planner's round robin, the same on every run. */
    final long order;

    // ---- the snapshot, written by the host ----
    private volatile double x, y, z;
    private volatile double lookX, lookY, lookZ = 1;
    private volatile int viewBlocks = 160;
    private volatile boolean mod;
    /** Where the player's feet are (y), or NaN: their eyes less a standing player's eye height. */
    private volatile double feetY = Double.NaN;
    /** The blocks a standable top should stand on for the player, x y z interleaved; written by the core. */
    private volatile int[] tops = new int[0];
    /** The planner's tick when the host first and last reported the player. */
    volatile long firstSeen = Long.MIN_VALUE, seenTick = Long.MIN_VALUE;
    /** Set when the player left the world: the planner skips the viewer from then on. */
    volatile boolean forgotten;

    // ---- the planner's, under the world lock ----
    static final class Shown {
        int dataVersion, motionVersion, period;
        long nextMove;
        long planned;
    }

    final Int2ObjectOpenHashMap<Shown> shown = new Int2ObjectOpenHashMap<>();

    // ---- the outbox, guarded by this ----
    static final int SPAWN = 1, DATA = 2, MOVE = 4, REMOVE = 8;

    private static final class Op {
        final int id;
        int flags;
        long priority;
        DisplayLook look;
        int period;
        double sx, sy, sz, mx, my, mz;

        Op(int id) {
            this.id = id;
            this.priority = Long.MAX_VALUE;
        }
    }

    private final Int2ObjectOpenHashMap<Op> pending = new Int2ObjectOpenHashMap<>();
    private long pendingBytes;
    private long credit;
    private final ArrayList<Op> sorted = new ArrayList<>();
    private final IntArrayList removals = new IntArrayList();
    // what went to the host: bytes as costed, and records by kind
    private long bytes, spawns, datas, moves, removes;

    DisplayViewer(UUID id, long order) {
        this.id = id;
        this.order = order;
    }

    /**
     * Where the player's eyes are and where they look (yaw and pitch in degrees, as Minecraft has
     * them), and how far they see (blocks: view distance × 16).
     */
    public void at(double x, double y, double z, float yaw, float pitch, int viewBlocks) {
        double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
        this.lookX = -Math.sin(yr) * Math.cos(pr);
        this.lookY = -Math.sin(pr);
        this.lookZ = Math.cos(yr) * Math.cos(pr);
        this.x = x;
        this.y = y;
        this.z = z;
        this.viewBlocks = Math.max(16, viewBlocks);
    }

    /** Where the player's feet are (y), when the host knows it: a sneaking or swimming player's eyes are lower. */
    public void feet(double y) {
        this.feetY = y;
    }

    /** The y of the player's feet: as the host gave it, else their eyes less a standing player's eye height (1.62). */
    public double feetY() {
        double f = feetY;
        return f == f ? f : y - 1.62;
    }

    /**
     * The blocks where a standable top should be for this player (pumice rafts, {@code RaftDisplay}): x y z of each,
     * interleaved, sorted. The host keeps one invisible solid entity filling each block and takes away the others.
     * Any thread.
     */
    public int[] tops() {
        return tops;
    }

    /** Sets the blocks a standable top should fill for this player (the core, under the world lock). */
    public void tops(int[] xyz) {
        this.tops = xyz;
    }

    /** Whether the client has the Typhon mod: it draws from our own data and is sent no display entities, but for what it does not draw yet. */
    public void mod(boolean mod) {
        this.mod = mod;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    double lookX() {
        return lookX;
    }

    double lookY() {
        return lookY;
    }

    double lookZ() {
        return lookZ;
    }

    public int viewBlocks() {
        return viewBlocks;
    }

    public boolean hasMod() {
        return mod;
    }

    /** Displays the player has or is about to get. */
    public int shownCount() {
        return shown.size();
    }

    public synchronized long bytes() {
        return bytes;
    }

    public synchronized long spawns() {
        return spawns;
    }

    public synchronized long datas() {
        return datas;
    }

    public synchronized long moves() {
        return moves;
    }

    public synchronized long removes() {
        return removes;
    }

    private long sampleBytes, sampleTick = Long.MIN_VALUE;
    private double rate, peakRate;

    /** Bytes a tick over the last sample window ({@link Displays#SAMPLE_TICKS}), and the most of any window. */
    public synchronized double rate() {
        return rate;
    }

    public synchronized double peakRate() {
        return peakRate;
    }

    synchronized void sample(long tick) {
        if (sampleTick != Long.MIN_VALUE && tick > sampleTick) {
            rate = (double) (bytes - sampleBytes) / (tick - sampleTick);
            peakRate = Math.max(peakRate, rate);
        }
        sampleBytes = bytes;
        sampleTick = tick;
    }

    /** Bytes waiting in the outbox, as costed. */
    public synchronized long backlogBytes() {
        return pendingBytes;
    }

    /** Records waiting in the outbox. */
    public synchronized int backlog() {
        return pending.size();
    }

    // ---- queueing, by the planner under the world lock ----

    private static long cost(int flags, VirtualDisplay.Costs c) {
        if ((flags & REMOVE) != 0) return c.removeId();
        long n = 0;
        if ((flags & SPAWN) != 0) n += c.spawn();
        else if ((flags & DATA) != 0) n += c.data();
        if ((flags & MOVE) != 0) n += c.move();
        return n;
    }

    private Op op(int id, VirtualDisplay.Costs c) {
        Op op = pending.get(id);
        if (op == null) pending.put(id, op = new Op(id));
        else pendingBytes -= cost(op.flags, c);
        return op;
    }

    private void booked(Op op, VirtualDisplay.Costs c) {
        pendingBytes += cost(op.flags, c);
    }

    synchronized void queueSpawn(int id, DisplayLook look, double x, double y, double z, int period, long priority, VirtualDisplay.Costs c) {
        Op op = op(id, c);
        if ((op.flags & REMOVE) != 0) {
            // the client still has it: the removal had not gone yet
            op.flags = DATA | MOVE;
            op.mx = x;
            op.my = y;
            op.mz = z;
        } else {
            op.flags = SPAWN;
            op.sx = x;
            op.sy = y;
            op.sz = z;
        }
        op.look = look;
        op.period = period;
        op.priority = priority;
        booked(op, c);
    }

    synchronized void queueData(int id, DisplayLook look, int period, long priority, VirtualDisplay.Costs c) {
        Op op = op(id, c);
        if ((op.flags & SPAWN) == 0) op.flags |= DATA;
        op.look = look;
        op.period = period;
        op.priority = Math.min(op.priority, priority);
        booked(op, c);
    }

    synchronized void queueMove(int id, double x, double y, double z, long priority, VirtualDisplay.Costs c) {
        Op op = op(id, c);
        op.flags |= MOVE;
        op.mx = x;
        op.my = y;
        op.mz = z;
        op.priority = Math.min(op.priority, priority);
        booked(op, c);
    }

    synchronized void queueRemove(int id, VirtualDisplay.Costs c) {
        Op op = pending.get(id);
        if (op != null && (op.flags & SPAWN) != 0) {
            // never sent: nothing to take away
            pendingBytes -= cost(op.flags, c);
            pending.remove(id);
            return;
        }
        op = op(id, c);
        op.flags = REMOVE;
        op.look = null;
        op.priority = Long.MIN_VALUE;
        booked(op, c);
    }

    /**
     * The bytes this player may still be sent this tick after the displays drained: other packets of the visual
     * budget ({@code visual.bytesPerTick}), such as the ash-fog biomes, spend it with {@link #spend}. On the
     * player's thread, after {@link Displays#drain}.
     */
    public synchronized long credit() {
        return credit;
    }

    /** Spends bytes of the credit on packets that are not displays: what goes over it is taken off the next ticks. */
    public synchronized void spend(long n) {
        credit -= n;
        bytes += n;
    }

    // ---- draining, on the player's thread ----

    /**
     * Hands what may go this tick to the host: {@code bytesPerTick} of credit a call, spent record by
     * record, most urgent first; removals go first and together. The first record always goes, so
     * nothing waits forever. The records are chosen under the viewer's lock and handed to the host
     * after it is released: building and sending packets never holds up the planner, which queues
     * under the world lock. A record taken out of the outbox is not touched again by the planner (a
     * new one is made for its display), so it is read safely outside the lock.
     */
    void drain(VirtualDisplay.Out out, int bytesPerTick, VirtualDisplay.Costs c) {
        int[] ids = null;
        ArrayList<Op> going;
        synchronized (this) {
            credit = Math.min(credit + bytesPerTick, (long) bytesPerTick + c.spawn() + c.move());
            if (pending.isEmpty()) {
                credit = Math.min(credit, bytesPerTick);
                return;
            }
            removals.clear();
            sorted.clear();
            for (Op op : pending.values()) {
                if (op.flags == REMOVE) removals.add(op.id);
                else sorted.add(op);
            }
            if (!removals.isEmpty()) {
                long n = c.remove() + (long) c.removeId() * removals.size();
                ids = removals.toIntArray();
                java.util.Arrays.sort(ids);
                for (int id : ids) pending.remove(id);
                pendingBytes -= (long) c.removeId() * ids.length;
                credit -= n;
                bytes += n;
                removes += ids.length;
            }
            // most urgent first; ties by id, so the order is the same on every run
            sorted.sort((a, b) -> a.priority != b.priority ? Long.compare(a.priority, b.priority) : Integer.compare(a.id, b.id));
            boolean first = ids == null;
            going = new ArrayList<>();
            for (Op op : sorted) {
                if (credit <= 0 && !first) break;
                first = false;
                long n = cost(op.flags, c);
                if ((op.flags & SPAWN) != 0) spawns++;
                else if ((op.flags & DATA) != 0) datas++;
                if ((op.flags & MOVE) != 0) moves++;
                pending.remove(op.id);
                pendingBytes -= n;
                credit -= n;
                bytes += n;
                going.add(op);
            }
            sorted.clear();
            if (pending.isEmpty()) credit = Math.min(credit, bytesPerTick); // nothing waits: no burst saved up beyond a tick
        }
        if (ids != null) out.remove(ids);
        for (Op op : going) {
            if ((op.flags & SPAWN) != 0) out.spawn(op.id, op.look, op.sx, op.sy, op.sz, op.period);
            else if ((op.flags & DATA) != 0) out.data(op.id, op.look, op.period);
            if ((op.flags & MOVE) != 0) out.move(op.id, op.mx, op.my, op.mz);
        }
    }

    /** The player left the world: what waits goes, and the planner forgets what they had. */
    synchronized void clearOutbox() {
        pending.clear();
        pendingBytes = 0;
        credit = 0;
    }
}
