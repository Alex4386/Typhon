package me.alex4386.typhon.core.succession;

import static me.alex4386.typhon.core.succession.SuccessionConstants.CRYPTOGAM;
import static me.alex4386.typhon.core.succession.SuccessionConstants.FORMS;
import static me.alex4386.typhon.core.succession.SuccessionConstants.HERB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.SHRUB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.TREE;

import me.alex4386.typhon.core.StateHash;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * Vegetation succession on new ground (products plan P25), in closed form: the cover of each life form follows from
 * its effective age, the substrate, the climate and the distance to survivors, so a column that was not loaded for
 * years gets exactly the state it would have had.
 *
 * <p>Cover of form L: {@code C = 1 − exp(−m(d)·(k·τ/τ_L)^SHAPE)}, where τ is the effective age less the amelioration
 * lag, k the substrate and climate factor, and m(d) the seed rain near survivors. A column shows the highest life form
 * whose {@link StateHash} number is below its cover: the hash stands for the microsites that decide where plants
 * settle (del Moral and Wood 1993; Smathers and Mueller-Dombois 1974). Each cover only grows with age, so the stage
 * shown only moves up while the inputs stay the same.
 *
 * <p>Pure and allocation-free: a caller keeps one {@link Site} and refills it.
 */
public final class Succession {
    private Succession() {}

    /** {@link StateHash} stream of the microsite number of life form L is {@code STREAM + L}. */
    static final int STREAM = 0x5C_C0;
    /** {@link StateHash} stream of a column's place in the tree-line ecotone. */
    static final int TREELINE_STREAM = 0x5C_CF;

    /**
     * The ground plants grow on, from its top layer. The time factor of vascular plants on each (lava 1) is a
     * calibration on the order del Moral and Grishin 1999 give: lava is always slow, coarse tephra is inhospitable (dry,
     * poor, unstable), fine ash and ignimbrite can be fast, and debris (lahars) is fertile (Walker and del Moral 2003,
     * Table 2.1: fertility 1 on lava, 3 on tephra, 4 on lahars). Cryptogams take 1 on every ground (flag).
     */
    public enum Substrate {
        /** Lava rock. One class for a'a and pāhoehoe until lava records its texture (owner decision P25.5). */
        LAVA(1),
        /** Scoria, pumice, lapilli and bombs. As slow as lava (flag): Surtsey tephra outgrew block lava, Ksudach pumice did not. */
        COARSE_TEPHRA(1),
        /** Fine ash and density-current deposits. */
        FINE_ASH(2),
        /** Debris avalanche deposits. */
        DEBRIS(2),
        /** The old ground, killed in place without a deposit: secondary succession, its soil intact (flag). */
        SOIL(4);

        /** Time factor of vascular plants. */
        public final double vascular;

        Substrate(double vascular) {
            this.vascular = vascular;
        }

        /** The substrate a column's top layer gives; {@link #SOIL} without layers. */
        public static Substrate of(DepositGround.Column g) {
            if (g.layers() == 0) return SOIL;
            return switch (g.source(0)) {
                case LAVA -> LAVA;
                case PDC -> FINE_ASH;
                case AVALANCHE -> DEBRIS;
                case LAHAR -> g.kind(0) == BlockKind.ASH ? FINE_ASH : DEBRIS;
                case BALLISTIC -> COARSE_TEPHRA;
                case TEPHRA -> g.kind(0) == BlockKind.ASH ? FINE_ASH : COARSE_TEPHRA;
            };
        }
    }

    /** What the model needs of one column. Reused: fill it, then ask. */
    public static final class Site {
        /** The world seed and the column, for the microsite numbers. */
        public long seed;
        public int x, z;
        public Substrate substrate = Substrate.LAVA;
        /** Biome downfall 0..1; NaN takes the reference. */
        public double downfall = SuccessionConstants.REFERENCE_DOWNFALL;
        /**
         * When each life form's clock starts (physical s): the later of its death and the ground cooling below its heat
         * limit. −∞ for a form never killed here: it is still standing, and the model leaves it to the world.
         */
        public final double[] startS = new double[FORMS];
        /** Distance to the nearest seed source of each life form (m); +∞ for none in reach. */
        public final double[] sourceM = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY};
        /** Growing season at the column: its length (days) and mean (°C). Set by {@link #climate}. */
        public double seasonDays = 365.25, seasonC = SuccessionConstants.REFERENCE_SEASON_C;

