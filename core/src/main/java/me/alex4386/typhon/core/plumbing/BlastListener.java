package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.settings.GeoScale;

/**
 * Who takes the air blasts of a volcano's explosions (products plan P17d): a Vulcanian plug failure and the phreatomagmatic
 * explosions that are not contained. The plumbing calls it once per explosion it tells; never in a sprint.
 */
@FunctionalInterface
public interface BlastListener {
    /**
     * @param uid the volcano's plumbing
     * @param x,y,z the burst: the block over the vent
     * @param energyJ the explosion's energy
     * @param depthM its depth below the ground over it (m); 0 at the surface
     */
    void blast(long uid, int x, int y, int z, double energyJ, double depthM, GeoScale scale);

    BlastListener NONE = (uid, x, y, z, energyJ, depthM, scale) -> {};
}
