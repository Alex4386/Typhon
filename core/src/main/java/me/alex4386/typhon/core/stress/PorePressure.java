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

    /**
     * The same, under water standing over the ground (a lake, the sea): the water's weight loads the
     * rock as much as it loads the pores, and the stress field counts the rock from its own surface.
     * So the pore pressure is counted from the ground: what the water above it adds is taken off.
     *
     * @param groundM elevation of the ground at the column (m)
     */
    public static double pressurePa(double elevationM, double tableM, double groundM, double temperatureC) {
        return pressurePa(elevationM, tableM, groundM, temperatureC, 0);
    }

    /**
     * The same with an excess pressure over the hydrostatic one ({@code excessPa}, the thermal pressurisation of
     * {@code water.ThermalPressure}): the liquid is at the hydrostatic pressure plus the excess, and where the ground
     * boils at no less than the saturation pressure of its temperature; liquid pressed above that no longer boils.
     */
    public static double pressurePa(double elevationM, double tableM, double groundM, double temperatureC, double excessPa) {
        if (!(elevationM < tableM)) return 0;
        double p = WATER_DENSITY * GRAVITY * (tableM - elevationM) + excessPa;
        if (temperatureC >= WaterSaturation.boilingPointC(tableM - elevationM, tableM))
            p = Math.max(p, WaterSaturation.saturationPressurePa(temperatureC) - WaterSaturation.atmosphericPressurePa(tableM));
        if (tableM > groundM) p -= WATER_DENSITY * GRAVITY * (tableM - groundM);
        return Math.max(0, p);
    }
}
