package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * The coefficients of the conduit, the clasts and the unrest readout of one volcano, in SI units,
 * as the volcano's settings ({@code conduit.*}, {@code clast.*}, {@code unrest.*}) say now. This is
 * a snapshot the plumbing refreshes at every step ({@link #read}), so that the conduit solver reads
 * plain fields in its inner loop; the settings are the only place the values are kept. A config made
 * with {@code new} holds the built-in defaults (tests, and code that runs before any settings exist).
 */
public final class ConduitConfig implements Cloneable {
    /** Standard atmosphere at the datum (Pa) and the density of air there (kg/m³): constants, not settings. */
    public static final double ATMOSPHERIC_PA = 101325, AIR_DENSITY_KG_PER_M3 = 1.2;
    /** Density of the water over a vent (kg/m³). */
    public static final double WATER_DENSITY_KG_PER_M3 = 1000;

    // --- conduit ---
    /** Darcy friction factor of turbulent flow (Wilson & Head 1981). */
    public double frictionFactor = 0.02;
    /** Gas volume fraction at which the magma foam breaks up. */
    public double fragmentationPorosity = 0.75;
    /** Permeability of the bubble network gas escapes through (m²) (Klug & Cashman 1996: 1e-14..1e-11). */
    public double permeabilityM2 = 1e-11;
    public double gasViscosityPaS = 3e-5;
    /** Bubble size that rises through the melt on its own (m). */
    public double bubbleDiameterM = 0.03;
    /** Melt viscosity above which bubbles no longer merge into slugs (Pa·s). */
    public double coalescenceViscosityPaS = 1e3;
    /** Slug length in conduit radii, and magma mass a bursting slug throws out per mass of gas. */
    public double slugLengthRadii = 4, slugEjectaMassRatio = 50;
    public double thermalDiffusivityM2PerS = 1e-6;
    /** Graetz number u r²/(κ L) below which the rising magma freezes in the conduit. */
    public double criticalGraetz = 10;

    // --- vent ---
    public double atmosphericPressurePa = ATMOSPHERIC_PA, airDensityKgPerM3 = AIR_DENSITY_KG_PER_M3;
    /** Stress at which melt breaks like glass instead of flowing (Pa) (Papale 1999). */
    public double brittleStressPa = 1e8;
    /** Median clast of brittle ash before gas correction, and of fluid spatter (m). */
    public double ashMedianM = 5e-4, fluidClastMedianM = 0.05;
    /** Spread of the log-normal clast sizes (phi units), and the size above which clasts are bombs (m). */
    public double clastSigmaPhi = 2, bombSizeM = 0.064;
    public double clastDensityKgPerM3 = 1500, clastDragCoefficient = 1, clastHeatCapacityJPerKgK = 1200;
    /** Heat loss of a flying clast (W/m²/K), and the mass rate at which a fountain shields its interior (kg/s). */
    public double clastHeatTransferWPerM2K = 700, fountainOpacityRateKgPerS = 1e5;

    // --- eruption column (Column) ---
    /** Radial entrainment coefficient α of the plume (Morton, Taylor & Turner 1956; Bursik 2001 about 0.1). */
    public double columnEntrainment = 0.1;
    /** Cross-wind entrainment coefficient β (Bursik 2001: about 0.5; calibration, 0.3 to 1 in the literature). */
    public double columnWindEntrainment = 0.5;
    /** Shape factor λ of the umbrella intrusion, R = (3λNq/2π)^{1/3} t^{2/3} (Suzuki & Koyaguchi 2009; Costa et al. 2013, verify). */
    public double umbrellaShape = 0.2;
    /** Lava viscosity at which it piles up as a dome instead of flowing away (Pa·s). */
    public double domeViscosityPaS = 1e9;

    // --- external water ---
    public double waterDensityKgPerM3 = WATER_DENSITY_KG_PER_M3;
    /** Share of the weir inflow 2πr·d·√(g d) that actually mixes with the magma. */
    public double waterAccessCoefficient = 0.1;
    /** Water/magma mass ratio of peak explosivity (Sheridan & Wohletz 1983). */
    public double optimalWaterRatio = 0.3;
    /** Water depth over which hydrostatic pressure suppresses steam explosions (m). */
    public double waterSuppressionDepthM = 60;

    // --- unrest ---
    /** Share of the conduit flow's mechanical power radiated as tremor. */
    public double seismicEfficiency = 1e-3;

    public static final double YEAR_S = 365.25 * 86400;

    /** Takes every coefficient from the settings as they resolve on {@code layer} now. */
    /** A copy with the same values: for a computation on another thread while this one is read again. */
    public ConduitConfig copy() {
        try {
            return (ConduitConfig) super.clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    public ConduitConfig read(SettingsLayer layer) {
        frictionFactor = layer.get(Settings.CONDUIT_FRICTION);
        fragmentationPorosity = layer.get(Settings.CONDUIT_FRAGMENTATION_POROSITY);
        permeabilityM2 = layer.get(Settings.CONDUIT_PERMEABILITY);
        gasViscosityPaS = layer.get(Settings.CONDUIT_GAS_VISCOSITY);
        bubbleDiameterM = layer.get(Settings.CONDUIT_BUBBLE_DIAMETER);
        coalescenceViscosityPaS = layer.get(Settings.CONDUIT_COALESCENCE_VISCOSITY);
        slugLengthRadii = layer.get(Settings.CONDUIT_SLUG_LENGTH);
        slugEjectaMassRatio = layer.get(Settings.CONDUIT_SLUG_EJECTA_RATIO);
        thermalDiffusivityM2PerS = layer.get(Settings.CONDUIT_THERMAL_DIFFUSIVITY);
        criticalGraetz = layer.get(Settings.CONDUIT_CRITICAL_GRAETZ);
        brittleStressPa = layer.get(Settings.CONDUIT_BRITTLE_STRESS);
        domeViscosityPaS = layer.get(Settings.CONDUIT_DOME_VISCOSITY);
        columnEntrainment = layer.get(Settings.COLUMN_ENTRAINMENT);
        columnWindEntrainment = layer.get(Settings.COLUMN_WIND_ENTRAINMENT);
        umbrellaShape = layer.get(Settings.COLUMN_UMBRELLA_SHAPE);
        fountainOpacityRateKgPerS = layer.get(Settings.CONDUIT_FOUNTAIN_OPACITY_RATE);
        waterAccessCoefficient = layer.get(Settings.CONDUIT_WATER_ACCESS);
        optimalWaterRatio = layer.get(Settings.CONDUIT_OPTIMAL_WATER_RATIO);
        waterSuppressionDepthM = layer.get(Settings.CONDUIT_WATER_SUPPRESSION_DEPTH);
        ashMedianM = layer.get(Settings.CLAST_ASH_MEDIAN);
        fluidClastMedianM = layer.get(Settings.CLAST_FLUID_MEDIAN);
        clastSigmaPhi = layer.get(Settings.CLAST_SIGMA_PHI);
        bombSizeM = layer.get(Settings.CLAST_BOMB_SIZE);
        clastDensityKgPerM3 = layer.get(Settings.CLAST_DENSITY);
        clastDragCoefficient = layer.get(Settings.CLAST_DRAG);
        clastHeatCapacityJPerKgK = layer.get(Settings.CLAST_HEAT_CAPACITY);
        clastHeatTransferWPerM2K = layer.get(Settings.CLAST_HEAT_TRANSFER);
        seismicEfficiency = layer.get(Settings.UNREST_SEISMIC_EFFICIENCY);
        return this;
    }
}
