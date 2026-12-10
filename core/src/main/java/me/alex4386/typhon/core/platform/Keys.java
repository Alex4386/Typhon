package me.alex4386.typhon.core.platform;

/**
 * Packed {@code long} keys for primitive hash maps. There is no single-long block key: two 26-bit
 * horizontals (the world border) leave 12 bits for Y, which is Minecraft's own limit and not enough
 * for tall or cubic worlds. Addressing is two-level instead: a section or region key, and a local
 * index inside it.
 *
 * <ul>
 * <li>column: x 32 bits, z 32 bits, every {@code int};
 * <li>section (16³ blocks) and region (256³ blocks, 16 sections a side): x 22, y 20, z 22 bits,
 * signed, so ±33.5 M blocks horizontally and ±8.3 M blocks of Y for sections;
 * <li>local index of a block in its section: {@code (y&15)<<8 | (z&15)<<4 | (x&15)}.
 * </ul>
 */
public final class Keys {
    private Keys() {}

    /** Blocks per section side, as a shift. */
    public static final int SECTION_SHIFT = 4;
    /** Blocks per region side, as a shift: 256. Written into every region file. */
    public static final int REGION_SHIFT = 8;
    /** Sections per region side, as a shift. */
    public static final int REGION_SECTION_SHIFT = REGION_SHIFT - SECTION_SHIFT;
    /** Sections in a region. */
    public static final int REGION_SECTIONS = 1 << (3 * REGION_SECTION_SHIFT);

    /** Largest and smallest section (or region) coordinate a key holds, horizontally and vertically. */
    public static final int MAX_HORIZONTAL = (1 << 21) - 1, MIN_HORIZONTAL = -(1 << 21);
    public static final int MAX_VERTICAL = (1 << 19) - 1, MIN_VERTICAL = -(1 << 19);

    private static final long MASK_22 = (1L << 22) - 1, MASK_20 = (1L << 20) - 1;

    // --- columns ---

    public static long column(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }

    public static int columnX(long key) {
        return (int) (key >> 32);
    }

    public static int columnZ(long key) {
        return (int) key;
    }

    // --- sections ---

    /** Key of the section with these section coordinates (block coordinates {@code >> 4}). */
    public static long section(int sx, int sy, int sz) {
        return (sx & MASK_22) << 42 | (sy & MASK_20) << 22 | (sz & MASK_22);
    }

    /** Key of the section holding this block. */
    public static long sectionOf(int x, int y, int z) {
        return section(x >> SECTION_SHIFT, y >> SECTION_SHIFT, z >> SECTION_SHIFT);
    }

    public static int sectionX(long key) {
        return (int) (key >> 42);
    }

    public static int sectionY(long key) {
        return (int) (key << 22 >> 44);
    }

    public static int sectionZ(long key) {
        return (int) (key << 42 >> 42);
    }

    /** Index of a block in its section, 0..4095. */
    public static int local(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | (x & 15);
    }

    public static int localX(int local) {
        return local & 15;
    }

    public static int localY(int local) {
        return local >> 8 & 15;
    }

    public static int localZ(int local) {
        return local >> 4 & 15;
    }

    // --- regions ---

    /** Key of the region with these region coordinates (block coordinates {@code >> 8}). Same layout as a section key. */
    public static long region(int rx, int ry, int rz) {
        return section(rx, ry, rz);
    }

    /** Key of the region holding this block. */
    public static long regionOf(int x, int y, int z) {
        return section(x >> REGION_SHIFT, y >> REGION_SHIFT, z >> REGION_SHIFT);
    }

    /** Key of the region holding this section. */
    public static long regionOfSection(long sectionKey) {
        return section(sectionX(sectionKey) >> REGION_SECTION_SHIFT, sectionY(sectionKey) >> REGION_SECTION_SHIFT,
                sectionZ(sectionKey) >> REGION_SECTION_SHIFT);
    }

    public static int regionX(long key) {
        return sectionX(key);
    }

    public static int regionY(long key) {
        return sectionY(key);
    }

    public static int regionZ(long key) {
        return sectionZ(key);
    }

    /** Index of a section in its region, 0..4095: the same layout as {@link #local}. */
    public static int sectionInRegion(long sectionKey) {
        return local(sectionX(sectionKey), sectionY(sectionKey), sectionZ(sectionKey));
    }
}
