package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.platform.BlockKind;

/**
 * The names of igneous rock: what a frozen block is written as, by its silica and its grain class.
 * The heat field's laws do not depend on these names ({@link PhaseModel#plutonic}).
 *
 * <h2>Silica</h2>
 * Basalt below 52 wt% SiO2, andesite from 52 to 63, dacite from 63 to the dacite–rhyolite line of
 * the TAS diagram, rhyolite above it (Le Bas et al. 1986, J. Petrol. 27:745). The line runs from
 * (77, 0) to (69, 8) in SiO2 against Na2O + K2O. Core does not track alkalis: they are estimated from
 * silica ({@link #alkaliWt}), which puts the line at {@link #DACITE_RHYOLITE_WT}. The coarse rocks
 * take the same limits (GRANODIORITE against GRANITE; Middlemost 1994, verify). Silica is on a
 * volatile-free basis, as core carries it.
 *
 * <h2>Grain</h2>
 * Fine, medium or coarse by the size crystals reach: G·t, with t = L²/κ the conduction time of a body
 * of half-thickness L. This is a class decision only, not a crystal size: G falls as cooling slows
 * (Cashman 1993), so G·t overstates the grains of large bodies and understates those of small ones.
 * The class limits are the IUGS names: fine below 1 mm, coarse above 5 mm.
 */
public final class IgneousRock {
    private IgneousRock() {}

    public enum Grain { FINE, MEDIUM, COARSE }

    /**
     * Na2O + K2O (wt%) against SiO2 of a sub-alkaline series: the basalt (Iceland) to rhyolite (Lipari)
     * glasses of Vetere et al. 2015 (Earth-Sci. Rev. 150:25), Table 1 of Iezzi et al. 2018 (arXiv:1802.10520).
     */
    private static final double[] SERIES_SILICA = {48.02, 53.01, 57.97, 62.73, 67.91, 73.97},
            SERIES_ALKALI = {1.83, 3.20, 4.58, 5.97, 7.28, 8.64};

    /** Na2O + K2O (wt%) estimated from silica along that series; straight beyond its ends. */
    public static double alkaliWt(double silicaWt) {
        return interpolate(SERIES_SILICA, SERIES_ALKALI, silicaWt);
    }

    /**
     * SiO2 (wt%) where the estimated alkalis cross the TAS dacite–rhyolite line, Na2O + K2O = 77 − SiO2:
     * about 69.4 wt%. Between the series' dacite (67.9) and its rhyolite (74.0), as Vetere et al. name them.
     */
    public static final double DACITE_RHYOLITE_WT;

    static {
        double lo = 63, hi = 77;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (alkaliWt(mid) < 77 - mid) lo = mid;
            else hi = mid;
        }
        DACITE_RHYOLITE_WT = 0.5 * (lo + hi);
    }

    /** The silica limits of basalt and of andesite (wt%), as {@code Palette.SilicaClass} has them. */
    public static final double BASALT_MAX_WT = 52, ANDESITE_MAX_WT = 63;

    /** The rock a melt of this silica freezes to at this grain. */
    public static BlockKind name(double silicaWt, Grain grain) {
        int range = silicaWt < BASALT_MAX_WT ? 0 : silicaWt < ANDESITE_MAX_WT ? 1 : silicaWt < DACITE_RHYOLITE_WT ? 2 : 3;
        return switch (grain) {
            case FINE -> range == 0 ? BlockKind.BASALT : range == 1 ? BlockKind.ANDESITE : range == 2 ? BlockKind.DACITE : BlockKind.RHYOLITE;
            // microdiorite covers microgranodiorite: no own block between them
            case MEDIUM -> range == 0 ? BlockKind.DOLERITE : range == 3 ? BlockKind.MICROGRANITE : BlockKind.MICRODIORITE;
            case COARSE -> range == 0 ? BlockKind.GABBRO : range == 1 ? BlockKind.DIORITE : range == 2 ? BlockKind.GRANODIORITE : BlockKind.GRANITE;
        };
    }

    /** Thermal diffusivity of rock (m²/s), as the plumbing's conduits take it. */
    public static final double ROCK_DIFFUSIVITY_M2_PER_S = 1e-6;
    /**
     * Crystal growth rate (m/s): plagioclase in the Makaopuhi lava lake, 1e-12 to 1e-13 m/s (Cashman and
     * Marsh 1988, Contrib. Mineral. Petrol. 99:292; verify). The upper value: a calibration, flagged.
     */
    public static final double GROWTH_M_PER_S = 1e-12;
    /** The IUGS grain names: fine below 1 mm, coarse above 5 mm. */
    public static final double FINE_MAX_M = 1e-3, MEDIUM_MAX_M = 5e-3;

    /**
     * The grain class of a body of half-thickness {@code halfThicknessM}: G·L²/κ against the IUGS
     * limits. Fine below about 32 m (a 63 m sheet), coarse from about 71 m (a 141 m body).
     */
    public static Grain grain(double halfThicknessM) {
        double size = GROWTH_M_PER_S * halfThicknessM * halfThicknessM / ROCK_DIFFUSIVITY_M2_PER_S;
        return size < FINE_MAX_M ? Grain.FINE : size < MEDIUM_MAX_M ? Grain.MEDIUM : Grain.COARSE;
    }

    /** The least half-thickness of a body of a grain class: the inverse of {@link #grain} at the class's lower limit (0 for fine). */
    public static double leastHalfThicknessM(Grain grain) {
        double size = switch (grain) {
            case FINE -> 0;
            case MEDIUM -> FINE_MAX_M;
            case COARSE -> MEDIUM_MAX_M;
        };
        return Math.sqrt(size * ROCK_DIFFUSIVITY_M2_PER_S / GROWTH_M_PER_S);
    }

    /**
     * Critical cooling rate Rc (K/s) of a degassed melt: the constant rate from above the liquidus at
     * which it solidifies with at most 2 area% crystals (Vetere et al. 2015). Measured 9000, 8020, 3020,
     * 620 and 7 °C/h at 48.0, 53.0, 58.0, 62.7 and 67.9 wt% SiO2, and below 1 °C/h at 74.0 (a bound).
     * Interpolated in log Rc; above 67.9 the last measured slope goes on (0.04 °C/h at 74.0, under the
     * bound: an extrapolation, flagged); below 48 it stays at the basalt's.
     * The glasses held 50–400 ppm H2O. Water raises Rc; that is not in here yet (no source to hand).
     */
    public static double criticalCoolingRateKPerS(double silicaWt) {
        return Math.pow(10, interpolate(RC_SILICA, RC_LOG10_C_PER_H, Math.max(RC_SILICA[0], silicaWt))) / 3600;
    }

    private static final double[] RC_SILICA = {48.02, 53.01, 57.97, 62.73, 67.91},
            RC_LOG10_C_PER_H = {Math.log10(9000), Math.log10(8020), Math.log10(3020), Math.log10(620), Math.log10(7)};

    /** Piecewise linear through the points, straight on beyond the first and the last segment. */
    private static double interpolate(double[] xs, double[] ys, double x) {
        int last = xs.length - 1, i = 0;
        while (i < last - 1 && x > xs[i + 1]) i++;
        return ys[i] + (ys[i + 1] - ys[i]) * (x - xs[i]) / (xs[i + 1] - xs[i]);
    }
}
