package me.alex4386.typhon.core.express;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.plumbing.MetalPhase;

/**
 * Magmatic ore as blocks: which block a mineral is in which host, and how many blocks the floor
 * masses of a body make ({@code docs/v1/block-palette.md}, "Magmatic ore").
 *
 * <p>The host variant follows vanilla's own ore placement: the stone family takes {@code X_ore},
 * the deepslate family {@code deepslate_X_ore}. It is keyed on the kind (what the palette reads a
 * block back as), never on Y. Sandstone, quartzite and the loose kinds take no magmatic ore.
 *
 * <p>One ore block is a block of rock at a typical mined grade of its metal: a definition of what a
 * block shows (flagged), not a cutoff. Mass that makes less than a block stays in the rock, spread
 * as grains. A block that is wholly the phase is massive ore.
 */
public final class OreTable {
    private OreTable() {}

    /** What a block of ore is of, in the order the floor masses are laid from the floor up. */
    public enum Mineral {
        /** A block that is wholly sulfide. The sulfide liquid drains through the crystal pile to the floor (flagged order). */
        MASSIVE_SULFIDE,
        /** Fe–Ni sulfide (pyrrhotite, pentlandite): the base of a sulfide mass. */
        SULFIDE,
        /** Cu-rich sulfide (chalcopyrite): the top and margins. */
        COPPER,
        GOLD,
        /** A block that is wholly Ti-magnetite. */
        MASSIVE_OXIDE,
        /** Ti-magnetite (and ilmenite, which is not told apart). */
        MAGNETITE,
        /** Chromite. Booked in the ledger with the oxide's Cr; no chromite phase forms yet, so no block is planned. */
        CHROMITE;

        /** Whether the mineral is of the sulfide (else of the oxide). */
        public boolean sulfide() {
            return ordinal() <= GOLD.ordinal();
        }
    }

    private static final Mineral[] MINERALS = Mineral.values();

    /** The host families of vanilla's ore placement ({@code stone_ore_replaceables}, {@code deepslate_ore_replaceables}). */
    public enum Host { LIGHT, DARK }

    /** The family a block of this kind hosts ore as, or null for a kind that hosts no magmatic ore. */
    public static Host host(BlockKind kind) {
        if (kind == null) return null;
        return switch (kind) {
            // the deepslate family, and the dark rock Typhon places on deepslate, smooth basalt, basalt, blackstone and tuff
            case DENSE_ROCK, TUFF, BASALT, HORNFELS, GABBRO, DOLERITE, PILLOW, SCORIA, RED_SCORIA, HYALOCLASTITE -> Host.DARK;
            // the stone family, and the light rock Typhon places on stone, granite, diorite and andesite
            case ROCK, GRANITE, DIORITE, ANDESITE, RHYOLITE, DACITE, GRANODIORITE, MICRODIORITE, MICROGRANITE -> Host.LIGHT;
            default -> null;
        };
    }

    /** As {@link #host(BlockKind)} for a vanilla id, read as its natural kind; null for an id the palette does not name. */
    public static Host host(String vanillaId) {
        return host(Palette.natural(vanillaId));
    }

    /** The block kind of a mineral in a host family. Massive ore has no host variant. */
    public static BlockKind kind(Mineral mineral, Host host) {
        boolean dark = host == Host.DARK;
        return switch (mineral) {
            case MASSIVE_SULFIDE, MASSIVE_OXIDE -> BlockKind.MASSIVE_ORE;
            case SULFIDE -> dark ? BlockKind.DEEPSLATE_SULFIDE_ORE : BlockKind.SULFIDE_ORE;
            case COPPER -> dark ? BlockKind.DEEPSLATE_COPPER_ORE : BlockKind.COPPER_ORE;
            case GOLD -> dark ? BlockKind.DEEPSLATE_GOLD_ORE : BlockKind.GOLD_ORE;
            case MAGNETITE -> dark ? BlockKind.DEEPSLATE_MAGNETITE_ORE : BlockKind.MAGNETITE_ORE;
            case CHROMITE -> dark ? BlockKind.DEEPSLATE_CHROMITE_ORE : BlockKind.CHROMITE_ORE;
        };
    }

