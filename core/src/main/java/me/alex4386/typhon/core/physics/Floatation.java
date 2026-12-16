package me.alex4386.typhon.core.physics;

/**
 * Pumice that floats on trapped gas and sinks as the gas diffuses out (Fauria, Manga &amp; Wei 2017, read in full). Pure.
 *
 * <ul>
 * <li>Water fills a clast's connected pores within seconds to minutes and traps gas in part of them (their section 4.1).
 * Cold pumice keeps gas in 54–79 % of its pores, pumice quenched from 500 °C in about 23 % (their Table 1).</li>
 * <li>Hot gas contracts as it cools: V_f / V_i = T_f / T_i (their eq. 13). A hot clast keeps the cold share of its pores
 * times T_water / T_clast (kelvin).</li>
 * <li>It floats while (1 − φ) ρ_r + φ (1 − ξ) ρ_l &lt; ρ_l (their eq. 15): ξ the share of the pores holding gas.</li>
 * <li>The trapped gas diffuses out of a sphere of diameter L (their eq. 14, Carslaw &amp; Jaeger, ten terms as their Fig. 7):
 * ξ(t) = (6 ξ_i / π²) Σ (1/n²) exp(−D_eff n² π² t / (L/2)²), D_eff = D (1 − ξ_i)². It sinks when ξ reaches ξ* of eq. 15.</li>
 * </ul>
 */
public final class Floatation {
    private Floatation() {}

    /**
     * Share of a cold clast's pores that hold gas once water has filled the rest: the middle of the 54–79 % Fauria et al.
     * 2017 measured (Table 1 and section 4.2). A measured range: flagged.
     */
    public static final double COLD_GAS_SATURATION = (0.54 + 0.79) / 2;
    /** Diffusion coefficient of air in water at room temperature (m²/s): 1.9e-5 cm²/s (Fauria et al. 2017, section 3.3). */
    public static final double DIFFUSION_M2_PER_S = 1.9e-9;
    /** Terms of eq. 14 summed, as Fauria et al. 2017 sum for their Fig. 7. */
    public static final int TERMS = 10;
    /** Water's density (kg/m³): fresh water, as the rest of the products (flag: sea water is about 1025). */
    public static final double WATER_DENSITY = 1000;
    /** Glass density where a source knows none (kg/m³): the 2.4 g/cm³ of Fauria et al. 2017's Fig. 7 (flag). */
    public static final double GLASS_DENSITY = 2400;
    private static final double KELVIN = 273.15;
    /** eq. 14's sum at t = 0, (6/π²) Σ 1/n² over the ten terms: about 0.94, not 1. */
    private static final double SUM_AT_ZERO = sum(0);

    /** Porosity of a clast of bulk density {@code clastDensity} made of glass of {@code glassDensity}; 0 where it has none. */
    public static double porosity(double clastDensity, double glassDensity) {
        if (!(clastDensity > 0) || !(glassDensity > clastDensity)) return 0;
        return 1 - clastDensity / glassDensity;
    }

    /**
     * Share of the pores holding gas once in water (ξ_i): the cold share, times T_water / T_clast (eq. 13) for a clast hotter
     * than the water.
     */
    public static double initialSaturation(double clastC, double waterC) {
        if (!(clastC > waterC)) return COLD_GAS_SATURATION;
        return COLD_GAS_SATURATION * (waterC + KELVIN) / (clastC + KELVIN);
    }

    /** ξ* of eq. 15: the gas saturation at which a clast is as dense as the water; above 1 where it never floats. */
    public static double neutralSaturation(double porosity, double glassDensity, double waterDensity) {
        if (!(porosity > 0)) return Double.POSITIVE_INFINITY;
        return 1 - (waterDensity - (1 - porosity) * glassDensity) / (porosity * waterDensity);
    }

    /** Whether a clast floats with {@code saturation} of its pores holding gas (eq. 15). */
    public static boolean floats(double porosity, double glassDensity, double saturation, double waterDensity) {
        return saturation > neutralSaturation(porosity, glassDensity, waterDensity);
    }

    /** The gas saturation ξ(t) of eq. 14 after {@code seconds} in water. */
    public static double saturation(double initial, double diameterM, double seconds) {
        if (!(diameterM > 0)) return 0;
        double r = diameterM / 2, dEff = DIFFUSION_M2_PER_S * (1 - initial) * (1 - initial);
        return initial * sum(dEff * Math.PI * Math.PI * Math.max(0, seconds) / (r * r));
    }

    /**
     * Time afloat (s) of a clast of diameter L: when ξ(t) of eq. 14 reaches ξ* of eq. 15. 0 where ξ* is at or above what the
     * ten terms give at t = 0 (it sinks at once); infinite where the clast floats with no gas (it is lighter than water).
     * Grows as L² for fixed porosity and ξ_i (eq. 6).
     */
    public static double floatSeconds(double diameterM, double porosity, double glassDensity, double initial, double waterDensity) {
        double neutral = neutralSaturation(porosity, glassDensity, waterDensity);
        if (!(neutral > 0)) return Double.POSITIVE_INFINITY;
        if (!(initial > 0) || !(diameterM > 0)) return 0;
        double tau = tau(neutral / initial);
        if (!(tau > 0)) return 0;
        double r = diameterM / 2, dEff = DIFFUSION_M2_PER_S * (1 - initial) * (1 - initial);
        return tau * r * r / (dEff * Math.PI * Math.PI);
    }

    /**
     * Share of a size class one φ wide that has sunk at {@code seconds}, its middle size afloat {@code middleS}: its sizes
     * spread evenly in φ (flag), each sinking at middleS × (L / L_middle)², so none before middleS / 2 and all by 2 middleS.
     */
    public static double sunkShare(double seconds, double middleS) {
        if (!(middleS > 0)) return 1;
        if (middleS == Double.POSITIVE_INFINITY || !(seconds > 0)) return 0;
        return Math.clamp(0.5 + 0.5 * Math.log(seconds / middleS) / Math.log(2), 0, 1);
    }

    /** (6/π²) Σ_{n ≤ 10} e^(−n² τ) / n². */
    static double sum(double tau) {
        double s = 0;
        for (int n = 1; n <= TERMS; n++) s += Math.exp(-n * n * tau) / (n * n);
        return 6 / (Math.PI * Math.PI) * s;
    }

    /** The τ at which {@link #sum} falls to {@code ratio}; 0 where it starts at or below it. Newton's steps kept inside a bracket. */
    static double tau(double ratio) {
        if (!(ratio < SUM_AT_ZERO)) return 0;
        if (!(ratio > 0)) return Double.POSITIVE_INFINITY;
        // every term falls at least as e^(−τ): sum(τ) ≤ e^(−τ) sum(0), which bounds the root above
        double lo = 0, hi = Math.max(1e-12, Math.log(SUM_AT_ZERO / ratio));
        while (sum(hi) > ratio) hi *= 2;
        double t = 0.5 * (lo + hi);
        for (int i = 0; i < 100; i++) {
            double f = sum(t) - ratio;
            if (f > 0) lo = t;
            else hi = t;
            double d = 0;
            for (int n = 1; n <= TERMS; n++) d -= Math.exp(-n * n * t);
            d *= 6 / (Math.PI * Math.PI);
            double next = d < 0 ? t - f / d : Double.NaN;
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            if (Math.abs(next - t) <= 1e-13 * Math.max(1, t)) return next;
            t = next;
        }
        return t;
    }
}
