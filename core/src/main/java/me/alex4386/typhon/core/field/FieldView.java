package me.alex4386.typhon.core.field;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

/**
 * Immutable snapshots of the fields for listeners and entity tasks on other threads: no lock, at
 * most one tick old. The simulation publishes once per tick ({@link #publish}); a reader costs one
 * volatile read, a hash probe and an array read, and never waits for a simulation step.
 *
 * <p>This step holds the ground temperature. {@code holds}, air temperature and the gas levels join
 * with the engines that own them.
 */
public final class FieldView {
    /** Values per chunk: one per {@link SurfaceModel#CELL} × CELL block columns. */
    private static final int SIDE = 16 >> SurfaceModel.SHIFT, VALUES = SIDE * SIDE;

    /** Never changed once published: a new map replaces it. Chunk key to ground temperatures (°C), NaN where the ground is at its background. */
    private volatile Long2ObjectOpenHashMap<float[]> ground = new Long2ObjectOpenHashMap<>();
    /** The writer's side, under the world lock: chunks changed since the last publish (null value: gone). */
    private final Long2ObjectOpenHashMap<float[]> pending = new Long2ObjectOpenHashMap<>();

    private static int index(int x, int z) {
        return ((z & 15) >> SurfaceModel.SHIFT) * SIDE + ((x & 15) >> SurfaceModel.SHIFT);
    }

    /**
     * Temperature of the ground surface of a column (°C), or NaN where nothing has warmed it: the
     * caller then uses the air temperature it knows. Callable from any thread.
     */
    public float groundC(int x, int z) {
        float[] values = ground.get(Keys.column(x >> 4, z >> 4));
        return values == null ? Float.NaN : values[index(x, z)];
    }

    /** Chunks with a published ground temperature. */
    public int chunks() {
        return ground.size();
    }

    // ---- the writer ----

    /** The values of a chunk to change in the next publish; all NaN to start with. Writer only. */
    public float[] edit(int chunkX, int chunkZ) {
        long key = Keys.column(chunkX, chunkZ);
        float[] values = pending.get(key);
        if (values == null) {
            float[] old = ground.get(key);
            values = old == null ? new float[VALUES] : old.clone();
            if (old == null) java.util.Arrays.fill(values, Float.NaN);
            pending.put(key, values);
        }
        return values;
    }

    /** Sets the ground temperature of the column cell holding x, z in the next publish. Writer only. */
    public void groundC(int x, int z, float celsius) {
        edit(x >> 4, z >> 4)[index(x, z)] = celsius;
    }

    /** Swaps in what changed since the last call: a copy of the chunk table with the new arrays. Costs nothing when nothing changed. */
    public void publish() {
        if (pending.isEmpty()) return;
        Long2ObjectOpenHashMap<float[]> next = ground.clone();
        for (var entry : pending.long2ObjectEntrySet()) {
            float[] values = entry.getValue();
            boolean any = false;
            for (float v : values) any |= v == v;
            if (any) next.put(entry.getLongKey(), values);
            else next.remove(entry.getLongKey());
        }
        pending.clear();
        ground = next;
    }
}
