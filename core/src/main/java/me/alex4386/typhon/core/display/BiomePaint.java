package me.alex4386.typhon.core.display;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;

/**
 * The ash-fog biomes one player is shown (products plan P9; community-frameworks question 9): chunks are
 * painted by packet only, never in the world. The chunks around the player whose fog level
 * ({@link FieldView#air}) differs from what the player was sent are sent again, nearest first, while the
 * player's visual credit lasts ({@link DisplayViewer#credit}, shared with the virtual displays). A level of
 * 0 sends the real biomes back.
 *
 * <p>The chunks are looked at in sweeps, ring by ring from the player's chunk, at most {@link #LOOKS_PER_TICK}
 * a tick: a sweep goes on where the last tick stopped. A new one begins when the player moves to another
 * chunk or the view changes, and when the published ash changed ({@link FieldView#airVersion}) since the
 * last began; while nothing changes nothing is looked at.
 *
 * <p>What was sent is forgotten for chunks that left the player's view: the client dropped them, and the
 * server sends their real biomes when they come back. On the player's thread.
 */
public final class BiomePaint {
    /** Sends chunks to the player. */
    @FunctionalInterface
    public interface Out {
        /**
         * Sends chunk {@code cx, cz} painted at fog level {@code level}, or with its real biomes for 0. Answers the
         * bytes sent, or -1 where it cannot be sent now (the chunk is not loaded): it is asked again later.
         */
        int paint(int cx, int cz, int level);
    }

    /** Ticks between two looks for chunks that left the view. */
    static final int FORGET_TICKS = 20;
    /**
     * Chunks looked at per player and tick (a work bound, flagged): a view of 32 chunks each way (4225 chunks) is
     * swept in 17 ticks, under a second; each look is a lookup in the published map and in what was sent.
     */
    public static final int LOOKS_PER_TICK = 256;

    private final Long2ByteOpenHashMap sent = new Long2ByteOpenHashMap();
    private int ticks;
    /** The sweep under way: around which chunk, how far, painting or not, the air's version as it began; where it is. */
    private int sweepX, sweepZ, sweepRadius = -1, ring, along;
    private boolean sweepPaint, swept;
    private long sweepVersion = -1;
    /** Chunks painted and restored since this was made, and chunks looked at. */
    public long painted, restored, looked;

    /** Chunks shown with a fog level now. */
    public int shown() {
        return sent.size();
    }

    /** The level a chunk was last sent at, 0 for its real biomes. */
    public int level(int cx, int cz) {
        return sent.get(Keys.column(cx, cz));
    }

    /** The real biomes of a chunk were sent (they changed in the world): what was painted there is gone. */
    public void forget(int cx, int cz) {
        sent.remove(Keys.column(cx, cz));
        sweepVersion = -1; // the next sweep looks at it again
    }

    /** Chunks whose real biomes another thread sent ({@link #forgetLater}): forgotten at the start of the next tick. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Long> sentElsewhere = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** {@link #forget}, from any thread: a host that sends chunks off the player's thread (Folia's region threads). */
    public void forgetLater(int cx, int cz) {
        sentElsewhere.add(Keys.column(cx, cz));
    }

    /** The player changed worlds or rejoined: the client holds nothing painted. */
    public void reset() {
        sent.clear();
        sweepVersion = -1;
    }

    /**
     * One tick: sends what changed around chunk {@code cx, cz} within {@code radius} chunks, nearest first,
     * within the player's credit (at least one chunk while it is positive) and {@link #LOOKS_PER_TICK}. With
     * {@code paint} off everything shown goes back to its real biomes.
     */
    public void tick(FieldView view, int cx, int cz, int radius, boolean paint, DisplayViewer budget, Out out) {
        for (Long key; (key = sentElsewhere.poll()) != null; ) forget(Keys.columnX(key), Keys.columnZ(key));
        if (++ticks % FORGET_TICKS == 0) forget(cx, cz, radius);
        if (sent.isEmpty() && (!paint || view.airChunks() == 0)) return;
        long version = view.airVersion();
        if (cx != sweepX || cz != sweepZ || radius != sweepRadius || paint != sweepPaint || swept && version != sweepVersion) {
            sweepX = cx;
            sweepZ = cz;
            sweepRadius = radius;
            sweepPaint = paint;
            sweepVersion = version;
            ring = along = 0;
            swept = false;
        }
        if (swept) return;
        for (int n = 0; n < LOOKS_PER_TICK; n++) {
            if (ring > radius) {
                swept = true;
                return;
            }
            int dx, dz;
            if (ring == 0) {
                dx = dz = 0;
            } else {
                int side = along / (2 * ring), off = along % (2 * ring);
                switch (side) {
                    case 0 -> { dx = -ring + off; dz = -ring; }
                    case 1 -> { dx = ring; dz = -ring + off; }
                    case 2 -> { dx = ring - off; dz = ring; }
                    default -> { dx = -ring; dz = ring - off; }
                }
            }
            int x = cx + dx, z = cz + dz;
            long key = Keys.column(x, z);
            looked++;
            int want = paint ? view.air(x, z).fogLevel() : 0, have = sent.get(key);
            if (want != have) {
                if (budget.credit() <= 0) return; // goes on from this chunk next tick
                int bytes = out.paint(x, z, want);
                if (bytes >= 0) {
                    budget.spend(bytes);
                    if (want == 0) {
                        sent.remove(key);
                        restored++;
                    } else {
                        sent.put(key, (byte) want);
                        painted++;
                    }
                } else {
                    sweepVersion = -1; // not loaded: looked at again in the next sweep
                }
            }
            if (++along >= Math.max(1, 8 * ring)) {
                ring++;
                along = 0;
            }
        }
    }

    private void forget(int cx, int cz, int radius) {
        var it = sent.keySet().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            if (Math.max(Math.abs(Keys.columnX(key) - cx), Math.abs(Keys.columnZ(key) - cz)) > radius + 1) it.remove();
        }
    }
}
