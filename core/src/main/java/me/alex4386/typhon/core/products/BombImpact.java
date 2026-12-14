package me.alex4386.typhon.core.products;

import java.util.Locale;

/**
 * What one clast does where it hits (products plan P5, the event tier). Pure: no state, no world.
 *
 * <p>Roofs: a hit of kinetic energy E = ½mv² breaks through the cladding with the probability of a
 * lognormal fragility curve, P = Φ(ln(E / (F·E₅₀)) / β). The medians are the impact energies of
 * {@link Cladding}; F is the cushioning of the deposit lying on the roof. Hits come from owed
 * accumulators, so a probability is owed too: no dice.
 *
 * <p>Fire: a clast hotter at its surface than the flaming-ignition temperature of its size lights what
 * burns (Hadden et al. 2011, hot steel spheres on cellulose).
 *
 * <p>Players: damage by impact energy, and fire as above. A game's health has no physical scale: one
 * heart per {@link #HEART_J} is a calibration.
 */
public final class BombImpact {
    private BombImpact() {}

    /**
     * What a built roof is clad with, from its block, and the impact energy that breaks through it
     * (median E₅₀, J) with the spread β of its fragility curve. Values from the full texts read
     * (thresholds table, P5):
     * <ul>
     * <li>{@link #GLASS} 8–20 J (research note, Spence 2007; full text not read: flagged verify);
     * <li>{@link #TILE} clay tiles: penetration usually exceeded above 73 J (Williams et al. 2019);
     * <li>{@link #SHEET} metal sheet: 400–1000 J (Blong 1981, Pomonis et al. 1999, Jenkins et al. 2014, as
     *     cited by Fitzgerald et al. 2018);
     * <li>{@link #TIMBER} a cedar board roof: 1.2 kJ (Yamada et al. 2018, as cited by Williams et al. 2019);
     * <li>{@link #MASONRY} most other cladding: above 2 kJ (Blong 1981 and others, as cited by Williams et al. 2019);
     * <li>{@link #CONCRETE} reinforced slabs: 4–12 kJ (Jenkins &amp; Spence 2009; Jenkins et al. 2014, as cited by
     *     Williams et al. 2019).
     * </ul>
     * A band is taken as ±1σ of the curve; a single value has the spread of the sheet band (flag).
     */
    public enum Cladding {
        GLASS(8, 20),
        TILE(73, 73),
        SHEET(400, 1000),
        TIMBER(1200, 1200),
        MASONRY(2000, 2000),
        CONCRETE(4000, 12000);

        /** Median energy that breaks through (J) and the spread of ln E. */
        public final double medianJ, beta;

        Cladding(double lowJ, double highJ) {
            this.medianJ = Math.sqrt(lowJ * highJ);
            this.beta = highJ > lowJ ? Math.log(highJ / lowJ) / 2 : SINGLE_BETA;
        }

        private static final Cladding[] ALL = values();

        public static Cladding of(int ordinal) {
            return ordinal >= 0 && ordinal < ALL.length ? ALL[ordinal] : MASONRY;
        }
    }

    /** Spread of the fragility curve of a cladding known by one value: the sheet band's, ln(2.5)/2 (flag). */
    static final double SINGLE_BETA = Math.log(2.5) / 2;
    /** Deposit on a roof that triples the energy a clast needs to break through: 5 cm of ash (Williams et al. 2019; NHRP report 4629). */
    public static final double CUSHION_M = 0.05;
    /**
     * Flaming ignition of cellulose by hot spheres (Hadden et al. 2011): at least 650 °C for the largest
     * tested, 19.1 mm; 1200 °C at 2.4 mm, below which nothing flamed. Log-linear between; the largest's
     * value for bigger clasts (flag: extrapolated, and steel on cellulose powder, not rock on wood).
     */
    public static final double IGNITE_SMALL_M = 2.4e-3, IGNITE_SMALL_C = 1200, IGNITE_LARGE_M = 19.1e-3, IGNITE_LARGE_C = 650;
    /**
     * Impact energy that takes one heart (2 health points) from a player: 20 J, the energy that
     * penetrates soft tissue (Journée's 15 ft-lb, via Sperazza 1976, as cited by Pudlak et al. 2018).
     * Calibration: so 156 J, the energy that surely fractures a large bone there, takes 15.6 of 20.
     */
    public static final double HEART_J = 20;
    /**
     * A standing adult's projected area (m²) from above and from the side: shoulder breadth 0.45 m, chest
     * depth 0.25 m, stature 1.75 m (estimate: typical anthropometry, flagged).
     */
    public static final double BODY_TOP_M2 = 0.45 * 0.25, BODY_SIDE_M2 = 0.45 * 1.75;
    /** A player's hitbox in blocks: 0.6 wide, 1.8 tall (vanilla); world scale multiplies it by the block length. */
    public static final double HITBOX_WIDTH = 0.6, HITBOX_HEIGHT = 1.8;

