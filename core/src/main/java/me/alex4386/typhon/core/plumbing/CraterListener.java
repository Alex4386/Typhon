package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.products.ExplosionCrater;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;

/**
 * Who digs a vent's crater when a phreatomagmatic explosion widens it, and throws out what it held
 * (products plan P14b): the geothermal engine's digger and the bomb field. The plumbing calls it once
 * per explosion that grew the crater; never in a sprint.
 */
@FunctionalInterface
public interface CraterListener {
    /**
     * @param uid the volcano's plumbing
     * @param x the vent's column, the crater's middle
     * @param topY the block over the vent's original ground
     * @param z the vent's column
     * @param blast the explosion: the new cone, the old one under it and the room between
     * @param steamPa the pressure the water and magma reached equilibrium at (Pa, absolute)
     * @param steamK the temperature they reached (K)
     * @param settings the volcano's settings
     */
    void grew(long uid, int x, int topY, int z, ExplosionCrater.Blast blast, double steamPa, double steamK, GeoScale scale, SettingsLayer settings);

    CraterListener NONE = (uid, x, topY, z, blast, steamPa, steamK, scale, settings) -> {};
}
