package me.alex4386.typhon.core.physics;

/**
 * What stands in a conduit over its magma's level ({@link ConduitPressure#levelM}): the load that confines the magma's top and
 * the water that meets it there. Depths are below the vent (m); negative is over it.
 *
 * <ul>
 * <li>Flooding: under the water table the hole fills with water from the ground up to the table. That water stands on the
 * magma, ρw g (z − t) at a depth z under a table t below the vent.</li>
 * <li>Diatreme fill: debris that fell back into the crater, and the brecciated column the explosions left under it, fills the
 * hole from {@code debrisTopM} down to {@code debrisBottomM}. Its weight stands on the magma: (1 − n) ρs g a metre over the
 * table, (1 − n) ρs g + n ρw g under it, the pores full of water (Valentine et al. 2017: the fill is itself an aquifer, kept
 * saturated by the ground around it).</li>
 * </ul>
 * The water in the hole, and in the fill's pores, is at the table's head: {@link #porePa}. What the magma's top carries is the
 * whole load over it: {@link #loadPa} (flag: the total weight, not the fill's own strength or the walls' friction).
 *
 * <p>That is the hole at rest. Where flow runs through it ({@code drawn}: an eruption under way, a conduit held open), magma
 * rising into its water is broken up there and the mix carries the water up as fast as the ground lets it in: the wet-fill
 * state ({@code Conduit}, products wet-fill).
 *
 * @param tableDepthM the water table's depth under the vent (m); 0 or less: the hole floods from the vent; NaN: no water
 *        stands in the hole (dry ground)
 * @param debrisTopM the top of the debris over the vent's column (m): the ground there, negative where it stands over the vent
 * @param debrisBottomM the bottom of the debris (m): the deepest the explosions brecciated; at or over {@code debrisTopM}: none
 * @param debrisDensityKgPerM3 the debris's dry bulk density, (1 − n) ρs
 * @param debrisPorosity the debris's porosity n
 * @param waterDensityKgPerM3 the water's density
 * @param drawn whether flow runs through the hole: its water is carried up with what the magma meets there, not at rest
 */
public record ConduitHole(double tableDepthM, double debrisTopM, double debrisBottomM, double debrisDensityKgPerM3, double debrisPorosity,
                          double waterDensityKgPerM3, boolean drawn) {
    /** A hole at rest. */
    public ConduitHole(double tableDepthM, double debrisTopM, double debrisBottomM, double debrisDensityKgPerM3, double debrisPorosity,
                       double waterDensityKgPerM3) {
        this(tableDepthM, debrisTopM, debrisBottomM, debrisDensityKgPerM3, debrisPorosity, waterDensityKgPerM3, false);
    }

    /** Water only, from {@code tableDepthM} down: no debris; at rest. */
    public static ConduitHole flooded(double tableDepthM, double waterDensityKgPerM3) {
        return new ConduitHole(tableDepthM, 0, 0, 0, 0, waterDensityKgPerM3);
    }

    /** This hole with flow running through it, or at rest. */
    public ConduitHole withDrawn(boolean drawn) {
        return new ConduitHole(tableDepthM, debrisTopM, debrisBottomM, debrisDensityKgPerM3, debrisPorosity, waterDensityKgPerM3, drawn);
    }

    /** Whether water stands in the hole. */
    public boolean wet() {
        return tableDepthM == tableDepthM;
    }

    /** Whether debris fills part of the hole. */
    public boolean filled() {
        return debrisBottomM > debrisTopM && debrisDensityKgPerM3 > 0;
    }

    /**
     * The depth the water stands from (m): the table's, not over the vent; +∞ where none stands. Under it the hole is flooded or
     * its fill saturated: magma whose top stands there meets the water ({@link Conduit}'s wet-fill state).
     */
    public double waterFromM() {
        return wet() ? Math.max(0, tableDepthM) : Double.POSITIVE_INFINITY;
    }

    /** The weight per area of what stands in the hole from its top down to {@code depthM} (Pa): the debris and the water. */
    public double loadPa(double depthM) {
        double g = Magma.GRAVITY, w = waterFromM(), top = filled() ? Math.min(0, debrisTopM) : 0;
        if (!(depthM > top)) return 0;
        double load = 0;
        if (filled()) {
            double a = debrisTopM, b = Math.min(debrisBottomM, depthM);
            if (b > a) {
                // the debris: dry over the water, saturated under it
                double dryTo = Math.clamp(w, a, b);
                load += debrisDensityKgPerM3 * g * (dryTo - a);
                load += (debrisDensityKgPerM3 + debrisPorosity * waterDensityKgPerM3) * g * (b - dryTo);
            }
        }
        // the water standing in the open hole, where no debris is
        double from = Math.max(0, w);
        if (depthM > from && from < Double.POSITIVE_INFINITY) {
            double open = depthM - from;
            if (filled()) open -= Math.max(0, Math.min(depthM, debrisBottomM) - Math.max(from, debrisTopM));
            load += waterDensityKgPerM3 * g * Math.max(0, open);
        }
        return load;
    }

    /** The water's pressure in the hole at {@code depthM} over the vent's (Pa): at the table's head, nothing over it. */
    public double porePa(double depthM) {
        double w = waterFromM();
        return depthM > w ? waterDensityKgPerM3 * Magma.GRAVITY * (depthM - w) : 0;
    }
}
