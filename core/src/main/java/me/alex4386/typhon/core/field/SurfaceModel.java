package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Where the ground ends, per column, for fields that also run under chunks nobody has loaded: the
 * top solid block, whether water stands on it, and the biome climate. Kept in the region layer
 * {@code field.surface} and across unloads: an observation is never forgotten, only overwritten.
 *
 * <p>Resolution: one value per {@value #CELL} × {@value #CELL} block columns, taken from the one
 * column in the middle of them (so that neighbouring columns of a slope do not make the value
 * flicker), in patches of 64 × 64 such cells, which is one region column. Climate is one value per chunk.
 *
 * <p>Where a column cell was never observed, {@link #topY} estimates: the nearest observed cell of
 * the same patch within {@value #NEAR} cells, else the patch's mean, else the caller's fallback (the
 * datum of its domain, a setting). Used under the world lock.
 */
public final class SurfaceModel implements RegionLayer<SurfaceModel.Patch> {
    /** Blocks per column cell, as a shift and a length. */
    public static final int SHIFT = 2, CELL = 1 << SHIFT;
    /** How far (cells) an unobserved column looks for an observed neighbour before it takes the patch mean. */
    static final int NEAR = 8;
    /**
     * Air temperature at the datum (°C) where no biome was ever read and none nearby is known: the
     * sea-level value of the ICAO standard atmosphere. Replaced by the first observation.
     */
    public static final double STANDARD_AIR_C = 15;
    /** Fall of air temperature with height above the datum (K/m): the standard atmosphere's 6.5 K/km. */
    public static final double LAPSE_K_PER_M = 6.5e-3;

    private static final int CELLS = 64 * 64, CHUNKS = 16 * 16;
    private static final short NONE = Short.MIN_VALUE;

    /** Told when an observation changed what the model says about a column cell or a chunk. */
    public interface Listener {
        /** The top of the column cell holding block column x, z is now {@code topY} (it was {@code oldTopY}, an estimate or an earlier observation). */
        void surfaceChanged(int x, int z, int oldTopY, int topY);

        /** The climate of a chunk became known or changed. */
        void climateChanged(int chunkX, int chunkZ);
    }

    public static final class Patch {
        final long key;
        final short[] top = new short[CELLS];
        final long[] wet = new long[CELLS / 64];
        /** °C at the datum and downfall 0..1 per chunk; NaN where not known. */
        final float[] climateC = new float[CHUNKS], downfall = new float[CHUNKS];
        int observed;
        long sumTop;

        Patch(long key) {
            this.key = key;
            Arrays.fill(top, NONE);
            Arrays.fill(climateC, Float.NaN);
            Arrays.fill(downfall, Float.NaN);
        }
    }

    private final LayerStore<Patch> patches;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    /** Mean of every climate value seen since the world was opened: the estimate for chunks without one. */
    private double climateSum;
    private long climateCount;

    /** @param store null keeps the model in memory */
    public SurfaceModel(WorldStore store) {
        patches = store == null ? LayerStore.inMemory(this) : store.layer(this);
    }

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    private static long key(int x, int z) {
        return Keys.region(x >> Keys.REGION_SHIFT, 0, z >> Keys.REGION_SHIFT);
    }

    private static int cell(int x, int z) {
        return (z >> SHIFT & 63) << 6 | (x >> SHIFT & 63);
    }

    private static int chunk(int chunkX, int chunkZ) {
        return (chunkZ & 15) << 4 | (chunkX & 15);
    }

    private Patch patch(int x, int z) {
        return patches.region(key(x, z)); // the store keeps the region asked last at hand
    }

    /** Patches in memory. */
    int loaded() {
        return patches.loaded();
    }

    /** What a region with no file and nothing observed reads as: never written. */
    private static final Patch NOTHING = new Patch(Long.MIN_VALUE);

    /**
     * The patch to read a column from: {@link #NOTHING} for a region not in memory that surely has no file. Reading made
     * an empty patch of 11 KiB for every region a far reach looked at (performance, not physics); one made by an
     * observation is read from then on.
     */
    private Patch read(int x, int z) {
        long key = key(x, z);
        if (patches.ifLoaded(key) == null && patches.inMemoryOrEmpty(key)) return NOTHING;
        return patches.region(key); // stamped as used, as before
    }

    /**
     * Whether what is known of the column is on disk and not read yet: its read is then started off
     * the world's thread, and asking for the column now would wait for the disk. A read that is in is
     * taken up at once (a patch parses in well under a millisecond): callers ask this for columns they
     * may then read through the terrain's tiles, or not at all, and a read left untaken would hold its
     * place among the reads in flight for good.
     */
    public boolean onDisk(int x, int z) {
        long key = key(x, z);
        if (!patches.request(key)) return true;
        patches.takeIfRead(key);
        return false;
    }

    /** Whether the block column is the one its column cell is observed through. */
    public static boolean representative(int x, int z) {
        return (x & CELL - 1) == CELL >> 1 && (z & CELL - 1) == CELL >> 1;
    }

    // ---- reading ----

    /** Whether the column cell holding x, z was ever observed. */
    public boolean observed(int x, int z) {
        return read(x, z).top[cell(x, z)] != NONE;
    }

    /**
     * Y of the top solid block of the column: the observed floor, else an estimate (see the class
     * comment), else {@code fallbackY}.
     */
    public int topY(int x, int z, int fallbackY) {
        Patch p = read(x, z);
        int c = cell(x, z);
        if (p.top[c] != NONE) return p.top[c];
        if (p.observed == 0) return fallbackY;
        int cx = c & 63, cz = c >> 6;
        for (int r = 1; r <= NEAR; r++) {
            for (int d = -r; d <= r; d++) {
                short t;
                if ((t = at(p, cx + d, cz - r)) != NONE || (t = at(p, cx + d, cz + r)) != NONE
                        || (t = at(p, cx - r, cz + d)) != NONE || (t = at(p, cx + r, cz + d)) != NONE) return t;
            }
        }
        return (int) Math.floorDiv(p.sumTop, p.observed);
    }

    private static short at(Patch p, int cx, int cz) {
        return (cx | cz) < 0 || cx > 63 || cz > 63 ? NONE : p.top[cz << 6 | cx];
    }

    /** Whether water stands on the column, as last observed. */
    public boolean wet(int x, int z) {
        int c = cell(x, z);
        return (read(x, z).wet[c >> 6] & 1L << c) != 0;
    }

    /** Whether the climate of the chunk holding x, z is known. */
    public boolean climateKnown(int x, int z) {
        float t = read(x, z).climateC[chunk(x >> 4, z >> 4)];
        return t == t;
    }

    /**
     * Air temperature at the datum over a column (°C): the chunk's biome climate, else the mean of
     * what was seen in this world, else {@link #STANDARD_AIR_C}.
     */
    public double climateC(int x, int z) {
        float t = read(x, z).climateC[chunk(x >> 4, z >> 4)];
        if (t == t) return t;
        return climateCount > 0 ? climateSum / climateCount : STANDARD_AIR_C;
    }

    /** Biome downfall 0..1 of a column, or NaN if it is not known. */
    public double downfall(int x, int z) {
        return read(x, z).downfall[chunk(x >> 4, z >> 4)];
    }

    // ---- observations ----

    /** The floor of a block column was read from the world. Only the representative column of a cell is taken. */
    public void observe(int x, int z, int floorY, boolean wet) {
        if (!representative(x, z) || floorY == HostWorld.UNKNOWN) return;
        Patch p = patch(x, z);
        int c = cell(x, z);
        short top = (short) Math.clamp(floorY, Short.MIN_VALUE + 1, Short.MAX_VALUE);
        long bit = 1L << c;
        boolean wasWet = (p.wet[c >> 6] & bit) != 0;
        short old = p.top[c];
        if (old == top && wasWet == wet) return;
        int before = old == top ? top : listeners.isEmpty() ? 0 : topY(x, z, top);
        if (old == NONE) p.observed++;
        else p.sumTop -= old;
        p.sumTop += top;
        p.top[c] = top;
        if (wet) p.wet[c >> 6] |= bit;
        else p.wet[c >> 6] &= ~bit;
        patches.markDirty(p.key);
        for (int i = 0; i < listeners.size(); i++) listeners.get(i).surfaceChanged(x, z, before, top);
    }

    /** The biome climate of a chunk was read from the world. */
    public void climate(int chunkX, int chunkZ, float temperatureC, float downfall) {
        Patch p = patch(chunkX << 4, chunkZ << 4);
        int c = chunk(chunkX, chunkZ);
        if (p.climateC[c] == temperatureC && p.downfall[c] == downfall) return;
        if (p.climateC[c] != p.climateC[c]) {
            climateSum += temperatureC;
            climateCount++;
        }
        p.climateC[c] = temperatureC;
        p.downfall[c] = downfall;
        patches.markDirty(p.key);
        for (int i = 0; i < listeners.size(); i++) listeners.get(i).climateChanged(chunkX, chunkZ);
    }

    // ---- the layer: one patch per region column, at region y 0 ----

    @Override
    public String id() {
        return "field.surface";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public Patch empty(long regionKey) {
        return new Patch(regionKey);
    }

    @Override
    public boolean isEmpty(Patch p) {
        if (p.observed > 0) return false;
        for (float t : p.climateC) if (t == t) return false;
        return true;
    }

    @Override
    public void write(Patch p, DataOutput out) throws IOException {
        for (short t : p.top) out.writeShort(t);
        for (long w : p.wet) out.writeLong(w);
        for (float t : p.climateC) out.writeFloat(t);
        for (float d : p.downfall) out.writeFloat(d);
    }

    @Override
    public Patch read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("a surface patch outside region y 0");
        Patch p = new Patch(regionKey);
        for (int i = 0; i < CELLS; i++) {
            short t = p.top[i] = in.readShort();
            if (t == NONE) continue;
            p.observed++;
            p.sumTop += t;
        }
        for (int i = 0; i < p.wet.length; i++) p.wet[i] = in.readLong();
        for (int i = 0; i < CHUNKS; i++) {
            float t = p.climateC[i] = in.readFloat();
            if (Float.isInfinite(t)) throw new IOException("a climate that is not a number");
            if (t == t) {
                climateSum += t;
                climateCount++;
            }
        }
        for (int i = 0; i < CHUNKS; i++) p.downfall[i] = in.readFloat();
        return p;
    }

    /** Nothing to compare: the next observation overwrites what is stored. */
    @Override
    public boolean reconcile(Patch region, long sectionKey, HostWorld world) {
        return false;
    }
}
