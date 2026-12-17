package me.alex4386.typhon.core.terrain;

import java.util.Arrays;

/**
 * A set of longs (column keys) that keeps the order they were added in, so that walking it is the
 * same on every run, and gives each member its index. Open addressing, no boxing.
 *
 * <p>A round of the terrain adds hundreds of thousands of columns to a set within one step. One
 * table that doubled rehashed all of them at once (up to about 30 ms in one tick). So the keys are
 * spread over {@link #SHARDS} tables by their hash, each of which doubles on its own, and the order
 * is kept in pages that are added, never copied (performance, not physics).
 */
final class LongSet {
    private static final int SHARD_BITS = 6, SHARDS = 1 << SHARD_BITS;
    /** Slots of a shard's first table, and the size above which {@link #clear} lets a table go. */
    private static final int FIRST_SLOTS = 8, KEPT_SLOTS = 1024;
    private static final int PAGE_SHIFT = 12, PAGE = 1 << PAGE_SHIFT, FIRST_PAGE = 32;
    /** A key is held as {@code k ^ Long.MIN_VALUE}, so that a table as allocated (zeros) is free: {@link Long#MIN_VALUE} cannot be held. */
    private static final long FREE = 0;

    private final long[][] tables = new long[SHARDS][];
    private final int[][] slotIndex = new int[SHARDS][];
    private final int[] shardSize = new int[SHARDS];
    /** The members in the order they were added, in pages of {@link #PAGE}; the first page grows up to it. */
    private long[][] order = {new long[FIRST_PAGE]};
    private int size;

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    long get(int index) {
        return order[index >>> PAGE_SHIFT][index & PAGE - 1];
    }

    private static int mix(long k) {
        long h = k * 0x9E3779B97F4A7C15L;
        return (int) (h ^ h >>> 32);
    }

    /** The index of {@code k}, or -1. */
    int indexOf(long k) {
        int h = mix(k);
        int shard = h >>> 32 - SHARD_BITS;
        long[] table = tables[shard];
        if (table == null) return -1;
        long held = k ^ Long.MIN_VALUE;
        int mask = table.length - 1;
        for (int s = h & mask; ; s = s + 1 & mask) {
            long t = table[s];
            if (t == FREE) return -1;
            if (t == held) return slotIndex[shard][s];
        }
    }

    boolean contains(long k) {
        return indexOf(k) >= 0;
    }

    /** Adds {@code k}; false if it was there. {@link Long#MIN_VALUE} cannot be held. */
    boolean add(long k) {
        int h = mix(k);
        int shard = h >>> 32 - SHARD_BITS;
        long[] table = tables[shard];
        if (table == null) {
            tables[shard] = table = new long[FIRST_SLOTS];
            slotIndex[shard] = new int[FIRST_SLOTS];
        } else if ((shardSize[shard] + 1) * 2 > table.length) {
            table = grow(shard);
        }
        long held = k ^ Long.MIN_VALUE;
        int mask = table.length - 1;
        for (int s = h & mask; ; s = s + 1 & mask) {
            long t = table[s];
            if (t == held) return false;
            if (t == FREE) {
                table[s] = held;
                slotIndex[shard][s] = size;
                append(k);
                shardSize[shard]++;
                return true;
            }
        }
    }

    private void append(long k) {
        int page = size >>> PAGE_SHIFT, at = size & PAGE - 1;
        if (page == order.length) {
            order = Arrays.copyOf(order, page + 1);
            order[page] = new long[PAGE];
        } else if (at == order[page].length) {
            order[page] = Arrays.copyOf(order[page], at * 2); // the first page, below a full page
        }
        order[page][at] = k;
        size++;
    }

    /** Doubles a shard's table: its keys go to the same slots their hash gives, with the indices they had. */
    private long[] grow(int shard) {
        long[] old = tables[shard];
        int[] oldIndex = slotIndex[shard];
        long[] table = new long[old.length * 2];
        int[] index = new int[table.length];
        int mask = table.length - 1;
        for (int i = 0; i < old.length; i++) {
            long t = old[i];
            if (t == FREE) continue;
            int s = mix(t ^ Long.MIN_VALUE) & mask;
            while (table[s] != FREE) s = s + 1 & mask;
            table[s] = t;
            index[s] = oldIndex[i];
        }
        tables[shard] = table;
        slotIndex[shard] = index;
        return table;
    }

    void clear() {
        if (size == 0) return;
        for (int i = 0; i < SHARDS; i++) {
            if (shardSize[i] == 0) continue;
            if (tables[i].length > KEPT_SLOTS) {
                tables[i] = null;
                slotIndex[i] = null;
            } else {
                Arrays.fill(tables[i], FREE);
            }
            shardSize[i] = 0;
        }
        if (order.length > 1) order = new long[][] {new long[FIRST_PAGE]};
        size = 0;
    }
}
