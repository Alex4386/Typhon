package me.alex4386.typhon.core.visual;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.inspect.InspectView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One player as the visual feed and the inspect tool see them. The host writes the snapshot (where the
 * player is, what they look at, whether their client has the mod) from a thread that owns the player;
 * the core reads it under the world lock and never touches the player. What the core has for the
 * player waits here until the host drains it ({@link VisualFeed#drain}), again on the player's thread.
 */
public final class Viewer {
    public final UUID id;

    // ---- the snapshot, written by the host ----
    private volatile double x, y, z;
    private volatile int viewBlocks = 160;
    private volatile int modVersion;
    private volatile boolean hasTarget;
    private volatile int tx, ty, tz;
    /** The feed's tick when the host last wrote the snapshot. */
    volatile long seenTick = Long.MIN_VALUE;

    // ---- the core's, under the world lock ----
    /** Whether the player wants the subsurface streams (inspect is on). */
    boolean subscribed;
    /** Content version (hash) of each key last queued: what is unchanged is not sent again. */
    final Long2IntOpenHashMap sent = new Long2IntOpenHashMap();
    /** The feed's tick when a density-current state that draws something was last queued (none: {@link Long#MIN_VALUE}). */
    long pdcSentTick = Long.MIN_VALUE;
    /** Set by the host's thread when {@link #sent} must be forgotten; the feed clears it under the world lock. */
    volatile boolean resync;

    // ---- the outbox, guarded by this ----
    private static final class Pending {
        final long key;
        final int priority, type;
        byte[] bytes;

        Pending(long key, int priority, int type, byte[] bytes) {
            this.key = key;
            this.priority = priority;
            this.type = type;
            this.bytes = bytes;
        }
    }

    private final ArrayList<Pending> pending = new ArrayList<>();
    /** The entries of {@link #pending} by key: a replacement is found without a walk. */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Pending> pendingByKey = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final ArrayDeque<byte[]> inFlight = new ArrayDeque<>();
    private int inFlightType;
    private final Chunker chunker = new Chunker();
    private long credit;
    /** Bytes and messages handed to the host, by message type (a part counts as the type it carries). */
    private final long[] bytesByType = new long[VisualProtocol.TYPES + 1];
    private long messages;
    private volatile InspectView view;
    private InspectView shownView;
    private boolean viewShown;

    Viewer(UUID id) {
        this.id = id;
    }

    /** Where the player is (blocks) and how far they see (blocks: render distance × 16). */
    public void at(double x, double y, double z, int viewBlocks) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.viewBlocks = Math.max(16, viewBlocks);
    }

    /** The block the player looks at within {@code Inspector.REACH}, or none. */
    public void look(boolean hasTarget, int x, int y, int z) {
        this.tx = x;
        this.ty = y;
        this.tz = z;
        this.hasTarget = hasTarget;
    }

    /** The protocol version agreed with the player's client; 0 for a vanilla client. */
    public void mod(int version) {
        this.modVersion = version;
        resync = true; // a new hello resends everything: the client starts empty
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

    public int viewBlocks() {
        return viewBlocks;
    }

    public int modVersion() {
        return modVersion;
    }

    /** Whether the client draws the data messages of this protocol version. */
    public boolean hasMod() {
        return modVersion >= VisualProtocol.VERSION;
    }

    public boolean hasTarget() {
        return hasTarget;
    }

    public int targetX() {
        return tx;
    }

    public int targetY() {
        return ty;
    }

    public int targetZ() {
        return tz;
    }

    public boolean subscribed() {
        return subscribed;
    }

    /** Bytes handed to the host for this player, of a message type. */
    public synchronized long bytes(int type) {
        return bytesByType[type];
    }

    /** Bytes handed to the host for this player, of every type. */
    public synchronized long bytes() {
        long n = 0;
        for (long b : bytesByType) n += b;
        return n;
    }

    public synchronized long messages() {
        return messages;
    }

    /** Bytes waiting. */
    public synchronized long queuedBytes() {
        long n = 0;
        for (Pending p : pending) n += p.bytes.length;
        for (byte[] b : inFlight) n += b.length;
        return n;
    }

    /** The view a vanilla client is shown, or null for none. */
    void view(InspectView view) {
        this.view = view;
    }

    InspectView view() {
        return view;
    }

    /**
     * Queues an encoded message under a key: one still waiting under the same key is replaced (a
     * newer state of the same thing). Lower priorities go first. Called under the world lock, which
     * also guards {@link #sent}.
     */
    synchronized void queue(long key, int priority, byte[] bytes) {
        int type = bytes[0] & 0xff;
        Pending waiting = pendingByKey.get(key);
        if (waiting != null) {
            waiting.bytes = bytes;
            return;
        }
        int at = pending.size();
        while (at > 0 && pending.get(at - 1).priority > priority) at--;
        Pending added = new Pending(key, priority, type, bytes);
        pending.add(at, added);
        pendingByKey.put(key, added);
        if (pending.size() > MAX_PENDING) {
            // the least urgent goes; it was never delivered, so it is not counted as sent and is planned again
            Pending dropped = pending.removeLast();
            pendingByKey.remove(dropped.key);
            sent.remove(dropped.key);
        }
    }

    /** Messages that may wait for one player; beyond, the least urgent is dropped. */
    static final int MAX_PENDING = 512;

    /** Whether something is waiting under a key. */
    synchronized boolean waiting(long key) {
        return pendingByKey.containsKey(key);
    }

    /**
     * Hands what may go this tick to the host: {@code bytesPerTick} of credit a call, spent message by
     * message (a long message part by part); the first piece always goes, so nothing waits forever.
     */
    synchronized void drain(VisualFeed.Out out, int bytesPerTick) {
        InspectView v = view;
        if (v != shownView) {
            if (v != null) out.show(v);
            else if (viewShown) out.hide();
            viewShown = v != null;
            shownView = v;
        }
        credit = Math.min(credit + bytesPerTick, (long) bytesPerTick + VisualProtocol.PART_BYTES);
        while (credit > 0) {
            if (inFlight.isEmpty()) {
                if (pending.isEmpty()) {
                    credit = Math.min(credit, bytesPerTick); // nothing waits: no burst saved up beyond a tick
                    return;
                }
                Pending next = pending.removeFirst();
                pendingByKey.remove(next.key);
                inFlightType = next.type;
                inFlight.addAll(chunker.split(next.bytes));
                messages++;
            }
            byte[] piece = inFlight.removeFirst();
            out.send(piece);
            credit -= piece.length;
            bytesByType[inFlightType] += piece.length;
        }
    }

    /** Drops what is waiting and forgets what was sent: the player left, or changed worlds. */
    synchronized void reset() {
        pending.clear();
        pendingByKey.clear();
        inFlight.clear();
        credit = 0;
        view = null;
        shownView = null;
        viewShown = false;
        resync = true;
    }

    /** The keys waiting, for tests. */
    synchronized List<Long> waitingKeys() {
        List<Long> keys = new ArrayList<>();
        for (Pending p : pending) keys.add(p.key);
        return keys;
    }
}
