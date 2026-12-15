package me.alex4386.typhon.core.products.pdc;

import java.util.Locale;
import java.util.Map;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.platform.HostWorld;

/**
 * Whether a density current fells a tree (products plan P13b), and which way it falls. Pure: no world, no settings, no
 * randomness. A host measures the tree it owns and asks here with the passage {@link FieldView} published.
 *
 * <p>The trunk is a cylinder that snaps at its foot when the bending moment of the drag passes what the wood carries
 * (Guinn et al. 2022, after Clarke &amp; Voight 2000):
 * <ul>
 * <li>M = d Cd ∫ Pdyn(y) y dy over the height the current covers (beam statics: the load on each height times its arm);</li>
 * <li>it snaps at M ≥ π d³ σ / 32, the moment that brings the outer fibre of a round section to σ.</li>
 * </ul>
 * Where the load is uniform over the whole tree, M = d Cd P H² / 2 and the rule is Guinn et al.'s eq. 6,
 * P = π d² σ / (16 Cd H²). A layer thinner than the tree loads only its lower part. The dense layer and the surge pass a
 * cell at different times; the one with the larger moment is taken (flag: the two do not add).
 */
public final class TreeFall {
    private TreeFall() {}

    /** Drag coefficient of a trunk: 1.1 (Guinn et al. 2022, after Clarke &amp; Voight 2000). */
    public static final double DRAG = 1.1;
    /**
     * Wood strength σ (Pa): 63.8 MPa, young Douglas fir and western hemlock of western Washington (Guinn et al. 2022,
     * citing Langum et al. 2009). Flag: taken for every species.
     */
    public static final double STRENGTH_PA = 63.8e6;
    /**
     * Trunk diameter at breast height from the tree's height: DBH (cm) = 0.97 H (m)^1.4, Guinn et al. 2022 Fig. 7 (995
     * Washington trees of McPherson et al. 2016, R² 0.85). Flag: the figure's axes are read this way round (the other
     * way gives 100 m trees), and one region's trees stand for all.
     */
    public static final double DBH_COEFF_CM = 0.97, DBH_EXPONENT = 1.4;
    /**
     * Wood buried in a deposit at least this hot chars through (°C): about 300, where the cell walls homogenise (Wibowo et
     * al. 2018 citing Scott 2000). Scott &amp; Glasspool 2005, the curve, is not read: <b>verify</b>.
     */
    public static final double CHARRING_C = 300;

    /** How tall a tree is taken to be, in the order of the setting {@code effects.treeSize}'s values. */
    public enum Mode {
        /** Each species at its real height, the trunk by the allometry. */
        REAL,
        /** Trunk blocks × 1 m: a tree as tall and thick as it looks to a player. */
        APPARENT,
        /** Trunk blocks × the world's metres per block. */
        WORLD;

        private static final Mode[] VALUES = values();

        /** The mode of the setting's value (its index). */
        public static Mode of(double value) {
            int i = (int) Math.round(value);
            return i >= 0 && i < VALUES.length ? VALUES[i] : REAL;
        }
    }

    /**
     * Height of a grown tree by species (m), keyed by the wood's name without its namespace, "stripped_" and the
     * "_log"/"_wood" suffix. Flag: typical heights of the genera the game's trees stand for, not yet from a source:
     * oak (Quercus robur) 25, spruce (Picea abies) 35, birch (Betula pendula) 20, jungle (a rainforest canopy tree) 40,
     * acacia (Vachellia tortilis) 10, dark oak 25, mangrove (Rhizophora) 10, cherry (Prunus serrulata) 10, pale oak 25.
     */
    static final Map<String, Double> HEIGHTS_M = Map.of("oak", 25.0, "spruce", 35.0, "birch", 20.0, "jungle", 40.0, "acacia", 10.0,
            "dark_oak", 25.0, "mangrove", 10.0, "cherry", 10.0, "pale_oak", 25.0);
    /** Height of a tree of a species the table does not hold (m): a mod's or the nether's. Flag. */
    public static final double DEFAULT_HEIGHT_M = 20;

    /** A tree's height and trunk diameter (m). */
    public record Tree(double heightM, double diameterM) {}

    /** The species' height (m), from the id of its wood ("minecraft:spruce_log"); {@link #DEFAULT_HEIGHT_M} where unknown. */
    public static double speciesHeightM(String woodId) {
        Double h = woodId == null ? null : HEIGHTS_M.get(species(woodId));
        return h != null ? h : DEFAULT_HEIGHT_M;
    }

    /** "minecraft:stripped_dark_oak_wood" → "dark_oak". */
    static String species(String woodId) {
        String name = woodId.toLowerCase(Locale.ROOT);
        int colon = name.indexOf(':');
        if (colon >= 0) name = name.substring(colon + 1);
        if (name.startsWith("stripped_")) name = name.substring("stripped_".length());
        for (String suffix : new String[] {"_log", "_wood", "_stem", "_hyphae"}) {
            if (name.endsWith(suffix)) return name.substring(0, name.length() - suffix.length());
        }
        return name;
    }

    /** Trunk diameter (m) of a tree of that height (m), by the allometry. */
    public static double diameterM(double heightM) {
        return DBH_COEFF_CM * Math.pow(Math.max(0, heightM), DBH_EXPONENT) / 100;
    }