        /**
         * The climate of the column: {@code datumC} the annual mean air temperature at the datum (the biome's, owner
         * decision P25.1), {@code elevationM} the column's height above the datum, {@code coolingK} a cooling of the
         * climate (P24's sulfate veil, D31; 0 without). The air cools by the standard lapse rate.
         */
        public Site climate(double datumC, double elevationM, double coolingK) {
            double annualC = datumC - me.alex4386.typhon.core.field.SurfaceModel.LAPSE_K_PER_M * Math.max(0, elevationM) - coolingK;
            season(annualC, this);
            return this;
        }
    }

    /**
     * The growing season of a sinusoidal year around {@code annualC} with half-range
     * {@link SuccessionConstants#YEAR_HALF_RANGE_K}: the days with a mean of at least
     * {@link SuccessionConstants#SEASON_DAY_C} and their mean, into {@code out}.
     */
    static void season(double annualC, Site out) {
        double a = SuccessionConstants.YEAR_HALF_RANGE_K;
        double s = (SuccessionConstants.SEASON_DAY_C - annualC) / a;
        if (s <= -1) {
            out.seasonDays = 365.25;
            out.seasonC = annualC;
        } else if (s >= 1) {
            out.seasonDays = 0;
            out.seasonC = Double.NaN;
        } else {
            double theta = Math.asin(s);
            double fraction = 0.5 - theta / Math.PI;
            out.seasonDays = 365.25 * fraction;
            out.seasonC = annualC + a * Math.cos(theta) / (Math.PI * fraction);
        }
    }

    /**
     * The start times of a column's plants, into {@code out.startS}: each killed life form starts when it died, or later,
     * when the top deposit's base has cooled below the form's heat limit ({@link #cooledAtS}). The substrate is set too.
     */
    public static void fromColumn(DepositGround.Column g, double diffusivity, double ambientC, Site out) {
        out.substrate = Substrate.of(g);
        for (int f = 0; f < FORMS; f++) {
            double killed = g.killedAtS[f];
            if (killed == Double.NEGATIVE_INFINITY) {
                out.startS[f] = Double.NEGATIVE_INFINITY;
                continue;
            }
            double cooled = g.layers() == 0 ? Double.NEGATIVE_INFINITY
                    : cooledAtS(g.frozenC, g.slabM, g.frozenAtS, diffusivity, ambientC, SuccessionConstants.heatLimitC(f));
            out.startS[f] = Math.max(killed, cooled);
        }
    }

    /**
     * When a deposit {@code slabM} thick that was {@code frozenC} at {@code atS} has cooled at its base to
     * {@code limitC} ({@link DepositLedger#slabTemperatureC}), solved for the erf argument by bisection. {@code atS} if it
     * was never hotter; +∞ if the ambient air itself is as warm.
     */
    public static double cooledAtS(double frozenC, double slabM, double atS, double diffusivity, double ambientC, double limitC) {
        if (!(frozenC > limitC) || !(slabM > 0)) return atS;
        if (ambientC >= limitC || !(diffusivity > 0)) return Double.POSITIVE_INFINITY;
        double q = (limitC - ambientC) / (frozenC - ambientC);
        double lo = 0, hi = 6;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (DepositLedger.erf(mid) > q) hi = mid;
            else lo = mid;
        }
        double x = 0.5 * (lo + hi);
        return atS + slabM * slabM / (4 * diffusivity * x * x);
    }

    /** Seed rain near survivors over seed rain far from them, for a source {@code d} metres away. */
    public static double nearness(int form, double d) {
        if (!(d < Double.POSITIVE_INFINITY)) return 1;
        double peak = SuccessionConstants.NEAR_OVER_FAR - 1;
        d = Math.max(0, d);
        return switch (form) {
            case HERB -> 1 + Math.min(peak, SuccessionConstants.HERB_TAIL_M / d);
            case SHRUB -> 1 + peak * Math.exp(-d / SuccessionConstants.SHRUB_REACH_M);
            case TREE -> 1 + peak * Math.exp(-d / SuccessionConstants.TREE_REACH_M);
            default -> 1; // spores travel far: Fuller and del Moral 2003 leave mosses out of their gradient (flag)
        };
    }

    /** The climate's time factor for a life form: season share, warmth (Q10) and moisture. 0 outside its season limit. */
    public static double climateFactor(int form, Site s) {
        double need = form == TREE ? SuccessionConstants.TREE_SEASON_DAYS
                : form == CRYPTOGAM ? 0 : SuccessionConstants.LOW_SEASON_DAYS;
        if (!(s.seasonDays > need) || !(s.seasonDays > 0)) return 0;
        double warmth = Math.pow(SuccessionConstants.Q10, (s.seasonC - SuccessionConstants.REFERENCE_SEASON_C) / 10);
        double w = s.downfall == s.downfall ? Math.max(0, s.downfall) : SuccessionConstants.REFERENCE_DOWNFALL;
        double moist = (w + SuccessionConstants.DOWNFALL_FLOOR) / (SuccessionConstants.REFERENCE_DOWNFALL + SuccessionConstants.DOWNFALL_FLOOR);
        if (form != CRYPTOGAM) moist *= moist;
        return s.seasonDays / 365.25 * warmth * moist;
    }

    /**
     * How far (K) the column's growing season is above what trees need, with the column's place in the ecotone: below 0
     * no tree stands. −∞ where the season is too short.
     */
    public static double treelineMarginK(Site s) {
        if (!(s.seasonDays >= SuccessionConstants.TREE_SEASON_DAYS)) return Double.NEGATIVE_INFINITY;
        double band = SuccessionConstants.TREELINE_BAND_K * (2 * StateHash.unit(s.seed, s.x, s.z, TREELINE_STREAM) - 1);
        return s.seasonC - (SuccessionConstants.TREELINE_C + band);
    }

    /**
     * Cover (0..1) of a killed life form at {@code nowS}, {@code speed} the setting {@code speed.succession}. A form
     * still standing ({@code startS} −∞) answers 1.
     */
    public static double cover(int form, Site s, double nowS, double speed) {
        double start = s.startS[form];
        if (start == Double.NEGATIVE_INFINITY) return 1;
        double tau = speed * (nowS - start) / SuccessionConstants.YEAR_S - SuccessionConstants.lagYears(form);
        if (!(tau > 0)) return 0;
        if (form == TREE && treelineMarginK(s) < 0) return 0;
        double k = climateFactor(form, s) * (form == CRYPTOGAM ? 1 : s.substrate.vascular);
        if (!(k > 0)) return 0;
        double h = nearness(form, s.sourceM[form]) * Math.pow(k * tau / SuccessionConstants.tauYears(form), SuccessionConstants.SHAPE);
        return 1 - Math.exp(-h);
    }

    /**
     * The life form the column shows at {@code nowS}: the highest killed form whose microsite number is below its cover,
     * {@link SuccessionConstants#SHOWN_NONE} for bare ground. Forms still standing are left to the world.
     */
    public static byte stage(Site s, double nowS, double speed) {
        for (int f = FORMS - 1; f >= 0; f--) {
            if (s.startS[f] == Double.NEGATIVE_INFINITY) continue;
            if (StateHash.unit(s.seed, s.x, s.z, STREAM + f) < cover(f, s, nowS, speed)) return (byte) f;
        }
        return SuccessionConstants.SHOWN_NONE;
    }

    /**
     * The stage to keep: never below the one shown, since a live setting turned down must not take plants back. Only a
     * disturbance lowers it ({@link DepositGround.Column#kill}).
     */
    public static byte advance(byte shown, byte computed) {
        return (byte) Math.max(shown, computed);
    }
}
