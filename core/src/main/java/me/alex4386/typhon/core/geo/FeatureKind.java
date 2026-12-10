package me.alex4386.typhon.core.geo;

/**
 * What the shallow ground of one column of cells is, named from its fields
 * ({@link Geothermal#classify}). Nothing is chosen: the name follows from temperature, water and steam.
 */
public enum FeatureKind {
    /** Nothing to name: the cell is watched because gas lies over it or something of it is still drawn. */
    NONE,
    /** Ground above freezing and above its climate: snow and ice do not last on it. */
    WARM_GROUND,
    /** Sulfur left by scrubbed gas, thick enough to show, with nothing hotter going on. */
    SULFUR_DEPOSIT,
    /** More steam than the soil condenses, over a water table below the ground: a dry vent. No block; steam and sound. */
    FUMAROLE,
    /** Water at the ground, warm (37 °C or more): a pool. Also a pool that boils but is fed faster than it boils off. */
    HOT_SPRING,
    /** Between boiling at the surface and boiling at depth, and fed slower than it boils off: the pool empties and refills. */
    GEYSER_PERIODIC,
    /** Above boiling at depth and fed at least as fast as it boils off: it erupts without pause. */
    GEYSER_CONTINUOUS;

    private static final FeatureKind[] VALUES = values();

    public static FeatureKind of(int ordinal) {
        return VALUES[ordinal];
    }

    /** Whether the kind is drawn as a pool of water. */
    public boolean pool() {
        return this == HOT_SPRING || this == GEYSER_PERIODIC || this == GEYSER_CONTINUOUS;
    }
}
