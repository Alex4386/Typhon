package me.alex4386.typhon.core.physics;

/**
 * The conduit a magma rises through.
 *
 * @param lengthM from the feed to the vent, along the real path (m)
 * @param radiusM (m)
 * @param crustDensityKgPerM3 mean density of the rock the conduit crosses
 * @param config the conduit, clast and vent coefficients
 */
public record ConduitInput(double lengthM, double radiusM, double crustDensityKgPerM3, MagmaSystemConfig config) {
    /** Slowest ascent that still keeps the conduit molten (m/s): Graetz number u r²/(κ L) at its critical value. */
    public double freezingSpeedMPerS() {
        return config.criticalGraetz * config.thermalDiffusivityM2PerS * lengthM / (radiusM * radiusM);
    }
}
