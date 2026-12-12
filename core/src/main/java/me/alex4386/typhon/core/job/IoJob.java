package me.alex4386.typhon.core.job;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;

/**
 * File work on an I/O thread: the owning thread hands over bytes or a path and goes on; the job is
 * done when the I/O thread has finished. Chain an apply after it to take the result back on the
 * owning thread ({@link ResumableJob#then}).
 */
public final class IoJob {
    private IoJob() {}

    /** A job running {@code work} once on {@code io} (one thread keeps the writes to a file in order). */
    public static <T> ResumableJob<T> of(Executor io, Callable<? extends T> work) {
        return Jobs.<T>offThread(io, work).named("io");
    }
}
