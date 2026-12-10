package me.alex4386.typhon.core.geo;

/**
 * Something a host shows or plays at a place without changing a block there: particles, a sound.
 * {@link Geothermal} makes them for what is near a player; a host draws them its own way, on a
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
    COPPER;

    /** Where a host takes the effects from ({@link Geothermal#drainEffects}). */
    public interface Sink {
        void effect(WorldEffect kind, int x, int y, int z, float intensity);
    }
}
