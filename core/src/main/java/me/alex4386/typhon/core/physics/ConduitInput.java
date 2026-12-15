package me.alex4386.typhon.core.physics;

/**
 * The conduit a magma rises through.
 *
 * @param lengthM from the feed to the vent, along the real path (m)
 * @param radiusM (m)
 * @param crustDensityKgPerM3 mean density of the rock the conduit crosses
 * @param config the conduit, clast and vent coefficients
 * @param fissureLengthM active length of a fissure along its strike (m), the sum of its segments; 0 for a pipe. The
 *                       flow is solved for the pipe of {@code radiusM} either way; the length only shapes the
 *                       fountain's cloud ({@link FountainShield})
 */
public record ConduitInput(double lengthM, double radiusM, double crustDensityKgPerM3, ConduitConfig config, double fissureLengthM) {
    /** A pipe: no fissure length. */
    public ConduitInput(double lengthM, double radiusM, double crustDensityKgPerM3, ConduitConfig config) {
        this(lengthM, radiusM, crustDensityKgPerM3, config, 0);
    }

    /** Slowest ascent that still keeps the conduit molten (m/s): Graetz number u r²/(κ L) at its critical value. */
    public double freezingSpeedMPerS() {
        return config.criticalGraetz * config.thermalDiffusivityM2PerS * lengthM / (radiusM * radiusM);
    }
}
