package me.alex4386.plugin.typhon.physics;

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
    /** Ash carried up by the buoyant column (kg/s) and how high it rises above the vent (m). */
    public double ashKgPerS, plumeHeightM;
    /** Pyroclastic density currents: column collapse, dome collapse and wet base surges (kg/s). */
    public double pdcKgPerS;
    /** Water vapour released at the vent (kg/s). */
    public double gasKgPerS;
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
    VentOutput scaleRates(double factor) {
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
        wetKgPerS *= factor;
        drainM3PerS *= factor;
        return this;
    }
}
