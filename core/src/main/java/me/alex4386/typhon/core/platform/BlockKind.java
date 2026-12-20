package me.alex4386.typhon.core.platform;

/**
 * What the simulation tells blocks apart by. Each host maps these to its own blocks, both ways.
 * Expected to grow with the lava, bomb and ash rebuilds (layered ash, glowing crust stages, ice and snow).
 */
public enum BlockKind {
    AIR, WATER, LAVA,
    /** Hot crust over molten lava. */
    MOLTEN_CRUST,
    BASALT, ANDESITE, RHYOLITE, SCORIA,
    /** Loose fresh ash, as it fell. Its silica class picks the block (Palette). */
    ASH,
    OBSIDIAN,
    /** Any other solid ground; read only, a host never has to place it. */
    ROCK,
    /** Burns or is buried: plants, wood, leaves. Read only. */
    VEGETATION,
    /** Anything else the simulation does not care about. Read only. */
    OTHER,
    // Read only, added for the subsurface fields (RockTable): appended, so earlier ordinals stay.
    /** The deepslate family: the denser lower crust. */
    DENSE_ROCK,
    /** Sandstone, terracotta and the like. */
    SEDIMENT,
    SOIL, SAND, GRAVEL, CLAY,
    /** Ice of any kind; solid ground for lava, void for the heat field. */
    ICE,
    /** Snow blocks (not the thin layer, which is OTHER). */
    SNOW,
    // Added with block expression: the plutonic rocks a frozen intrusion is written as, and ore.
    /** Coarse mafic rock: what basaltic magma freezes to at depth. */
    GABBRO,
    DIORITE,
    /** Coarse felsic rock. */
    GRANITE,
    /** Any ore: solid ground with the rock row of the crust; magma takes it like the rock around it. Read only. */
    ORE,
    // Added with the geothermal features: what hot water and volcanic gas leave at the surface.
    /** Native sulfur: the crust of a fumarole field. */
    SULFUR,
    /** The bed of a hot pool. A host places the plain block; its state (bubbling, geyser) is the game's own, from the blocks around it. */
    POTENT_SULFUR,
    /** A sulfur crystal standing on sulfur. Not ground: lava and probes pass it. */
    SULFUR_SPIKE,
    /** Mercury sulfide at the rim of a hot pool. */
    CINNABAR,
    // Added with the block palette: the products ASH used to stand for.
    /** Welded or lithified ash: ignimbrite, and the tuff of the world. */
    TUFF,
    /** Lava shattered by quenching in water, of any silica: glass shards, later palagonite. */
    HYALOCLASTITE,
    /** Lava of 63 wt% SiO2 up to the TAS dacite–rhyolite line (IgneousRock). */
    DACITE,
    /** Mafic lava that stayed coherent when it was quenched under water. */
    PILLOW,
    // Medium-grained intrusive rock, and the coarse rock between diorite and granite (IgneousRock.name).
    DOLERITE,
    /** Medium-grained, 52 wt% SiO2 up to the dacite–rhyolite line: microgranodiorite is folded in. */
    MICRODIORITE,
    GRANODIORITE,
    MICROGRANITE,
    // Contact rock (AlterationTable), and the vanilla stand-in for charcoal (products stage).
    /** Fine-grained rock recrystallised beside magma. Of the crust's composition: it keeps no silica of its own. */
    HORNFELS,
    /** Sandstone recrystallised in the inner aureole. */
    QUARTZITE,
    /** Wood charred where it stood, by a pyroclastic flow. Burns, as plants do. Reserved: the products stage places it. */
    CHARRED_WOOD,
    // Magmatic ore (express.OreTable): what a body's segregated sulfide and oxide are written as, by mineral and
    // host. The light host is the stone family, the dark one the deepslate family; MASSIVE_ORE has no host.
    /** Rock with Ti-magnetite at an ore grade. */
    MAGNETITE_ORE, DEEPSLATE_MAGNETITE_ORE,
    /** Rock with Fe–Ni sulfide (pyrrhotite, pentlandite) at an ore grade. */
    SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE,
    /** Rock with chromite. Booked; no chromite phase forms yet. */
    CHROMITE_ORE, DEEPSLATE_CHROMITE_ORE,
    /** Rock with Cu-rich sulfide (chalcopyrite); also the world's own copper ore. */
    COPPER_ORE, DEEPSLATE_COPPER_ORE,
    /** Rock with gold; also the world's own gold ore. */
    GOLD_ORE, DEEPSLATE_GOLD_ORE,
    /** A block that is wholly sulfide or magnetite: massive ore. Also the world's raw iron blocks. */
    MASSIVE_ORE,
    // Hydrothermal rock (S8): what acid gas leaves of the ground.
    /** Rock that acid gas turned to clay (kaolinite, alunite): bleached, soft, tight. Of the crust's composition. */
    ARGILLIC,
    // Products stage (G3): the deposits' own kinds.
    /** Frothy silicic glass, loose: pumice lapilli and blocks, of intermediate or felsic magma. */
    PUMICE,
    /** Scoria oxidised while hot in air: red-brown, as cone rims and flow tops are. */
    RED_SCORIA,
    /** Lithic debris: the matrix of a debris avalanche. Its hummocks keep the kinds of the flank they came from. */
    DEBRIS,
    // Products stage (G6): what players built.
    /**
     * Solid ground a player placed: masonry, bricks, stone, glass. Read only: a host never places it.
     * The engines' world reports it where its host's record of placed blocks ({@link HostWorld#built})
     * marks a block that is ground; placed blocks that are not ground (planks, torches) keep their kind.
     */
    BUILT,
    // The rock picks (reward.rockPicks, products P27c): a gameplay reward, not physics. Each is the vanilla block it is
    // named after and reads back as itself; the fields take it as the rock it stands in (RockTable).
    /** Amethyst block, in silicic bombs and high-silica lava. */
    AMETHYST,
    /** Quartz block, in silicic bombs and lava. */
    QUARTZ,
    /** Crying obsidian, in obsidian. */
    CRYING_OBSIDIAN,
    /** Nether quartz ore, in bombs. */
    QUARTZ_ORE,
    // The geodes (reward.geodes, products P27d): a gameplay reward. The shell of a geode in the upper part of a thick
    // flow, with AMETHYST; each the vanilla block it is named after, read back as itself.
    /** Calcite: the rim of a geode. */
    CALCITE,
    /** Budding amethyst: part of a geode's lining, where the game grows its clusters. */
    BUDDING_AMETHYST;

    private static final BlockKind[] KINDS = values();

    /**
     * The kind of an ordinal: {@code values()} makes a copy of the array on every call, and kinds stored as ordinals are
     * read per column and block (performance, not physics).
     */
    public static BlockKind of(int ordinal) {
        return KINDS[ordinal];
    }
}
