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
    private static final Map<BlockKind, String> MOD_PLACED = new EnumMap<>(BlockKind.class);
    private static final Map<String, List<Entry>> BY_MOD_ID = new java.util.LinkedHashMap<>();
    /** Every id the palette names, placed or read; an id's number is its index here. */
    private static final List<String> IDS = new ArrayList<>();
    private static final Map<String, Integer> ID_NUMBERS = new HashMap<>();

    private static void entry(BlockKind kind, SilicaClass silica, String vanillaId, String modId) {
        ENTRIES.add(new Entry(kind, silica, "minecraft:" + vanillaId, modId == null ? null : "typhon:" + modId));
    }

    private static void entry(BlockKind kind, String vanillaId, String modId) {
        entry(kind, SilicaClass.NONE, vanillaId, modId);
    }

    /** One entry per silica class, all on the same blocks. */
    private static void classed(BlockKind kind, String vanillaId, String modId) {
        for (SilicaClass silica : new SilicaClass[] {SilicaClass.MAFIC, SilicaClass.INTERMEDIATE, SilicaClass.FELSIC}) {
            entry(kind, silica, vanillaId, modId);
        }
    }

    private static void natural(String vanillaId, BlockKind kind) {
        if (NATURAL.put("minecraft:" + vanillaId, kind) != null) throw new IllegalStateException(vanillaId + " has two natural kinds");
    }

    static {
        entry(BlockKind.AIR, "air", null);
        entry(BlockKind.WATER, "water", null);
        entry(BlockKind.LAVA, "lava", null);
        entry(BlockKind.MOLTEN_CRUST, "magma_block", null);
        entry(BlockKind.BASALT, "basalt", null);
        entry(BlockKind.PILLOW, "basalt", "pillow_basalt");
        entry(BlockKind.ANDESITE, "andesite", null);
        entry(BlockKind.DACITE, "andesite", "dacite");
        entry(BlockKind.RHYOLITE, "granite", "rhyolite");
        entry(BlockKind.SCORIA, "blackstone", "scoria");
        // oxidised scoria on blackstone too: netherrack would burn for ever (owner decision 18 of the products stage)
        entry(BlockKind.RED_SCORIA, "blackstone", "red_scoria");
        // pumice, loose: white powder, which no world generates. Never calcite, which reads as carbonate (block palette)
        entry(BlockKind.PUMICE, "white_concrete_powder", "pumice");
        // the matrix of a debris avalanche: gravel, which reads back as the loose gravel it is closest to
        entry(BlockKind.DEBRIS, "gravel", "debris");
        classed(BlockKind.OBSIDIAN, "obsidian", null);
        // loose ash by silica class: basaltic ash is black, rhyolitic light grey. Its colour follows its composition.
        entry(BlockKind.ASH, SilicaClass.MAFIC, "black_concrete_powder", "ash");
        entry(BlockKind.ASH, SilicaClass.INTERMEDIATE, "gray_concrete_powder", "ash");
        entry(BlockKind.ASH, SilicaClass.FELSIC, "light_gray_concrete_powder", "ash");
        classed(BlockKind.TUFF, "tuff", null);
        classed(BlockKind.HYALOCLASTITE, "tuff", "hyaloclastite");
        // magma that froze at depth: the medium and coarse rock of its composition (IgneousRock.name)
        entry(BlockKind.DOLERITE, "smooth_basalt", "dolerite");
        entry(BlockKind.GABBRO, "smooth_basalt", "gabbro");
        entry(BlockKind.MICRODIORITE, "andesite", "microdiorite");
        entry(BlockKind.DIORITE, "diorite", null);
        entry(BlockKind.GRANODIORITE, "diorite", "granodiorite");
        entry(BlockKind.MICROGRANITE, "granite", "microgranite");
        entry(BlockKind.GRANITE, "granite", null);
        // contact rock (AlterationTable): hornfels on deepslate (owner decision 9), quartzite on the sandstone it was
        entry(BlockKind.HORNFELS, "deepslate", "hornfels");
        entry(BlockKind.QUARTZITE, "sandstone", "quartzite");
        // rock acid gas turned to clay: the bleached ground of a fumarole field, white terracotta (kaolinite is white)
        entry(BlockKind.ARGILLIC, "white_terracotta", "argillic");
        // wood charred by a pyroclastic flow: coal stands in for charcoal (owner decision 10). Reserved for the products stage.
        entry(BlockKind.CHARRED_WOOD, "coal_block", "charred_log");
        // what hot water and volcanic gas leave at the surface; the game works out the states of the last two
        entry(BlockKind.SULFUR, "sulfur", null);
        entry(BlockKind.POTENT_SULFUR, "potent_sulfur", null);
        entry(BlockKind.SULFUR_SPIKE, "sulfur_spike", null);
        entry(BlockKind.CINNABAR, "cinnabar", null);
        // magmatic ore (OreTable): light host as vanilla's stone ores, dark host as its deepslate ores. Magnetite and
        // Fe-Ni sulfide stand on iron ore; chromite on the base block of its host (owner decision 3); massive ore is a
        // raw iron block (owner decision 4). Copper and gold ore are what they are.
        entry(BlockKind.MAGNETITE_ORE, "iron_ore", "magnetite_ore");
        entry(BlockKind.DEEPSLATE_MAGNETITE_ORE, "deepslate_iron_ore", "deepslate_magnetite_ore");
        entry(BlockKind.SULFIDE_ORE, "iron_ore", "sulfide_ore");
        entry(BlockKind.DEEPSLATE_SULFIDE_ORE, "deepslate_iron_ore", "deepslate_sulfide_ore");
        entry(BlockKind.CHROMITE_ORE, "stone", "chromite_ore");
        entry(BlockKind.DEEPSLATE_CHROMITE_ORE, "deepslate", "deepslate_chromite_ore");
        entry(BlockKind.COPPER_ORE, "copper_ore", null);
        entry(BlockKind.DEEPSLATE_COPPER_ORE, "deepslate_copper_ore", null);
        entry(BlockKind.GOLD_ORE, "gold_ore", null);
        entry(BlockKind.DEEPSLATE_GOLD_ORE, "deepslate_gold_ore", null);
        entry(BlockKind.MASSIVE_ORE, "raw_iron_block", null);
        // the rock picks (reward.rockPicks, products P27c): a reward, each the vanilla block it is named after
        entry(BlockKind.AMETHYST, "amethyst_block", null);
        entry(BlockKind.QUARTZ, "quartz_block", null);
        entry(BlockKind.CRYING_OBSIDIAN, "crying_obsidian", null);
        entry(BlockKind.QUARTZ_ORE, "nether_quartz_ore", null);
        // the geodes (reward.geodes, products P27d): a reward, each the vanilla block it is named after
        entry(BlockKind.CALCITE, "calcite", null);
        entry(BlockKind.BUDDING_AMETHYST, "budding_amethyst", null);

        // One kind per id: what the block is where nobody placed it. An entry whose kind is not its id's is a stand-in.
        natural("air", BlockKind.AIR);
        natural("water", BlockKind.WATER);
        natural("lava", BlockKind.LAVA);
        natural("magma_block", BlockKind.MOLTEN_CRUST);
        natural("basalt", BlockKind.BASALT);
        // the amethyst-geode shell and the nether's dark lava rock: basalt, not gabbro or scoria
        natural("smooth_basalt", BlockKind.BASALT);
        natural("blackstone", BlockKind.BASALT);
        natural("andesite", BlockKind.ANDESITE);
        natural("diorite", BlockKind.DIORITE);
        natural("granite", BlockKind.GRANITE);
        natural("obsidian", BlockKind.OBSIDIAN);
        natural("tuff", BlockKind.TUFF);
        // the protoliths contact rules name by id: the kinds they read as are wider (AlterationTable.product)
        natural("stone", BlockKind.ROCK);
        natural("deepslate", BlockKind.DENSE_ROCK);
        natural("sandstone", BlockKind.SEDIMENT);
        // the argillic stand-in: terracotta is sediment to the hosts, as the rest of the family
        natural("white_terracotta", BlockKind.SEDIMENT);
        // a coal block burns, as the plants it is made of: charred wood placed as coal is a stand-in
        natural("coal_block", BlockKind.VEGETATION);
        // no world generates concrete powder: a loose powder of these colours is ash
        natural("black_concrete_powder", BlockKind.ASH);
        natural("gray_concrete_powder", BlockKind.ASH);
        natural("light_gray_concrete_powder", BlockKind.ASH);
        // and white powder, pumice's stand-in, falls back as ash: loose tephra, the nearest kind
        natural("white_concrete_powder", BlockKind.ASH);
        natural("gravel", BlockKind.GRAVEL);
        natural("sulfur", BlockKind.SULFUR);
        natural("potent_sulfur", BlockKind.POTENT_SULFUR);
        natural("sulfur_spike", BlockKind.SULFUR_SPIKE);
        natural("cinnabar", BlockKind.CINNABAR);
        // vanilla's iron ore is no one mineral: ore of the crust. Its copper and gold ore and the raw iron blocks of its
        // ore veins are what Typhon places for those.
        natural("iron_ore", BlockKind.ORE);
        natural("deepslate_iron_ore", BlockKind.ORE);
        natural("copper_ore", BlockKind.COPPER_ORE);
        natural("deepslate_copper_ore", BlockKind.DEEPSLATE_COPPER_ORE);
        natural("gold_ore", BlockKind.GOLD_ORE);
        natural("deepslate_gold_ore", BlockKind.DEEPSLATE_GOLD_ORE);
        natural("raw_iron_block", BlockKind.MASSIVE_ORE);
        // the rock picks read back as themselves; RockTable takes each as the rock it stands in
        natural("amethyst_block", BlockKind.AMETHYST);
        natural("quartz_block", BlockKind.QUARTZ);
        natural("crying_obsidian", BlockKind.CRYING_OBSIDIAN);
        natural("nether_quartz_ore", BlockKind.QUARTZ_ORE);
        // a geode's shell reads back as itself; RockTable takes it as the world's rock, as it was read before
        natural("calcite", BlockKind.CALCITE);
        natural("budding_amethyst", BlockKind.BUDDING_AMETHYST);

        for (Entry e : ENTRIES) PLACED.merge(e.kind(), e.vanillaId(), (a, b) -> a.equals(b) ? a : "");
        PLACED.values().removeIf(String::isEmpty);
        for (Entry e : ENTRIES) if (e.modId() != null) MOD_PLACED.merge(e.kind(), e.modId(), (a, b) -> a.equals(b) ? a : "");
        MOD_PLACED.values().removeIf(String::isEmpty);
        for (Entry e : ENTRIES) if (e.modId() != null) BY_MOD_ID.computeIfAbsent(e.modId(), k -> new ArrayList<>()).add(e);
        for (Entry e : ENTRIES) number(e.vanillaId());
        for (String id : NATURAL.keySet().stream().sorted().toList()) number(id);
    }

    private static void number(String id) {
        if (ID_NUMBERS.putIfAbsent(id, IDS.size()) == null) IDS.add(id);
    }

    /** The entry of a kind for a silica class; a kind without classes answers its one entry for any class. Null for a read-only kind. */
    public static Entry entry(BlockKind kind, SilicaClass silica) {
        Entry any = null;
        for (Entry e : ENTRIES) {
            if (e.kind() != kind) continue;
            if (e.silica() == silica) return e;
            if (e.silica() == SilicaClass.NONE) any = e;
        }
        return any;
    }

    /**
     * The vanilla id a kind of a silica class is placed as: {@link #placed(BlockKind)} where the kind
     * alone decides it, else the entry of the class. Null for a read-only kind, and for a classed kind
     * given {@link SilicaClass#NONE}.
     */
    public static String placedId(BlockKind kind, SilicaClass silica) {
        String id = PLACED.get(kind);
        if (id != null) return id;
        if (silica == SilicaClass.NONE) return null;
        Entry e = entry(kind, silica);
        return e == null ? null : e.vanillaId();
    }

    private static final SilicaClass[] CLASSES = SilicaClass.values();

    /** The class of an ordinal as {@code HostWorld.place} passes it; {@link SilicaClass#NONE} for null. */
    public static SilicaClass silicaClass(byte[] silica, int i) {
        return silica == null ? SilicaClass.NONE : CLASSES[silica[i]];
    }

    /** Density of water (kg/m³): a clast lighter than it floats. */
    public static final double WATER_DENSITY = 1000;

    /**
     * The kind a lapillus (a clast of 2 to 64 mm) is written as, by its type (owner decision 18 of the
     * products stage). A lithic clast, torn from the wall rock, is GRAVEL. A juvenile clast is PUMICE
     * where it is lighter than water and floats, SCORIA where it sinks: pumice and scoria differ by
     * vesicularity and clast density, not by a silica cut (USGS volcano glossary: pumice floats on
     * water; reticulite, the most vesicular basaltic clast, is a basaltic pumice). The clast density
     * is that of the melt with its vesicles: {@code meltDensity × (1 − porosity)}.
     * Colour is not told apart: a floating basaltic clast is written as pumice (flag).
     *
     * @param porosity the clast's vesicles by volume ({@code VentOutput.porosity})
     * @param meltDensity the bubble-free density of its magma (kg/m³)
     */
    public static BlockKind lapilli(boolean juvenile, double porosity, double meltDensity) {
        if (!juvenile) return BlockKind.GRAVEL;
        if (!(porosity >= 0 && porosity < 1) || !(meltDensity > 0)) throw new IllegalArgumentException("a juvenile clast has a porosity and a melt");
        return meltDensity * (1 - porosity) < WATER_DENSITY ? BlockKind.PUMICE : BlockKind.SCORIA;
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

    /**
     * The mod's block a kind is placed as where the kind alone decides it, or null: for a kind with
     * no mod block (the vanilla one is honest) and one whose block depends on more than the kind.
     */
    public static String modPlaced(BlockKind kind) {
        return MOD_PLACED.get(kind);
    }

    /** Every mod block the palette names, each with the entries it shows (several where only the silica class differs). */
    public static Map<String, List<Entry>> modBlocks() {
        return Collections.unmodifiableMap(BY_MOD_ID);
    }

    /**
     * The entry a mod block is written back as in vanilla blocks ({@code /typhon palette vanilla}).
     * The mod block of a classed kind does not keep the class. Where the classes differ in their
     * vanilla block (ash only), the intermediate one is taken: the middle of the range, so the error
     * is at most one class (flagged; the ash-fall stage is to give the mod block its class).
     * Null for an id that is no mod block of the palette.
     */
    public static Entry vanillaOf(String modId) {
        List<Entry> entries = BY_MOD_ID.get(modId);
        if (entries == null) return null;
        for (Entry e : entries) if (!e.vanillaId().equals(entries.get(0).vanillaId())) {
            for (Entry m : entries) if (m.silica() == SilicaClass.INTERMEDIATE) return m;
        }
        return entries.get(0);
    }

    /** The kind a block id reads back as, or null for an id the palette does not name (the host classifies it). */
    public static BlockKind natural(String vanillaId) {
        return NATURAL.get(vanillaId);
    }

    /**
     * Every id the palette names, placed or read back. An id's {@link #idNumber} is its index. The
     * numbers hold for one run only and are never saved: hosts use them to tell the store which id a
     * block has without a string per block. Fewer than 128, so a byte holds one.
     */
    public static List<String> ids() {
        return Collections.unmodifiableList(IDS);
    }

    /** The number of an id the palette names, or -1. */
    public static int idNumber(String vanillaId) {
        Integer n = ID_NUMBERS.get(vanillaId);
        return n == null ? -1 : n;
    }

    /** Every id the palette reads back, with its kind. */
    public static Map<String, BlockKind> naturalIds() {
        return Collections.unmodifiableMap(NATURAL);
    }
}
