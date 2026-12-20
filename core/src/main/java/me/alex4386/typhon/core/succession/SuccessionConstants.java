package me.alex4386.typhon.core.succession;

/**
 * The life forms vegetation succession tells apart (products plan P25), and what kills each of them.
 * Each form is a bit in a mask: {@code 1 << form}.
 */
public final class SuccessionConstants {
    private SuccessionConstants() {}

    /** Algae, mosses and lichens: the first on fresh rock (Smathers and Mueller-Dombois 1974). */
    public static final int CRYPTOGAM = 0;
    /** Grasses, forbs and ferns. */
    public static final int HERB = 1;
    /** Shrubs and dwarf shrubs. */
    public static final int SHRUB = 2;
    /** Upright trees. */
    public static final int TREE = 3;
    /** How many life forms there are. */
    public static final int FORMS = 4;
    /** All of them, as a mask. */
    public static final int ALL = (1 << FORMS) - 1;
    /** No life form shown: the column shows what the world left there. */
    public static final byte SHOWN_NONE = -1;

    /**
     * Fresh tephra over the ground a life form lives on that kills it (true metres), by form. Grishin et al. 1996
     * (Ksudach 1907, Table 7 and conclusions): "the moss layer was eliminated by 10 cm deposits, the herb-dwarf shrub
     * layer by deposits of 30 cm, and the tree layer by deposits over 70 cm". Below 10 cm plants are damaged and no
     * species is lost; 30-70 cm loses herbs and most shrubs while isolated trees survive. Each value is the lower end
     * of the band where the form is lost (sourced).
     */
    private static final double[] BURIAL_KILL_M = {0.10, 0.30, 0.30, 0.70};

    /** {@link #BURIAL_KILL_M} of a life form. */
    public static double burialKillM(int form) {
        return BURIAL_KILL_M[form];
    }

    /** The bit of a life form in a mask. */
    public static int bit(int form) {
        return 1 << form;
    }
}