    /** The ore a mineral is in a block of this kind, or null where the kind hosts none. */
    public static BlockKind variant(Mineral mineral, BlockKind host) {
        Host h = host(host);
        return h == null ? null : kind(mineral, h);
    }

    /** As {@link #variant(Mineral, BlockKind)} for a host block's vanilla id. */
    public static BlockKind variant(Mineral mineral, String vanillaId) {
        Host h = host(vanillaId);
        return h == null ? null : kind(mineral, h);
    }

    /** Whether the kind is magmatic ore of this table. */
    public static boolean ore(BlockKind kind) {
        return kind.ordinal() >= BlockKind.MAGNETITE_ORE.ordinal() && kind.ordinal() <= BlockKind.MASSIVE_ORE.ordinal();
    }

    /** The mineral a block of ore is of; massive ore answers {@link Mineral#MASSIVE_SULFIDE} (the block does not tell). Null for no ore. */
    public static Mineral mineral(BlockKind kind) {
        return switch (kind) {
            case MASSIVE_ORE -> Mineral.MASSIVE_SULFIDE;
            case SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE -> Mineral.SULFIDE;
            case COPPER_ORE, DEEPSLATE_COPPER_ORE -> Mineral.COPPER;
            case GOLD_ORE, DEEPSLATE_GOLD_ORE -> Mineral.GOLD;
            case MAGNETITE_ORE, DEEPSLATE_MAGNETITE_ORE -> Mineral.MAGNETITE;
            case CHROMITE_ORE, DEEPSLATE_CHROMITE_ORE -> Mineral.CHROMITE;
            default -> null;
        };
    }

    // ---- how many blocks ----

    /** Density of the sulfide liquid's solid, pyrrhotite with pentlandite (kg/m³; about 4600, verify). */
    public static final double SULFIDE_KG_PER_M3 = 4600;
    /** Density of magnetite (kg/m³; 5150, the worked example of the palette note). */
    public static final double MAGNETITE_KG_PER_M3 = 5150;
    /**
     * Grades one ore block stands for (mass fractions of the rock), typical mined grades (all verify;
     * flagged as the definition of a block, not physics): magnetite iron ore (taconite) 30 % Fe;
     * magmatic Ni–Cu sulfide ore about 1 % Ni and 1 % Cu (Naldrett 2004); underground gold ore 5 g/t.
     */
    public static final double FE_GRADE = 0.30, NI_GRADE = 0.01, CU_GRADE = 0.01, AU_GRADE = 5e-6;

    /**
     * The blocks the floor masses of a body make, by {@link Mineral} ordinal.
     *
     * <p>Massive blocks first: as many as the phase fills whole blocks. What is left of the phase is
     * rock with the phase in it; it makes as many blocks as its metal fills at the grade of
     * {@link #FE_GRADE} and the rest. Ni, Cu and Au of the sulfide are in the same rock, so its blocks
     * are counted once, by the metal that fills the most rock at its grade, and shared out among
     * Fe–Ni sulfide, copper and gold by each metal's blocks. Chromite makes none until a chromite
     * phase exists.
     *
     * @param blockM3 volume of one block (m³)
     * @param rockKgPerM3 density of the rock the ore is in
     */
    public static int[] blocks(MetalPhase sulfide, MetalPhase oxide, double blockM3, double rockKgPerM3) {
        int[] n = new int[MINERALS.length];
        double rockKg = blockM3 * rockKgPerM3;
        n[Mineral.MASSIVE_SULFIDE.ordinal()] = whole(sulfide.massKg, SULFIDE_KG_PER_M3 * blockM3);
        double restS = rest(sulfide.massKg, n[Mineral.MASSIVE_SULFIDE.ordinal()] * SULFIDE_KG_PER_M3 * blockM3);
        disseminated(n, sulfide.niKg * restS / (rockKg * NI_GRADE), sulfide.cuKg * restS / (rockKg * CU_GRADE),
                sulfide.auKg * restS / (rockKg * AU_GRADE));
        n[Mineral.MASSIVE_OXIDE.ordinal()] = whole(oxide.massKg, MAGNETITE_KG_PER_M3 * blockM3);
        double restO = rest(oxide.massKg, n[Mineral.MASSIVE_OXIDE.ordinal()] * MAGNETITE_KG_PER_M3 * blockM3);
        n[Mineral.MAGNETITE.ordinal()] = whole(oxide.feKg * restO, rockKg * FE_GRADE);
        return n;
    }

