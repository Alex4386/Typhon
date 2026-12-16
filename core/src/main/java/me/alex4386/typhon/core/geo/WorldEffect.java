package me.alex4386.typhon.core.geo;

/**
 * Something a host shows or plays at a place without changing a block there: particles, a sound.
 * {@link Geothermal} makes them for what is near a player, the products' lightning wherever a plume is charged, the density
 * currents' display where a dense layer moves near a player; a host draws them its own way, on a
 * thread that owns the place.
 */
public enum WorldEffect {
    /** A puff of a fumarole. Intensity: the steam leaving the ground (kg/m²/s). */
    FUMAROLE,
    /** Steam off hot wet ground or a boiling pool. Intensity: the steam flux (kg/m²/s). */
    STEAM,
    /** Rock warm enough to notice near a player underground: shimmer and a low rumble. Intensity: its temperature (°C). */
    WARM_ROCK,
    /** As {@link #WARM_ROCK}, above the boiling point: exposed faces hiss. Intensity: the temperature (°C). */
    HISS,
    /** Magma within reach of a player, through rock: rumble and dust from the ceiling. Intensity: 0 at the edge of the range to 1 beside it. */
    RUMBLE,
    /**
     * The ground of a column of cells took another {@code effects.copperDose} of acid gas: the host
     * weathers the copper standing there by one stage. x and z: the lowest corner of the cell;
     * y: its ground; intensity: the side of the cell in blocks.
     */
    COPPER,
    /**
     * Vent discharges: 10–100 m sparks in the mouth of an exploding vent (Thomas et al. 2010). x, y, z:
     * the vent's top; intensity: the number of discharges since the last tick. Visual only.
     */
    VENT_SPARKS,
    /**
     * A lightning flash inside an eruption column or its umbrella, or near-vent lightning: a bolt that
     * changes nothing (a packet bolt) and its thunder. x, y, z: where in the plume; intensity: the
     * flashes it stands for (more than 1 where a tick's flashes were merged).
     */
    FLASH,
    /**
     * A cloud-to-ground strike under the charged plume: a real strike that sets fires and hits lightning
     * rods (when {@code effects.lightningStrikes} is on). x, z: the column; y: the vent's top (the host
     * strikes the highest block there, or a rod or mob by its own rules); intensity: the strikes it stands for.
     */
    STRIKE,
    /**
     * Smoke where the dense layer of a pyroclastic density current moves (products plan P13d). x and z: the lowest
     * corner of the cell; y: its floor; intensity: the side of the cell in blocks. Visual only.
     */
    PDC_SMOKE,
    /**
     * Discoloured water over a submarine fountain (products plan P15d): the ash its density currents carry, seen from above.
     * x and z: the vent; y: the highest water block there; intensity: the radius of the patch in blocks (the fountain's
     * run-out). Visual only; the mod does not draw it.
     */
    DISCOLOURED_WATER;

    /** Where a host takes the effects from ({@link Geothermal#drainEffects}). */
    public interface Sink {
        void effect(WorldEffect kind, int x, int y, int z, float intensity);
    }
}
