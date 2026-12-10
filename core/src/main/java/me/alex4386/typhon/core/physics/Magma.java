package me.alex4386.typhon.core.physics;

/**
 * A magma: what it is made of and how hot it is. Everything else (viscosity, density, how it
 * erupts) follows from these four numbers.
 *
 * @param silicaWt SiO2 of the melt (wt%)
 * @param temperatureC temperature (°C)
 * @param waterWt H2O of the melt, dissolved plus bubbles (wt%)
 * @param crystalFraction suspended crystals (volume fraction, 0..1)
 */
public record Magma(double silicaWt, double temperatureC, double waterWt, double crystalFraction) {
    public static final double GRAVITY = 9.81; // m/s²
    public static final double WATER_GAS_CONSTANT = 461.5; // J/kg/K
    /** Crystal fraction at which the magma locks up (Einstein–Roscoe maximum packing). */
    public static final double MAX_PACKING = 0.6;
    private static final double SILICA_BASALT = 48, SILICA_RHYOLITE = 75; // wt%

    /** 0 for basalt, 1 for rhyolite. */
    public static double felsic(double silicaWt) {
        return Math.clamp((silicaWt - SILICA_BASALT) / (SILICA_RHYOLITE - SILICA_BASALT), 0, 1);
    }

    /** H2O the melt can hold at a pressure (wt%): 0.411 √P[MPa] (Wilson & Head 1981). */
    public static double waterSolubilityWt(double pressurePa) {
        return 0.411 * Math.sqrt(Math.max(0, pressurePa) / 1e6);
    }

    /**
     * Crystal-free melt viscosity (Pa·s) holding {@code dissolvedWaterWt}. VFT form
     * log10 η = A + B/(T − C) with the Giordano et al. (2008) high-temperature limit A = −4.55;
     * B and C are interpolated between basalt and rhyolite and lowered by water (simplified fit).
     */
    public double meltViscosity(double dissolvedWaterWt) {
        double s = felsic(silicaWt);
        double lnWater = Math.log1p(Math.max(0, dissolvedWaterWt));
        double b = (5718 + (12020 - 5718) * s) * (1 - 0.12 * lnWater);
        double c = (600 + (300 - 600) * s) - 42 * lnWater;
        double denominator = temperatureC + 273.15 - c;
        double log10 = denominator <= 1 ? 14 : Math.clamp(-4.55 + b / denominator, -1, 14);
        return Math.pow(10, log10);
    }

    /** Bulk viscosity (Pa·s) with crystals: η_melt (1 − φ/φm)^−2.5 (Einstein–Roscoe). */
    public double viscosity(double dissolvedWaterWt) {
        double ratio = Math.clamp(crystalFraction, 0, 1) / MAX_PACKING;
        if (ratio >= 0.999) return 1e14;
        return Math.min(1e14, meltViscosity(dissolvedWaterWt) * Math.pow(1 - ratio, -2.5));
    }

    /**
     * Bubble-free density (kg/m³). Linear fit to typical values (basaltic melt ~2750, rhyolitic
     * ~2300, about −35 per wt% H2O, crystals ~300 denser); not a partial-molar-volume model.
     */
    public double density() {
        double melt = 2750 - 450 * felsic(silicaWt) - 35 * Math.max(0, waterWt);
        return melt + 300 * Math.clamp(crystalFraction, 0, 1);
    }

    public double temperatureK() {
        return temperatureC + 273.15;
    }
}
