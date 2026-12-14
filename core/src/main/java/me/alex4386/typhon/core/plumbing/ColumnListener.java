package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * Who follows each step of an erupting vent's column: the products' lightning (P2). The plumbing calls
 * it once per step of a vent that erupted in it, after the step's books; never in a sprint.
 */
@FunctionalInterface
public interface ColumnListener {
    /**
     * @param uid the volcano's plumbing
     * @param vent the vent's name; x, topY, z the block over its opening
     * @param out what left the vent, rates averaged over {@code dtS}; {@code out.column} the solved column or null
     * @param umbrellaRadiusM the umbrella as old as its feeding (m; 0 without one)
     * @param settings the volcano's settings
     */
    void step(long uid, String vent, int x, int topY, int z, VentOutput out, double umbrellaRadiusM, double dtS, GeoScale scale,
              SettingsLayer settings);

    ColumnListener NONE = (uid, vent, x, topY, z, out, umbrellaRadiusM, dtS, scale, settings) -> {};
}
