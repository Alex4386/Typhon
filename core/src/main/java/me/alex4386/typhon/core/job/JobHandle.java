package me.alex4386.typhon.core.job;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * What the submitter of a job holds ({@link JobScheduler#submit}): ask whether it is done, read its
 * result, cancel it, or attach continuations. A continuation runs on the thread that owns the job's
 * place (the thread that stepped it), right after it ends, or soon after if attached later.
 *
 * <p>Thread safety: every method may be called from any thread.
 */
public final class JobHandle<T> {
    /** Where a job stands. */
    public enum State {
        PENDING,
        DONE,
        FAILED,
        CANCELLED
    }

    private final JobScheduler scheduler;
    private final Place place;
    private final String name;
    private volatile State state = State.PENDING;
    private volatile boolean cancelAsked;
    private T result;
    private Throwable failure;
    private List<Consumer<JobHandle<T>>> continuations = new ArrayList<>();

    JobHandle(JobScheduler scheduler, Place place, String name) {
        this.scheduler = scheduler;
        this.place = place;
        this.name = name;
    }

    public State state() {
        return state;
    }

    /** True once the job ended in any way. */
    public boolean isDone() {
        return state != State.PENDING;
    }

    public boolean succeeded() {
        return state == State.DONE;
    }

    public boolean cancelled() {
        return state == State.CANCELLED;
    }

    public Place place() {
        return place;
    }

    public String name() {
        return name;
    }

    /** The result of a job that succeeded. */
    public synchronized T result() {
        if (state != State.DONE) throw new IllegalStateException("job " + name + " is " + state);
        return result;
    }

    /** What a failed job threw, else null. */
    public synchronized Throwable failure() {
        return failure;
    }

    /**
     * Asks for the job to be dropped. It is dropped on its owning thread before its next step
     * ({@link ResumableJob#cancel} is called there); a job already done stays done.
     */
    public void cancel() {
        cancelAsked = true;
        scheduler.wake(place);
    }

    boolean cancelAsked() {
        return cancelAsked;
    }

    /** Runs {@code then} with the result once the job succeeds, on the owning thread. */
    public JobHandle<T> whenDone(Consumer<? super T> then) {
        return whenFinished(h -> {
            if (h.succeeded()) then.accept(h.result());
        });
    }

    /** Runs {@code then} once the job ended in any way, on the owning thread. */
    public JobHandle<T> whenFinished(Consumer<JobHandle<T>> then) {
        synchronized (this) {
            if (continuations != null) {
                continuations.add(then);
                return this;
            }
        }
        // already ended: run it on the owning thread all the same
        scheduler.submit(Jobs.run(() -> then.accept(this), 1).at(place).withPriority(Priority.IMMEDIATE).named("continuation"));
        return this;
    }

    /** A future completed (on the owning thread) when the job ends; cancelled when the job is. */
    public CompletableFuture<T> toFuture() {
        CompletableFuture<T> f = new CompletableFuture<>();
        whenFinished(h -> {
            switch (h.state()) {
                case DONE -> f.complete(h.result());
                case FAILED -> f.completeExceptionally(h.failure());
                default -> f.cancel(false);
            }
        });
        return f;
    }

    /** Ends the job; runs the continuations on the calling (owning) thread. */
    void finish(State end, T value, Throwable error) {
        List<Consumer<JobHandle<T>>> run;
        synchronized (this) {
            if (state != State.PENDING) return;
            result = value;
            failure = error;
            state = end;
            run = continuations;
            continuations = null;
        }
        for (Consumer<JobHandle<T>> c : run) {
            try {
                c.accept(this);
            } catch (RuntimeException | AssertionError e) {
                scheduler.failed(e);
            }
        }
    }
}
