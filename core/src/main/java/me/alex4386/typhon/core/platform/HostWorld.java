package me.alex4386.typhon.core.platform;

import java.nio.file.Path;

/**
 * One world (dimension) of the host, as the simulation sees it. Coordinates are blocks.
 * Expected to grow: entity heat damage.
 */
public interface HostWorld {
    /** "Not known": a vertical limit a world does not have, a sea level a host does not report, a floor that was not found. */
    int UNKNOWN = Integer.MIN_VALUE;

    /** Answers of {@link #probe} for one column. */
    byte STATE_OPEN = 0, STATE_CLOSED = 1, STATE_UNKNOWN = 2;
    /** Modes of the bulk {@link #place(int, int[], int[], int[], BlockKind[], byte[], byte[], byte[])}. */
    byte MODE_PLACE = 0, MODE_CONVERT = 1;
    /**
     * As {@link #MODE_PLACE}, and the game is told as it is of a block a player placed: the block and
     * its neighbours work out their own states (a potent sulfur block under water becomes a pool or a
     * geyser, a sulfur spike joins the one under it). For the blocks of geothermal features.
     */
    byte MODE_UPDATE = 2;
    /**
     * Axes of the bulk {@link #place(int, int[], int[], int[], BlockKind[], byte[], byte[], byte[])}: the
     * direction a block with an axis (basalt, logs) points. Y, the default, is 0, so an array of
     * zeros, or none, stands every block upright.
     */
    byte AXIS_Y = 0, AXIS_X = 1, AXIS_Z = 2;

    /** Vertical range: blocks exist in [minY, maxY). {@link #UNKNOWN} for a side that has no limit (cubic chunks). */
    int minY();

    int maxY();

    /** Sea level, or {@link #UNKNOWN}. */
    int seaLevel();

    /**
     * Folder beside this dimension's chunk storage; the store lives in its "typhon" child.
     * Null for a world that keeps nothing (tests): its lava and volcanoes live in memory only.
     */
    Path saveDirectory();

    /** The kind of a block. Only asked in loaded sections; anything else may answer AIR but must load nothing. */
    BlockKind kind(int x, int y, int z);

    /**
     * Whether the 16³ section with these section coordinates is loaded and this thread may touch it.
     * Must not load anything. A section outside a known vertical range is not loaded.
     */
    boolean loaded(int sectionX, int sectionY, int sectionZ);

    /**
     * The level the world generator fills caves with water up to around a block (the y of the top
     * water block), or {@link #UNKNOWN}: for a host that can ask its generator cheaply. Nothing may
     * be loaded or generated for it. Flooded caves that are loaded are read from their blocks anyway.
     */
    default int aquiferLevel(int x, int y, int z) {
        return UNKNOWN;
    }

    /** Whether the block's section is loaded and no protection forbids changing this block. */
    boolean open(int x, int y, int z);