    /** Kinetic energy of a sphere (J). */
    public static double energyJ(double diameterM, double densityKgPerM3, double speedMPerS) {
        return 0.5 * mass(diameterM, densityKgPerM3) * speedMPerS * speedMPerS;
    }

    public static double mass(double diameterM, double densityKgPerM3) {
        return densityKgPerM3 * Math.PI / 6 * diameterM * diameterM * diameterM;
    }

    /** How much a deposit lying on a roof raises the energy needed to break through: 3× at 5 cm, linear (flag). */
    public static double cushion(double depositM) {
        return 1 + 2 * Math.max(0, depositM) / CUSHION_M;
    }

    /** Probability that a hit of {@code energyJ} breaks through the cladding under {@code depositM} of deposit. */
    public static double breakShare(double energyJ, Cladding cladding, double depositM) {
        if (!(energyJ > 0)) return 0;
        double median = cladding.medianJ * cushion(depositM);
        return BombField.cdf(Math.log(energyJ / median) / cladding.beta);
    }

    /** Surface temperature a clast of this size must have to light cellulose (°C); infinite below the smallest that did. */
    public static double ignitionC(double diameterM) {
        if (!(diameterM >= IGNITE_SMALL_M)) return Double.POSITIVE_INFINITY;
        if (diameterM >= IGNITE_LARGE_M) return IGNITE_LARGE_C;
        double f = Math.log(diameterM / IGNITE_SMALL_M) / Math.log(IGNITE_LARGE_M / IGNITE_SMALL_M);
        return IGNITE_SMALL_C + f * (IGNITE_LARGE_C - IGNITE_SMALL_C);
    }

    /** Health points a player loses to a hit of {@code energyJ}. */
    public static double damageHp(double energyJ) {
        return Math.max(0, 2 * energyJ / HEART_J);
    }

    /**
     * The ground area over which a clast falling at {@code sinFromVertical} hits a player (m²): the
     * body's top plus its side, seen through the ground. The clasts n per m² of ground are a flux
     * through a horizontal plane; through the body's side, a vertical plane, the same clasts are
     * n tan θ per m². So the hits are n (A_top + A_side tan θ). At world scale the hitbox's areas at the
     * block length. A clast moving flat never crosses the ground: 0 there.
     */
    public static double playerAreaM2(double sinFromVertical, boolean apparent, double metresPerBlock) {
        double s = Math.clamp(sinFromVertical, 0, 1), c = Math.sqrt(1 - s * s);
        if (!(c > 0)) return 0;
        double tan = s / c;
        if (apparent) return BODY_TOP_M2 + BODY_SIDE_M2 * tan;
        double w = HITBOX_WIDTH * metresPerBlock, h = HITBOX_HEIGHT * metresPerBlock;
        return w * w + w * h * tan;
    }

    /** The area of a built block's top face a clast can hit (m²): 1 m² at the apparent scale (D6), else the block's face. */
    public static double roofAreaM2(boolean apparent, double metresPerBlock) {
        return apparent ? 1 : metresPerBlock * metresPerBlock;
    }

    /** Whether a block is a pitched roof, by its id: stairs, 45°. Hosts ask it as they record a player's block. */
    public static boolean pitched(String blockId) {
        return blockId != null && blockId.endsWith("_stairs");
    }

    /** The cladding a block stands for, by its id ("minecraft:glass_pane"). Hosts ask it as they record a player's block. */
    public static Cladding cladding(String blockId) {
        String id = blockId.toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        if (colon >= 0) id = id.substring(colon + 1);
        if (id.contains("glass")) return Cladding.GLASS;
        if (id.contains("terracotta") || id.contains("tiles") || id.contains("pot")) return Cladding.TILE;
        if (id.contains("concrete") && !id.contains("powder")) return Cladding.CONCRETE;
        if (id.contains("iron") || id.contains("copper") || id.contains("gold") || id.contains("netherite") || id.contains("chain")
                || id.contains("anvil")) return Cladding.SHEET;
        if (id.contains("planks") || id.contains("log") || id.contains("wood") || id.contains("stem") || id.contains("hyphae")
                || id.contains("bamboo") || id.contains("wool") || id.contains("carpet") || id.contains("thatch") || id.contains("hay")
                || id.startsWith("oak") || id.startsWith("spruce") || id.startsWith("birch") || id.startsWith("jungle") || id.startsWith("acacia")
                || id.startsWith("dark_oak") || id.startsWith("mangrove") || id.startsWith("cherry") || id.startsWith("pale_oak")
                || id.startsWith("crimson") || id.startsWith("warped")) return Cladding.TIMBER;
        return Cladding.MASONRY;
    }
}
