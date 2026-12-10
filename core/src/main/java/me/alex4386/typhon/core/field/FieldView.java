package me.alex4386.typhon.core.field;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

import java.util.Arrays;

/**
 * Immutable snapshots of the fields for listeners and entity tasks on other threads: no lock, at
 * most one tick old. The simulation publishes once per tick ({@link #publish}); a reader costs one
 * volatile read, a hash probe and an array read, and never waits for a simulation step.
 *
 * <p>Held per chunk, one value per {@link SurfaceModel#CELL} × CELL block columns: the temperature
 * of the ground (the shallow temperature the groundwater works out where heat lies under a column,
 * else the heat field's top cell), the gas hazard level of the air next to the ground and
 * the acid gas dose the ground has taken. {@code holds} joins with block expression.
 */
public final class FieldView {
    /** Values per chunk. */
    private static final int SIDE = 16 >> SurfaceModel.SHIFT, VALUES = SIDE * SIDE;

    /** What is published of one chunk. Never changed once published. */
    private static final class Chunk {
        final float[] ground = new float[VALUES], shallow = new float[VALUES], acid = new float[VALUES];
        final byte[] gas = new byte[VALUES];

        Chunk() {
            Arrays.fill(ground, Float.NaN);
            Arrays.fill(shallow, Float.NaN);
        }

        Chunk(Chunk other) {
            System.arraycopy(other.ground, 0, ground, 0, VALUES);
            System.arraycopy(other.shallow, 0, shallow, 0, VALUES);
            System.arraycopy(other.acid, 0, acid, 0, VALUES);
            System.arraycopy(other.gas, 0, gas, 0, VALUES);
        }

        boolean empty() {
            for (int i = 0; i < VALUES; i++) if (ground[i] == ground[i] || shallow[i] == shallow[i] || acid[i] != 0 || gas[i] != 0) return false;
            return true;
        }
    }

    /** Never changed once published: a new map replaces it. By chunk key. */
    private volatile Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
    /** The writer's side, under the world lock: chunks changed since the last publish. */
    private final Long2ObjectOpenHashMap<Chunk> pending = new Long2ObjectOpenHashMap<>();

    private static int index(int x, int z) {
        return ((z & 15) >> SurfaceModel.SHIFT) * SIDE + ((x & 15) >> SurfaceModel.SHIFT);
    }

    /**
     * Temperature of the ground surface of a column (°C), or NaN where nothing has warmed it: the
     * caller then uses the air temperature it knows. Callable from any thread.
     */
    public float groundC(int x, int z) {
        Chunk chunk = chunks.get(Keys.column(x >> 4, z >> 4));
        if (chunk == null) return Float.NaN;
        int i = index(x, z);
        float shallow = chunk.shallow[i];
        return shallow == shallow ? shallow : chunk.ground[i];
    }

    /**
     * {@code GasHazard} level (0 none, 1 nausea, 2 damage) of the air next to the ground of a column.
     * {@code y} is taken to be within the gas layer: the view does not hold the floor. Callable from any thread.
     */
    public int gasLevel(int x, int y, int z) {
        Chunk chunk = chunks.get(Keys.column(x >> 4, z >> 4));
        return chunk == null ? 0 : chunk.gas[index(x, z)];
    }

    /** Acid gas (SO2 and H2S) the ground of a column has taken (ppm·s). Callable from any thread. */
    public float acidDose(int x, int z) {
        Chunk chunk = chunks.get(Keys.column(x >> 4, z >> 4));
        return chunk == null ? 0 : chunk.acid[index(x, z)];
    }

    /** Chunks with anything published. */
    public int chunks() {
        return chunks.size();
    }

    // ---- the writer ----

    private Chunk edit(int x, int z) {
        long key = Keys.column(x >> 4, z >> 4);
        Chunk chunk = pending.get(key);
        if (chunk == null) {
            Chunk old = chunks.get(key);
            pending.put(key, chunk = old == null ? new Chunk() : new Chunk(old));
        }
        return chunk;
    }

    /** Sets the temperature of the heat field's top cell at the column cell holding x, z in the next publish. Writer only. */
    public void groundC(int x, int z, float celsius) {
        edit(x, z).ground[index(x, z)] = celsius;
    }

    /** Sets the shallow temperature of the groundwater there (NaN: none). Writer only. */
    public void shallowC(int x, int z, float celsius) {
        edit(x, z).shallow[index(x, z)] = celsius;
    }

    /** Sets the gas hazard level there. Writer only. */
    public void setGasLevel(int x, int z, int level) {
        edit(x, z).gas[index(x, z)] = (byte) level;
    }

    /** Sets the acid gas dose there (ppm·s). Writer only. */
    public void acidDose(int x, int z, float ppmS) {
        edit(x, z).acid[index(x, z)] = ppmS;
    }

    /** Swaps in what changed since the last call: a copy of the chunk table with the new chunks. Costs nothing when nothing changed. */
    public void publish() {
        if (pending.isEmpty()) return;
        Long2ObjectOpenHashMap<Chunk> next = chunks.clone();
        for (var entry : pending.long2ObjectEntrySet()) {
            Chunk chunk = entry.getValue();
            if (chunk.empty()) next.remove(entry.getLongKey());
            else next.put(entry.getLongKey(), chunk);
        }
        pending.clear();
        chunks = next;
    }
}
