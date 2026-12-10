package me.alex4386.typhon.core.physics;

/**
 * What the vent opens into, and what the ground lets into the conduit.
 *
 * @param waterDepthM standing water above the vent (m), 0 on dry land
 * @param aquiferInflowKgPerS groundwater entering the conduit between the water table and the fragmentation level (kg/s)
 */
public record VentEnvironment(double waterDepthM, double aquiferInflowKgPerS) {
    public static final VentEnvironment DRY = new VentEnvironment(0, 0);

    public VentEnvironment(double waterDepthM) {
        this(waterDepthM, 0);
    }
}
