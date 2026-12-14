package me.alex4386.typhon.core.terrain;

import java.util.Arrays;

/**
 * A set of longs (column keys) that keeps the order they were added in, so that walking it is the
 * same on every run, and gives each member its index. Open addressing, no boxing.
 */
final class LongSet {
    private static final long FREE = Long.MIN_VALUE;
    private long[] table = new long[64];
    private int[] slotIndex = new int[64];
    private long[] order = new long[32];
    private int size;

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    long get(int index) {
        return order[index];
    }

    {
        Arrays.fill(table, FREE);
    }

    private static int mix(long k) {
        long h = k * 0x9E3779B97F4A7C15L;
        return (int) (h ^ h >>> 32);
    }

    /** The index of {@code k}, or -1. */
    int indexOf(long k) {
        int mask = table.length - 1;
        for (int s = mix(k) & mask; ; s = s + 1 & mask) {
            long t = table[s];
            if (t == FREE) return -1;
            if (t == k) return slotIndex[s];
        }
    }

    boolean contains(long k) {
        return indexOf(k) >= 0;
    }

    /** Adds {@code k}; false if it was there. {@link Long#MIN_VALUE} cannot be held. */
    boolean add(long k) {
        if ((size + 1) * 2 > table.length) grow();
        int mask = table.length - 1;
        for (int s = mix(k) & mask; ; s = s + 1 & mask) {
            long t = table[s];
            if (t == k) return false;
            if (t == FREE) {
                table[s] = k;
                slotIndex[s] = size;
                if (size == order.length) order = Arrays.copyOf(order, size * 2);
                order[size++] = k;
                return true;
            }
        }
    }

    private void grow() {
        long[] old = order;
        int n = size;
        table = new long[table.length * 2];
        slotIndex = new int[table.length];
        Arrays.fill(table, FREE);
        size = 0;
        order = new long[Math.max(32, old.length)];
        for (int i = 0; i < n; i++) add(old[i]);
    }

    void clear() {
        if (size == 0) return;
        if (table.length > 1024) {
            table = new long[64];
            slotIndex = new int[64];
            order = new long[32];
        }
        Arrays.fill(table, FREE);
        size = 0;
    }
}
