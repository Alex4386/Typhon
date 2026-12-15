package me.alex4386.typhon.core.display;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;

/**
 * The ash-fog biomes one player is shown (products plan P9; community-frameworks question 9): chunks are
 * painted by packet only, never in the world. Each tick the chunks around the player whose fog level
 * ({@link FieldView#air}) differs from what the player was sent are sent again, nearest first, while the
 * player's visual credit lasts ({@link DisplayViewer#credit}, shared with the virtual displays). A level of
 * 0 sends the real biomes back.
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

    private final Long2ByteOpenHashMap sent = new Long2ByteOpenHashMap();
    private int ticks;
    /** Chunks painted and restored since this was made. */
    public long painted, restored;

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
    }

    /** The player changed worlds or rejoined: the client holds nothing painted. */
    public void reset() {
        sent.clear();
    }

    /**
     * One tick: sends what changed around chunk {@code cx, cz} within {@code radius} chunks, nearest first,
     * within the player's credit (at least one chunk while it is positive). With {@code paint} off everything shown
     * goes back to its real biomes.
     */
    public void tick(FieldView view, int cx, int cz, int radius, boolean paint, DisplayViewer budget, Out out) {
        if (++ticks % FORGET_TICKS == 0) forget(cx, cz, radius);
        if (sent.isEmpty() && (!paint || view.airChunks() == 0)) return;
        for (int ring = 0; ring <= radius; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int x = cx + dx, z = cz + dz;
                    long key = Keys.column(x, z);
                    int want = paint ? view.air(x, z).fogLevel() : 0, have = sent.get(key);
                    if (want == have) continue;
                    if (budget.credit() <= 0) return;
                    int n = out.paint(x, z, want);
                    if (n < 0) continue;
                    budget.spend(n);
                    if (want == 0) {
                        sent.remove(key);
                        restored++;
                    } else {
                        sent.put(key, (byte) want);
                        painted++;
                    }
                }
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
