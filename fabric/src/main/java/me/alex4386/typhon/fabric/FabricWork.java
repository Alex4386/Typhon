package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.job.JobScheduler;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.job.WorkerPool;

/**
 * The mod's one {@link JobScheduler} for work on the server's worlds that is too large for one
 * tick (a palette conversion), run on the server thread after the worlds' tick with what they left
 * of {@code budget.tickMillis} (at least an eighth of it). {@link #WORKERS} runs pure computations
 * and file listings of its jobs.
 */
public final class FabricWork {
    public static final JobScheduler QUEUE = new JobScheduler(e -> TyphonMod.LOGGER.warn("Typhon: a queued job failed", e));
    public static final WorkerPool WORKERS = new WorkerPool("Typhon worker", WorkerPool.defaultThreads());

    private FabricWork() {}

    /**
     * @param tickNanos {@code budget.tickMillis} in ns
     * @param usedNanos what the worlds' tick spent of it already
     */
    static void tick(long tickNanos, long usedNanos) {
        if (QUEUE.pending() == 0) return;
        QUEUE.run(new StepBudget(Math.max(tickNanos / 8, tickNanos - usedNanos)));
    }
}
