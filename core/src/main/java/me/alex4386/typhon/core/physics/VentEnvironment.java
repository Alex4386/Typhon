package me.alex4386.typhon.core.physics;

/**
 * What the vent opens into, and what the ground lets into the conduit.
 *
 * @param waterDepthM standing water above the vent (m), 0 on dry land
 * @param aquiferInflowKgPerS groundwater entering the conduit between the water table and the fragmentation level (kg/s)
 * @param air the air over the vent the eruption column rises through
 */
public record VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air) {
    /** A dry vent at the datum under standard calm air. */
    public static final VentEnvironment DRY = new VentEnvironment(0, 0, Column.Air.STANDARD);

    public VentEnvironment {
        if (air == null) air = Column.Air.STANDARD;
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS) {
        this(waterDepthM, aquiferInflowKgPerS, Column.Air.STANDARD);
    }

    public VentEnvironment(double waterDepthM) {
        this(waterDepthM, 0);
    }

    /** Dry, under this air. */
    public static VentEnvironment dry(Column.Air air) {
        return new VentEnvironment(0, 0, air);
    }

    /** Whether water reaches the magma: over the vent or from the ground. */
    public boolean wet() {
        return waterDepthM > 0 || aquiferInflowKgPerS > 0;
    }
}
