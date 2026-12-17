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
 * <li>It floats for τ = L² / (D θ²) (their eq. 6, no prefactor, as their Fig. 6 draws it against the measured times):
 * L the clast's size, θ = 1 − ξ_i its water saturation once filled. Their eq. 14 model gives about 1/200 of that and
 * misses their own Table 2 (owner decision of 2026-12-17: eq. 6).</li>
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
    /** Water's density (kg/m³): fresh water, as the rest of the products (flag: sea water is about 1025). */
    public static final double WATER_DENSITY = 1000;
    /** Glass density where a source knows none (kg/m³): the 2.4 g/cm³ of Fauria et al. 2017's Fig. 7 (flag). */
    public static final double GLASS_DENSITY = 2400;
    private static final double KELVIN = 273.15;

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

    /**
     * Time afloat (s) of a clast of diameter L: τ = L² / (D θ²) of eq. 6, θ = 1 − ξ_i. 0 where it does not float at ξ_i
     * (eq. 15: it sinks at once); infinite where it floats with no gas (it is lighter than water) or holds no water.
     *
     * <p>Eq. 6 has no porosity in it: a clast that floats at all floats as long as any other of its size and ξ_i. Their
     * Fig. 7 (eq. 14) has more porous clasts sink sooner; that is not kept (flag).
     */
    public static double floatSeconds(double diameterM, double porosity, double glassDensity, double initial, double waterDensity) {
        double neutral = neutralSaturation(porosity, glassDensity, waterDensity);
        if (!(neutral > 0)) return Double.POSITIVE_INFINITY;
        if (!(initial > neutral) || !(diameterM > 0)) return 0;
        double theta = 1 - initial;
        if (!(theta > 0)) return Double.POSITIVE_INFINITY;
        return diameterM * diameterM / (DIFFUSION_M2_PER_S * theta * theta);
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
}
