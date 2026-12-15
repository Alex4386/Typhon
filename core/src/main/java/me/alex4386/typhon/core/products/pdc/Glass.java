package me.alex4386.typhon.core.products.pdc;

/**
 * Whether a density current breaks a window (products plan P13c). Pure: no world, no settings, no randomness.
 *
 * <p>Spence et al. 2007 (read) take glazing as a building's weak point. Their Table 1 gives the share of typical windows
 * that the flow's pressure breaks: 0.029 at 1.84 kPa and 0.885 at 3.04 kPa (from Spence et al. 2004a, not read). A
 * window here breaks at the 50 % point between them, read on the straight line through the two (flag: no dice, and
 * every window is a typical one).
 *
 * <p>Heat lowers that pressure by ΔP = c T², c = 4e-5 Pa/°C² for typical windows (their eq. 2, T in °C). The paper
 * prints c in Pa/°C², so a 600 °C current lowers the pressure by only 14 Pa (flag: owner question).
 *
 * <p>Missiles in the flow (their eqs. 3–6) are not modelled (flag).
 */
public final class Glass {
    private Glass() {}

    /** Spence et al. 2007 Table 1, typical windows: the pressure (Pa) and the share broken at the two points around 50 %. */
    public static final double LOW_PA = 1840, LOW_SHARE = 0.029, HIGH_PA = 3040, HIGH_SHARE = 0.885;
    /** The share of windows whose breaking pressure is taken: the median. Flag. */
    public static final double SHARE = 0.5;
    /** The pressure at which a typical window breaks in a cool current (Pa): about 2.50 kPa. */
    public static final double BREAK_PA = LOW_PA + (SHARE - LOW_SHARE) / (HIGH_SHARE - LOW_SHARE) * (HIGH_PA - LOW_PA);
    /** c of eq. 2 for typical windows (Pa/°C²; Spence et al. 2007). Their small windows are 9e-5, large 3e-5. */
    public static final double HEAT_PA_PER_C2 = 4e-5;

    /** The pressure at which a typical window breaks in a current at {@code tempC} (Pa): {@link #BREAK_PA} − c T², at least 0. */
    public static double breakPa(double tempC) {
        double t = tempC == tempC ? tempC : 0;
        return Math.max(0, BREAK_PA - HEAT_PA_PER_C2 * t * t);
    }

    /** Whether a load (Pa) on a window's face in a current at {@code tempC} breaks it. */
    public static boolean breaks(double loadPa, double tempC) {
        return loadPa > 0 && loadPa >= breakPa(tempC);
    }

    /**
     * Share of a block's volume that is glass: a glass block is solid; a pane is 2 of 16 pixels thick (the game's model).
     * Flag: a block of the game's glass is taken as solid glass.
     */
    public static final double BLOCK_SHARE = 1, PANE_SHARE = 2.0 / 16;
    /** Density of soda-lime window glass (kg/m³). */
    public static final double DENSITY = 2500;
    /** SiO2 of soda-lime glass (wt%): about 72. It decides the palette class of the debris the glass joins. */
    public static final double SILICA_WT = 72;
}
