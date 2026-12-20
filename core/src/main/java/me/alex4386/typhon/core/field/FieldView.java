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
 * the acid gas dose the ground has taken. The last density current's passage ({@link #passage}) is held at the
 * same cells, which are the density currents' cells too.
 *
 * <p>{@link #holds} is held per 16³ section, one bit per block and layer: the blocks the lava
 * fields, block expression and (later) geothermal features put in the world as lava and keep
 * vanilla's fluid rules off.
 */
public final class FieldView {
    /** Values per chunk. */
    private static final int SIDE = 16 >> SurfaceModel.SHIFT, VALUES = SIDE * SIDE;

    /** What is published of one chunk. Never changed once published. */
    private static final class Chunk {
        final float[] ground = new float[VALUES], shallow = new float[VALUES], acid = new float[VALUES];
        /**
         * CO2, SO2 and H2S in the gas layer (ppm by volume), three per value; null until gas has been there,
         * so the copies of chunks only warmed or cooled stay small.
         */
        float[] ppm;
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
            if (other.ppm != null) ppm = other.ppm.clone();
        }

        boolean empty() {
            for (int i = 0; i < VALUES; i++) if (ground[i] == ground[i] || shallow[i] == shallow[i] || acid[i] != 0 || gas[i] != 0) return false;
            if (ppm != null) for (float v : ppm) if (v != 0) return false;
            return true;
        }
    }

    /** Never changed once published: a new map replaces it. By chunk key. */
    private volatile Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
    /** Ash in the air per chunk: as {@link #chunks}, and the writer's changes (null: cleared). */
    private volatile Long2ObjectOpenHashMap<Air> air = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Air> airPending = new Long2ObjectOpenHashMap<>();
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

    /**
     * CO2, SO2 and H2S in the gas layer next to the ground of a column (ppm by volume) into {@code out[0..2]};
     * zeros where there is none. As {@link #gasLevel}, {@code y} is not looked at. Callable from any thread.
     */
    public void gasPpm(int x, int z, float[] out) {
        Chunk chunk = chunks.get(Keys.column(x >> 4, z >> 4));
        if (chunk == null || chunk.ppm == null) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        int i = 3 * index(x, z);
        out[0] = chunk.ppm[i];
        out[1] = chunk.ppm[i + 1];
        out[2] = chunk.ppm[i + 2];
    }

    /**
     * The ash in the air near the ground of a chunk ({@code products.AshAir}): its fog level (0 none), all of it, its
     * PM10 part and its inhalable part (kg/m³), and the visibility (m). Never changed once published.
     */
    public record Air(int fogLevel, float ashKgPerM3, float pm10KgPerM3, float inhalableKgPerM3, float visibilityM) {
        public static final Air NONE = new Air(0, 0, 0, 0, Float.POSITIVE_INFINITY);
    }

    /** The ash in the air of a chunk near the ground ({@link Air#NONE} where there is none). Callable from any thread. */
    public Air air(int chunkX, int chunkZ) {
        Air a = air.get(Keys.column(chunkX, chunkZ));
        return a == null ? Air.NONE : a;
    }

    /** Bumped by every publish that changed the ash in the air: a reader that saw this version has seen it all. */
    private volatile long airVersion;

    /** The version of the ash in the air published ({@link #publish}). Callable from any thread. */
    public long airVersion() {
        return airVersion;
    }

    /** Chunks with ash in the air published. */
    public int airChunks() {
        return air.size();
    }

    /** Sets the ash in the air of a chunk for the next publish; {@link Air#NONE} or null clears it. Writer only. */
    public void air(int chunkX, int chunkZ, Air a) {
        long key = Keys.column(chunkX, chunkZ);
        Air now = airPending.containsKey(key) ? airPending.get(key) : air.get(key);
        Air next = a == null || a.equals(Air.NONE) ? null : a;
        if (java.util.Objects.equals(now, next)) return;
        airPending.put(key, next);
    }

    /**
     * A density current's passage over one cell of {@link SurfaceModel#CELL}² columns (products plan P13a), as
     * {@code products.pdc.Pdc} booked it. Times are on the world clock (s); NaN where that layer never reached the cell.
     * Never changed once published.
     *
     * <p>The dense layer at its pressure peak: speed u (m/s), thickness h (m), bulk density ρd (kg/m³), its vector
     * (m/s) and temperature (°C). The surge at its pressure peak, all from one solver step: density ρs (kg/m³), speed |v|
     * (m/s), thickness hs (m), its vector (m/s); its particles' settling speed w_t (m/s) at ρs, the gas density ρg and the
     * particle density ρp (kg/m³) at its temperature (°C) there, and its particle diameter (m). {@code products.pdc.Impact}
     * turns these into loads.
     */
    public record Current(double denseArrivalS, double denseEndS, float denseSpeed, float denseThicknessM, float denseDensity, float denseX,
                          float denseZ, float denseC, double surgeArrivalS, double surgeEndS, float surgeDensity, float surgeSpeed,
                          float surgeThicknessM, float surgeX, float surgeZ, float settlingMPerS, float gasDensity, float particleDensity,
                          float surgeC, float surgeDiameterM) {
        /** The earliest arrival of either layer (s), NaN where neither came. */
        public double arrivalS() {
            return denseArrivalS == denseArrivalS ? surgeArrivalS == surgeArrivalS ? Math.min(denseArrivalS, surgeArrivalS) : denseArrivalS
                    : surgeArrivalS;
        }

        /** The latest end of either layer's passage (s), NaN where neither came. */
        public double endS() {
            return denseEndS == denseEndS ? surgeEndS == surgeEndS ? Math.max(denseEndS, surgeEndS) : denseEndS : surgeEndS;
        }
    }

    /**
     * A lahar's passage over one cell of {@link SurfaceModel#CELL}² columns (products plan P26f), as
     * {@code products.lahar.Lahars} booked it. Times on the world clock (s): from its arrival to the last time it was at
     * least 10 cm thick there. Its peak thickness (m) and peak speed (m/s); at its peak dynamic pressure its velocity (m/s,
     * east and south), the mixture's density (kg/m³) and its sediment concentration by volume. Never changed once published.
     */
    public record Mudflow(double arrivalS, double endS, float depthM, float speed, float x, float z, float density, float cv) {
        /** Whether it passes at {@code clockS}. */
        public boolean passing(double clockS) {
            return clockS >= arrivalS && clockS <= endS;
        }
    }

    /** Lahars' passages per chunk, as {@link #currents}. */
    private volatile Long2ObjectOpenHashMap<Mudflow[]> mudflows = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Mudflow[]> mudflowsPending = new Long2ObjectOpenHashMap<>();

    /** The last lahar that passed the cell holding a column, or null. Callable from any thread. */
    public Mudflow mudflow(int x, int z) {
        Mudflow[] cells = mudflows.get(Keys.column(x >> 4, z >> 4));
        return cells == null ? null : cells[index(x, z)];
    }

    /** Chunks with a lahar's passage published. */
    public int mudflowChunks() {
        return mudflows.size();
    }

    /** Sets the lahar's passage at the cell holding a column for the next publish; null clears it. Writer only. */
    public void mudflow(int x, int z, Mudflow m) {
        long key = Keys.column(x >> 4, z >> 4);
        Mudflow[] cells = mudflowsPending.get(key);
        if (cells == null) {
            Mudflow[] old = mudflows.get(key);
            if (old == null ? m == null : old[index(x, z)] == m) return;
            mudflowsPending.put(key, cells = old == null ? new Mudflow[VALUES] : old.clone());
        }
        cells[index(x, z)] = m;
    }

    /** Density currents' passages per chunk, one per value ({@link #index}); null entries where none. As {@link #chunks}. */
    private volatile Long2ObjectOpenHashMap<Current[]> currents = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Current[]> currentsPending = new Long2ObjectOpenHashMap<>();

    /**
     * The latest world time (s) a published surge may still hold ash at the ground: its end, plus the time its top takes to
     * settle there ({@code products.pdc.PdcAir#clearedS} at the ground). Callable from any thread.
     */
    private volatile double passageAshUntilS = Double.NEGATIVE_INFINITY;

    public double passageAshUntilS() {
        return passageAshUntilS;
    }

    /** The last density current that passed the cell holding a column, or null. Callable from any thread. */
    public Current passage(int x, int z) {
        Current[] cells = currents.get(Keys.column(x >> 4, z >> 4));
        return cells == null ? null : cells[index(x, z)];
    }

    /** Chunks with a density current's passage published. */
    public int passageChunks() {
        return currents.size();
    }

    /** Sets the passage at the cell holding a column for the next publish; null clears it. A later passage replaces an earlier. Writer only. */
    public void passage(int x, int z, Current c) {
        long key = Keys.column(x >> 4, z >> 4);
        Current[] cells = currentsPending.get(key);
        if (cells == null) {
            Current[] old = currents.get(key);
            if (old == null ? c == null : old[index(x, z)] == c) return;
            currentsPending.put(key, cells = old == null ? new Current[VALUES] : old.clone());
        }
        cells[index(x, z)] = c;
        if (c != null && c.surgeSpeed() > 0) {
            double until = c.surgeEndS() + (c.settlingMPerS() > 0 ? c.surgeThicknessM() / c.settlingMPerS() : 0);
            if (until > passageAshUntilS) passageAshUntilS = until;
        }
    }

    /** Acid gas (SO2 and H2S) the ground of a column has taken (ppm·s). Callable from any thread. */
    public float acidDose(int x, int z) {
        Chunk chunk = chunks.get(Keys.column(x >> 4, z >> 4));
        return chunk == null ? 0 : chunk.acid[index(x, z)];
    }

    /** Who holds a block: the layers of {@link #hold}. */
    public static final int HOLD_LAVA = 0, HOLD_EXPRESS = 1, HOLD_FEATURE = 2, HOLD_LAYERS = 3;
    private static final int WORDS = 64;

    private volatile Long2ObjectOpenHashMap<long[]> held = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<long[]> heldPending = new Long2ObjectOpenHashMap<>();

    /**
     * Whether the block is lava that Typhon put in the world and still moves itself (a lava field's
     * lava, a chamber's, a dike's): vanilla must not let it flow, react with water or set fire.
     * One hash probe and a bit test. Callable from any thread.
     */
    public boolean holds(int x, int y, int z) {
        Long2ObjectOpenHashMap<long[]> map = held;
        if (map.isEmpty()) return false;
        long[] bits = map.get(Keys.sectionOf(x, y, z));
        if (bits == null) return false;
        int i = Keys.local(x, y, z), w = i >> 6;
        return ((bits[w] | bits[WORDS + w] | bits[2 * WORDS + w]) & 1L << i) != 0;
    }

    /** {@link #holds} for one layer: who it is that holds the block. Callable from any thread. */
    public boolean holds(int layer, int x, int y, int z) {
        Long2ObjectOpenHashMap<long[]> map = held;
        if (map.isEmpty()) return false;
        long[] bits = map.get(Keys.sectionOf(x, y, z));
        if (bits == null) return false;
        int i = Keys.local(x, y, z);
        return (bits[layer * WORDS + (i >> 6)] & 1L << i) != 0;
    }

    /**
     * Distance (blocks) from a block to the nearest block one layer holds, or −1 if none is within
     * {@code range}. Looks at the sections the range touches and, in those that hold anything, at
     * the set bits only. Callable from any thread.
     */
    public double nearestHeld(int layer, int x, int y, int z, int range) {
        Long2ObjectOpenHashMap<long[]> map = held;
        if (map.isEmpty() || range <= 0) return -1;
        long best = (long) range * range + 1;
        for (int sy = y - range >> 4; sy <= y + range >> 4; sy++) {
            for (int sz = z - range >> 4; sz <= z + range >> 4; sz++) {
                for (int sx = x - range >> 4; sx <= x + range >> 4; sx++) {
                    long[] bits = map.get(Keys.section(sx, sy, sz));
                    if (bits == null) continue;
                    for (int w = 0; w < WORDS; w++) {
                        long word = bits[layer * WORDS + w];
                        while (word != 0) {
                            int i = (w << 6) + Long.numberOfTrailingZeros(word);
                            word &= word - 1;
                            long dx = (sx << 4) + Keys.localX(i) - x, dy = (sy << 4) + Keys.localY(i) - y, dz = (sz << 4) + Keys.localZ(i) - z;
                            long d = dx * dx + dy * dy + dz * dz;
                            if (d < best) best = d;
                        }
                    }
                }
            }
        }
        return best > (long) range * range ? -1 : Math.sqrt(best);
    }

    /** Sections with a held block. */
    public int heldSections() {
        return held.size();
    }

    private long[] editHeld(long sectionKey) {
        long[] bits = heldPending.get(sectionKey);
        if (bits == null) {
            long[] old = held.get(sectionKey);
            heldPending.put(sectionKey, bits = old == null ? new long[HOLD_LAYERS * WORDS] : old.clone());
        }
        return bits;
    }

    /** Holds or lets go of one block in a layer, in the next publish. Writer only. */
    public void hold(int layer, int x, int y, int z, boolean on) {
        long key = Keys.sectionOf(x, y, z);
        int i = Keys.local(x, y, z), w = layer * WORDS + (i >> 6);
        long[] pending = heldPending.get(key);
        if (pending == null) {
            long[] old = held.get(key);
            if (old == null ? !on : (old[w] & 1L << i) != 0 == on) return; // as published already
            pending = editHeld(key);
        }
        if (on) pending[w] |= 1L << i;
        else pending[w] &= ~(1L << i);
    }

    /** Replaces a layer's bits of one section ({@code bits}: 64 longs at index {@code Keys.local}, or null for none). Writer only. */
    public void hold(int layer, long sectionKey, long[] bits) {
        if (bits == null && heldPending.get(sectionKey) == null && held.get(sectionKey) == null) return;
        long[] pending = editHeld(sectionKey);
        if (bits == null) Arrays.fill(pending, layer * WORDS, (layer + 1) * WORDS, 0);
        else System.arraycopy(bits, 0, pending, layer * WORDS, WORDS);
    }

    private static boolean none(long[] bits) {
        for (long b : bits) if (b != 0) return false;
        return true;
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

    /**
     * Temperatures closer than this to what is published are not published again (K). What reads the
     * view (effects, features, inspect) does not tell such a step apart; a stepping heat field moves
     * its exposed cells by less than this most of the time, and each publish copies the chunk table.
     */
    static final float QUANTUM_K = 0.05f;

    /** The chunk as it stands for the next publish, or null if nothing of it changed. */
    private Chunk current(int x, int z) {
        long key = Keys.column(x >> 4, z >> 4);
        Chunk chunk = pending.get(key);
        return chunk != null ? chunk : chunks.get(key);
    }

    private static boolean same(float was, float now) {
        return was != was ? now != now : now == now && Math.abs(now - was) < QUANTUM_K;
    }

    /** Sets the temperature of the heat field's top cell at the column cell holding x, z in the next publish. Writer only. */
    public void groundC(int x, int z, float celsius) {
        Chunk chunk = current(x, z);
        if (same(chunk == null ? Float.NaN : chunk.ground[index(x, z)], celsius)) return;
        edit(x, z).ground[index(x, z)] = celsius;
    }

    /** Sets the shallow temperature of the groundwater there (NaN: none). Writer only. */
    public void shallowC(int x, int z, float celsius) {
        Chunk chunk = current(x, z);
        if (same(chunk == null ? Float.NaN : chunk.shallow[index(x, z)], celsius)) return;
        edit(x, z).shallow[index(x, z)] = celsius;
    }

    /** Sets the gas hazard level there. Writer only. */
    public void setGasLevel(int x, int z, int level) {
        Chunk chunk = current(x, z);
        if ((chunk == null ? 0 : chunk.gas[index(x, z)]) == level) return;
        edit(x, z).gas[index(x, z)] = (byte) level;
    }

    /** Sets the CO2, SO2 and H2S ppm there. Writer only. */
    public void gasPpm(int x, int z, float co2, float so2, float h2s) {
        Chunk chunk = current(x, z);
        int i = 3 * index(x, z);
        float[] was = chunk == null ? null : chunk.ppm;
        if (was != null ? was[i] == co2 && was[i + 1] == so2 && was[i + 2] == h2s : co2 == 0 && so2 == 0 && h2s == 0) return;
        Chunk edited = edit(x, z);
        if (edited.ppm == null) edited.ppm = new float[3 * VALUES];
        float[] ppm = edited.ppm;
        ppm[i] = co2;
        ppm[i + 1] = so2;
        ppm[i + 2] = h2s;
    }

    /** Sets the acid gas dose there (ppm·s). Writer only. */
    public void acidDose(int x, int z, float ppmS) {
        Chunk chunk = current(x, z);
        if ((chunk == null ? 0 : chunk.acid[index(x, z)]) == ppmS) return;
        edit(x, z).acid[index(x, z)] = ppmS;
    }

    /** Swaps in what changed since the last call: a copy of the chunk table with the new chunks. Costs nothing when nothing changed. */
    public void publish() {
        publishHeld();
        if (!currentsPending.isEmpty()) {
            Long2ObjectOpenHashMap<Current[]> next = currents.clone();
            for (var entry : currentsPending.long2ObjectEntrySet()) {
                boolean any = false;
                for (Current c : entry.getValue()) any |= c != null;
                if (any) next.put(entry.getLongKey(), entry.getValue());
                else next.remove(entry.getLongKey());
            }
            currentsPending.clear();
            currents = next;
        }
        if (!mudflowsPending.isEmpty()) {
            Long2ObjectOpenHashMap<Mudflow[]> next = mudflows.clone();
            for (var entry : mudflowsPending.long2ObjectEntrySet()) {
                boolean any = false;
                for (Mudflow m : entry.getValue()) any |= m != null;
                if (any) next.put(entry.getLongKey(), entry.getValue());
                else next.remove(entry.getLongKey());
            }
            mudflowsPending.clear();
            mudflows = next;
        }
        if (!airPending.isEmpty()) {
            Long2ObjectOpenHashMap<Air> next = air.clone();
            for (var entry : airPending.long2ObjectEntrySet()) {
                if (entry.getValue() == null) next.remove(entry.getLongKey());
                else next.put(entry.getLongKey(), entry.getValue());
            }
            airPending.clear();
            air = next;
            airVersion++;
        }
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

    /**
     * Swaps in the held blocks that changed since the last publish. Writer only. Also called when the
     * world is served: lava taken up from the store there must be held before the host ticks its fluids.
     */
    public void publishHeld() {
        if (heldPending.isEmpty()) return;
        Long2ObjectOpenHashMap<long[]> next = held.clone();
        for (var entry : heldPending.long2ObjectEntrySet()) {
            if (none(entry.getValue())) next.remove(entry.getLongKey());
            else next.put(entry.getLongKey(), entry.getValue());
        }
        heldPending.clear();
        held = next;
    }
}
