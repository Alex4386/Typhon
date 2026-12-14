package me.alex4386.typhon.core.physics;

/** What comes out of the vent, as rates averaged over one step. All zero when nothing erupts. */
public final class VentOutput {
    /** All erupted magma (kg/s) = lava + dome + bombs + ash + pdc. */
    public double massRateKgPerS;
    /** Lava that flows away, including fountain clots that land molten (kg/s). */
    public double lavaKgPerS;
    /** Lava too stiff to flow, piling up over the vent (kg/s). */
    public double domeKgPerS;
    /** Clasts thrown out and landing solid near the vent (kg/s), their number, median size and launch speed. */
    public double bombKgPerS, bombsPerS, bombDiameterM, bombSpeedMPerS;
    /** Part of the bombs thrown by bursting gas slugs (kg/s), and the number of bursts. */
    public double burstKgPerS, burstsPerS;
    /**
     * Speed of the gas jet at the vent (m/s; 0 where the magma did not fragment) and launch speed of
     * the clots of a bursting gas slug (m/s). {@link #bombSpeedMPerS} is the two mixed by mass.
     */
    public double jetSpeedMPerS, burstSpeedMPerS;
    /**
     * The fragments' log-normal size distribution: median diameter (m) and sorting σφ (φ = −log2 of
     * the size in mm); and the largest clast the jet carries (m; 0 where nothing fragmented). Without
     * fragmentation the median is the size of the fluid clots that bursts throw.
     */
    public double grainMedianM, grainSigmaPhi, carriedSizeM;
    /** Free gas leaving with the magma (mass fraction) and the temperature it leaves at (K). */
    public double exitGasFraction, exitTemperatureK;
    /**
     * Depth of the fragmentation level below the vent (m; 0 where none), and the gas volume fraction
     * of what leaves: the fragmentation porosity for clasts, the vesicles of lava otherwise.
     */
    public double fragmentationDepthM, porosity;
    /** Water still dissolved in the melt of the clasts or lava that leave (wt%). */
    public double residualWaterWt;
    /** Ash carried up by the buoyant column (kg/s) and how high it rises above the vent (m). */
    public double ashKgPerS, plumeHeightM;
    /** Pyroclastic density currents: column collapse, dome collapse and wet base surges (kg/s). */
    public double pdcKgPerS;
    /** Gas released at the vent (kg/s): the sum of the six species below. */
    public double gasKgPerS;
    /** Water vapour, carbon dioxide, sulfur dioxide and hydrogen sulfide released at the vent (kg/s). */
    public double h2oKgPerS, co2KgPerS, so2KgPerS, h2sKgPerS;
    /** Hydrogen chloride and hydrogen fluoride released at the vent (kg/s): the Cl and F of the magma that left with the gas. */
    public double hclKgPerS, hfKgPerS;
    /** Magma fragmented by external water (kg/s) and the water/magma mass ratio. */
    public double wetKgPerS, waterMagmaRatio;
    /** Height of the fountain or jet (m). */
    public double fountainHeightM;
    /** Viscosity of the magma as it leaves the vent (Pa·s) and its bubble-free density (kg/m³). */
    public double exitViscosityPaS, magmaDensityKgPerM3;
    /** Rise speed in the conduit (m/s), the pressure driving it (Pa) and the volume leaving the chamber (m³/s). */
    public double ascentSpeedMPerS, drivingPressurePa, drainM3PerS;

    public double lavaM3PerS() {
        return magmaDensityKgPerM3 > 0 ? lavaKgPerS / magmaDensityKgPerM3 : 0;
    }

    public double domeM3PerS() {
        return magmaDensityKgPerM3 > 0 ? domeKgPerS / magmaDensityKgPerM3 : 0;
    }

    /** Share of the erupted mass that left as fragments (0 = pure effusion, 1 = pure explosion). */
    public double explosivity() {
        return massRateKgPerS > 0 ? (bombKgPerS + ashKgPerS + pdcKgPerS) / massRateKgPerS : 0;
    }

    /** Multiplies every rate (not the heights, speeds or sizes) by {@code factor}. */
    public VentOutput scaleRates(double factor) {
        massRateKgPerS *= factor;
        lavaKgPerS *= factor;
        domeKgPerS *= factor;
        bombKgPerS *= factor;
        bombsPerS *= factor;
        burstKgPerS *= factor;
        burstsPerS *= factor;
        ashKgPerS *= factor;
        pdcKgPerS *= factor;
        gasKgPerS *= factor;
        h2oKgPerS *= factor;
        co2KgPerS *= factor;
        so2KgPerS *= factor;
        h2sKgPerS *= factor;
        hclKgPerS *= factor;
        hfKgPerS *= factor;
        wetKgPerS *= factor;
        drainM3PerS *= factor;
        return this;
    }

    /** Adds {@code weight} × every rate of {@code o}; heights, speeds and sizes are those of the first part added. */
    public VentOutput add(VentOutput o, double weight) {
        if (massRateKgPerS == 0) {
            bombDiameterM = o.bombDiameterM;
            bombSpeedMPerS = o.bombSpeedMPerS;
            jetSpeedMPerS = o.jetSpeedMPerS;
            burstSpeedMPerS = o.burstSpeedMPerS;
            grainMedianM = o.grainMedianM;
            grainSigmaPhi = o.grainSigmaPhi;
            carriedSizeM = o.carriedSizeM;
            exitGasFraction = o.exitGasFraction;
            exitTemperatureK = o.exitTemperatureK;
            fragmentationDepthM = o.fragmentationDepthM;
            porosity = o.porosity;
            residualWaterWt = o.residualWaterWt;
            plumeHeightM = o.plumeHeightM;
            waterMagmaRatio = o.waterMagmaRatio;
            fountainHeightM = o.fountainHeightM;
            exitViscosityPaS = o.exitViscosityPaS;
            magmaDensityKgPerM3 = o.magmaDensityKgPerM3;
            ascentSpeedMPerS = o.ascentSpeedMPerS;
            drivingPressurePa = o.drivingPressurePa;
        }
        massRateKgPerS += weight * o.massRateKgPerS;
        lavaKgPerS += weight * o.lavaKgPerS;
        domeKgPerS += weight * o.domeKgPerS;
        bombKgPerS += weight * o.bombKgPerS;
        bombsPerS += weight * o.bombsPerS;
        burstKgPerS += weight * o.burstKgPerS;
        burstsPerS += weight * o.burstsPerS;
        ashKgPerS += weight * o.ashKgPerS;
        pdcKgPerS += weight * o.pdcKgPerS;
        gasKgPerS += weight * o.gasKgPerS;
        h2oKgPerS += weight * o.h2oKgPerS;
        co2KgPerS += weight * o.co2KgPerS;
        so2KgPerS += weight * o.so2KgPerS;
        h2sKgPerS += weight * o.h2sKgPerS;
        hclKgPerS += weight * o.hclKgPerS;
        hfKgPerS += weight * o.hfKgPerS;
        wetKgPerS += weight * o.wetKgPerS;
        drainM3PerS += weight * o.drainM3PerS;
        return this;
    }
}
