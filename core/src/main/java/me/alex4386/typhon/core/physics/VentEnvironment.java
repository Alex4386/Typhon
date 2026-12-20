package me.alex4386.typhon.core.physics;

import java.util.Arrays;

/**
 * What the vent opens into, and what the ground lets into the conduit.
 *
 * @param waterDepthM standing water above the vent (m), 0 on dry land
 * @param aquiferInflowKgPerS groundwater entering the conduit at its present pressure (kg/s). Where {@code aquifer} is given,
 *        a conduit solve takes its inflow from that at the pressure it solves, and this is for comparing surroundings only
 * @param air the air over the vent the eruption column rises through
 * @param pondDepthM lava standing over a pipe's vent (m), which its jet goes through ({@link FountainPond}); 0 for none
 * @param slotPondDepthM the lava standing over each slot of a fissure (m), in the slots' order; null for a pipe or none
 * @param aquiferDepthM depth below the vent where the groundwater meets the magma at the conduit's present pressure (m): the
 *        mean depth by what flows in ({@link Aquifer#inflow}); NaN where it is not known: the middle of the conduit
 * @param rimHeadM the standing water's head over what it must run over to reach the vent (m): its surface over the spill
 *        level of the depression the vent lies in (products P15b), the weir's head; NaN: the depth over the vent
 * @param aquifer the saturated ground the conduit crosses, from which the inflow at the conduit's own pressure is worked out
 *        ({@link Aquifer}); null: the inflow is {@code aquiferInflowKgPerS} whatever the pressure
 * @param hole what stands in the conduit over its magma's level: water up to the table, debris fallen back
 *        ({@link ConduitHole}); null: nothing, an open, dry hole at the vent's pressure
 * @param drainbackKgPerS degassed lava falling back into a pipe's opening (kg/s), which mixes into the top of its column
 *        (Greenland, Okamura &amp; Stokes 1988); 0 for none
 * @param slotDrainbackKgPerS the same for each slot of a fissure, in the slots' order; null for a pipe or none
 * @param pondDensityKgPerM3 the bulk density of the lava standing over the vent (kg/m³), vesicles in: its weight on the conduit's
 *        exit ({@link #pondLoadPa}); NaN where not known: the magma's own, as Huppert et al. 1982 eq. 5.7 have it
 * @param iceThicknessM the snow and ice over the vent (m; products P26d); 0 for none. While the vault under it holds water,
 *        {@code waterDepthM} is the ice's weight as a depth of water (ρ_i H / ρ_w) and {@code rimHeadM} the vault's water
 * @param vaultWaterKg the meltwater in the vault under the ice over the vent (kg), which the conduit draws on; 0 for none
 */
