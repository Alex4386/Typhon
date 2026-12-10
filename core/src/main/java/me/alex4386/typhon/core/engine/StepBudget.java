package me.alex4386.typhon.core.engine;

/**
 * Wall time an engine may spend in one call. The clock is read once every {@value #SAMPLE} work units
 * ({@link #work}), so asking {@link #spent} in an inner loop is one comparison.
 */
public final class StepBudget {
    /** Work units between two looks at the clock. */
    public static final int SAMPLE = 64;

    private long deadline;
    private int untilSample;
    private boolean spent;
    private long units;

    /** A budget of {@code nanos} from now; anything below 1 is spent at once. */
    public StepBudget(long nanos) {
        reset(nanos);
    }

    /** A budget that is never spent: tests, and catching up on purpose. */
    public static StepBudget unlimited() {
        return new StepBudget(Long.MAX_VALUE);
    }

    public void reset(long nanos) {
        long now = System.nanoTime();
        deadline = nanos == Long.MAX_VALUE ? Long.MAX_VALUE : now + Math.max(0, nanos);
        // an unlimited budget must stay unlimited when nanoTime is negative
        if (nanos == Long.MAX_VALUE) deadline = Long.MAX_VALUE;
        spent = nanos <= 0;
        untilSample = SAMPLE;
        units = 0;
    }

    public boolean spent() {
        return spent;
    }

    /** Nanoseconds left; samples the clock. */
    public long remainingNanos() {
        if (deadline == Long.MAX_VALUE) return Long.MAX_VALUE;
        long left = deadline - System.nanoTime();
        if (left <= 0) spent = true;
        return Math.max(0, left);
    }

    /** Counts work done: about a microsecond per unit is the intended grain (a section step is many). */
    public void work(int n) {
        units += n;
        if ((untilSample -= n) > 0) return;
        untilSample = SAMPLE;
        if (deadline != Long.MAX_VALUE && System.nanoTime() - deadline >= 0) spent = true;
    }

    /** Work units counted since the last {@link #reset}. */
    public long units() {
        return units;
    }

    /**
     * Splits {@code totalNanos} between worlds in proportion to the work each had due
     * ({@link EngineSet#dueWork}), no world getting less than 5 % of the total (or an equal share
     * where there are more than twenty). The shares sum to the total exactly.
     */
    public static void slices(long totalNanos, long[] dueWork, long[] out) {
        int n = dueWork.length;
        if (n == 0) return;
        long floor = Math.min(totalNanos / 20, totalNanos / n);
        long rest = totalNanos - floor * n, sum = 0, given = 0;
        for (long w : dueWork) sum += Math.max(0, w);
        for (int i = 0; i < n; i++) {
            long share = sum == 0 ? rest / n : (long) ((double) rest * Math.max(0, dueWork[i]) / sum);
            out[i] = floor + share;
            given += out[i];
        }
        out[0] += totalNanos - given; // rounding
    }
}
