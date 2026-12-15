package me.alex4386.typhon.core.physics;

/**
 * What the dense layer of a pyroclastic density current (products plan P11) and the forecast share: the current's bulk
 * density and its mobility, the energy line.
 */
public final class DenseCurrent {
    private DenseCurrent() {}

    /**
     * Volume share of solids in the dense current: 0.5, as Doyle et al. 2010 (read) take for the basal flow, "consistent
     * with field estimates" (Sparks 1976; Druitt 1998, not read). A closure.
     */
    public static final double SOLIDS_FRACTION = 0.5;
    /**
     * ΔH/L of block-and-ash flows against volume: 0.11 V^−0.14, V in km³ (the global FlowDat regression of Ogburn &amp;
     * Calder 2017, eq. 2, read; R² 0.61, the prediction band drawn in their Fig. 2 but not printed). Flows from a
     * collapsing column are more mobile than block-and-ash flows of the same volume (Hayashi &amp; Self 1992, not read,
     * <b>verify</b>).
     */
    public static final double MOBILITY_COEFF = 0.11, MOBILITY_EXPONENT = -0.14;
    /** Smallest volume the regression is evaluated at (m³; a floor against a vanishing flow, numerical). */
    static final double MIN_VOLUME_M3 = 1e-3;

    /** Bulk density of the dense current (kg/m³): its solids; the gas's mass is left out. */
    public static double bulkDensity(double clastDensity) {
        return SOLIDS_FRACTION * clastDensity;
    }

    /** ΔH/L of a flow of {@code volumeM3} of bulk deposit ({@link #MOBILITY_COEFF}). */
    public static double heightOverLength(double volumeM3) {
        return MOBILITY_COEFF * Math.pow(Math.max(volumeM3, MIN_VOLUME_M3) / 1e9, MOBILITY_EXPONENT);
    }

    /**
     * Runout on the energy line (m): a current that falls from {@code collapseM} above its vent runs until the line
     * down from the collapse's top at slope {@code mu} (ΔH/L) meets the ground. The ground falls away from the vent along
     * the steepest descent as a plane of sine {@code sinSlope} (flag: the slope at the vent, extrapolated), and by at
     * most {@code maxDropM} (the vent's height above the datum: the ground drops no lower than the sea).
     * L = H / (μ − tan α) while that drop stays under the most; else L = (H + H_max) / μ.
     */
    public static double reachM(double collapseM, double mu, double sinSlope, double maxDropM) {
        if (!(mu > 0)) return Double.NaN;
        double h = Math.max(0, collapseM), most = Math.max(0, maxDropM);
        double s = Math.clamp(sinSlope == sinSlope ? sinSlope : 0, 0, 1);
        double tan = s < 1 ? s / Math.sqrt(1 - s * s) : Double.POSITIVE_INFINITY;
        if (mu > tan) {
            double l = h / (mu - tan);
            if (l * tan <= most) return l;
        }
        return (h + most) / mu;
    }
}
