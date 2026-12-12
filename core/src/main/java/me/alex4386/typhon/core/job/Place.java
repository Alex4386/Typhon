package me.alex4386.typhon.core.job;

/**
 * Where a job runs: the thread that owns a chunk column of a world, or the global thread
 * ({@link #GLOBAL}). On a host where one thread owns everything every place is that thread; on a
 * host with regions (Folia) each place goes to the region that owns it ({@link Dispatcher}).
 *
 * @param world the host's world object, compared by identity and equals; null for {@link #GLOBAL}
 * @param chunkX chunk column x
 * @param chunkZ chunk column z
 */
public record Place(Object world, int chunkX, int chunkZ) {
    /** The place of jobs that touch no chunk. */
    public static final Place GLOBAL = new Place(null, 0, 0);

    /** The chunk column holding block column ({@code blockX}, {@code blockZ}). */
    public static Place ofBlock(Object world, int blockX, int blockZ) {
        return new Place(world, blockX >> 4, blockZ >> 4);
    }

    public boolean global() {
        return world == null;
    }
}
