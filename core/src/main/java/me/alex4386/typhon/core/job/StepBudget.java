package me.alex4386.typhon.core.job;

/**
 * What a piece of work may spend in one call: wall time, or (for tests that must come out the same
 * on every machine) a number of work units. The clock is read at most once every {@value #SAMPLE}
 * work units ({@link #work}), so asking {@link #spent} in an inner loop is one comparison.
 *
 * <p>A unit is meant to be about a microsecond, but callers can only guess what their work costs.
 * So a budget of time does not trust the guess: it reads the clock after the first unit, and widens
 * the gap between two reads (doubling it, up to {@value #SAMPLE} units) only while the units between
 * two reads take less than {@value #SAMPLE_TARGET_NANOS} ns; it narrows it again when they take more.
 * Work counted too low then overruns by about one call to {@link #work}, not by {@value #SAMPLE} of
 * them. A budget of units ({@link #ofUnits}) and an unlimited one never read the clock.
 *
 * <p>Not thread-safe: a budget belongs to the thread that runs the work.
 */
public final class StepBudget {
    /** Work units between two looks at the clock. */
    public static final int SAMPLE = 64;
    /** Wall time the units between two looks at the clock should take at most (ns). */
    public static final long SAMPLE_TARGET_NANOS = 20_000;

    private long deadline;
    private int untilSample, interval;
    private long sampledAt;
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
        interval = deadline == Long.MAX_VALUE ? SAMPLE : 1;
        untilSample = interval;
        sampledAt = now;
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
        if (deadline == Long.MAX_VALUE) {
            untilSample = SAMPLE;
            return;
        }
        long now = System.nanoTime(), took = now - sampledAt;
        sampledAt = now;
        if (now - deadline >= 0) spent = true;
        // the units since the last look were cheap: look less often; dear: more often
        if (took < SAMPLE_TARGET_NANOS / 2) interval = Math.min(SAMPLE, interval << 1);
        else if (took > SAMPLE_TARGET_NANOS) interval = Math.max(1, interval >> 1);
        untilSample = interval;
    }

    /**
     * A budget of {@code fraction} of what is left of this one, for one part of a step: time for a
     * budget of time, units for a budget of units, unlimited for an unlimited one. The part's work is
     * not counted here: add it with {@link #work}{@code (part.units())} when the part is done.
     */
    public StepBudget part(double fraction) {
        double f = Math.clamp(fraction, 0, 1);
        if (unitLimit != Long.MAX_VALUE) return ofUnits((long) Math.ceil(Math.max(0, unitLimit - units) * f));
        if (deadline == Long.MAX_VALUE) return unlimited();
        return new StepBudget((long) (remainingNanos() * f));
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
