package me.alex4386.typhon.core.driver;

import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.Json;

import com.google.gson.JsonObject;

import java.io.IOException;

/**
 * What a volcano's eruptions mean for a host: the conduit coefficients of its vents
 * ({@link #config}, read from its settings), and the output of a vent turned into what the host's engines have to do, in
 * blocks. Nothing here decides a style, a start or a stop, and nothing here is stepped: the
 * {@code plumbing} engine steps the conduits, and a host asks {@code Plumbing.poll} what a vent
 * did. Lengths and volumes go out through the volcano's {@link GeoScale}.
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

    /** Blocks the host's engines have placed so far, by product; only the differences between calls matter. */
    public record Placed(long lava, long ash) {}

    /**
     * What the host's engines should do until the next step.
     *
     * @param lavaBlocksPerS lava and dome supply at the vent (blocks per real second)
     * @param pdc whether ash is owed and pyroclastic flows are running
     */
    public record Feed(double lavaBlocksPerS, boolean pdc) {}

    /** The conduit coefficients of every vent of the volcano, as its settings say: refreshed by the plumbing at each step. */
    public final ConduitConfig config;

    public EruptionDriver() {
        this(new ConduitConfig());
    }

    /** Books of another vent of the same volcano: the coefficients are shared. */
    public EruptionDriver(ConduitConfig config) {
        this.config = config;
    }

    /** Erupted volume (blocks) the host has not placed in the world yet: lava and dome, and flows. Bombs are core's (products P3). */
    private double lavaOwed = 0, ashOwed = 0;
    /** The host's placed-block counters at the last step. */
    private Placed seen = new Placed(0, 0);

    /** From here the eruption is ours to feed; nothing is owed and what is already placed is not ours. */
    public void takeOver(Placed placed) {
        lavaOwed = ashOwed = 0;
        seen = placed;
    }

    /**
     * Books a stretch of output as volume owed to the world and says how to feed the host's engines.
     * The erupted volume is owed in blocks; what the engines report as placed pays it off. An engine
     * unit (a lava source that spreads, a flow) places an unknown number of blocks, so each engine is
     * fed only while its debt is open. Bombs are not the host's: core lands them (products P3).
     * shortcut: on/off control, so the placed volume runs ahead by what is already under way (the lava
     * still spreading, a flow); feed in proportion to a measured blocks-per-unit if that shows.
     *
     * @param seconds physical time the output lasted, and {@code ticks} the server ticks that took
     * @param placed the engines' counters now
     */
    public Feed feed(VentOutput out, GeoScale scale, double seconds, long ticks, Placed placed) {
        double lava = scale.cubicMetresToBlocks((out.lavaM3PerS() + out.domeM3PerS()) * seconds);
        lavaOwed += lava - Math.max(0, placed.lava() - seen.lava()); // the dome's counter starts again with a new dome
        // the column's ash is no block of the legacy engines: it is the tephra fall's (products P6); flows place theirs
        ashOwed += scale.cubicMetresToBlocks(out.pdcKgPerS / config.clastDensityKgPerM3 * seconds)
                - (placed.ash() - seen.ash());
        seen = placed;
        // A source leaves at least one block, so never more sources than the blocks that erupted.
        return new Feed(Math.clamp(lavaOwed, 0, lava) * 20 / Math.max(1, ticks), ashOwed >= 1 && out.pdcKgPerS > 0);
    }

    // ---- volcano.json ----

    /**
     * The {@code magma} section of volcano.json: {@code state}, this driver's books of what the host
     * still has to place. The coefficients are settings, and the magma itself is the plumbing's.
     */
    public JsonObject save() {
        JsonObject o = new JsonObject();
        JsonObject state = new JsonObject();
        state.addProperty("lavaOwed", lavaOwed);
        state.addProperty("ashOwed", ashOwed);
        state.addProperty("seenLava", seen.lava());
        state.addProperty("seenAsh", seen.ash());
        o.add("state", state);
        return o;
    }

    /**
     * Sets the driver to what {@link #save} wrote. Strict: a missing or unknown key anywhere fails the
     * load and leaves the driver as it was.
     */
    public void load(JsonObject o) throws IOException {
        Json.keys(o, "magma", "state");
        JsonObject state = Json.object(o, "state");
        Json.keys(state, "magma state", "lavaOwed", "ashOwed", "seenLava", "seenAsh");
        double lava = Json.number(state, "lavaOwed"), ash = Json.number(state, "ashOwed");
        Placed placed = new Placed(Json.integer(state, "seenLava"), Json.integer(state, "seenAsh"));
        lavaOwed = lava;
        ashOwed = ash;
        seen = placed;
    }
}
