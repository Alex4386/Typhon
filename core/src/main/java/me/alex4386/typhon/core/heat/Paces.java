package me.alex4386.typhon.core.heat;

import me.alex4386.typhon.core.field.ScaleDomain;

import java.util.Arrays;

/**
 * The sprint paces a domain's conduction ran at, for the sections that have not yet stepped past a
 * change. Each section holds the epoch of the pace its current step is scheduled with; a step never
 * runs past the start of the next epoch, so no step spans a change, and a section takes up the next
 * pace only once it has stepped up to that change. Epochs nobody is left in are dropped.
 */
final class Paces {
    final ScaleDomain domain;
    /** Epoch of index 0. */
    long base;
    int size = 1;
    /** From when each pace holds (s; −∞ for the first), the pace, and how many scheduled sections are in it. */
    double[] fromS = {Double.NEGATIVE_INFINITY};
    double[] pace;
    int[] count = {0};

    Paces(ScaleDomain domain) {
        this.domain = domain;
        pace = new double[]{domain.sprint()};
    }

    long latest() {
        return base + size - 1;
    }

    double pace(long epoch) {
        return pace[(int) (epoch - base)];
    }

    /** The epoch whose pace holds at {@code tS}; the oldest kept for a time before it. */
    long epochAt(double tS) {
        for (int i = size - 1; i > 0; i--) if (fromS[i] <= tS) return base + i;
        return base;
    }

    /** Where the pace of {@code epoch} ends (s): +∞ for the latest. */
    double endS(long epoch) {
        int i = (int) (epoch - base) + 1;
        return i < size ? fromS[i] : Double.POSITIVE_INFINITY;
    }

    /** A new pace from {@code atS}; returns its epoch. */
    long add(double atS, double newPace) {
        if (fromS[size - 1] >= atS) {
            // two changes at the same instant: the later one is what holds from then on
            pace[size - 1] = newPace;
            return latest();
        }
        if (size == fromS.length) {
            fromS = Arrays.copyOf(fromS, size * 2);
            pace = Arrays.copyOf(pace, size * 2);
            count = Arrays.copyOf(count, size * 2);
        }
        fromS[size] = atS;
        pace[size] = newPace;
        count[size] = 0;
        size++;
        return latest();
    }

    void enter(long epoch) {
        count[(int) (epoch - base)]++;
    }

    void leave(long epoch) {
        count[(int) (epoch - base)]--;
        prune();
    }

    private void prune() {
        int drop = 0;
        while (drop < size - 1 && count[drop] == 0) drop++;
        if (drop == 0) return;
        System.arraycopy(fromS, drop, fromS, 0, size - drop);
        System.arraycopy(pace, drop, pace, 0, size - drop);
        System.arraycopy(count, drop, count, 0, size - drop);
        size -= drop;
        base += drop;
    }
}
