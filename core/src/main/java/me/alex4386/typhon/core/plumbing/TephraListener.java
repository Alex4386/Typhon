package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * Who takes the tephra of each step of an erupting vent's column: the products' tephra phases (P6). The
 * plumbing calls it once per step of a vent that erupted in it, after the bombs; never in a sprint.
 */
@FunctionalInterface
public interface TephraListener {
    /**
     * @param uid the volcano's plumbing
     * @param conduit the vent's conduit: its block, magma, air and umbrella age
     * @param out what left the vent, rates averaged over {@code dtS}; {@code out.column} the solved column or null
     * @param umbrellaRadiusM the umbrella as old as its feeding (m; 0 without one)
     * @param settings the volcano's settings
     */
    void step(long uid, ConduitState conduit, VentOutput out, double umbrellaRadiusM, double dtS, GeoScale scale, SettingsLayer settings);

    TephraListener NONE = (uid, conduit, out, umbrellaRadiusM, dtS, scale, settings) -> {};
}