    /**
     * Share of a phase in each block of a mineral, for {@code n} from {@link #blocks}: a massive block
     * holds a block of the phase, the other blocks of the phase share the rest equally. What no
     * block holds (no block of the phase but massive ones, or none at all) is left to the caller.
     */
    public static double[] shares(MetalPhase sulfide, MetalPhase oxide, double blockM3, int[] n) {
        double[] s = new double[MINERALS.length];
        share(s, n, sulfide.massKg, SULFIDE_KG_PER_M3 * blockM3, Mineral.MASSIVE_SULFIDE, Mineral.SULFIDE, Mineral.GOLD);
        share(s, n, oxide.massKg, MAGNETITE_KG_PER_M3 * blockM3, Mineral.MASSIVE_OXIDE, Mineral.MAGNETITE, Mineral.CHROMITE);
        return s;
    }

    private static void share(double[] s, int[] n, double phaseKg, double massiveKg, Mineral massive, Mineral first, Mineral last) {
        if (!(phaseKg > 0)) return;
        double inMassive = Math.min(1, n[massive.ordinal()] * massiveKg / phaseKg);
        if (n[massive.ordinal()] > 0) s[massive.ordinal()] = inMassive / n[massive.ordinal()];
        int others = 0;
        for (int m = first.ordinal(); m <= last.ordinal(); m++) others += n[m];
        if (others == 0) return;
        for (int m = first.ordinal(); m <= last.ordinal(); m++) if (n[m] > 0) s[m] = (1 - inMassive) / others;
    }

    /**
     * The blocks of disseminated sulfide, from the blocks each metal alone would fill at its grade:
     * the most of them, split by those numbers (largest remainder; ties to the lower mineral).
     */
    private static void disseminated(int[] n, double ni, double cu, double au) {
        double[] by = {ok(ni), ok(cu), ok(au)};
        double sum = by[0] + by[1] + by[2];
        int total = whole(Math.max(by[0], Math.max(by[1], by[2])), 1);
        if (total == 0) return;
        int[] count = new int[3];
        double[] left = new double[3];
        int given = 0;
        for (int i = 0; i < 3; i++) {
            double share = total * by[i] / sum;
            count[i] = (int) Math.floor(share);
            left[i] = share - count[i];
            given += count[i];
        }
        for (; given < total; given++) {
            int best = 0;
            for (int i = 1; i < 3; i++) if (left[i] > left[best]) best = i;
            count[best]++;
            left[best] = -1;
        }
        n[Mineral.SULFIDE.ordinal()] = count[0];
        n[Mineral.COPPER.ordinal()] = count[1];
        n[Mineral.GOLD.ordinal()] = count[2];
    }

    private static double ok(double blocks) {
        return blocks > 0 ? blocks : 0;
    }

    private static int whole(double kg, double perBlockKg) {
        if (!(kg > 0) || !(perBlockKg > 0)) return 0;
        return (int) Math.min(Integer.MAX_VALUE / 2, Math.floor(kg / perBlockKg));
    }

    private static double rest(double phaseKg, double inMassiveKg) {
        return phaseKg > 0 ? Math.max(0, 1 - inMassiveKg / phaseKg) : 0;
    }
}
