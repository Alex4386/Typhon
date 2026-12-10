package me.alex4386.typhon.core.driver;

import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.Json;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * What a volcano's eruptions mean for a host: the conduit coefficients of its vents
 * ({@link #config}), and the output of a vent turned into what the host's engines have to do, in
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
    public static Alert alert(Unrest unrest, double backgroundQuakesPerDay) {
        return BY_LEVEL[unrest.alertLevel(backgroundQuakesPerDay)];
    }

    /**
     * What one vent did over a stretch of time.
     *
     * @param alert what the unrest amounts to; EXTINCT once a volcano that held magma has none molten and no supply
     * @param quake whether a felt quake falls into the stretch
     */
    public record Tick(VentOutput vent, Unrest unrest, boolean started, boolean ended, Alert alert, boolean quake) {}

    /** Blocks the host's engines have placed so far, by product; only the differences between calls matter. */
    public record Placed(long lava, long bombs, long ash) {}

    /**
     * What the host's engines should do until the next step.
     *
     * @param lavaBlocksPerS lava and dome supply at the vent (blocks per real second)
     * @param bombs bombs to throw now
     * @param ashPlume whether ash is owed and the column carries ash
     * @param pdc whether ash is owed and pyroclastic flows are running
     */
    public record Feed(double lavaBlocksPerS, int bombs, boolean ashPlume, boolean pdc) {}

    /** The conduit coefficients of every vent of the volcano: one object for the volcano's life, changed in place. */
    public final MagmaSystemConfig config = new MagmaSystemConfig();

    /** Erupted volume (blocks) the host has not placed in the world yet: lava and dome, bombs, ash and flows. */
    private double lavaOwed = 0, bombOwed = 0, ashOwed = 0;
    /** The host's placed-block counters at the last step. */
    private Placed seen = new Placed(0, 0, 0);
    /** Bombs handed to the host in this eruption, and its bomb counter when the eruption was taken over. */
    private long bombsThrown = 0, bombStart = 0;

    /** From here the eruption is ours to feed; nothing is owed and what is already placed is not ours. */
    public void takeOver(Placed placed) {
        lavaOwed = bombOwed = ashOwed = 0;
        seen = placed;
        bombStart = placed.bombs();
        bombsThrown = 0;
    }

    /**
     * Books a stretch of output as volume owed to the world and says how to feed the host's engines.
     * The erupted volume is owed in blocks; what the engines report as placed pays it off. An engine
     * unit (a lava source that spreads, a bomb, a plume) places an unknown number of blocks, so each
     * engine is fed only while its debt is open.
     * shortcut: on/off control, so the placed volume runs ahead by what is already under way (one bomb,
     * one plume, the lava still spreading); feed in proportion to a measured blocks-per-unit if that shows.
     *
     * @param seconds physical time the output lasted, and {@code ticks} the server ticks that took
     * @param placed the engines' counters now
     * @param bombsUnderWay bombs queued or flying
     * @param bombRoom most bombs the host can still take before the next step
     * @param bombRadiusBlocks radius a bomb is assumed to have until the first ones have landed
     */
    public Feed feed(VentOutput out, GeoScale scale, double seconds, long ticks, Placed placed,
            int bombsUnderWay, long bombRoom, double bombRadiusBlocks) {
        double lava = scale.cubicMetresToBlocks((out.lavaM3PerS() + out.domeM3PerS()) * seconds);
        lavaOwed += lava - Math.max(0, placed.lava() - seen.lava()); // the dome's counter starts again with a new dome
        bombOwed += scale.cubicMetresToBlocks(out.bombKgPerS / config.clastDensityKgPerM3 * seconds)
                - (placed.bombs() - seen.bombs());
        ashOwed += scale.cubicMetresToBlocks((out.ashKgPerS + out.pdcKgPerS) / config.clastDensityKgPerM3 * seconds)
                - (placed.ash() - seen.ash());
        seen = placed;

        int bombs = 0;
        if (bombOwed >= 1) {
            // What a bomb of this eruption has placed so far; before the first lands, a sphere of the given radius.
            long landed = bombsThrown - bombsUnderWay;
            double blocksPerBomb = landed > 0 && placed.bombs() > bombStart
                    ? Math.max(1, (double) (placed.bombs() - bombStart) / landed)
                    : 4.0 / 3 * Math.PI * bombRadiusBlocks * bombRadiusBlocks * bombRadiusBlocks;
            // no more than the host throws before the next step; the rest stays owed
            bombs = (int) Math.max(0, Math.min(bombRoom, Math.ceil(bombOwed / blocksPerBomb) - bombsUnderWay));
            bombsThrown += bombs;
        }

        // A source leaves at least one block, so never more sources than the blocks that erupted.
        return new Feed(Math.clamp(lavaOwed, 0, lava) * 20 / Math.max(1, ticks), bombs,
                ashOwed >= 1 && out.ashKgPerS > 0, ashOwed >= 1 && out.pdcKgPerS > 0);
    }

    // ---- volcano.json ----

    /** Every numeric tunable of {@link MagmaSystemConfig}, by field name. */
    public static List<Field> tunables() {
        List<Field> fields = new ArrayList<>();
        for (Field field : MagmaSystemConfig.class.getFields()) {
            if (field.getType() == double.class && !Modifier.isStatic(field.getModifiers())) fields.add(field);
        }
        return fields;
    }

    /**
     * The {@code magma} section of volcano.json: {@code config} (every tunable) and {@code state}
     * (this driver's books of what the host still has to place). The magma itself is the plumbing's.
     */
    public JsonObject save() {
        JsonObject o = new JsonObject();
        JsonObject c = new JsonObject();
        try {
            for (Field field : tunables()) c.addProperty(field.getName(), field.getDouble(config));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        o.add("config", c);
        JsonObject state = new JsonObject();
        state.addProperty("lavaOwed", lavaOwed);
        state.addProperty("bombOwed", bombOwed);
        state.addProperty("ashOwed", ashOwed);
        state.addProperty("seenLava", seen.lava());
        state.addProperty("seenBombs", seen.bombs());
        state.addProperty("seenAsh", seen.ash());
        state.addProperty("bombsThrown", bombsThrown);
        state.addProperty("bombStart", bombStart);
        o.add("state", state);
        return o;
    }

    /**
     * Sets the driver to what {@link #save} wrote. Strict: a missing or unknown key anywhere fails the
     * load and leaves the driver as it was.
     */
    public void load(JsonObject o) throws IOException {
        Json.keys(o, "magma", "config", "state");
        JsonObject c = Json.object(o, "config");
        List<Field> fields = tunables();
        String[] names = new String[fields.size()];
        for (int i = 0; i < names.length; i++) names[i] = fields.get(i).getName();
        Json.keys(c, "magma config", names);
        double[] values = new double[names.length];
        for (int i = 0; i < names.length; i++) values[i] = Json.number(c, names[i]);
        JsonObject state = Json.object(o, "state");
        Json.keys(state, "magma state", "lavaOwed", "bombOwed", "ashOwed", "seenLava", "seenBombs", "seenAsh", "bombsThrown", "bombStart");
        double lava = Json.number(state, "lavaOwed"), bombs = Json.number(state, "bombOwed"), ash = Json.number(state, "ashOwed");
        Placed placed = new Placed(Json.integer(state, "seenLava"), Json.integer(state, "seenBombs"), Json.integer(state, "seenAsh"));
        long thrown = Json.integer(state, "bombsThrown"), start = Json.integer(state, "bombStart");
        try {
            for (int i = 0; i < names.length; i++) fields.get(i).setDouble(config, values[i]);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        lavaOwed = lava;
        bombOwed = bombs;
        ashOwed = ash;
        seen = placed;
        bombsThrown = thrown;
        bombStart = start;
    }
}
