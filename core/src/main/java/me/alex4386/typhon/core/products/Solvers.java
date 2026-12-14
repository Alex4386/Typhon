package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.SnapshotJob;
import me.alex4386.typhon.core.job.StepBudget;

import java.util.ArrayList;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * The products' off-thread runner: a solver's snapshot is taken on the world's thread in budgeted
 * pieces, its computation runs on a worker ({@code WorkerPool}), and its result goes to the
 * {@link ApplyQueue}. Built on {@link SnapshotJob}; the world never waits for a worker: a solver
 * still computing is passed over.
 *
 * <p>One solver per source is in flight at a time. A source that asks while its last solver still
 * runs is told so ({@link #submit} returns false) and keeps its input for the next ask: the backlog
 * is merged at the source, nothing is dropped.
 *
 * <p>Used on the world's thread only.
 */
public final class Solvers {
    private record Flight(Object source, ResumableJob<ApplyQueue.Result> job) {}

    private final Executor workers;
    private final ArrayList<Flight> flying = new ArrayList<>();
    /** Solvers that failed (an exception in the snapshot or the computation), and the last failure. */
    public long failures;
    public Throwable lastFailure;

    public Solvers(Executor workers) {
        this.workers = workers;
    }

    /** Whether a solver of this source is in flight. */
    public boolean busy(Object source) {
        for (Flight f : flying) if (f.source.equals(source)) return true;
        return false;
    }

    /** Solvers in flight. */
    public int inFlight() {
        return flying.size();
    }

    /**
     * Starts a solver unless one of the same source is in flight.
     *
     * @param snapshot copies what the computation needs, on the world's thread; shares nothing that changes
     * @param compute pure: reads only the snapshot
     * @return false: one of this source is still in flight; nothing was started
     */
    public <S> boolean submit(Object source, ResumableJob<S> snapshot, Function<? super S, ? extends ApplyQueue.Result> compute) {
        if (busy(source)) return false;
        ResumableJob<ApplyQueue.Result> job = SnapshotJob.of(snapshot, workers, compute, r -> Jobs.<ApplyQueue.Result>done(r));
        flying.add(new Flight(source, job));
        return true;
    }

    /** Steps the solvers that can go on (a snapshot being taken, a result come back) and hands finished results to {@code into}. */
    public void step(StepBudget budget, ApplyQueue into) {
        for (int i = 0; i < flying.size() && !budget.spent(); ) {
            Flight f = flying.get(i);
            boolean done;
            try {
                if (!f.job.ready()) {
                    i++;
                    continue;
                }
                done = f.job.step(budget);
                if (done) {
                    ApplyQueue.Result r = f.job.result();
                    if (r != null) into.offer(r);
                }
            } catch (RuntimeException e) {
                failures++;
                lastFailure = e;
                done = true;
            }
            if (done) flying.remove(i);
            else i++;
        }
    }

    /** Drops every solver in flight: the world closes. */
    public void cancel() {
        for (Flight f : flying) f.job.cancel();
        flying.clear();
    }
}
