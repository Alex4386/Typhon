package me.alex4386.typhon.core.physics;

import java.util.Arrays;

/**
 * What the vent opens into, and what the ground lets into the conduit.
 *
 * @param waterDepthM standing water above the vent (m), 0 on dry land
 * @param aquiferInflowKgPerS groundwater entering the conduit between the water table and the fragmentation level (kg/s)
 * @param air the air over the vent the eruption column rises through
 * @param pondDepthM lava standing over a pipe's vent (m), which its jet goes through ({@link FountainPond}); 0 for none
 * @param slotPondDepthM the lava standing over each slot of a fissure (m), in the slots' order; null for a pipe or none
 */
public record VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM) {
    /** A dry vent at the datum under standard calm air. */
    public static final VentEnvironment DRY = new VentEnvironment(0, 0, Column.Air.STANDARD);

    public VentEnvironment {
        if (air == null) air = Column.Air.STANDARD;
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air) {
        this(waterDepthM, aquiferInflowKgPerS, air, 0, null);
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

    /** These surroundings with another aquifer inflow. */
    public VentEnvironment withAquifer(double aquiferInflowKgPerS) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM);
    }

    /** These surroundings with lava standing over the vent: a pipe's, and each slot's of a fissure (or null). */
    public VentEnvironment withPond(double pondDepthM, double[] slotPondDepthM) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM);
    }

    /** The lava standing over slot {@code i} of {@code n} (m): its own where one is given a slot, else the pipe's. */
    public double pondDepthM(int i, int n) {
        return slotPondDepthM != null && slotPondDepthM.length == n ? slotPondDepthM[i] : pondDepthM;
    }

    /** Whether water reaches the magma: over the vent or from the ground. */
    public boolean wet() {
        return waterDepthM > 0 || aquiferInflowKgPerS > 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VentEnvironment e && Double.compare(waterDepthM, e.waterDepthM) == 0
                && Double.compare(aquiferInflowKgPerS, e.aquiferInflowKgPerS) == 0 && air.equals(e.air)
                && Double.compare(pondDepthM, e.pondDepthM) == 0 && Arrays.equals(slotPondDepthM, e.slotPondDepthM);
    }

    @Override
    public int hashCode() {
        return ((Double.hashCode(waterDepthM) * 31 + Double.hashCode(aquiferInflowKgPerS)) * 31 + air.hashCode()) * 31
                + Double.hashCode(pondDepthM) * 17 + Arrays.hashCode(slotPondDepthM);
    }

    @Override
    public String toString() {
        return "VentEnvironment[water " + waterDepthM + " m, aquifer " + aquiferInflowKgPerS + " kg/s, pond " + pondDepthM + " m"
                + (slotPondDepthM != null ? " " + Arrays.toString(slotPondDepthM) : "") + "]";
    }
}
