package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * What the conduit integrator ({@code MagmaSystem}) needs from whatever feeds a vent: a reservoir,
 * the deep melt source, or a guided eruption's solved feed. A {@link ConduitState} is the feed the integrator
 * sees: it adds the conduit's own length, radius and openness to the body it draws on.
 */
public interface MagmaFeed {
    /** Eruptible magma at the conduit inlet. */
    Magma magma();

    /** Pressure above lithostatic at the inlet (Pa). */
    double overpressurePa();

    void overpressurePa(double pa);

    /** V β including the exsolved gas (m³/Pa): volume that has to leave for the pressure to fall by 1 Pa. */
    double capacityM3PerPa();

    /** What refills the feed while its conduit flows (m³/s). */
    double inflowM3PerS();

    double conduitLengthM();

    double conduitRadiusM();

    /** The slots of the fissure the conduit opens as, along its strike; null for a pipe. */
    default me.alex4386.typhon.core.physics.Fissure fissure() {
        return null;
    }

    double meanCrustDensityKgPerM3();

    /** Whether a conduit reaches the surface. */
    boolean open();

    /** Removes erupted volume (dense rock, m³) from the feed and books it with the gas of {@code out}. */
    void withdraw(double m3, VentOutput out);

    /** The overpressure at which the feed's wall ruptures (Pa): what the Voight unrest term measures the distance to. */
    default double ruptureLimitPa() {
        return Double.POSITIVE_INFINITY;
    }

    /**
     * How long the conduit has held magma (s, on the flow clock its transit is on), pipe or fissure: its magma cools only
     * over the time it has met the walls ({@link me.alex4386.typhon.core.physics.ConduitInput#freezingSpeedMPerS(double)}).
     * Infinite for a feed with no conduit of its own: its freezing is the steady one.
     */
    default double ageS() {
        return Double.POSITIVE_INFINITY;
    }

    /** A user holds the conduit open: the freezing end criterion is not applied to it. */
    default boolean heldOpen() {
        return false;
    }

    /**
     * The overpressure a plug in the conduit breaks at (Pa): a quiet conduit starts to flow again only
     * above it. NaN for an open conduit, which flows as soon as the pressure drives any flow.
     */
    default double plugPa() {
        return Double.NaN;
    }

    /**
     * NaN for a feed whose pressure decides the flux. A number for a manual eruption's held flux (m³/s
     * of dense rock): its body is held at the pressure that gives it and refilled from below, so the
     * conduit erupts exactly that for as long as it is open, and the physical end criteria are not applied.
     */
    default double imposedFluxM3PerS() {
        return Double.NaN;
    }
}
