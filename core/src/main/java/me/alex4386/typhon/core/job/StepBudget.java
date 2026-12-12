package me.alex4386.typhon.core.job;

/**
 * What a piece of work may spend in one call: wall time, or (for tests that must come out the same
 * on every machine) a number of work units. The clock is read once every {@value #SAMPLE} work units
 * ({@link #work}), so asking {@link #spent} in an inner loop is one comparison.
 *
 * <p>Not thread-safe: a budget belongs to the thread that runs the work.
 */
public final class StepBudget {
    /** Work units between two looks at the clock. */
    public static final int SAMPLE = 64;

    private long deadline;
    private int untilSample;
    private boolean spent;
    private long units;
    /** Units after which the budget is spent, or {@code Long.MAX_VALUE} for a budget of time. */
    private long unitLimit = Long.MAX_VALUE;

    /** A budget of {@code nanos} from now; anything below 1 is spent at once. */
    public StepBudget(long nanos) {
        reset(nanos);
    }

    /** A budget that is never spent: tests, and catching up on purpose. */
    public static StepBudget unlimited() {
        return new StepBudget(Long.MAX_VALUE);
    }

    /**
     * A budget of {@code units} work units and no clock: the same work fits in it on every machine,
     * so runs under it are deterministic.
     */
    public static StepBudget ofUnits(long units) {
        StepBudget b = unlimited();
        b.unitLimit = Math.max(0, units);
        b.spent = units <= 0;
        return b;
    }

    public void reset(long nanos) {
        long now = System.nanoTime();
        // an unlimited budget must stay unlimited when nanoTime is negative
        deadline = nanos == Long.MAX_VALUE ? Long.MAX_VALUE : now + Math.max(0, nanos);
        spent = nanos <= 0;
        untilSample = SAMPLE;
        units = 0;
        unitLimit = Long.MAX_VALUE;
    }

    public boolean spent() {
        return spent;
    }

    /** Whether the budget ends in time: false for {@link #unlimited} and {@link #ofUnits}, where waiting costs it nothing. */
    public boolean timed() {
        return deadline != Long.MAX_VALUE;
    }

    /** Nanoseconds left; samples the clock. A budget of units has no end in time. */
    public long remainingNanos() {
        if (spent) return 0;
        if (deadline == Long.MAX_VALUE) return Long.MAX_VALUE;
        long left = deadline - System.nanoTime();
        if (left <= 0) spent = true;
        return Math.max(0, left);
    }

    /** Counts work done: about a microsecond per unit is the intended grain (a section step is many). */
    public void work(int n) {
        units += n;
        if (units >= unitLimit) spent = true;
        if ((untilSample -= n) > 0) return;
        untilSample = SAMPLE;
        if (deadline != Long.MAX_VALUE && System.nanoTime() - deadline >= 0) spent = true;
    }

    /** Work units counted since the last {@link #reset}. */
    public long units() {
        return units;
    }

    /**
     * Splits {@code totalNanos} between consumers in proportion to the work each has due, none
     * getting less than 5 % of the total (or an equal share where there are more than twenty). The
     * shares sum to the total exactly.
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
