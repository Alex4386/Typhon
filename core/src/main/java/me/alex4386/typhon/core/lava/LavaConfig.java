package me.alex4386.typhon.core.lava;

/**
 * Every tunable of a lava field, in SI units. Each is a material property (with where the number comes
 * from), or marked numerical (bounds work or resolution, no physical meaning) or presentation.
 */
public class LavaConfig {
    // --- material ---
    /** Bulk density of flowing lava (kg/m³): dense basaltic melt ~2700, vesicular flows 2000-2600. */
    public double densityKgPerM3 = 2600;
    /** Heat capacity of silicate melt (J/kg/K), 1100-1500. */
    public double specificHeatJPerKgK = 1150;
    /** Latent heat of crystallisation (J/kg), 3.5-4.2e5 for basalt; released between liquidus and solidus. */
    public double latentHeatJPerKg = 4e5;
    /** Emissivity of a lava surface, 0.9-0.99. */
    public double emissivity = 0.95;
    /** Convective heat transfer from the surface to air (W/m²/K); order of magnitude for wind over a flow. */
    public double convectionWPerM2K = 50;
    /** Heat transfer from lava into boiling water (W/m²/K); poorly constrained, order of magnitude. */
    public double waterHeatTransferWPerM2K = 3000;
    /** Conductivity of the vesicular crust (W/m/K): gives a pond crust of ~0.3-0.4 m after a day (Hon et al. 1994). */
    public double crustConductivityWPerMK = 1;
    /**
     * Tensile strength of a cooling-jointed crust (Pa): intact basalt ~1e7, taken an order weaker as rock
     * masses are. A crust thinner than (driving stress × cell length / this) is carried and stirred back
     * by the flow; a thicker one stands as a roof. 0 = no crust ever stands over moving lava.
     */
    public double crustTensileStrengthPa = 1e6;
    /**
     * Width of a tube inside one cell (m), the span of its roof where no neighbour across it has a roof over
     * headspace too. Flagged: low-slope Hawaiian tubes are commonly 3-5 m wide, rarely 10 m (Kauahikaua et al.
     * 2003, USGS PP1676 ch. 6). Never more than the cell.
     */
    public double tubeWidthM = 4;
    /**
     * Conductivity of the molten lava (W/m/K): 0.9 for basalt at 1450 K, the fit of Keszthelyi 1994 (thesis
     * appendix A.1.1) to the data of Touloukian et al. 1989.
     */
    public double meltConductivityWPerMK = 0.9;
    /**
     * Nusselt number of the heat that melt flowing under a crust that stands gives the crust's underside, on the
     * hydraulic diameter of a wide duct, twice the melt's depth. Flagged: the laminar, fully developed value for a
     * wide duct with one wall at a uniform temperature and the other insulated (Shah & London 1978, not read:
     * verify), until Kerr 2001 is read. Lava in a tube runs laminar (Reynolds number tens) and its thermal entry
     * length is far longer than a tube, so this is the low side. 0 = the stream gives the crust no heat.
     */
    public double streamNusselt = 4.86;
    /**
     * How fast melt running with a free surface in a tube with headspace cuts its floor (m/s). 10 cm/day, observed in
     * Kilauea's tubes (Kauahikaua et al. 1998, read only as cited by Kauahikaua et al. 2003, USGS PP1676 ch. 6).
     * Flagged: a calibration, to be replaced by Kerr 2001's thermal erosion from the stream's heat. 0 = no tube cuts.
     */
    public double tubeDowncutMPerS = 0.1 / 86400;
    /** Conductivity (W/m/K) and volumetric heat capacity (J/m³/K) of the ground under the flow. */
    public double groundConductivityWPerMK = 2, groundHeatCapacityJPerM3K = 2.4e6;
    /** Water temperature (°C). The air and ground temperature is the world's ({@code LavaWorld.ambientC}). */
    public double waterC = 15;
    /**
     * Water depth over which quench fragmentation dies out (m), as exp(-depth/this): shallower lava
     * shatters to hyaloclastite, deeper lava stays coherent (pillows).
     */
    public double quenchFragmentationDepthM = 60;
    /** Frozen lava within this of the ambient temperature (K) counts as cold: its warmth is forgotten. */
    public double coldRockK = 5;

    // --- numerical ---
    /** Fastest flow the grid resolves (m/s): the internal time step is one cell length at this speed. */
    public double courantSpeedMPerS = 10;
    /** Largest share of a head difference moved to one neighbour per internal step (below 0.5 for stability). */
    public double relaxation = 0.25;
    /** Films thinner than this (m) count as frozen. A yield-strength stop happens well above it. */
    public double minFilmM = 1e-3;
    /** Most cell updates and most block changes in one {@link LavaField#step}. */
    public int maxCellUpdatesPerStep = 20000, maxBlocksPerStep = 500;
    /**
     * Most physical time (s) a field may owe from earlier steps because {@link #maxCellUpdatesPerStep}
     * did not pay for it. What exceeds it is given up: a field too large for its time scale then runs
     * in slow motion (flowing and cooling alike), instead of owing ever more and running on long after
     * its eruption. Erupted volume is never given up; it waits at the vent.
     */
    public double maxLagS = 600;
    /**
     * Whether cells that move nothing and are not fed leave the list swept every internal step and are
     * only cooled in turns. False keeps every cell in the sweep: the reference the sleeping field is tested against.
     */
    public boolean sleep = true;

    // --- presentation ---
    /** Lava thinner than this share of a block is not shown as a block (vanilla's lowest fluid level is 1/8). */
    public double displayThresholdBlocks = 0.125;
    /** Crust thickness (m) at which a surface shows no glow any more: shown as MOLTEN_CRUST, crust share 1. */
    public double opaqueCrustM = 0.04;
}
