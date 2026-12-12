package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.job.Dispatcher;
import me.alex4386.typhon.core.job.JobScheduler;
import me.alex4386.typhon.core.job.Place;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.job.WorkerPool;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.logging.Level;

/**
 * The plugin's one {@link JobScheduler}: the block writes of the vents' own systems and every other
 * pass too large for one tick, as resumable jobs. It runs at the end of the worlds' tick with what
 * the engines left of {@code budget.tickMillis} (at least an eighth of it); on Folia each place runs
 * on the region that owns it, within that region thread's own share per tick. {@link #WORKERS} runs
 * the pure computations of snapshot jobs.
 */
public final class TyphonWork {
    public static final JobScheduler QUEUE = new JobScheduler(e -> {
        if (TyphonPlugin.plugin != null) TyphonPlugin.plugin.getLogger().log(Level.WARNING, "a queued job failed", e);
    });

    public static final WorkerPool WORKERS = new WorkerPool("Typhon worker", WorkerPool.defaultThreads());

    /** Folia: the global region for {@link Place#GLOBAL}, else the region owning the chunk. */
    private static final Dispatcher REGIONS = (place, task) -> {
        if (place.global()) Bukkit.getGlobalRegionScheduler().run(TyphonPlugin.plugin, t -> task.run());
        else Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, (World) place.world(), place.chunkX(), place.chunkZ(), t -> task.run());
    };

    private TyphonWork() {}

    /** The place of a world's block column. */
    public static Place at(World world, int blockX, int blockZ) {
        return Place.ofBlock(world, blockX, blockZ);
    }

    /**
     * Runs the queue for this tick.
     *
     * @param tickNanos {@code budget.tickMillis} in ns
     * @param usedNanos what the worlds' tick spent of it already on this thread
     */
    static void tick(long tickNanos, long usedNanos) {
        if (QUEUE.pending() == 0) return;
        if (TyphonMultithreading.isPaperMultithread) {
            QUEUE.dispatch(REGIONS, tickNanos);
            return;
        }
        QUEUE.run(new StepBudget(Math.max(tickNanos / 8, tickNanos - usedNanos)));
    }

    /** The plugin stops: queued jobs are dropped and the workers stop. */
    static void shutdown() {
        QUEUE.clear();
        WORKERS.close(1000);
    }
}
