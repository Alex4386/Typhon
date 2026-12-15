package me.alex4386.typhon.core.driver;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ConduitState;

/**
 * What a volcano's eruptions mean for a host: the conduit coefficients of its vents ({@link #config}, read from its
 * settings), and what a vent did over a step ({@link Tick}). Nothing here decides a style, a start or a stop, and
 * nothing here is stepped: the {@code plumbing} engine steps the conduits, and a host asks {@code Plumbing.poll} what
 * a vent did.
 */
public final class EruptionDriver {
    /** The style follows what the eruption did over this much physical time, so it names the current phase (s). */
    public static final double STYLE_WINDOW_S = ConduitState.STYLE_WINDOW_S;

    /** How restless the volcano is while it is not erupting. Same names as the plugin's vent status. */
    public enum Alert { DORMANT, MINOR_ACTIVITY, MAJOR_ACTIVITY, ERUPTION_IMMINENT, EXTINCT }

    /** By {@link Unrest#alertLevel}. */
    private static final Alert[] BY_LEVEL = {
        Alert.DORMANT, Alert.MINOR_ACTIVITY, Alert.MAJOR_ACTIVITY, Alert.ERUPTION_IMMINENT
    };

    /** What an unrest amounts to, by how many alert thresholds its quake rate has passed. */
    public static Alert alert(Unrest unrest) {
        return BY_LEVEL[unrest.alertLevel()];
    }

    /**
     * What one vent did over a stretch of time.
     *
     * @param alert what the unrest amounts to; EXTINCT once a volcano that held magma has none molten and no supply
     * @param quake whether a felt quake falls into the stretch
     */
    public record Tick(VentOutput vent, Unrest unrest, boolean started, boolean ended, Alert alert, boolean quake) {}

    /** The conduit coefficients of every vent of the volcano, as its settings say: refreshed by the plumbing at each step. */
    public final ConduitConfig config;

    public EruptionDriver() {
        this(new ConduitConfig());
    }

    /** Another vent of the same volcano: the coefficients are shared. */
    public EruptionDriver(ConduitConfig config) {
        this.config = config;
    }
}
