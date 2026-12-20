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

    // ---- succession model (P25b): the numbers Succession uses ----

    /** Seconds in a year. */
    public static final double YEAR_S = 365.25 * 86_400;

    /**
     * The warmest the ground may be for a life form to settle on it (°C), by form. Smathers and Mueller-Dombois 1974
     * (Kilauea Iki, year 9): algae and lichens reached ground of 54 °C, native woody plants 52-53 °C, grasses and forbs
     * only 43 °C. Those are surface maxima with the sun's heat in them; the ledger's slab has none and is read at its
     * warm base, so each limit is an approximation (flag). Shrubs and trees take the woody plants' value.
     */
    private static final double[] HEAT_LIMIT_C = {54, 43, 52, 52};

    /**
     * Years after the ground is open before the first seedlings of vascular plants (amelioration lag). Del Moral and
     * Wood 1993 (Mount St. Helens): none on lahars in 1980-81, on the Pumice Plain until 1983, on the Plains of Abraham
     * until 1987, so 2-7 years. 3 years, the Pumice Plain's, is chosen from that range (flag). Cryptogams have none:
     * algae were on Kilauea Iki in the first year (Smathers and Mueller-Dombois 1974).
     */
    private static final double[] LAG_YEARS = {0, 3, 3, 3};

    /**
     * Years for a life form's hazard to reach 1 (cover 1 − 1/e) on lava far from any survivor, under the reference
     * climate (a growing-season mean of {@link #REFERENCE_SEASON_C} all year, downfall {@link #REFERENCE_DOWNFALL}).
     * Calibration, fitted to the anchors (del Moral and Grishin 1999): Sakurajima lava herb-dominated at 47 years and a
     * late seral forest at 475; Kamchatka woody plants rare at 50 years, shrubs (Pinus pumila) dense at 1000;
     * Ksudach still a lichen desert at 87 years.
     */
    private static final double[] TAU_YEARS = {25, 50, 100, 300};

    /**
     * Shape of cover against time: cover = 1 − exp(−m·(k·age/τ)^SHAPE). Above 1 the growth speeds up once plants are
     * there, as their own seed rain takes over (del Moral and Wood 1993). The MSH cover series give 1.5 (Plains of
     * Abraham, 11 to 30 years) to 2.6 (lahar next to woodland); 2 is chosen (calibration).
     */
    public static final double SHAPE = 2;

    /** The growing-season mean of the reference climate (°C): where the climate factor is 1 (calibration). */
    public static final double REFERENCE_SEASON_C = 15;
    /** The biome downfall of the reference climate, a forest's (calibration). */
    public static final double REFERENCE_DOWNFALL = 0.8;
    /**
     * Rise of succession rates per 10 K of growing-season warmth. 2, the common Q10 of plant metabolism, gives
     * Kamchatka (annual mean about −2 °C) 4.2 times slower than Sakurajima (about 17.5 °C), against "at least 4×" (del
     * Moral and Grishin 1999). Calibration.
     */
    public static final double Q10 = 2;
    /**
     * Downfall added before the moisture factor, so the driest biome (downfall 0) is very slow rather than stopped:
     * moisture = ((downfall + this)/(reference + this))^p, p = 1 for cryptogams and 2 for vascular plants. Fitted to
     * Mount St. Helens summer-dry lavas, still moss and lichen with a few plants in cracks at 2000 years (del Moral and
     * Grishin 1999). Calibration.
     */
    public static final double DOWNFALL_FLOOR = 0.05;

    /**
     * Half the yearly range of daily mean air temperature (K): a sinusoidal year around the annual mean gives the
     * growing season and its mean (owner decision P25.1, pending review). Chosen (flag): mid-latitude continental
     * climates range 20-40 K over the year.
     */
    public static final double YEAR_HALF_RANGE_K = 15;
    /** A day belongs to the growing season when its mean is at least this (°C). Paulsen and Körner, in Körner 2012. */
    public static final double SEASON_DAY_C = 0.9;
    /** Growing-season mean air temperature at the tree line (°C). Körner 2012: 6.4 ± 0.7 °C. */
    public static final double TREELINE_C = 6.4;
    /** Half-width of the tree-line ecotone (K): the SD of Körner 2012's 6.4 ± 0.7 °C, as a uniform band (flag). */
    public static final double TREELINE_BAND_K = 0.7;
    /** Shortest growing season trees grow in (days). Körner 2012: 94 days with a daily mean of at least 0.9 °C. */
    public static final double TREE_SEASON_DAYS = 94;
    /**
     * Shortest growing season herbs and shrubs grow in (days). Körner 2012: "seasons as short as 45 days suffice to
     * complete a seasonal life cycle" for herbs; shrubs take the same value (flag).
     */
    public static final double LOW_SEASON_DAYS = 45;

    /**
     * Cover next to survivors over cover far from them: 81.8 % in refugia against 4.24 % on pumice over 100 m away,
     * 18 years after the eruption (Fuller and del Moral 2003, Table 3). Taken for every life form that spreads from
     * survivors (flag for shrubs and trees; Walker and del Moral 2003 give 14 % against 0.6 % for Abies on the MSH lahar).
     */
    public static final double NEAR_OVER_FAR = 81.8 / 4.24;
    /**
     * Length of the herbs' fat tail (m): the hazard multiplier is 1 + this / d. Fitted to Fuller and del Moral 2003
     * Table 3 (1-5, 6-10, 11-15, 16-20 m: 25.5, 13.8, 10.3, 8.2 % over 4.24 % far away), every bin within 5 %.
     */
    public static final double HERB_TAIL_M = 18.4;
    /**
     * How far shrubs spread from survivors (m, an e-folding length). Fuller and del Moral 2003: shrubs spread only
     * vegetatively, "essentially absent > 1 m from refugia" after 18 years. 0.5 m is chosen (flag).
     */
    public static final double SHRUB_REACH_M = 0.5;
    /**
     * How far trees spread from survivors (m, an e-folding length). Mean dispersal of tree seeds 22-194 m (Augspurger
     * 1986, in Walker and del Moral 2003 ch. 5); Abies on the MSH lahar falls off over 30-180 m. 65 m, the geometric
     * mean of the range, is chosen (flag).
     */
    public static final double TREE_REACH_M = 65;

    /** {@link #HEAT_LIMIT_C} of a life form. */
    public static double heatLimitC(int form) {
        return HEAT_LIMIT_C[form];
    }

    /** {@link #LAG_YEARS} of a life form. */
    public static double lagYears(int form) {
        return LAG_YEARS[form];
    }

    /** {@link #TAU_YEARS} of a life form. */
    public static double tauYears(int form) {
        return TAU_YEARS[form];
    }

    /** The bit of a life form in a mask. */
    public static int bit(int form) {
        return 1 << form;
    }
}
