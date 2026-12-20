package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.settings.GeoScale;

/**
 * Who looks after the stability of the lava standing over a vent (products plan P17c, the dome's collapse). The plumbing
 * tells it each step of each conduit, after the conduit's plug has moved; it decides itself whether anything changed
 * enough to look again. Not told while a sprint runs.
 */
public interface DomeListener {
    /**
     * @param uid the volcano's plumbing
     * @param conduit the vent's conduit: its block, radius, magma, last output, plug and the gas it put into the dome
     *     ({@link ConduitState#carapace})
     * @param nowS the plumbing's clock, which the conduit's gas history is on
     * @param shakeMPerS2 the largest acceleration of the plug's slips this step (m/s²), 0 in a step without one
     * @param config the conduit's configuration: the gas's viscosity
     */
    void step(long uid, ConduitState conduit, double nowS, double shakeMPerS2, ConduitConfig config, GeoScale scale);

    /** Told where its events go; the plumbing's world calls it when the listener is set. */
    default void events(PdcListener.Events events) {}

    DomeListener NONE = (uid, conduit, nowS, shake, config, scale) -> {};
}
