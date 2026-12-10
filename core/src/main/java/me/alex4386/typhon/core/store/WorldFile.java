package me.alex4386.typhon.core.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.WorldProfile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code world.json}: what Typhon keeps per world besides volcanoes and regions. Written last by
 * every save, carrying the save sequence, so it tells which save completed.
 */
public final class WorldFile {
    /** 2: the clock is the world's (always written), and the subsurface fields keep their domains and heat budget here. */
    public static final int FORMAT = 2;

    private Map<String, Double> settings = new LinkedHashMap<>();
    private int lavaLevelY = WorldProfile.UNKNOWN;
    private double clockS;
    private JsonArray domains = new JsonArray();
    private JsonObject heatBudget;
    private long saveSequence;
    private boolean dirty;

    /** The world layer's overrides ({@code SettingsLayer.overrides()}). */
    public Map<String, Double> settings() {
        return settings;
    }

    public void settings(Map<String, Double> overrides) {
        if (settings.equals(overrides)) return;
        settings = new LinkedHashMap<>(overrides);
        dirty = true;
    }

    /** The observed lava level, or {@link WorldProfile#UNKNOWN}. */
    public int lavaLevelY() {
        return lavaLevelY;
    }

    public void lavaLevelY(int y) {
        if (lavaLevelY == y) return;
        lavaLevelY = y;
        dirty = true;
    }

    /** The world's physical clock (s): what frozen-at times of the region layers are measured on. */
    public double clockS() {
        return clockS;
    }

    public void clockS(double seconds) {
        if (clockS == seconds) return;
        clockS = seconds;
        dirty = true;
    }

    /** The table of field geometries ({@code field.Domains}). */
    public JsonArray domains() {
        return domains;
    }

    public void domains(JsonArray rows) {
        if (domains.equals(rows)) return;
        domains = rows;
        dirty = true;
    }

    /** The heat field's energy counters ({@code heat.HeatBudget}), or null while it has none. */
    public JsonObject heatBudget() {
        return heatBudget;
    }

    public void heatBudget(JsonObject counters) {
        if (java.util.Objects.equals(heatBudget, counters)) return;
        heatBudget = counters;
        dirty = true;
    }

    /** Number of the last save that wrote anything. Region files carry the sequence of the save that wrote them. */
    public long saveSequence() {
        return saveSequence;
    }

    public boolean dirty() {
        return dirty;
    }

    void saved(long sequence) {
        saveSequence = sequence;
        dirty = false;
    }

    JsonObject toJson(long sequence) {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("regionShift", Keys.REGION_SHIFT);
        o.addProperty("saveSequence", sequence);
        o.add("settings", Json.numbers(settings));
        if (lavaLevelY == WorldProfile.UNKNOWN) o.add("lavaLevelY", JsonNull.INSTANCE);
        else o.addProperty("lavaLevelY", lavaLevelY);
        o.addProperty("clockS", clockS);
        o.add("domains", domains);
        o.add("heatBudget", heatBudget == null ? JsonNull.INSTANCE : heatBudget);
        return o;
    }

    static WorldFile fromJson(JsonObject o) throws IOException {
        // the format is checked before anything else: a file of another format has other keys
        if (!o.has("format") || Json.int32(o, "format") != FORMAT) throw new IOException("format is not " + FORMAT);
        Json.keys(o, "world.json", "format", "regionShift", "saveSequence", "settings", "lavaLevelY", "clockS", "domains", "heatBudget");
        if (Json.int32(o, "regionShift") != Keys.REGION_SHIFT) throw new IOException("regionShift is not " + Keys.REGION_SHIFT);
        WorldFile file = new WorldFile();
        file.saveSequence = Json.integer(o, "saveSequence");
        file.settings = Json.numbers(o, "settings");
        file.lavaLevelY = o.get("lavaLevelY").isJsonNull() ? WorldProfile.UNKNOWN : Json.int32(o, "lavaLevelY");
        file.clockS = Json.number(o, "clockS");
        file.domains = Json.array(o, "domains");
        file.heatBudget = o.get("heatBudget").isJsonNull() ? null : Json.object(o, "heatBudget");
        return file;
    }
}
