package me.alex4386.typhon.core.products.pdc;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import me.alex4386.typhon.core.job.WorkerPool;

/**
 * Runs a loop over rows (or columns) of the density currents' grid on several threads, for {@link DenseLayer#solve}.
 *
 * <p>Its own pool, not the workers' ({@link WorkerPool}): the solve runs on a worker, and a worker that waits for work queued
 * behind itself would wait forever. The calling thread works too, and takes rows until none is left; it then waits only for
 * rows already being worked on. So a busy pool only slows a loop down, it never holds it.
 *
 * <p>Each row is worked by one thread from start to end, and what a row adds up it keeps for itself (the caller sums the rows
 * in order after the loop). So which thread works a row, and how many there are, never changes a result.
 */
final class Lanes {
    /** A loop's body: works row {@code index} with the scratch of {@code lane} (0 to {@link #lanes} − 1). */
    @FunctionalInterface
    interface Body {
        void run(int index, int lane);
    }

    /** One thread: every loop runs on the caller. */
    static final Lanes SERIAL = new Lanes(null, 1, 0);
    /**
     * Fewest cells of the dense layer alone a loop must cover before it is shared out; below it the caller works it alone
     * (a part where the surge works counts each cell {@link DenseLayer#SURGE_WORK} times). Chosen from runs on cones of
     * 24² to 192² cells with 8 lanes: with every loop shared out, a small dense flow ran at twice its time on one thread;
     * at 1024 no run was slower than on one thread, and 4096 or 16384 gave less.
     */
    static final int MIN_CELLS = 1024;

    private static volatile Lanes shared;

    private final ForkJoinPool pool;
    /** How many threads work a loop at most, the caller included; scratch is made per lane. */
    final int lanes;
    /** Fewest cells a loop is shared out at. */
    private final long minCells;

    private Lanes(ForkJoinPool pool, int lanes, long minCells) {
        this.pool = pool;
        this.lanes = lanes;
        this.minCells = minCells;
    }

    /** Lanes on a pool of {@code threads} threads, plus the caller, sharing out loops of {@link #MIN_CELLS} or more. */
    static Lanes of(int threads) {
        return of(threads, MIN_CELLS);
    }

    /** As {@link #of(int)}, sharing out loops of {@code minCells} cells or more (tests: 0 shares out every loop). */
    static Lanes of(int threads, long minCells) {
        if (threads < 1) return SERIAL;
        AtomicInteger n = new AtomicInteger();
        ForkJoinPool pool = new ForkJoinPool(threads, p -> {
            ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(p);
            t.setName("typhon-pdc-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        }, null, true);
        return new Lanes(pool, threads + 1, minCells);
    }

    /**
     * The density currents' lanes, made on first use: as many pool threads as {@link WorkerPool#defaultThreads}, so a solve
     * takes at most the workers' share of the cores again. Daemons below normal priority: nothing needs to close them.
     */
    static Lanes shared() {
        Lanes l = shared;
        if (l != null) return l;
        synchronized (Lanes.class) {
            if (shared == null) shared = WorkerPool.defaultThreads() > 1 ? of(WorkerPool.defaultThreads()) : SERIAL;
            return shared;
        }
    }

    /**
     * Runs {@code body} for each index {@code from..to}, then returns. {@code cells} is the work in all, for the
     * shared-out bound. An exception in a row is thrown here, after every row started has ended.
     */
    void each(int from, int to, long cells, Body body) {
        int count = to - from + 1;
        if (count <= 0) return;
        if (pool == null || count < 2 || cells < minCells) {
            for (int i = from; i <= to; i++) body.run(i, 0);
            return;
        }
        int helpers = Math.min(lanes, count) - 1;
        // a few rows per grab: enough to balance rows of unequal work, few enough not to fight over the counter
        int grain = Math.max(1, count / (4 * (helpers + 1)));
        Loop loop = new Loop(from, to, grain, body, Thread.currentThread());
        for (int h = 1; h <= helpers; h++) {
            int lane = h;
            pool.execute(() -> loop.work(lane));
        }
        loop.work(0);
        while (loop.unfinished.get() != 0) LockSupport.park(loop);
        if (loop.failure != null) {
            if (loop.failure instanceof RuntimeException r) throw r;
            if (loop.failure instanceof Error e) throw e;
            throw new IllegalStateException(loop.failure);
        }
    }

    /** One loop's shared state: the next row to hand out, the rows not yet finished, the first failure. */
    private static final class Loop {
        final int from, to, grain;
        final Body body;
        final Thread caller;
        final AtomicInteger next;
        final AtomicInteger unfinished;
        volatile Throwable failure;

        Loop(int from, int to, int grain, Body body, Thread caller) {
            this.from = from;
            this.to = to;
            this.grain = grain;
            this.body = body;
            this.caller = caller;
            next = new AtomicInteger(from);
            unfinished = new AtomicInteger(to - from + 1);
        }

        void work(int lane) {
            while (true) {
                int a = next.getAndAdd(grain);
                if (a > to) return;
                int b = Math.min(to, a + grain - 1);
                try {
                    if (failure == null) for (int i = a; i <= b; i++) body.run(i, lane);
                } catch (Throwable t) {
                    if (failure == null) failure = t;
                } finally {
                    if (unfinished.addAndGet(-(b - a + 1)) == 0 && Thread.currentThread() != caller) LockSupport.unpark(caller);
                }
            }
        }
    }
}