public record VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM,
                              double aquiferDepthM, double rimHeadM, Aquifer aquifer, ConduitHole hole, double drainbackKgPerS,
                              double[] slotDrainbackKgPerS, double pondDensityKgPerM3, double iceThicknessM, double vaultWaterKg) {
    /** A dry vent at the datum under standard calm air. */
    public static final VentEnvironment DRY = new VentEnvironment(0, 0, Column.Air.STANDARD);

    public VentEnvironment {
        if (air == null) air = Column.Air.STANDARD;
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM,
                           double aquiferDepthM, double rimHeadM, Aquifer aquifer, ConduitHole hole) {
        this(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, hole, 0, null, Double.NaN, 0, 0);
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM,
                           double aquiferDepthM, double rimHeadM, Aquifer aquifer) {
        this(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, null);
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM,
                           double aquiferDepthM, double rimHeadM) {
        this(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, null);
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM,
                           double aquiferDepthM) {
        this(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, Double.NaN);
    }

    public VentEnvironment(double waterDepthM, double aquiferInflowKgPerS, Column.Air air, double pondDepthM, double[] slotPondDepthM) {
        this(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, Double.NaN);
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

    /** These surroundings with another aquifer inflow, whatever the conduit's pressure: the ground's samples are dropped. */
    public VentEnvironment withAquifer(double aquiferInflowKgPerS) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, null, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with the ground the conduit crosses, and the inflow and its depth at the conduit's present pressure. */
    public VentEnvironment withAquifer(Aquifer aquifer, double inflowKgPerS, double depthM) {
        return new VentEnvironment(waterDepthM, inflowKgPerS, air, pondDepthM, slotPondDepthM, depthM, rimHeadM, aquifer, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with the groundwater meeting the magma {@code depthM} below the vent. */
    public VentEnvironment withAquiferDepth(double depthM) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, depthM, rimHeadM, aquifer, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with what stands in the conduit over its magma's level ({@link #hole}). */
    public VentEnvironment withHole(ConduitHole hole) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with the standing water's head over the rim it runs over ({@link #rimHeadM}). */
    public VentEnvironment withRimHead(double headM) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, headM, aquifer, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /**
     * These surroundings under {@code iceM} of snow and ice whose vault holds {@code vaultKg} of meltwater (products P26d): the
     * water stands at the ice's overburden as a depth of water {@code depthM}, and runs into the vent under the vault's
     * {@code headM}.
     */
    public VentEnvironment withIce(double iceM, double vaultKg, double depthM, double headM) {
        return new VentEnvironment(depthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, headM, aquifer, hole,
                drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceM, vaultKg);
    }

    /** The head the standing water runs into the vent under (m): over the rim where one is known, else the depth over the vent. */
    public double weirHeadM() {
        return rimHeadM == rimHeadM ? Math.min(rimHeadM, waterDepthM) : waterDepthM;
    }

    /** These surroundings with lava standing over the vent: a pipe's, and each slot's of a fissure (or null). */
    public VentEnvironment withPond(double pondDepthM, double[] slotPondDepthM) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, hole, drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with degassed lava falling back into the opening: a pipe's, and each slot's of a fissure (or null). */
    public VentEnvironment withDrainback(double drainbackKgPerS, double[] slotDrainbackKgPerS) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, hole,
                drainbackKgPerS, slotDrainbackKgPerS, pondDensityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /** These surroundings with the bulk density of the lava standing over the vent ({@link #pondDensityKgPerM3}). */
    public VentEnvironment withPondDensity(double densityKgPerM3) {
        return new VentEnvironment(waterDepthM, aquiferInflowKgPerS, air, pondDepthM, slotPondDepthM, aquiferDepthM, rimHeadM, aquifer, hole,
                drainbackKgPerS, slotDrainbackKgPerS, densityKgPerM3, iceThicknessM, vaultWaterKg);
    }

    /**
     * The weight of the lava standing {@code depthM} deep over an opening, on the conduit's exit (Pa): ρ g h, ρ the standing lava's
     * ({@link #pondDensityKgPerM3}) or, where not known, {@code magmaDensityKgPerM3}. Huppert et al. 1982 sec. 5d (read in full): the
     * driving pressure falls as ρ g (h_f − h), so the extrusion rate falls linearly with the dome's height and stops at h_f.
     */
    public double pondLoadPa(double depthM, double magmaDensityKgPerM3) {
        if (!(depthM > 0)) return 0;
        return (pondDensityKgPerM3 > 0 ? pondDensityKgPerM3 : magmaDensityKgPerM3) * Magma.GRAVITY * depthM;
    }

    /** The degassed lava falling back into slot {@code i} of {@code n} (kg/s): its own where one is given a slot, else the pipe's. */
    public double drainbackKgPerS(int i, int n) {
        return slotDrainbackKgPerS != null && slotDrainbackKgPerS.length == n ? slotDrainbackKgPerS[i] : drainbackKgPerS;
    }

    /** The lava standing over slot {@code i} of {@code n} (m): its own where one is given a slot, else the pipe's. */
    public double pondDepthM(int i, int n) {
        return slotPondDepthM != null && slotPondDepthM.length == n ? slotPondDepthM[i] : pondDepthM;
    }

    /** Whether water can reach the magma: over the vent, or from the ground at some pressure of the conduit. */
    public boolean wet() {
        return waterDepthM > 0 || aquiferInflowKgPerS > 0 || aquifer != null && aquifer.size() > 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VentEnvironment e && Double.compare(waterDepthM, e.waterDepthM) == 0
                && Double.compare(aquiferInflowKgPerS, e.aquiferInflowKgPerS) == 0 && air.equals(e.air)
                && Double.compare(pondDepthM, e.pondDepthM) == 0 && Arrays.equals(slotPondDepthM, e.slotPondDepthM)
                && Double.compare(aquiferDepthM, e.aquiferDepthM) == 0 && Double.compare(rimHeadM, e.rimHeadM) == 0
                && java.util.Objects.equals(aquifer, e.aquifer) && java.util.Objects.equals(hole, e.hole)
                && Double.compare(drainbackKgPerS, e.drainbackKgPerS) == 0 && Arrays.equals(slotDrainbackKgPerS, e.slotDrainbackKgPerS)
                && Double.compare(pondDensityKgPerM3, e.pondDensityKgPerM3) == 0
                && Double.compare(iceThicknessM, e.iceThicknessM) == 0 && Double.compare(vaultWaterKg, e.vaultWaterKg) == 0;
    }

    @Override
    public int hashCode() {
        return ((Double.hashCode(waterDepthM) * 31 + Double.hashCode(aquiferInflowKgPerS)) * 31 + air.hashCode()) * 31
                + Double.hashCode(pondDepthM) * 17 + Arrays.hashCode(slotPondDepthM) + Double.hashCode(aquiferDepthM) * 13
                + (rimHeadM == rimHeadM ? Double.hashCode(rimHeadM) * 7 : 0) + java.util.Objects.hashCode(aquifer) * 3 + java.util.Objects.hashCode(hole)
                + Double.hashCode(drainbackKgPerS) * 11 + Arrays.hashCode(slotDrainbackKgPerS) * 5
                + (pondDensityKgPerM3 == pondDensityKgPerM3 ? Double.hashCode(pondDensityKgPerM3) * 19 : 0)
                + Double.hashCode(iceThicknessM) * 23 + Double.hashCode(vaultWaterKg) * 29;
    }

    @Override
    public String toString() {
        return "VentEnvironment[water " + waterDepthM + " m, aquifer " + aquiferInflowKgPerS + " kg/s, pond " + pondDepthM + " m"
                + (slotPondDepthM != null ? " " + Arrays.toString(slotPondDepthM) : "")
                + (pondDensityKgPerM3 == pondDensityKgPerM3 ? " at " + pondDensityKgPerM3 + " kg/m³" : "")
                + (aquiferDepthM == aquiferDepthM ? ", aquifer at " + aquiferDepthM + " m" : "")
                + (rimHeadM == rimHeadM ? ", over the rim " + rimHeadM + " m" : "") + (aquifer != null ? ", " + aquifer : "") + (hole != null ? ", " + hole : "")
                + (drainbackKgPerS > 0 ? ", drainback " + drainbackKgPerS + " kg/s" : "")
                + (slotDrainbackKgPerS != null ? ", drainback " + Arrays.toString(slotDrainbackKgPerS) + " kg/s" : "")
                + (iceThicknessM > 0 ? ", under " + iceThicknessM + " m of ice, vault " + vaultWaterKg + " kg" : "") + "]";
    }
}