    /**
     * The tree a host measured, by the mode.
     *
     * @param woodId the id of its trunk's wood
     * @param trunkBlocks blocks of its trunk, foot to top
     * @param widthBlocks blocks across its trunk (1, or 2 for a 2×2 trunk)
     * @param metresPerBlock the world's real metres per block where the tree stands
     */
    public static Tree size(Mode mode, String woodId, int trunkBlocks, int widthBlocks, double metresPerBlock) {
        return switch (mode) {
            case REAL -> {
                double h = speciesHeightM(woodId);
                yield new Tree(h, diameterM(h));
            }
            case APPARENT -> new Tree(Math.max(0, trunkBlocks), Math.max(0, widthBlocks));
            case WORLD -> new Tree(Math.max(0, trunkBlocks) * metresPerBlock, Math.max(0, widthBlocks) * metresPerBlock);
        };
    }

    /** The moment that snaps the trunk at its foot (N m): π d³ σ / 32. */
    public static double criticalMomentNm(Tree t) {
        double d = t.diameterM();
        return Math.PI * d * d * d * STRENGTH_PA / 32;
    }

    /** The moment of a current's load at the trunk's foot (N m): d Cd ∫ Pdyn y dy over 0..H. */
    public static double momentNm(Impact.Profile p, Tree t) {
        return t.diameterM() * DRAG * p.momentNmPerM(t.heightM());
    }

    /** The uniform pressure over the whole tree that fells it (Pa): Guinn et al. 2022 eq. 6, π d² σ / (16 Cd H²). */
    public static double uniformCriticalPa(Tree t) {
        double d = t.diameterM(), h = t.heightM();
        return h > 0 ? Math.PI * d * d * STRENGTH_PA / (16 * DRAG * h * h) : Double.POSITIVE_INFINITY;
    }

    /** Whether a current's load fells the tree. */
    public static boolean falls(Impact.Profile p, Tree t) {
        return t.heightM() > 0 && t.diameterM() > 0 && momentNm(p, t) >= criticalMomentNm(t);
    }

    /**
     * Which way a felled tree lies: along the axis nearer the flow's vector, on its downstream side. {@code axis} is
     * {@link HostWorld#AXIS_X} or {@link HostWorld#AXIS_Z}; ({@code stepX}, {@code stepZ}) the block step from the foot.
     */
    public record Fall(byte axis, int stepX, int stepZ) {}

    /** The fall along a flow vector; null where it has no direction. On a diagonal, x (numerical). */
    public static Fall direction(double vx, double vz) {
        if (!(Math.abs(vx) > 0 || Math.abs(vz) > 0) || vx != vx || vz != vz) return null;
        if (Math.abs(vx) >= Math.abs(vz)) return new Fall(HostWorld.AXIS_X, vx > 0 ? 1 : -1, 0);
        return new Fall(HostWorld.AXIS_Z, 0, vz > 0 ? 1 : -1);
    }

    /** The dense layer of a passage as a profile, or null where it did not come. */
    public static Impact.Profile dense(FieldView.Current c) {
        if (c == null || !(c.denseArrivalS() == c.denseArrivalS())) return null;
        return Impact.dense(c.denseDensity(), c.denseSpeed(), c.denseThicknessM());
    }

    /** The surge of a passage as a profile, or null where it did not come. */
    public static Impact.Profile surge(FieldView.Current c) {
        if (c == null || !(c.surgeArrivalS() == c.surgeArrivalS()) || !(c.surgeThicknessM() > 0)) return null;
        return Impact.surge(c.surgeDensity(), c.surgeSpeed(), c.surgeThicknessM(), c.settlingMPerS(), c.gasDensity(), c.particleDensity(),
                c.surgeDrag());
    }

    /**
     * Whether and which way a passage fells the tree: the layer with the larger moment at its foot, along its vector.
     * Null where the tree stands.
     */
    public static Fall fall(FieldView.Current c, Tree t) {
        if (c == null) return null;
        Impact.Profile d = dense(c), s = surge(c);
        double md = d != null ? momentNm(d, t) : 0, ms = s != null ? momentNm(s, t) : 0;
        boolean byDense = md >= ms;
        double m = byDense ? md : ms;
        if (!(m > 0) || m < criticalMomentNm(t) || !(t.diameterM() > 0)) return null;
        return byDense ? direction(c.denseX(), c.denseZ()) : direction(c.surgeX(), c.surgeZ());
    }

    /**
     * What the heat of a passage does to the trees it does not fell: the hottest layer that came, at or above
     * {@link EffectRules#WOOD_C} {@link Alteration#BURN_TREE}, above {@link EffectRules#PLANT_C}
     * {@link Alteration#KILL_TREE}; else null. Flag: the time of exposure is not counted.
     */
    public static Alteration heat(FieldView.Current c) {
        if (c == null) return null;
        double t = Double.NEGATIVE_INFINITY;
        if (c.denseArrivalS() == c.denseArrivalS()) t = Math.max(t, c.denseC());
        if (c.surgeArrivalS() == c.surgeArrivalS()) t = Math.max(t, c.surgeC());
        if (EffectRules.woodBurns(t)) return Alteration.BURN_TREE;
        return t > EffectRules.PLANT_C ? Alteration.KILL_TREE : null;
    }
}
