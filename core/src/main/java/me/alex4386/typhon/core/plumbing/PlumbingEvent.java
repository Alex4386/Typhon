package me.alex4386.typhon.core.plumbing;

/** What a host has to know of that happened in a volcano's plumbing; drained with {@link Plumbing#drainEvents}. */
public sealed interface PlumbingEvent {
    /** A dike reached the surface away from the main vent: a vent record of that name was added to the volcano. */
    record FlankBreakout(int x, int y, int z, double strikeRad, int lengthBlocks, String ventName) implements PlumbingEvent {}

    /**
     * A fissure froze down to its last segment: the vent is a crater at that segment from now on
     * (a flank vent's record moved and changed its shape; the main vent stays where it is).
     */
    record FissureFocused(String vent, int x, int y, int z) implements PlumbingEvent {}

    /** A flank vent's conduit froze and no reservoir lies under it: its record was removed from the volcano. Its lava field stays until its lava has set. */
    record VentRetired(String vent) implements PlumbingEvent {}

    record EruptionStarted(String vent) implements PlumbingEvent {}

    record EruptionEnded(String vent) implements PlumbingEvent {}

    /**
     * The block inside a caldera's ring fault dropped in one event (Segall &amp; Anderson 2021): its ring
     * (axis at block x, z; radius and height in m; the share of the ring linked, 1 for a closed one), the
     * drop since the last event (m, the block's mean), the pressure the drop gave back to the body (Pa),
     * the volume it pressed into the body (m³), and how long it slipped faster than 0.1 m/s (s).
     */
    record CalderaSlip(int reservoirId, int x, int z, double radiusM, double heightM, double arcShare, double slipM, double pressurePa,
                       double volumeM3, double durationS) implements PlumbingEvent {}

    record Quake(SeismicEvent event) implements PlumbingEvent {}

    /**
     * A sealed cap over boiling water was thrown out: a steam-blast crater, written by core.
     *
     * @param y the block of the ground at the focus column
     * @param focusDepthM depth of the focus below the ground (m)
     * @param craterRadiusM radius of the crater at the ground (m)
     * @param rimM thickness of the debris apron from one to two crater radii (m)
     * @param overpressurePa the fluid's pressure over hydrostatic at the focus
     */
    record HydrothermalExplosion(int x, int y, int z, double focusDepthM, double craterRadiusM, double rimM, double overpressurePa)
            implements PlumbingEvent {}

    /**
     * Water met an erupting conduit's magma and exploded there (products plan P14b): one discrete
     * explosion, once its band of the conduit had taken one explosion's work. They come by the dozen
     * while a wet vent erupts.
     *
     * @param x the vent's column
     * @param y the block of the explosion
     * @param depthM its depth below the crater's floor (m)
     * @param energyJ its energy
     * @param radiusM the radius of the vent's crater after it (m); 0 where it is contained
     * @param contained whether it stayed underground: breccia, no crater, no ejecta
     */
    record PhreatomagmaticExplosion(int x, int y, int z, double depthM, double energyJ, double radiusM, boolean contained)
            implements PlumbingEvent {}

    /**
     * A dome plug failed and was thrown out with the gas-charged magma under it (products plan P17b): one Vulcanian
     * explosion ({@link Vulcanian}).
     *
     * @param x the vent's column
     * @param y the vent's block
     * @param depthM the plug's base below the vent (m)
     * @param energyJ its energy
     * @param massKg what it threw out, solids and gas
     * @param pressurePa the pressure under the plug when it failed (Pa, over the air's)
     * @param durationS how long it lasted (s)
     * @param emptiedM how deep it emptied the conduit (m below the vent)
     */
    record VulcanianExplosion(String vent, int x, int y, int z, double depthM, double energyJ, double massKg, double pressurePa,
                              double durationS, double emptiedM) implements PlumbingEvent {}

    /**
     * A sector of the lava dome over a vent slid off its basal plane (products plan P17c; Voight &amp; Elsworth 2000): its
     * factor of safety fell to 1 under its weight, the gas in it and the plug's shaking. What broke off its hot core runs
     * as a dense density current; its cooled carapace piles up as talus at its toe.
     *
     * @param x the toe of the sector's plane, where the block left the dome
     * @param y the block of the ground at the toe
     * @param volumeM3 lava the block took off the dome
     * @param hotKg of it, the hot core handed to the density currents (kg)
     * @param talusM3 of it, the carapace booked as talus
     * @param factorOfSafety the block's factor of safety when it failed (at most 1)
     * @param planeDeg the inclination of its basal plane (°)
     * @param gasPa the gas pressure in the conduit's cavity under the dome then (Pa)
     * @param shakeG the pseudo-static shaking taken at the toe (in g), 0 for none
     */
    record DomeCollapse(String vent, int x, int y, int z, double volumeM3, double hotKg, double talusM3, double factorOfSafety, double planeDeg,
                        double gasPa, double shakeG) implements PlumbingEvent {}

    /**
     * A release phase of a vent's collapse began to flow as a dense pyroclastic density current (products P11): once per
     * phase whose flow covered ground.
     *
     * @param massKg solids the phase released
     * @param runoutM farthest the flow covered at least 10 cm deep, from the vent
     * @param dropM ground drop from the vent to that cell
     * @param areaM2 ground its dense layer covered at least 10 cm deep
     * @param surgeAreaM2 what its surge covered at least 10 cm deep, over water too
     * @param loftedKg solids the surge lofted where it turned lighter than the air
     */
    record PdcStarted(String vent, int x, int y, int z, double massKg, double runoutM, double dropM, double areaM2, double surgeAreaM2,
                      double loftedKg) implements PlumbingEvent {}

    /**
     * A density current's dense layer entered water fast enough that its steam beat the flow's weight: a littoral blast
     * (products P12d; Dufek et al. 2007). Once per release phase and cluster of water cells where the steam rate passed the
     * critical rate. Its base surge and landforms are not modelled yet.
     *
     * @param x the first cell to pass, its middle block
     * @param y the block of the water's surface there
     * @param steamKgPerS the cluster's steam, its cells' peak rates summed
     * @param criticalKgPerM2S the critical steam rate per area at the first cell when it passed
     * @param flowThicknessM the dense layer's thickness that rate was taken for
     * @param areaM2 the cluster's area
     */
    record LittoralBlast(String vent, int x, int y, int z, double steamKgPerS, double criticalKgPerM2S, double flowThicknessM, double areaM2)
            implements PlumbingEvent {}

    /** A sprint ended:it ran its years, or stopped because a dike reached the surface. */
    record SprintEnded(double yearsDone, boolean atEruption) implements PlumbingEvent {}
}
