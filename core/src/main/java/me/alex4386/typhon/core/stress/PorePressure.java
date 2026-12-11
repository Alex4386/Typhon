package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.WaterSaturation;

/**
 * Pressure of the water in the pores of the rock, above the atmosphere (Pa): what Terzaghi's
 * effective stress takes off the normal stress on a plane.
 */
public final class PorePressure {
    private PorePressure() {}

    static final double WATER_DENSITY = 1000, GRAVITY = 9.81;

    /** The pore pressure at a point; the stress field asks it for each sample. */
    @FunctionalInterface
    public interface Source {
        Source DRY = (x, elevationM, z) -> 0;

        /** @param x block coordinates; {@code elevationM} in m over the datum */
        double pressurePa(double x, double elevationM, double z);
    }

    /**
     * Hydrostatic below the water table, and where the ground boils there (rock at or above the boiling
     * point of that depth) the saturation pressure of its temperature, which is what the liquid is at
     * in a boiling column. 0 above the table: the steam there is taken as open to the air. Water of
     * 1000 kg/m³, as {@link WaterSaturation#boilingPointC}. Above the critical point the liquid–vapour
     * line ends; the critical pressure is kept there (a limit, flagged).
     *
     * @param tableM elevation of the water table (m); NaN: no water
     */
    public static double pressurePa(double elevationM, double tableM, double temperatureC) {
        if (!(elevationM < tableM)) return 0;
        double hydrostatic = WATER_DENSITY * GRAVITY * (tableM - elevationM);
        if (!(temperatureC >= WaterSaturation.boilingPointC(tableM - elevationM, tableM))) return hydrostatic;
        return Math.max(hydrostatic, WaterSaturation.saturationPressurePa(temperatureC) - WaterSaturation.atmosphericPressurePa(tableM));
    }
}
