package me.alex4386.typhon.core.job;

import java.util.Objects;
import java.util.function.Function;

/**
 * A piece of work that goes on from where it stopped: each {@link #step} advances it from its own
 * cursor until the budget is spent and says whether it is done; {@link #result} then gives what it
 * made. A job is stepped only by the thread that owns its {@link #place} (see {@link JobScheduler}),
 * so it may touch whatever that thread owns without locks; work for other threads goes through
 * {@link Jobs#offThread} and comes back as the next job of a chain.
 *
 * <p>Jobs compose: {@link #map} turns the result, {@link #then} runs a further job on it. A chain
 * runs on the first job's place and priority. A typical shape takes a snapshot in budgeted pieces,
 * computes on a worker, and applies the result in budgeted pieces:
 *
 * <pre>{@code
 * ResumableJob<Void> job = snapshot                       // ResumableJob<S>, on the owning thread
 *         .then(s -> Jobs.offThread(workers, () -> compute(s)))  // R, on a worker
 *         .then(r -> apply(r));                           // ResumableJob<Void>, on the owning thread
 * }</pre>
 *
 * ({@link SnapshotJob#of} spells this out.)
 *
 * @param <T> what the job makes; {@link Void} for jobs that only act
 */
public interface ResumableJob<T> {
    /**
     * Advances the job while {@code budget} lasts. A job should do at least a little each call (so
     * that it finishes even under budgets spent on entry) and stop soon after the budget is spent,
     * counting its work with {@link StepBudget#work}.
     *
     * @return true when the job is done and {@link #result} may be read
     */
    boolean step(StepBudget budget);

    /** What the job made; only valid after {@link #step} returned true. */
    T result();

    /**
     * False while the job waits for something outside its thread (work on another thread); the
     * scheduler does not step it then. Default: always ready.
     */
    default boolean ready() {
        return true;
    }

    /** The priority it runs at. Default {@link Priority#NORMAL}. */
    default Priority priority() {
        return Priority.NORMAL;
    }

    /** Where it runs. Default {@link Place#GLOBAL}. */
    default Place place() {
        return Place.GLOBAL;
    }

    /** The name its costs are counted under in {@link JobScheduler#stats}. */
    default String name() {
        String n = getClass().getSimpleName();
        return n.isEmpty() ? "job" : n;
    }

    /**
     * The job is dropped before it is done: let go of what it holds. Called on its owning thread.
     * Default: nothing.
     */
    default void cancel() {}

    /** This job, then {@code f} of its result (applied on the owning thread when it is done). */
    default <R> ResumableJob<R> map(Function<? super T, ? extends R> f) {
        Objects.requireNonNull(f);
        return then(t -> Jobs.done(f.apply(t)));
    }

    /** This job, then the job {@code next} makes of its result, in the same budget where it fits. */
    default <R> ResumableJob<R> then(Function<? super T, ? extends ResumableJob<R>> next) {
        return new Chain<>(this, next);
    }

    /** This job at another place. */
    default ResumableJob<T> at(Place place) {
        return Jobs.with(this, Objects.requireNonNull(place), priority(), name());
    }

    /** This job at another priority. */
    default ResumableJob<T> withPriority(Priority priority) {
        return Jobs.with(this, place(), Objects.requireNonNull(priority), name());
    }

    /** This job counted under another name. */
    default ResumableJob<T> named(String name) {
        return Jobs.with(this, place(), priority(), Objects.requireNonNull(name));
    }
}
