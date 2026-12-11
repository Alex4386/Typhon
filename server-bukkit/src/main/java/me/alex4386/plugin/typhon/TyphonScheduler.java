package me.alex4386.plugin.typhon;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import java.util.HashMap;
import java.util.Map;

public class TyphonScheduler {
    public static Map<Integer, Object> tasks = new HashMap<>();
    private static int taskId = 1;

    private static synchronized int getNewTaskId() {
        while (tasks.containsKey(taskId)) {
            taskId++;
        }
        return taskId;
    }

    public static int registerGlobalTask(Runnable task, long interval) {
        return registerTask(null, task, interval);
    }

    public static int registerTask(Chunk chunk, Runnable task, long interval) {
        int targetId;

        // check if interval is less than 1, handle it.
        if (interval < 1) {
            interval = 1;
        }

        // check if this is a paper
        if (TyphonMultithreading.isPaperMultithread) {
            ScheduledTask scheduledTask;

            if (chunk == null) {
                scheduledTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                        TyphonPlugin.plugin,
                        _a -> task.run(),
                        1L,
                        interval
                );
            } else {
                scheduledTask = Bukkit.getRegionScheduler().runAtFixedRate(
                        TyphonPlugin.plugin,
                        chunk.getWorld(),
                        chunk.getX(),
                        chunk.getZ(),
                        _a -> task.run(),
                        1L,
                        interval
                );
            }

            targetId = TyphonScheduler.getNewTaskId();
            tasks.put(targetId, scheduledTask);
        } else {
            // THIS IS NOT A DEPRECATION. THIS IS A FALLBACK FOR NON-PAPER SERVERS
            targetId = Bukkit.getScheduler().scheduleSyncRepeatingTask(
                    TyphonPlugin.plugin,
                    task,
                    0L,
                    interval
            );

            if (targetId > taskId) taskId = targetId;
            tasks.put(taskId, task);
        }

        return taskId;
    }

    /**
     * A repeating task that runs where an entity is: on Folia by the entity's own scheduler (it follows
     * the entity between regions), elsewhere on the main thread. Retired with the entity.
     */
    public static int registerEntityTask(org.bukkit.entity.Entity entity, Runnable task, long interval) {
        if (interval < 1) interval = 1;
        if (!TyphonMultithreading.isPaperMultithread) return registerGlobalTask(task, interval);
        ScheduledTask scheduled = entity.getScheduler().runAtFixedRate(TyphonPlugin.plugin, _a -> task.run(), null, 1L, interval);
        if (scheduled == null) return -1; // the entity is gone
        synchronized (TyphonScheduler.class) {
            int id = getNewTaskId();
            tasks.put(id, scheduled);
            return id;
        }
    }

    public static void unregisterTask(int taskId) {
        if (tasks.containsKey(taskId)) {
            if (tasks.get(taskId) instanceof ScheduledTask) {
                ((ScheduledTask) tasks.get(taskId)).cancel();
            } else {
                Bukkit.getScheduler().cancelTask(taskId);
            }
            tasks.remove(taskId);
        }
    }


    // ========== delayed task ==============
    public static void runDelayed(Chunk chunk, Runnable task, long delay) {
        if (delay <= 0) {
            TyphonScheduler.run(chunk, task);
        }

        if (TyphonMultithreading.isPaperMultithread) {
            if (chunk == null) {
                Bukkit.getGlobalRegionScheduler().runDelayed(TyphonPlugin.plugin, _a -> task.run(), delay);
            } else {
                Bukkit.getRegionScheduler().runDelayed(TyphonPlugin.plugin, chunk.getWorld(), chunk.getX(), chunk.getZ(), _a -> task.run(), delay);
            }
        } else {
            Bukkit.getScheduler().runTaskLater(TyphonPlugin.plugin, task, delay);
        }
    }

    // =========== run task ============
    public static void run(Chunk chunk, Runnable task) {
        if (TyphonMultithreading.isPaperMultithread) {
            if (chunk == null) {
                Bukkit.getGlobalRegionScheduler().run(TyphonPlugin.plugin, _a -> task.run());
            } else {
                Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, chunk.getWorld(), chunk.getX(), chunk.getZ(), _a -> task.run());
            }
        } else {
            Bukkit.getScheduler().runTask(TyphonPlugin.plugin, task);
        }
    }



}
