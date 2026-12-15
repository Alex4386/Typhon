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
     * @return HF (kg) the step's ash took from the plume's gas over {@code dtS}: it is no longer gas
     */
    double step(long uid, ConduitState conduit, VentOutput out, double umbrellaRadiusM, double dtS, GeoScale scale, SettingsLayer settings);

    /**
     * The release of a column as the phases weigh it, per kg of its ash (products plan P8: the record of an eruption
     * that ran inside a sprint keeps it, to be released later); null where there is nothing to release.
     *
     * @param x the vent's block, for the air's humidity there
     */
    default double[] summary(int x, int z, double silicaWt, VentOutput out, double umbrellaRadiusM, SettingsLayer settings) {
        return null;
    }

    TephraListener NONE = (uid, conduit, out, umbrellaRadiusM, dtS, scale, settings) -> 0;
}
