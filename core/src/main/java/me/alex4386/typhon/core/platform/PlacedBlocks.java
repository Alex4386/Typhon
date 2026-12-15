package me.alex4386.typhon.core.platform;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.Arrays;

/**
 * The record of the blocks players placed in one chunk: one bit per block, a 4096-bit mask per
 * section that has any. Hosts keep one per chunk with the chunk (Paper in its persistent data
 * container, Fabric as a data attachment) and answer {@link HostWorld#built} and
 * {@link HostWorld#readBuilt} from it. Not thread safe: used by the thread that owns the chunk.
 */
public final class PlacedBlocks {
    /** Longs of one section's mask. */
    public static final int WORDS = 4096 / 64;
    /** Format of {@link #encode}: bumped on any change, and an older one reads as empty. */
    public static final long VERSION = 1;

    private final Int2ObjectOpenHashMap<long[]> sections = new Int2ObjectOpenHashMap<>();

    /** Whether a player placed the block. Coordinates are world blocks; only the low 4 bits of x and z count. */
    public boolean get(int x, int y, int z) {
        long[] mask = sections.get(y >> 4);
        if (mask == null) return false;
        int i = Keys.local(x, y, z);
        return (mask[i >>> 6] & 1L << i) != 0;
    }

    /** Marks or clears one block. True if that changed the record. */
    public boolean set(int x, int y, int z, boolean placed) {
        int sy = y >> 4, i = Keys.local(x, y, z);
        long[] mask = sections.get(sy);
        if (mask == null) {
            if (!placed) return false;
            sections.put(sy, mask = new long[WORDS]);
        }
        long bit = 1L << i, before = mask[i >>> 6];
        long after = placed ? before | bit : before & ~bit;
        if (after == before) return false;
        mask[i >>> 6] = after;
        if (!placed && empty(mask)) sections.remove(sy);
        return true;
    }

    /**
     * Copies a section's mask ({@link #WORDS} longs, the bit of a block at {@link Keys#local}) into
     * {@code mask}. False, and {@code mask} untouched, if no block of it is marked.
     */
    public boolean read(int sectionY, long[] mask) {
        long[] have = sections.get(sectionY);
        if (have == null) return false;
        System.arraycopy(have, 0, mask, 0, WORDS);
        return true;
    }

    /**
     * The highest marked block of a column (only the low 4 bits of x and z count), or
     * {@link Integer#MIN_VALUE} where none is: what bombs hit of a player's build (products plan P5).
     */
    public int topY(int x, int z) {
        int best = Integer.MIN_VALUE;
        for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<long[]> e : sections.int2ObjectEntrySet()) {
            int sy = e.getIntKey();
            if ((sy << 4) + 15 <= best) continue;
            long[] mask = e.getValue();
            for (int ly = 15; ly >= 0; ly--) {
                int y = (sy << 4) + ly;
                if (y <= best) break;
                int i = Keys.local(x, y, z);
                if ((mask[i >>> 6] & 1L << i) != 0) {
                    best = y;
                    break;
                }
            }
        }
        return best;
    }

    /** The marked blocks of a column (only the low 4 bits of x and z count), as their y from the bottom up. */
    public int[] marksIn(int x, int z) {
        it.unimi.dsi.fastutil.ints.IntArrayList ys = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<long[]> e : sections.int2ObjectEntrySet()) {
            int sy = e.getIntKey();
            long[] mask = e.getValue();
            for (int ly = 0; ly < 16; ly++) {
                int i = Keys.local(x, (sy << 4) + ly, z);
                if ((mask[i >>> 6] & 1L << i) != 0) ys.add((sy << 4) + ly);
            }
        }
        int[] out = ys.toIntArray();
        java.util.Arrays.sort(out);
        return out;
    }

    /** Calls {@code column} once for each (x, z) of the chunk that has a mark, with the chunk-local x and z (0..15). */
    public void forEachColumn(java.util.function.BiConsumer<Integer, Integer> column) {
        boolean[] seen = new boolean[256];
        for (long[] mask : sections.values()) {
            for (int w = 0; w < WORDS; w++) {
                long word = mask[w];
                while (word != 0) {
                    int i = w << 6 | Long.numberOfTrailingZeros(word);
                    word &= word - 1;
                    int xz = i & 255;
                    seen[xz] = true;
                }
            }
        }
        for (int xz = 0; xz < 256; xz++) if (seen[xz]) column.accept(xz & 15, xz >> 4);
    }

    public boolean isEmpty() {
        return sections.isEmpty();
    }

    /** Marked blocks in all. */
    public int count() {
        int n = 0;
        for (long[] mask : sections.values()) for (long w : mask) n += Long.bitCount(w);
        return n;
    }

    /** The record as longs: the version, then per section its Y and its mask, sections in ascending Y. */
    public long[] encode() {
        int[] ys = sections.keySet().toIntArray();
        Arrays.sort(ys);
        long[] out = new long[1 + ys.length * (1 + WORDS)];
        out[0] = VERSION;
        int at = 1;
        for (int sy : ys) {
            out[at++] = sy;
            System.arraycopy(sections.get(sy), 0, out, at, WORDS);
            at += WORDS;
        }
        return out;
    }

    /** The record {@link #encode} wrote. Anything of another version or shape reads as an empty record (no loader for old data). */
    public static PlacedBlocks decode(long[] in) {
        PlacedBlocks record = new PlacedBlocks();
        if (in == null || in.length == 0 || in[0] != VERSION || (in.length - 1) % (1 + WORDS) != 0) return record;
        for (int at = 1; at < in.length; at += 1 + WORDS) {
            long[] mask = Arrays.copyOfRange(in, at + 1, at + 1 + WORDS);
            if (!empty(mask)) record.sections.put((int) in[at], mask);
        }
        return record;
    }

    private static boolean empty(long[] mask) {
        for (long w : mask) if (w != 0) return false;
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof PlacedBlocks other) || other.sections.size() != sections.size()) return false;
        for (Int2ObjectMap.Entry<long[]> e : sections.int2ObjectEntrySet())
            if (!Arrays.equals(e.getValue(), other.sections.get(e.getIntKey()))) return false;
        return true;
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(encode());
    }
}
