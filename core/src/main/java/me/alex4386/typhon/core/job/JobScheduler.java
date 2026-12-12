package me.alex4386.typhon.core.job;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * Runs {@link ResumableJob}s within a per-tick budget, each on the thread that owns its
 * {@link Place}.
 *
 * <p>Order: all ready jobs of a higher {@link Priority} get the budget before any of a lower one.
 * Within a priority the places take turns, and the jobs of one place take turns in the order they
 * were queued; the turn starts one place further on each tick, so no place starves. A job is stepped
 * at most once per run, with what is left of the budget; one that is not done goes to the back of
 * its line. Jobs that are not {@linkplain ResumableJob#ready ready} (waiting for another thread) are
 * passed over. Under a budget of work units ({@link StepBudget#ofUnits}) jobs submitted from one
 * thread run in the same order on every run.
 *
 * <p>Two ways to run: where one thread owns every place, that thread calls {@link #run} each tick.
 * With regions (Folia), the host's tick calls {@link #dispatch}, which sends each place with work to
 * its owner through a {@link Dispatcher}, one task per place at a time; each thread then spends at
 * most {@code nanosPerTick} per tick of its own across the places it runs.
 *
 * <p>Thread safety: {@link #submit}, {@link JobHandle} and {@link #stats} may be used from any
 * thread. {@link #run} and {@link #dispatch} are called by the host's tick thread(s).
 */
public final class JobScheduler {
    private static final Priority[] PRIORITIES = Priority.values();
    /** A tick, for a thread run by {@link #dispatch}: its budget starts again this long after the last start. */
    private static final long TICK_NANOS = 50_000_000L;

    private static final class Entry<T> {
        final ResumableJob<T> job;
        final JobHandle<T> handle;
        long lastRun = -1;

        Entry(ResumableJob<T> job, JobHandle<T> handle) {
            this.job = job;
            this.handle = handle;
        }
    }

    private static final class Lane {
        final Place place;
        @SuppressWarnings("unchecked")
        final ConcurrentLinkedQueue<Entry<?>>[] queues = new ConcurrentLinkedQueue[PRIORITIES.length];
        final AtomicBoolean flying = new AtomicBoolean();
        /** Set under the lane's lock when it leaves the map; a submit then goes to a new lane. */
        boolean dead;

        Lane(Place place) {
            this.place = place;
            for (int i = 0; i < queues.length; i++) queues[i] = new ConcurrentLinkedQueue<>();
        }

        boolean empty() {
            for (ConcurrentLinkedQueue<Entry<?>> q : queues) if (!q.isEmpty()) return false;
            return true;
        }
    }

    /** What a kind of job (by {@link ResumableJob#name}) has cost so far. */
    public record Stats(String name, long steps, long finished, long totalNanos, long worstNanos) {
        public double meanMillis() {
            return steps == 0 ? 0 : totalNanos / 1e6 / steps;
        }
    }

    private static final class Cost {
        final LongAdder steps = new LongAdder(), finished = new LongAdder(), total = new LongAdder();
        final AtomicLong worst = new AtomicLong();
    }

    private final ConcurrentHashMap<Place, Lane> lanes = new ConcurrentHashMap<>();
    /** The lanes in the order they were made, for a deterministic turn. */
    private final ConcurrentLinkedQueue<Lane> order = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Cost> costs = new ConcurrentHashMap<>();
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong runs = new AtomicLong();
    private final int[] turn = new int[PRIORITIES.length];
    private final Consumer<Throwable> onFailure;
    private final ThreadLocal<long[]> spent = ThreadLocal.withInitial(() -> new long[] {System.nanoTime(), 0});

    /** @param onFailure where a job's or continuation's failure is reported (the job then ends as failed) */
    public JobScheduler(Consumer<Throwable> onFailure) {
        this.onFailure = Objects.requireNonNull(onFailure);
    }

    /** A scheduler that reports failures nowhere (they still end the job as failed). */
    public JobScheduler() {
        this(e -> {});
    }

    /** Queues a job; it runs at its place and priority. Any thread. */
    public <T> JobHandle<T> submit(ResumableJob<T> job) {
        Objects.requireNonNull(job);
        Place place = Objects.requireNonNull(job.place());
        JobHandle<T> handle = new JobHandle<>(this, place, job.name());
        Entry<T> entry = new Entry<>(job, handle);
        int p = job.priority().ordinal();
        pending.incrementAndGet();
        while (true) {
            Lane lane = lanes.computeIfAbsent(place, this::newLane);
            synchronized (lane) {
                if (lane.dead) continue;
                lane.queues[p].add(entry);
                return handle;
            }
        }
    }

    private Lane newLane(Place place) {
        Lane lane = new Lane(place);
        order.add(lane);
        return lane;
    }

    /** Jobs queued and not yet ended. */
    public long pending() {
        return pending.get();
    }

    /**
     * Runs the jobs of every place on the calling thread while {@code budget} lasts. Only for hosts
     * where the calling thread owns every place.
     */
    public void run(StepBudget budget) {
        long run = runs.incrementAndGet();
        Lane[] ls = order.toArray(new Lane[0]);
        if (ls.length > 0) {
            for (int p = 0; p < PRIORITIES.length && !budget.spent(); p++) {
                boolean progress = true;
                while (progress && !budget.spent()) {
                    progress = false;
                    int start = Math.floorMod(turn[p], ls.length);
                    for (int k = 0; k < ls.length && !budget.spent(); k++) {
                        if (stepOne(ls[(start + k) % ls.length], p, budget, run)) progress = true;
                    }
                }
                turn[p]++;
            }
        }
        prune();
    }

    /** Runs the jobs of one place on the calling thread (which owns it) while {@code budget} lasts. */
    public void run(Place place, StepBudget budget) {
        Lane lane = lanes.get(place);
        if (lane != null) runLane(lane, budget, runs.incrementAndGet());
    }

    /**
     * Sends each place with work to its owner, at most one task per place at a time. Each owning
     * thread spends at most {@code nanosPerTick} of each of its ticks on them (counted per thread
     * across places); what does not fit goes on at the next dispatch. Called once per tick.
     */
    public void dispatch(Dispatcher dispatcher, long nanosPerTick) {
        for (Lane lane : order) {
            if (lane.empty() || !lane.flying.compareAndSet(false, true)) continue;
            try {
                dispatcher.execute(lane.place, () -> {
                    try {
                        long left = threadLeft(nanosPerTick);
                        if (left <= 0) return;
                        long start = System.nanoTime();
                        runLane(lane, new StepBudget(left), runs.incrementAndGet());
                        threadSpend(System.nanoTime() - start);
                    } finally {
                        lane.flying.set(false);
                    }
                });
            } catch (RuntimeException e) {
                lane.flying.set(false);
                failed(e);
            }
        }
        prune();
    }

    private void runLane(Lane lane, StepBudget budget, long run) {
        for (int p = 0; p < PRIORITIES.length && !budget.spent(); p++) {
            while (!budget.spent() && stepOne(lane, p, budget, run)) {
                // each ready job once per run
            }
        }
    }

    /**
     * Steps the first job of a lane's line that is ready and not yet stepped in this run.
     *
     * @return true if one was stepped (or dropped)
     */
    private boolean stepOne(Lane lane, int p, StepBudget budget, long run) {
        ConcurrentLinkedQueue<Entry<?>> q = lane.queues[p];
        for (int seen = 0, n = q.size(); seen < n; seen++) {
            Entry<?> e = q.poll();
            if (e == null) return false;
            if (e.handle.cancelAsked()) {
                drop(e);
                return true;
            }
            if (e.lastRun == run || !e.job.ready()) {
                q.add(e);
                continue;
            }
            e.lastRun = run;
            if (!step(e, budget)) q.add(e);
            return true;
        }
        return false;
    }

    /** @return true when the entry ended (done or failed) */
    private <T> boolean step(Entry<T> e, StepBudget budget) {
        Cost cost = costs.computeIfAbsent(e.job.name(), k -> new Cost());
        long start = System.nanoTime();
        boolean done;
        T value = null;
        Throwable error = null;
        try {
            done = e.job.step(budget);
            if (done) value = e.job.result();
        } catch (RuntimeException | AssertionError | LinkageError x) {
            done = true;
            error = x;
        }
        long took = System.nanoTime() - start;
        cost.steps.increment();
        cost.total.add(took);
        cost.worst.accumulateAndGet(took, Math::max);
        if (!done) return false;
        cost.finished.increment();
        pending.decrementAndGet();
        if (error != null) {
            failed(error);
            e.handle.finish(JobHandle.State.FAILED, null, error);
        } else {
            e.handle.finish(JobHandle.State.DONE, value, null);
        }
        return true;
    }

    private void drop(Entry<?> e) {
        pending.decrementAndGet();
        try {
            e.job.cancel();
        } catch (RuntimeException x) {
            failed(x);
        }
        e.handle.finish(JobHandle.State.CANCELLED, null, null);
    }

    private void prune() {
        for (Lane lane : order) {
            if (!lane.empty() || lane.flying.get()) continue;
            synchronized (lane) {
                if (!lane.empty() || lane.flying.get()) continue;
                lane.dead = true;
                lanes.remove(lane.place, lane);
            }
            order.remove(lane);
        }
    }

    /**
     * Drops every job not yet ended, on the calling thread (a world closes, the host stops): their
     * handles end as cancelled.
     */
    public void clear() {
        for (Lane lane : order) {
            for (ConcurrentLinkedQueue<Entry<?>> q : lane.queues) {
                for (Entry<?> e = q.poll(); e != null; e = q.poll()) drop(e);
            }
        }
        prune();
    }

    /** What each kind of job has cost, most expensive in total first. */
    public List<Stats> stats() {
        List<Stats> out = new ArrayList<>();
        costs.forEach((name, c) -> out.add(new Stats(name, c.steps.sum(), c.finished.sum(), c.total.sum(), c.worst.get())));
        out.sort(Comparator.comparingLong(Stats::totalNanos).reversed());
        return out;
    }

    void failed(Throwable e) {
        try {
            onFailure.accept(e);
        } catch (RuntimeException ignored) {
            // a broken reporter must not stop the jobs
        }
    }

    /** A handle asked for a cancel: nothing to do until the place runs again. */
    void wake(Place place) {}

    private long threadLeft(long nanosPerTick) {
        long[] s = spent.get();
        long now = System.nanoTime();
        if (now - s[0] >= TICK_NANOS) {
            s[0] = now;
            s[1] = 0;
        }
        return nanosPerTick - s[1];
    }

    private void threadSpend(long nanos) {
        spent.get()[1] += nanos;
    }
}
