package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * Who takes the ballistic clasts of each step of an erupting vent: the products' bomb field (P3). The
 * plumbing calls it once per step of a vent that erupted in it, after the column's listener; never in a sprint.
 */
@FunctionalInterface
public interface BombListener {
    /**
     * @param uid the volcano's plumbing
     * @param conduit the vent's conduit: its block, radius, magma, segments and air
     * @param out what left the vent, rates averaged over {@code dtS}
     * @param settings the volcano's settings
     */
    void step(long uid, ConduitState conduit, VentOutput out, double dtS, GeoScale scale, SettingsLayer settings);

    /**
     * Molten clots of a vent falling back into its opening, by column, as of its last step (kg/s): the degassed lava that drains
     * back into the column (Greenland, Okamura &amp; Stokes 1988). Null where none falls back, or nobody knows.
     */
    default PlumbingWorld.StandingLava drainback(long uid, String vent) {
        return null;
    }

    BombListener NONE = (uid, conduit, out, dtS, scale, settings) -> {};
}
