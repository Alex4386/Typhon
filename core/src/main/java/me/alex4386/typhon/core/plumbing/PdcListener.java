package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.settings.GeoScale;

/**
 * Who takes the collapse of each step of an erupting vent: the products' density-current phases (P11). The plumbing
 * calls it once per step of a vent that erupted in it, next to the tephra; never in a sprint.
 */
@FunctionalInterface
public interface PdcListener {
    /**
     * @param uid the volcano's plumbing
     * @param conduit the vent's conduit: its block and magma
     * @param out what left the vent, rates averaged over {@code dtS}; {@code out.column} the solved column or null
     * @param config the conduit's configuration: the clasts' density and heat capacity where no column was solved
     */
    void step(long uid, ConduitState conduit, VentOutput out, ConduitConfig config, double dtS, GeoScale scale);

    /**
     * The collapse of an output as the phases weigh it, per kg of its solids (products plan P11c: the record of an
     * eruption that ran inside a sprint keeps it, to be released later); null where nothing collapses.
     */
    default double[] summary(VentOutput out, ConduitConfig config, double silicaWt) {
        return null;
    }

    /** Where the listener's events go: to the plumbing of {@code uid}, drained with its other events. */
    interface Events {
        void event(long uid, PlumbingEvent event);
    }

    /** Told where its events go; the plumbing's world calls it when the listener is set. */
    default void events(Events events) {}

    PdcListener NONE = (uid, conduit, out, config, dtS, scale) -> {};
}
