package me.alex4386.typhon.core.visual;

import java.util.List;

/**
 * The stand-ins of one 16³ section (from {@code palette.cells}), as a client with the mod needs them:
 * per block the index of an entry (0: none), and per entry the vanilla block the world holds there
 * and the mod block the client shows instead. Indices are packed as the store packs them: the fewest
 * bits that hold the entry count, as many to a long as fit, low first, in {@code Keys.local} order.
 * No entries means the section has none (any it had are gone).
 */
public record PaletteSection(long sectionKey, List<Entry> entries, long[] packed) implements VisualMessage {
    /** A vanilla block id and the mod block id shown in its place. */
    public record Entry(String vanillaId, String modId) {}

    public PaletteSection {
        entries = List.copyOf(entries);
        if (entries.size() > 255) throw new IllegalArgumentException(entries.size() + " entries in a section");
        if (packed.length != words(entries.size())) throw new IllegalArgumentException(packed.length + " words for " + entries.size() + " entries");
    }

    /** Bits per block for {@code n} entries: 0 for none. */
    public static int bits(int n) {
        return n == 0 ? 0 : 32 - Integer.numberOfLeadingZeros(n);
    }

    /** Longs the indices of a section with {@code n} entries take. */
    public static int words(int n) {
        if (n == 0) return 0;
        int perLong = 64 / bits(n);
        return (4096 + perLong - 1) / perLong;
    }

    /** Packs per-block indices (0..n, at {@code Keys.local}). */
    public static PaletteSection of(long sectionKey, List<Entry> entries, byte[] indices) {
        int n = entries.size(), bits = bits(n);
        long[] packed = new long[words(n)];
        if (n > 0) {
            int perLong = 64 / bits;
            for (int i = 0; i < 4096; i++) {
                int value = indices[i] & 0xFF;
                if (value > n) throw new IllegalArgumentException("index " + value + " of " + n + " entries");
                packed[i / perLong] |= (long) value << (i % perLong * bits);
            }
        }
        return new PaletteSection(sectionKey, entries, packed);
    }

    /** The entry index of a block (Keys.local), 0 for none. */
    public int index(int local) {
        int bits = bits(entries.size());
        if (bits == 0) return 0;
        int perLong = 64 / bits;
        return (int) (packed[local / perLong] >>> (local % perLong * bits) & ((1L << bits) - 1));
    }

    /** The entry of a block (Keys.local), or null. */
    public Entry entry(int local) {
        int i = index(local);
        return i == 0 ? null : entries.get(i - 1);
    }
}
