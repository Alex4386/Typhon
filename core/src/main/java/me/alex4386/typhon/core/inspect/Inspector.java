package me.alex4386.typhon.core.inspect;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.field.Fields;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The live inspect display of one world, computed here so that every host shows the same: every
 * {@code inspect.updateTicks} each inspecting player gets one line about the block they look at, in
 * the layer they chose. This is the minimal tool of the subsurface steps: a session exists while the
 * host keeps reporting the player's look target ({@link #look}) and is dropped when it stops.
 *
 * <p>{@link #look}, {@link #layer} and {@link #quit} may be called from any thread (a player's own);
 * {@link #tick} runs under the world lock and hands each line to the host's {@link Display}.
 */
public final class Inspector {
    /** How a host shows a view to a player. Called under the world lock; must not touch the world. */
    public interface Display {
        void show(UUID player, InspectView view);
    }

    /** A session whose host has not reported a look target for this many updates is dropped. */
    static final int STALE_UPDATES = 4;

    private final Fields fields;
    private final SettingsLayer settings;
    private final Map<UUID, InspectSession> sessions = new ConcurrentHashMap<>();
    private final FieldSample sample = new FieldSample();
    private volatile Display display;
    private volatile long tick;

    public Inspector(Fields fields, SettingsLayer settings) {
        this.fields = fields;
        this.settings = settings;
    }

    public void display(Display display) {
        this.display = display;
    }

    /**
     * The player looks at this block (or, {@code hasTarget} false, at nothing within reach) and wants
     * that layer: starts the session if there is none, and keeps it alive.
     */
    public void look(UUID player, InspectLayer layer, boolean hasTarget, int x, int y, int z) {
        InspectSession session = sessions.computeIfAbsent(player, id -> new InspectSession());
        session.layer = layer;
        session.x = x;
        session.y = y;
        session.z = z;
        session.hasTarget = hasTarget;
        session.lookedTick = tick;
    }

    public void quit(UUID player) {
        sessions.remove(player);
    }

    public int sessions() {
        return sessions.size();
    }

    /** Ticks between two updates. */
    public int updateTicks() {
        return Math.max(1, (int) settings.get(Settings.INSPECT_UPDATE_TICKS));
    }

    /** Call once per server tick, under the world lock. */
    public void tick(long tickCount) {
        tick = tickCount;
        if (sessions.isEmpty()) return;
        int every = updateTicks();
        if (tickCount % every != 0) return;
        Display to = display;
        for (var it = sessions.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, InspectSession> entry = it.next();
            InspectSession session = entry.getValue();
            if (tickCount - session.lookedTick > (long) STALE_UPDATES * every) {
                it.remove();
                continue;
            }
            if (to == null) continue;
            to.show(entry.getKey(), new InspectView(session.hasTarget ? line(session.layer, session.x, session.y, session.z)
                    : layerName(session.layer) + ": look at a block"));
        }
    }

    private static String layerName(InspectLayer layer) {
        return switch (layer) {
            case HEAT -> "Heat";
            case WATER -> "Water";
            case GAS -> "Gas";
        };
    }

    /** The line of a layer for one block, from {@link Fields#sample}. */
    public String line(InspectLayer layer, int x, int y, int z) {
        fields.sample(x, y, z, sample);
        return line(layer, sample);
    }

    /** The line of a layer for a sample. */
    public static String line(InspectLayer layer, FieldSample s) {
        return switch (layer) {
            case HEAT -> f("Heat %.0f C (peak %.0f C, background %.0f C) | steam %.3g g/s/m2", s.temperatureC, s.peakC, s.backgroundC,
                    s.steamFluxKgPerM2S * 1000);
            case WATER -> s.tableDepthM == s.tableDepthM
                    ? f("Water table %.1f m below | saturation %.2f | boiling at %.0f C here", s.tableDepthM, s.saturation, s.boilingC)
                    : "Water: no scale is set in this world";
            case GAS -> f("CO2 %.0f ppm | SO2 %.1f ppm | H2S %.1f ppm | sulfur %.2f kg/m2", s.co2Ppm, s.so2Ppm, s.h2sPpm, s.sulfurKgPerM2);
        };
    }

    private static String f(String format, Object... values) {
        return String.format(Locale.ROOT, format, values);
    }
}
