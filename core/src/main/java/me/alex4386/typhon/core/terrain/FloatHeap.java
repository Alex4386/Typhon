package me.alex4386.typhon.core.terrain;

import java.util.Arrays;

/** A binary min-heap of column keys by a float priority, ties by the key: the priority-flood's queue. */
final class FloatHeap {
    private float[] p = new float[64];
    private long[] k = new long[64];
    private int size;

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    void clear() {
        size = 0;
    }

    void push(float priority, long key) {
        if (size == p.length) {
            p = Arrays.copyOf(p, size * 2);
            k = Arrays.copyOf(k, size * 2);
        }
        int i = size++;
        while (i > 0) {
            int up = (i - 1) >> 1;
            if (!less(priority, key, p[up], k[up])) break;
            p[i] = p[up];
            k[i] = k[up];
            i = up;
        }
        p[i] = priority;
        k[i] = key;
    }

    float topPriority() {
        return p[0];
    }

    long topKey() {
        return k[0];
    }

    void pop() {
        float lp = p[--size];
        long lk = k[size];
        int i = 0;
        while (true) {
            int c = 2 * i + 1;
            if (c >= size) break;
            if (c + 1 < size && less(p[c + 1], k[c + 1], p[c], k[c])) c++;
            if (!less(p[c], k[c], lp, lk)) break;
            p[i] = p[c];
            k[i] = k[c];
            i = c;
        }
        p[i] = lp;
        k[i] = lk;
    }

    private static boolean less(float a, long ka, float b, long kb) {
        return a < b || a == b && ka < kb;
    }
}
