package me.alex4386.typhon.core.job;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * The shape of work too big for the owning thread: a snapshot taken there in budgeted pieces, a
 * computation over it on a worker, and the result applied back on the owning thread in budgeted
 * pieces. The owning thread never waits for the worker; the worker never sees anything but the
 * snapshot.
 */
public final class SnapshotJob {
    private SnapshotJob() {}

    /**
     * @param snapshot copies what the computation needs, on the owning thread; the copy must not be
     *     shared with anything that changes
     * @param workers where the computation runs ({@link WorkerPool})
     * @param compute pure: reads only the snapshot
     * @param apply makes the job that applies the result on the owning thread
     * @return one job, at the snapshot's place and priority
     */
    public static <S, R, V> ResumableJob<V> of(ResumableJob<S> snapshot, Executor workers, Function<? super S, ? extends R> compute,
            Function<? super R, ? extends ResumableJob<V>> apply) {
        Objects.requireNonNull(workers);
        Objects.requireNonNull(compute);
        Objects.requireNonNull(apply);
        ResumableJob<R> computed = snapshot.then(s -> Jobs.<R>offThread(workers, () -> compute.apply(s)));
        return computed.then(apply::apply);
    }
}
