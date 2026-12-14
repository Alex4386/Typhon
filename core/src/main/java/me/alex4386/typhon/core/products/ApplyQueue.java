package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.StepBudget;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * Results of the products' off-thread solvers waiting to be applied to the world, a piece at a time
 * in the products engine's apply share. The queue is bounded by merging, never by skipping: a result
 * that comes while one of the same source still waits merges into it, so the queue holds at most one
 * waiting result per source and the one being applied.
 *
 * <p>Used on the world's thread only.
 */
public final class ApplyQueue {
    /** A solver's result. */
    public interface Result {
        /** Results of the same source merge while they wait (a vent's tephra, say). */
        Object source();

        /**
         * This result and a later one of the same source as one, applied once: what applying both
         * would have done (the sum of two rasters of fallen mass, say). May return this, changed.
         */
        Result merge(Result later);

        /** Applies the next piece within the budget, at least a little; true once all is applied. */
        boolean apply(StepBudget budget);
    }

    private final LinkedHashMap<Object, Result> waiting = new LinkedHashMap<>();
    private Result current;
    /** Results offered, and merged into one that waited, since this object was made. */
    public long offered, merged;
    /** The most results ever held at once. */
    public int peak;

    public void offer(Result result) {
        offered++;
        Object source = result.source();
        Result there = waiting.get(source);
        if (there != null) {
            waiting.put(source, there.merge(result));
            merged++;
        } else {
            waiting.put(source, result);
        }
        peak = Math.max(peak, size());
    }

    /** Results held: waiting, and the one being applied. */
    public int size() {
        return waiting.size() + (current == null ? 0 : 1);
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    /** Applies results in the order their sources first waited, within the budget. */
    public void drain(StepBudget budget) {
        do {
            if (current == null) {
                Iterator<Result> it = waiting.values().iterator();
                if (!it.hasNext()) return;
                current = it.next();
                it.remove();
            }
            if (current.apply(budget)) current = null;
        } while (!budget.spent());
    }

    /** Drops everything held: the world closes. */
    public void clear() {
        waiting.clear();
        current = null;
    }
}
