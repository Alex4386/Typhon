package me.alex4386.typhon.core.physics;

/**
 * The conduit a magma rises through.
 *
 * @param lengthM from the feed to the vent, along the real path (m)
 * @param radiusM (m): a pipe's radius; for a fissure the pipe of the same laminar conductance, to which its slots are
 *                scaled ({@link Fissure#widthsAt})
 * @param crustDensityKgPerM3 mean density of the rock the conduit crosses
 * @param config the conduit, clast and vent coefficients
 * @param fissure the slots of a fissure along its strike, or null for a pipe. The conduit solves each slot as a slot
 *                ({@link Conduit#flow})
 */
public record ConduitInput(double lengthM, double radiusM, double crustDensityKgPerM3, ConduitConfig config, Fissure fissure) {
    /** A pipe: no fissure. */
    public ConduitInput(double lengthM, double radiusM, double crustDensityKgPerM3, ConduitConfig config) {
        this(lengthM, radiusM, crustDensityKgPerM3, config, null);
    }

    /** Whether it opens as a fissure of slots. */
    public boolean slotted() {
        return fissure != null && fissure.size() > 0;
    }

    /** Active length of a fissure along its strike (m), the sum of its slots; 0 for a pipe. */
    public double fissureLengthM() {
        return slotted() ? fissure.lengthM() : 0;
    }

    /** The conduit's opening at the vent (m²): a pipe's π r², a fissure's slots' Σ l w at that radius. */
    public double openingAreaM2() {
        if (!slotted()) return Math.PI * radiusM * radiusM;
        double[] w = fissure.widthsAt(radiusM), l = fissure.lengthsM();
        double sum = 0;
        for (int i = 0; i < w.length; i++) sum += l[i] * w[i];
        return sum;
    }

    /**
     * Slowest ascent that still keeps the conduit molten (m/s): Graetz number u a²/(κ L) at its critical value, a the
     * distance heat crosses. A pipe's radius; a fissure's widest slot's half width (Wilson &amp; Head 1981 eqs. 21–24
     * take the same form for both), the slot that freezes last; its rise speed is {@link VentOutput#ascentSpeedMPerS}.
     */
    public double freezingSpeedMPerS() {
        double a = freezingHalfWidthM();
        return config.criticalGraetz * config.thermalDiffusivityM2PerS * lengthM / (a * a);
    }

    /**
     * As {@link #freezingSpeedMPerS()}, for magma that has met the walls for at most {@code ageS}: the Graetz number on
     * the time of contact, a² / (κ min(L / u, age)). Until the age reaches a² / (κ Gz_c) no rise speed freezes it (0),
     * after that the steady speed does. A conduit, pipe or fissure, fills with magma as hot as it came, so it freezes
     * only once that magma has had the time to cool. Until then a waning flow ends at its free surface
     * ({@link VentSurface#freezingFluxM3PerS}).
     */
    public double freezingSpeedMPerS(double ageS) {
        double a = freezingHalfWidthM();
        if (config.criticalGraetz * config.thermalDiffusivityM2PerS * ageS < a * a) return 0;
        return config.criticalGraetz * config.thermalDiffusivityM2PerS * lengthM / (a * a);
    }

    /**
     * The age from which {@link #freezingSpeedMPerS(double)} is the steady speed (s): a² / (κ Gz_c), the time the magma in
     * the conduit needs to cool before any rise speed below the steady one freezes it.
     */
    public double freezingAgeS() {
        double a = freezingHalfWidthM();
        return a * a / (config.criticalGraetz * config.thermalDiffusivityM2PerS);
    }

    /** The distance heat crosses to freeze the conduit (m): a pipe's radius, a fissure's widest slot's half width. */
    private double freezingHalfWidthM() {
        double a = radiusM;
        if (slotted()) {
            a = 0;
            for (double w : fissure.widthsAt(radiusM)) a = Math.max(a, w / 2);
        }
        return a;
    }
}
