package me.alex4386.typhon.core.reward;

import me.alex4386.typhon.core.StateHash;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * The v0 rock picks, as a reward option ({@code reward.rockPicks}, products P27c). Gameplay, not physics:
 * a few blocks of frozen lava and of thrown bombs are written as amethyst, quartz, crying obsidian or
 * nether quartz ore. The rock under them stays what it is in the ledger; only the block changes, and the
 * fields take each pick as the rock it stands in ({@code RockTable}).
 *
 * <p>The shares are those of v0's {@code VolcanoComposition} (removed in 5045c48f), on its silica cuts
 * (v0's silicate level × 100 as SiO2 wt%), with its random rolls replaced by {@link StateHash}: a block
 * is picked where {@code unit(seed, x, y, z, STREAM)} falls under the share, so the same block in the
 * same world is always picked alike. Every share and cut below is a gameplay value (flagged in the
 * thresholds table, subsurface-design.md 2.12). v0's netherrack is dropped: it burns for ever
 * (owner decision 5 of P27, pending review).
 */
public final class RockPicks {
    private RockPicks() {}

    /** The seed of every pick: fixed, so a world's picks do not depend on anything but the block. */
    public static final long SEED = 0x5EC7_A11E_D5L;
    /** The hash stream of the picks. */
    static final int STREAM = 0x27C;

    // ---- bombs (ballistic deposits) ----

    /** Bombs below this silica (wt%) are basaltic: v0's 0.57 cut. */
    public static final double BOMB_BASALTIC_BELOW = 57;
    /** Bombs from this silica (wt%) are silicic: v0's 0.70 cut. Between the two, v0 wrote tuff and picked nothing. */
    public static final double BOMB_SILICIC_FROM = 70;
    /** Nether quartz ore in basaltic bombs: v0's 1e-4, which it rolled in the branch that is now dropped netherrack (taken of all). */
    public static final double BOMB_BASALTIC_QUARTZ_ORE = 1e-4;
    /** Amethyst in silicic bombs: v0's 0.1. */
    public static final double BOMB_SILICIC_AMETHYST = 0.10;
    /** Nether quartz ore in silicic bombs: v0's 0.09 (0.9 of its last tenth). */
    public static final double BOMB_SILICIC_QUARTZ_ORE = 0.09;
    /** Quartz block in silicic bombs: v0's 0.01 (0.1 of its last tenth). */
    public static final double BOMB_SILICIC_QUARTZ = 0.01;

    // ---- frozen lava ----

    /** Crying obsidian in obsidian of any silica: v0's one in ten of its obsidian. */
    public static final double LAVA_CRYING_OBSIDIAN = 0.10;
    /** Lava from this silica (wt%) is dacitic to v0 (its 0.65 cut): quartz starts here. */
    public static final double LAVA_DACITIC_FROM = 65;
    /** Lava from this silica (wt%) is rhyolitic to v0 (its 0.69 cut). */
    public static final double LAVA_RHYOLITIC_FROM = 69;
    /** Lava from this silica (wt%) is high-silica rhyolite to v0 (its 0.77 cut): amethyst starts here. */
    public static final double LAVA_HIGH_SILICA_FROM = 77;
    /** Quartz block in dacitic lava rock: the top of v0's 0.01 ramp. */
    public static final double LAVA_DACITIC_QUARTZ = 0.01;
    /** Quartz block in rhyolitic lava rock: v0's 0.02. */
    public static final double LAVA_RHYOLITIC_QUARTZ = 0.02;
    /** Amethyst in high-silica lava rock: v0's ramp (0.5 × its ratio) near 77–78 wt%, rounded. */
    public static final double LAVA_HIGH_SILICA_AMETHYST = 0.05;

    /**
     * The block a deposit's block is written as: a pick where the hash of the block falls under its share,
     * else {@code kind} itself. Only frozen lava rock ({@link DepositGround.Source#LAVA}) and bombs
     * ({@link DepositGround.Source#BALLISTIC}) are picked from.
     *
     * @param kind the rock the block is (what the ledger keeps)
     * @param silica its SiO2 (wt%)
     */
    public static BlockKind pick(BlockKind kind, double silica, DepositGround.Source source, int x, int y, int z, long seed) {
        if (source == DepositGround.Source.BALLISTIC) return bomb(kind, silica, StateHash.unit(seed, x, y, z, STREAM));
        if (source == DepositGround.Source.LAVA) return lava(kind, silica, StateHash.unit(seed, x, y, z, STREAM));
        return kind;
    }

    private static BlockKind bomb(BlockKind kind, double silica, double u) {
        if (!rock(kind)) return kind;
        if (silica < BOMB_BASALTIC_BELOW) return u < BOMB_BASALTIC_QUARTZ_ORE ? BlockKind.QUARTZ_ORE : kind;
        if (!(silica >= BOMB_SILICIC_FROM)) return kind;
        if (u < BOMB_SILICIC_AMETHYST) return BlockKind.AMETHYST;
        u -= BOMB_SILICIC_AMETHYST;
        if (u < BOMB_SILICIC_QUARTZ_ORE) return BlockKind.QUARTZ_ORE;
        u -= BOMB_SILICIC_QUARTZ_ORE;
        return u < BOMB_SILICIC_QUARTZ ? BlockKind.QUARTZ : kind;
    }

    private static BlockKind lava(BlockKind kind, double silica, double u) {
        if (kind == BlockKind.OBSIDIAN) return u < LAVA_CRYING_OBSIDIAN ? BlockKind.CRYING_OBSIDIAN : kind;
        if (kind != BlockKind.ANDESITE && kind != BlockKind.DACITE && kind != BlockKind.RHYOLITE) return kind;
        if (!(silica >= LAVA_DACITIC_FROM)) return kind;
        if (silica >= LAVA_HIGH_SILICA_FROM) {
            if (u < LAVA_HIGH_SILICA_AMETHYST) return BlockKind.AMETHYST;
            u -= LAVA_HIGH_SILICA_AMETHYST;
        }
        double quartz = silica >= LAVA_RHYOLITIC_FROM ? LAVA_RHYOLITIC_QUARTZ : LAVA_DACITIC_QUARTZ;
        return u < quartz ? BlockKind.QUARTZ : kind;
    }

    /**
     * A bomb block that can be picked: a juvenile bomb that came to rest in air, scoria or red scoria. Not the
     * lithic blocks of a steam blast (the crust it tore up) and not hyaloclastite (bombs quenched in water).
     */
    private static boolean rock(BlockKind kind) {
        return kind == BlockKind.SCORIA || kind == BlockKind.RED_SCORIA;
    }
}
