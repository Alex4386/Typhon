package me.alex4386.typhon.core.water;

import me.alex4386.typhon.core.heat.Hydrothermal;

/**
 * The near-surface state of a column of cells, below what a 10 to 40 m cell resolves: what features,
 * effects and the inspect tool read. Filled by {@code Groundwater.shallow}; the two closures it is
 * made with are here as pure functions.
 */
public final class Shallow {
    /** Temperature of the shallow ground (°C); NaN where nothing has warmed the column. */
    public double shallowC;
    /** Liquid saturation of the shallow ground, 0 to 1. */
    public double saturation;
    /** Steam leaving the ground (kg/m²/s). */
    public double steamFluxKgPerM2S;

    /**
     * Liquid saturation at a depth {@code reservoirDepthM} below the ground whose water table is
     * {@code tableDepthM} down: a ramp across one such depth either side of the table, ½ at the table
     * itself (the capillary fringe as hephaestus has it).
     */
    public static double saturation(double reservoirDepthM, double tableDepthM) {
        return Math.clamp(0.5 + (reservoirDepthM - tableDepthM) / (2 * reservoirDepthM), 0, 1);
    }

    /**
     * Temperature of the shallow ground from the steady balance of what reaches it and what the
     * surface gives off: conduction from the middle of the top cell and the latent heat of the steam
     * that condenses there or passes through it, against the transfer to air or standing water.
     *
     * @param cellC temperature of the top rock cell (°C)
     * @param cellWPerM2K conductance from the middle of that cell to the surface (W/m²/K)
     * @param surfaceWPerM2K transfer from the surface to air or water (W/m²/K)
     * @param airC what is over the surface (°C)
     * @param condensingKgPerM2S steam condensing in the top cell or leaving through the surface
     * @param boilingC boiling point at the surface (°C): condensing steam heats no further
     */
    public static double temperatureC(double cellC, double cellWPerM2K, double surfaceWPerM2K, double airC, double condensingKgPerM2S,
                                      double boilingC) {
        double t = (cellWPerM2K * cellC + surfaceWPerM2K * airC + Hydrothermal.LATENT_J_PER_KG * condensingKgPerM2S)
                / (cellWPerM2K + surfaceWPerM2K);
        return condensingKgPerM2S > 0 ? Math.min(t, Math.max(cellC, boilingC)) : t;
    }
}
