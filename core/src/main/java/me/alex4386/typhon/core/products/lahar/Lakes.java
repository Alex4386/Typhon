package me.alex4386.typhon.core.products.lahar;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

/**
 * Water left standing on land by the lahars (products plan P26e, D28): crater lakes and lakes behind dams of fresh
 * deposits. What a flow leaves ponded at rest stays here per cell of {@link LaharLayer#BLOCKS_PER_CELL} blocks, and is
 * given back as standing water to the next flow solved over the cell ({@link Lahars}). There it fills to its spill level,
 * runs over and cuts its dam where the dam is loose ground ({@link LaharLayer}: the ground follows the erosion), so the
 * breakout's hydrograph is the solver's own.
 *
 * <p>Between flows the water goes into the ground at the cell's infiltration capacity; nothing evaporates (flag). The
 * lakes are not written as blocks (owner decision 6 of P26; not built in P26f: see products.md), nor saved (flag: a reopened world has no
 * lakes). Books (m³): {@code inM3 − takenM3 − infiltratedM3 = heldM3()}. Used on the world's thread.
 */
public final class Lakes {
    /** Water per cell (m³), by the column key of its corner block, and when it was last counted (s). */
    private final Long2DoubleOpenHashMap m3 = new Long2DoubleOpenHashMap(), atS = new Long2DoubleOpenHashMap();
    /** Water ponded into the lakes, taken back into flows, gone into the ground (m³). */
    public double inM3, takenM3, infiltratedM3;

    /** Puts water left at rest on a cell (its corner block) at a time. */
    public void put(int x, int z, double waterM3, double nowS) {
        if (!(waterM3 > 0)) return;
        long key = Keys.column(x, z);
        m3.put(key, m3.get(key) + waterM3);
        atS.put(key, nowS);
        inM3 += waterM3;
    }

    /**
     * Takes the water of a cell for a flow: what is left after it went into the ground at {@code capacityMPerS} over its
     * {@code areaM2} since it was last counted (m³).
     */
    public double take(int x, int z, double nowS, double capacityMPerS, double areaM2) {
        long key = Keys.column(x, z);
        if (!m3.containsKey(key)) return 0;
        double w = m3.remove(key), since = Math.max(0, nowS - atS.remove(key));
        double lost = capacityMPerS > 0 ? Math.min(w, capacityMPerS * since * areaM2) : 0;
        infiltratedM3 += lost;
        takenM3 += w - lost;
        return w - lost;
    }

    /** Gives back water taken for a flow that was not solved, as it was. */
    void back(int x, int z, double waterM3, double atTimeS) {
        if (!(waterM3 > 0)) return;
        long key = Keys.column(x, z);
        m3.put(key, m3.get(key) + waterM3);
        atS.put(key, atTimeS);
        takenM3 -= waterM3;
    }

    /** Cells holding water. */
    public int cells() {
        return m3.size();
    }

    /** Water held (m³). */
    public double heldM3() {
        double sum = 0;
        for (double w : m3.values()) sum += w;
        return sum;
    }
}
