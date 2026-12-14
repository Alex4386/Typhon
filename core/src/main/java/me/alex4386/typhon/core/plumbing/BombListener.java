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

    BombListener NONE = (uid, conduit, out, dtS, scale, settings) -> {};
}
