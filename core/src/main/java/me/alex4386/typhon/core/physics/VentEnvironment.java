package me.alex4386.typhon.core.physics;

/**
 * What the vent opens into.
 *
 * @param waterDepthM standing water above the vent (m), 0 on dry land
 */
public record VentEnvironment(double waterDepthM) {
    public static final VentEnvironment DRY = new VentEnvironment(0);
}