    /**
     * Bulk surface probe. For column i, searches for the floor (the highest block lava cannot push
     * aside: not air, water, lava, molten crust, vegetation or OTHER) at or below {@code hintY[i] + reach},
     * down to {@code hintY[i] - reach}; a hint of {@link #UNKNOWN} searches from the top the host knows.
     * {@code state[i]} becomes
     * <ul>
     * <li>{@link #STATE_OPEN}: {@code floorY[i]} and {@code water[i]} (blocks of water standing on the
     * floor, up to the first block that is not water) are valid, and nothing solid lies between the
     * floor and what the host knows above it;
     * <li>{@link #STATE_CLOSED}: not loaded, or protected;
     * <li>{@link #STATE_UNKNOWN}: the loaded part was searched and holds no floor, or the sections
     * above are not loaded, so what is over the floor cannot be told.
     * </ul>
     * Nothing may conclude "sky" from an unloaded section. Engines treat CLOSED and UNKNOWN as a wall
     * and ask again later. {@code hintY} may be null (every hint unknown).
     */
    void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state);

    /**
     * Places n blocks at once. {@link #MODE_PLACE} sets the block; {@link #MODE_CONVERT} turns natural
     * ground into the kind where the host allows it, and silently leaves everything else (nothing solid
     * there, block entities, unbreakable or protected blocks). Only the kinds not documented as read
     * only have to be supported.
     *
     * <p>{@code axes[i]} ({@link #AXIS_Y}, {@link #AXIS_X} or {@link #AXIS_Z}) is the axis of a block
     * that has one; the host sets it where the block has the property and ignores it elsewhere.
     * Null: every block {@link #AXIS_Y}. Frozen lava passes the normal of its nearest cooling surface,
     * along which its columns grow; a frozen dike or sill the normal of its walls.
     *
     * <p>{@code silica[i]} is the {@link Palette.SilicaClass} ordinal of the block's composition: the
     * host places the palette entry of the kind and that class ({@link Palette#placedId}). {@code NONE}
     * (0) for a kind that has one entry. Null: every block {@code NONE}. A kind whose entries differ by
     * class (ash) must be given its class.
     */
    void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica);

    /**
     * {@link #place(int, int[], int[], int[], BlockKind[], byte[], byte[], byte[])}, and tells which blocks it
     * left: {@code refused[i]} is set true for each block the host did not write (a convert it skipped,
     * a protected block) and left as it was for the others. The caller clears it first. A host that
     * may leave blocks overrides this; the default writes every block.
     */
    default void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica, boolean[] refused) {
        place(n, xs, ys, zs, kinds, modes, axes, silica);
    }

    /**
     * Moves a block column up or down by {@code dy}: the ground rising or sinking under it (products
     * P20). {@code fromY} is the block where the column gives or takes: natural ground under
     * everything that must not change (deposits, builds). Rising, every block from fromY up to the
     * column's top block that is not air or water moves up by dy, and the block at fromY also fills the
     * dy blocks the move leaves (fromY to fromY + dy − 1 hold it). Sinking, the −dy blocks from fromY
     * down (fromY + dy + 1 to fromY) are removed, every block over them comes down by −dy, and the −dy
     * blocks under the old top take what stood over it (air, or water under a sea). Water over the top
     * stays where it is.
     *
     * <p>Block entities move with their contents, and the record of placed blocks ({@link #built})
     * moves with its blocks. Entities standing in the column at or above fromY move by dy. Only
     * vanilla state is copied: a host never places a custom block for a move. Only called for a
     * loaded chunk, on a thread that owns it.
     *
     * @return the Y of the column's top block before the move, or {@link #UNKNOWN}: refused (a section
     *         not loaded or not open, a block the host cannot move, out of the vertical range), and
     *         nothing was changed. The default refuses every move.
     */
    default int shiftColumn(int x, int z, int fromY, int dy) {
        return UNKNOWN;
    }

    /**
     * Where a block at {@code y} is after {@link #shiftColumn} moved its column from {@code fromY} by
     * {@code dy}. Rising: up by dy from fromY up, unchanged below. Sinking: down by −dy over fromY;
     * a block that was removed (fromY + dy + 1 to fromY) answers the block under them, fromY + dy;
     * unchanged below. {@link Integer#MIN_VALUE} stays itself (no Y).
     */
    static int shifted(int y, int fromY, int dy) {
        if (y == Integer.MIN_VALUE) return y;
        if (dy >= 0) return y >= fromY ? y + dy : y;
        if (y > fromY) return y + dy;
        return y > fromY + dy ? fromY + dy : y;
    }

    /** {@link #place(int, int[], int[], int[], BlockKind[], byte[], byte[], byte[])} with every block of silica class {@code NONE}. */
    default void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes) {
        place(n, xs, ys, zs, kinds, modes, axes, null);
    }

    /** {@link #place(int, int[], int[], int[], BlockKind[], byte[], byte[], byte[])} with every block {@link #AXIS_Y} and of silica class {@code NONE}. */
    default void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
        place(n, xs, ys, zs, kinds, modes, null, null);
    }

    /** What lava cannot push aside: the floor a {@link #probe} looks for, and what {@link #MODE_CONVERT} converts. */
    static boolean ground(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER, SULFUR_SPIKE, CHARRED_WOOD -> false;
            case BASALT, ANDESITE, RHYOLITE, SCORIA, ASH, OBSIDIAN, ROCK, DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL,
                    CLAY, ICE, SNOW, GABBRO, DIORITE, GRANITE, ORE, SULFUR, POTENT_SULFUR, CINNABAR, TUFF, HYALOCLASTITE,
                    DACITE, PILLOW, DOLERITE, MICRODIORITE, GRANODIORITE, MICROGRANITE, HORNFELS, QUARTZITE, MAGNETITE_ORE,
                    DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE, DEEPSLATE_CHROMITE_ORE, COPPER_ORE,
                    DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE, MASSIVE_ORE, ARGILLIC, PUMICE, RED_SCORIA, DEBRIS,
                    BUILT, AMETHYST, QUARTZ, CRYING_OBSIDIAN, QUARTZ_ORE, CALCITE, BUDDING_AMETHYST -> true;
        };
    }

    /**
     * Whether block expression may replace this block: natural ground that nobody would miss. Not air,
     * fluids, plants, block entities, unbreakable, protected or {@link #built} blocks. Natural ore is
     * ground like the rock around it. Only asked where {@link #open} is true. A host overrides it with
     * what it knows of its blocks.
     */
    default boolean convertible(int x, int y, int z) {
        BlockKind kind = kind(x, y, z);
        return ground(kind) && kind != BlockKind.ICE && kind != BlockKind.SNOW && kind != BlockKind.BUILT && !built(x, y, z);
    }

    /**
     * Whether a deposit falling on this block buries it: air, water, and a thin cover that is no solid
     * block, such as grass, flowers or a snow layer. Not a trunk, leaves, a block entity or a
     * {@link #built} block. Only asked where {@link #open} is true. The default knows only air and
     * water; a host overrides it with what it knows of its blocks.
     */
    default boolean buriable(int x, int y, int z) {
        BlockKind kind = kind(x, y, z);
        return kind == BlockKind.AIR || kind == BlockKind.WATER;
    }

    /**
     * Whether a player placed the block, from the host's record of placed blocks ({@link PlacedBlocks}).
     * The host marks a block a player places and clears it when the block is broken or replaced, also
     * by {@link #place}. Only asked in loaded sections, like {@link #kind}; anything else answers false
     * and loads nothing. A host without a record answers false everywhere.
     */
    default boolean built(int x, int y, int z) {
        return false;
    }

    /**
     * The {@link #built} marks of one section: {@link PlacedBlocks#WORDS} longs, the bit of a block at
     * {@link Keys#local}. Loads nothing: false, and {@code mask} untouched, if the section is not loaded,
     * this thread may not touch it, or no block of it is marked.
     */
    default boolean readBuilt(int sectionX, int sectionY, int sectionZ, long[] mask) {
        return false;
    }

    /**
     * Applies alterations to n blocks: {@code ops[i]} is the ordinal of an
     * {@code express.Alteration}. The host looks each block's id up in the core's
     * {@code AlterationTable} and sets what that says; what happens to trees and other plants is the
     * host's own routine. Blocks without a rule are left alone. Only called for loaded sections, on a
     * thread that owns them; a host skips blocks that are protected. Rock that an alteration makes a
     * palette kind (contact rock) is placed by the runtime's world ({@code PaletteWorld}) and does not
     * come here.
     */
    default void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {}

    /**
     * Makes the biome of the 4 x 4 x 4 blocks around a block the one of that id ("minecraft:sulfur_caves").
     * Optional: a host that cannot does nothing. Only called where {@code world.biomeChanges} is on,
     * for a loaded section, on a thread that owns it.
     */
    default void setBiome(int x, int y, int z, String biomeId) {}

    /**
     * Kinds of the 4096 blocks of one section, as {@link BlockKind} ordinals at index {@link Keys#local}.
     * Loads nothing: false, and {@code kinds} untouched, if the section is not loaded or this thread
     * may not touch it. The bulk read of the subsurface engines; a host makes it cheaper than 4096
     * {@link #kind} calls. Water inside another block (waterlogged) need not be told apart here.
     */
    boolean readSection(int sectionX, int sectionY, int sectionZ, byte[] kinds);

    /**
     * The {@link Palette#idNumber} of the block's id, or -1 for an id the palette does not name. Only
     * asked in loaded sections, like {@link #kind}. With it the store of placed stand-ins checks
     * that a block still is what Typhon placed. A host that answers -1 everywhere reads every block
     * by its id alone.
     */
    default int paletteId(int x, int y, int z) {
        return -1;
    }

    /**
     * {@link #paletteId} of the 4096 blocks of one section, at index {@link Keys#local}. Loads
     * nothing: false, and {@code ids} untouched, if the section is not loaded or the host cannot tell.
     */
    default boolean readPaletteIds(int sectionX, int sectionY, int sectionZ, byte[] ids) {
        return false;
    }

    /**
     * Whether {@link #place} writes a kind as its palette entry's vanilla id. False for a host that
     * writes the mod's own blocks (the Fabric mod outside vanilla-compatibility mode): those read back
     * as their kind, so nothing it places needs the store of stand-ins.
     */
    default boolean placesStandIns() {
        return true;
    }

    /**
     * Biome climate of a column:{@code out[0]} the air temperature in °C at the datum (see
     * {@link #celsius}), {@code out[1]} the downfall 0..1. False, and {@code out} untouched, if it is
     * not known without loading or generating anything.
     */
    boolean climate(int x, int z, float[] out);

    /**
     * What the world generator's climate noise is at a column: continentalness, erosion and
     * weirdness, from the noise router the world really uses, else approximated from biome tags
     * ({@code TectonicClassifier.Sample.ofBiomeTags}). Computed from the seed: loads and generates
     * nothing. Null where the host can tell nothing (a world without such a generator). Only for
     * inferring a site's tectonic setting, once per site.
     */
    default me.alex4386.typhon.core.plumbing.TectonicClassifier.Sample terrain(int x, int z) {
        return null;
    }

    /**
     * The Y of the top solid block the world generator puts at a column, the floor under water
     * included, as it would be before anything changed it. Computed from the seed: loads and
     * generates nothing. {@link #UNKNOWN} where the host cannot tell. For the terrain model where
     * nobody has observed the ground.
     */
    default int generatorHeight(int x, int z) {
        return UNKNOWN;
    }

    /**
     * The world's weather now. Asked once per tick by the runtime, on the thread that ticks it
     * (Folia: the global region, which owns the weather); a value the host keeps, so it loads and
     * reads no block. {@link Weather#CLEAR} for a host without weather.
     */
    default Weather weather() {
        return Weather.CLEAR;
    }

    /**
     * Air temperature (°C) that a vanilla biome temperature stands for: 0.15, where vanilla starts to
     * snow, is 0 °C, and one unit is 22 K, which puts plains (0.8) at 14 °C and a desert (2.0) at 41 °C.
     * A presentation choice shared by the hosts, not physics.
     */
    static float celsius(float biomeTemperature) {
        return (biomeTemperature - 0.15f) * 22f;
    }

    /**
     * Blocks of water standing directly on the block at x, floorY, z, counted up to the first block
     * that is not water; 0 where that section is not loaded. For hosts' probes and the vent environment.
     */
    static int waterOn(HostWorld world, int x, int floorY, int z) {
        int depth = 0, max = world.maxY();
        while (max == UNKNOWN || floorY + depth + 1 < max) {
            int y = floorY + depth + 1;
            if ((depth == 0 || (y & 15) == 0) && !world.loaded(x >> Keys.SECTION_SHIFT, y >> Keys.SECTION_SHIFT, z >> Keys.SECTION_SHIFT)) break;
            if (world.kind(x, y, z) != BlockKind.WATER) break;
            depth++;
        }
        return depth;
    }
}
