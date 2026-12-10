package me.alex4386.plugin.typhon.physics;

/**
 * Every tunable of one volcano's magma system, in SI units. Defaults describe a basaltic volcano
 * fed from a 5 km deep chamber; none of them is a style.
 */
public class MagmaSystemConfig {
    // --- supply (tunable magma inputs) ---
    /** Magma entering the chamber from depth (m³/s). */
    public double supplyRateM3PerS = 0.05;
    /** What that magma is. Its crystal fraction is recomputed from temperature. */
    public Magma supply = new Magma(50, 1200, 0.5, 0);

    // --- chamber ---
    public double chamberVolumeM3 = 1e9;
    /** Chamber top below the vent (m); also the conduit length. */
    public double chamberDepthM = 5000;
    /** Bubble-free magma + wall-rock compressibility (1/Pa). */
    public double compressibilityPerPa = 2e-10;
    /** Overpressure at which the chamber wall fails and a conduit opens (Pa) (Blake 1981). */
    public double wallStrengthPa = 2e7;
    /** Relative spread of the wall strength between cycles (rock heterogeneity and healing), 0 = none. */
    public double wallStrengthVariation = 0.1;
    /** Underpressure at which the drained chamber's roof founders and a caldera collapses (Pa). Uncalibrated. */
    public double roofStrengthPa = 2e7;
    public double crustDensityKgPerM3 = 2700;
    /** Wall-rock temperature the chamber cools towards (°C). */
    public double hostTemperatureC = 400;
    /** Conductive cooling time of the chamber (s). */
    public double coolingTimeS = 1e4 * YEAR_S;
    /** Time crystals take to settle out of the eruptible magma (s). */
    public double crystalSettlingTimeS = 1e3 * YEAR_S;
    /** Time exsolved gas takes to leak from the chamber to the surface (s). */
    public double degassingTimeS = 10 * YEAR_S;
    /** Liquidus of basalt (48 wt% SiO2) and rhyolite (75 wt%), interpolated in between (°C). */
    public double liquidusBasaltC = 1250, liquidusRhyoliteC = 950;
    /** How far each wt% of H2O in the melt lowers the liquidus (°C per wt%). */
    public double liquidusWaterDepressionCPerWt = 30;
    /** Temperature interval from liquidus to solidus (°C). */
    public double crystallisationIntervalC = 250;
    /** How much poorer in SiO2 the crystallising minerals are than the melt (wt%). */
    public double crystalSilicaDeficitWt = 6;

    // --- conduit ---
    public double conduitRadiusM = 2;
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
    public double atmosphericPressurePa = 101325, airDensityKgPerM3 = 1.2;
    /** Stress at which melt breaks like glass instead of flowing (Pa) (Papale 1999). */
    public double brittleStressPa = 1e8;
    /** Median clast of brittle ash before gas correction, and of fluid spatter (m). */
    public double ashMedianM = 5e-4, fluidClastMedianM = 0.05;
    /** Spread of the log-normal clast sizes (phi units), and the size above which clasts are bombs (m). */
    public double clastSigmaPhi = 2, bombSizeM = 0.064;
    /** Clasts finer than this stay in a pyroclastic flow (m). */
    public double pdcFinesSizeM = 1e-3;
    public double clastDensityKgPerM3 = 1500, clastDragCoefficient = 1, clastHeatCapacityJPerKgK = 1200;
    /** Heat loss of a flying clast (W/m²/K), and the mass rate at which a fountain shields its interior (kg/s). */
    public double clastHeatTransferWPerM2K = 700, fountainOpacityRateKgPerS = 1e5;
    /** Source Richardson number g r Δρ/(ρ_air u²) at which half the column collapses (lumped stand-in for Woods 1988). */
    public double collapseRichardson = 0.03;
    /** Lava viscosity at which it piles up as a dome instead of flowing away (Pa·s). */
    public double domeViscosityPaS = 1e9;

    // --- external water ---
    public double waterDensityKgPerM3 = 1000;
    /** Share of the weir inflow 2πr·d·√(g d) that actually mixes with the magma. */
    public double waterAccessCoefficient = 0.1;
    /** Water/magma mass ratio of peak explosivity (Sheridan & Wohletz 1983). */
    public double optimalWaterRatio = 0.3;
    /** Water depth over which hydrostatic pressure suppresses steam explosions (m). */
    public double waterSuppressionDepthM = 60;

    // --- unrest ---
    public double shearModulusPa = 1e10, poissonRatio = 0.25;
    /** Volcano-tectonic quakes per day with no overpressure. */
    public double backgroundQuakesPerDay = 1;
    /** Share of the conduit flow's mechanical power radiated as tremor. */
    public double seismicEfficiency = 1e-3;

    public static final double YEAR_S = 365.25 * 86400;

    /**
     * A volcano fed by this magma: it arrives at its liquidus, through a conduit as wide as that magma needs.
     * shortcut: the radius is interpolated between the two tested cases (basalt 2 m, rhyolite 25 m);
     * derive it from the dike's thermal survival (Bruce & Huppert 1989) once that is modelled.
     */
    public static MagmaSystemConfig forMagma(double silicaWt, double waterWt, double supplyRateM3PerS) {
        MagmaSystemConfig c = new MagmaSystemConfig();
        c.supplyRateM3PerS = supplyRateM3PerS;
        c.supply = new Magma(silicaWt, c.liquidusC(silicaWt, waterWt), waterWt, 0);
        c.conduitRadiusM = 2 * Math.pow(25.0 / 2, Magma.felsic(silicaWt));
        return c;
    }

    /** Slowest ascent that still keeps the conduit molten (m/s). */
    public double freezingSpeedMPerS() {
        return criticalGraetz * thermalDiffusivityM2PerS * chamberDepthM / (conduitRadiusM * conduitRadiusM);
    }

    public double liquidusC(double silicaWt, double waterWt) {
        return liquidusBasaltC + (liquidusRhyoliteC - liquidusBasaltC) * Magma.felsic(silicaWt)
                - liquidusWaterDepressionCPerWt * waterWt;
    }

    /** Crystal fraction a melt of this composition holds at this temperature, up to lock-up. */
    public double equilibriumCrystals(Magma m) {
        return Math.clamp((liquidusC(m.silicaWt(), m.waterWt()) - m.temperatureC()) / crystallisationIntervalC,
                0, Magma.MAX_PACKING);
    }
}
