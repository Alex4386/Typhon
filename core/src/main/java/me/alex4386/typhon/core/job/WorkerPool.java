package me.alex4386.typhon.core.job;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Threads for pure computation over snapshots ({@link Jobs#offThread}, {@link SnapshotJob}). Its
 * threads are daemons below normal priority, so they never hold up the host's own threads or its
 * exit. Work given to it must touch nothing a host thread owns.
 */
public final class WorkerPool implements Executor, AutoCloseable {
    private final ExecutorService executor;

    /** @param threads how many; at least one */
    public WorkerPool(String name, int threads) {
        AtomicInteger n = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        };
        executor = Executors.newFixedThreadPool(Math.max(1, threads), factory);
    }

    private static volatile WorkerPool shared;

    /**
     * One pool for whoever has none of their own, made on first use with {@link #defaultThreads}
     * threads. Its threads are daemons: nothing needs to close it.
     */
    public static WorkerPool shared() {
        WorkerPool pool = shared;
        if (pool != null) return pool;
        synchronized (WorkerPool.class) {
            if (shared == null) shared = new WorkerPool("worker", defaultThreads());
            return shared;
        }
    }

    /** About half the cores less one: the host's own threads keep the rest. */
    public static int defaultThreads() {
        return Math.max(1, Runtime.getRuntime().availableProcessors() / 2 - 1);
    }

    @Override
    public void execute(Runnable task) {
        executor.execute(task);
    }

    /** Stops taking work; waits up to {@code millis} for what runs. */
    public void close(long millis) {
        executor.shutdown();
        try {
            executor.awaitTermination(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor.shutdownNow();
    }

    @Override
    public void close() {
        close(1000);
    }
}
