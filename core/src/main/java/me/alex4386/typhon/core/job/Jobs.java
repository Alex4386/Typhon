package me.alex4386.typhon.core.job;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Ways to make jobs. */
public final class Jobs {
    private Jobs() {}

    /** One budgeted pass of a job that makes nothing: {@code true} when done. */
    @FunctionalInterface
    public interface Step {
        boolean step(StepBudget budget);
    }

    /** A job of {@code step} calls that makes nothing. */
    public static ResumableJob<Void> of(Step step) {
        Objects.requireNonNull(step);
        return new ResumableJob<>() {
            @Override
            public boolean step(StepBudget budget) {
                return step.step(budget);
            }

            @Override
            public Void result() {
                return null;
            }
        };
    }

    /** A job that runs {@code action} once, counted as {@code units} of work. */
    public static ResumableJob<Void> run(Runnable action, int units) {
        Objects.requireNonNull(action);
        return of(b -> {
            action.run();
            b.work(units);
            return true;
        });
    }

    /** A job that calls {@code work} once on its owning thread and makes what it returns. */
    public static <T> ResumableJob<T> supply(Supplier<? extends T> work) {
        Objects.requireNonNull(work);
        return new ResumableJob<>() {
            private T value;

            @Override
            public boolean step(StepBudget budget) {
                value = work.get();
                budget.work(1);
                return true;
            }

            @Override
            public T result() {
                return value;
            }
        };
    }

    /** A job that is done at once with {@code value}. */
    public static <T> ResumableJob<T> done(T value) {
        return new ResumableJob<>() {
            @Override
            public boolean step(StepBudget budget) {
                return true;
            }

            @Override
            public T result() {
                return value;
            }
        };
    }

    /**
     * A job that runs {@code work} once on {@code executor} (a worker pool, an I/O thread) and is
     * done when it has: it is not {@linkplain ResumableJob#ready ready} meanwhile, so the scheduler
     * does not wait for it. {@code work} must not touch anything the owning thread owns; give it a
     * snapshot. A failure of {@code work} fails the job.
     */
    public static <T> ResumableJob<T> offThread(Executor executor, Callable<? extends T> work) {
        return new OffThread<>(Objects.requireNonNull(executor), Objects.requireNonNull(work));
    }

    /** The jobs one after another, at the first's place; makes nothing. */
    public static ResumableJob<Void> sequence(List<? extends ResumableJob<?>> jobs) {
        List<ResumableJob<?>> list = new ArrayList<>(jobs);
        if (list.isEmpty()) return done(null);
        ResumableJob<Void> chain = list.get(0).map(x -> null);
        for (int i = 1; i < list.size(); i++) {
            ResumableJob<?> next = list.get(i);
            chain = chain.then(x -> next.map(y -> null));
        }
        return chain;
    }

    @SuppressWarnings("unchecked")
    static <T> ResumableJob<T> with(ResumableJob<T> job, Place place, Priority priority, String name) {
        ResumableJob<T> inner = job instanceof With<?> w ? (ResumableJob<T>) w.job : job;
        return new With<>(inner, place, priority, name);
    }

    /** A job with its place, priority or name changed. */
    private record With<T>(ResumableJob<T> job, Place place, Priority priority, String name) implements ResumableJob<T> {
        @Override
        public boolean step(StepBudget budget) {
            return job.step(budget);
        }

        @Override
        public T result() {
            return job.result();
        }

        @Override
        public boolean ready() {
            return job.ready();
        }

        @Override
        public void cancel() {
            job.cancel();
        }
    }

    private static final class OffThread<T> implements ResumableJob<T> {
        private final Executor executor;
        private final Callable<? extends T> work;
        private CompletableFuture<T> future;

        OffThread(Executor executor, Callable<? extends T> work) {
            this.executor = executor;
            this.work = work;
        }

        @Override
        public boolean step(StepBudget budget) {
            if (future == null) {
                future = new CompletableFuture<>();
                CompletableFuture<T> f = future;
                executor.execute(() -> {
                    if (f.isDone()) return; // cancelled before it ran
                    try {
                        f.complete(work.call());
                    } catch (Throwable e) {
                        f.completeExceptionally(e);
                    }
                });
                budget.work(1);
                return false;
            }
            return future.isDone();
        }

        @Override
        public T result() {
            try {
                return future.join();
            } catch (CompletionException e) {
                Throwable c = e.getCause();
                if (c instanceof RuntimeException r) throw r;
                if (c instanceof Error err) throw err;
                throw e;
            }
        }

        @Override
        public boolean ready() {
            return future == null || future.isDone();
        }

        @Override
        public void cancel() {
            if (future != null) future.cancel(false);
        }

        @Override
        public String name() {
            return "offThread";
        }
    }
}
