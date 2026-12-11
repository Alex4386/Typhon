package me.alex4386.typhon.core.platform;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The blocks the simulation's kinds are placed as, and the kind each block id is read back as. Both
 * hosts build their block maps from this table; no host keeps its own id literals.
 *
 * <p>An {@link Entry} is one placeable product. Ids are namespaced ({@code minecraft:basalt}); a host
 * resolves them in its own registry. See {@code docs/v1/block-palette.md}.
 */
public final class Palette {
    private Palette() {}

    /**
     * The silica class of an entry whose kind varies in composition. {@link #NONE} for a kind that
     * has one composition, or whose composition the block does not tell.
     */
    public enum SilicaClass {
        NONE, MAFIC, INTERMEDIATE, FELSIC;

        /** The class of a composition (SiO2 wt%), by the TAS limits of 52 and 63 wt% that {@code LavaRheology.rock} uses. */
        public static SilicaClass of(double silicaWt) {
            return silicaWt < 52 ? MAFIC : silicaWt < 63 ? INTERMEDIATE : FELSIC;
        }
    }

    /**
     * One placeable product.
     *
     * @param vanillaId the block a vanilla world holds for it
     * @param modId the mod's own block, or null where the vanilla block is an honest match
     */
    public record Entry(BlockKind kind, SilicaClass silica, String vanillaId, String modId) {
        /** Whether the vanilla block is not what this kind is: its id reads back as another kind, or as none. */
        public boolean standIn() {
            return natural(vanillaId) != kind;
        }
    }

    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final Map<BlockKind, String> PLACED = new EnumMap<>(BlockKind.class);
    private static final Map<String, BlockKind> NATURAL = new HashMap<>();

    private static void entry(BlockKind kind, String vanillaId, String modId) {
        ENTRIES.add(new Entry(kind, SilicaClass.NONE, "minecraft:" + vanillaId, modId == null ? null : "typhon:" + modId));
    }

    static {
        entry(BlockKind.AIR, "air", null);
        entry(BlockKind.WATER, "water", null);
        entry(BlockKind.LAVA, "lava", null);
        entry(BlockKind.MOLTEN_CRUST, "magma_block", null);
        entry(BlockKind.BASALT, "basalt", null);
        entry(BlockKind.ANDESITE, "andesite", null);
        entry(BlockKind.RHYOLITE, "granite", "rhyolite");
        entry(BlockKind.SCORIA, "blackstone", "scoria");
        entry(BlockKind.ASH, "tuff", "ash");
        entry(BlockKind.OBSIDIAN, "obsidian", null);
        // magma that froze at depth: the coarse rock of its composition
        entry(BlockKind.GABBRO, "smooth_basalt", "gabbro");
        entry(BlockKind.DIORITE, "diorite", null);
        entry(BlockKind.GRANITE, "granite", null);
        // what hot water and volcanic gas leave at the surface; the game works out the states of the last two
        entry(BlockKind.SULFUR, "sulfur", null);
        entry(BlockKind.POTENT_SULFUR, "potent_sulfur", null);
        entry(BlockKind.SULFUR_SPIKE, "sulfur_spike", null);
        entry(BlockKind.CINNABAR, "cinnabar", null);

        for (Entry e : ENTRIES) {
            PLACED.merge(e.kind(), e.vanillaId(), (a, b) -> a.equals(b) ? a : "");
            // the first kind of an id wins: granite is RHYOLITE
            NATURAL.putIfAbsent(e.vanillaId(), e.kind());
        }
        PLACED.values().removeIf(String::isEmpty);
    }

    /** Every placeable entry. */
    public static List<Entry> entries() {
        return Collections.unmodifiableList(ENTRIES);
    }

    /**
     * The vanilla id a kind is placed as where the kind alone decides it, or null: for a read-only
     * kind, and for a kind whose block depends on more than the kind (its silica class).
     */
    public static String placed(BlockKind kind) {
        return PLACED.get(kind);
    }

    /** The kind a block id reads back as, or null for an id the palette does not name (the host classifies it). */
    public static BlockKind natural(String vanillaId) {
        return NATURAL.get(vanillaId);
    }

    /** Every id the palette reads back, with its kind. */
    public static Map<String, BlockKind> naturalIds() {
        return Collections.unmodifiableMap(NATURAL);
    }
}
