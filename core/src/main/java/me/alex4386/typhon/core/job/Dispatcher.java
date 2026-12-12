package me.alex4386.typhon.core.job;

/**
 * Runs a task on the thread that owns a place. Hosts implement it: on Paper and Fabric every place
 * is the server thread; on Folia a chunk's place is its region's thread and {@link Place#GLOBAL} the
 * global region; tests and the standalone runner may run the task at once.
 */
@FunctionalInterface
public interface Dispatcher {
    /** Runs {@code task} later on the thread that owns {@code place}. Any thread may call it. */
    void execute(Place place, Runnable task);

    /** Runs every task at once on the calling thread (one thread owns everything, or a test). */
    Dispatcher CALLER = (place, task) -> task.run();
}
