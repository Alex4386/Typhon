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
    /** 7: the bombs still to land (products, step bugs). */
    public static final int FORMAT = 7;

    private Map<String, Double> settings = new LinkedHashMap<>();
    private int lavaLevelY = WorldProfile.UNKNOWN;
    private double clockS;
    private JsonArray domains = new JsonArray();
    private JsonObject heatBudget;
    private JsonArray lavaPockets = new JsonArray(), gasBudgets = new JsonArray(), craters = new JsonArray(), rafts = new JsonArray(), bombs = new JsonArray();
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

    /** Lava found above the world's lava level ({@code water.CaveObserver}): candidates for volcano sites. */
    public JsonArray lavaPockets() {
        return lavaPockets;
    }

    public void lavaPockets(JsonArray rows) {
        if (lavaPockets.equals(rows)) return;
        lavaPockets = rows;
        dirty = true;
    }

    /** The gas counters of each volcano and of the world ({@code gas.GasBudget}). */
    public JsonArray gasBudgets() {
        return gasBudgets;
    }

    public void gasBudgets(JsonArray rows) {
        if (gasBudgets.equals(rows)) return;
        gasBudgets = rows;
        dirty = true;
    }

    /** The craters of hydrothermal explosions still being written ({@code geo.Geothermal}). */
    public JsonArray craters() {
        return craters;
    }

    public void craters(JsonArray rows) {
        if (craters.equals(rows)) return;
        craters = rows;
        dirty = true;
    }

    /** The pumice rafts afloat ({@code products.Rafts}). */
    public JsonArray rafts() {
        return rafts;
    }

    public void rafts(JsonArray rows) {
        if (rafts.equals(rows)) return;
        rafts = rows;
        dirty = true;
    }

    /** The bombs still to land ({@code products.BombField}). */
    public JsonArray bombs() {
        return bombs;
    }

    public void bombs(JsonArray rows) {
        if (bombs.equals(rows)) return;
        bombs = rows;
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
        o.add("lavaPockets", lavaPockets);
        o.add("gasBudgets", gasBudgets);
        o.add("craters", craters);
        o.add("rafts", rafts);
        o.add("bombs", bombs);
        return o;
    }

    static WorldFile fromJson(JsonObject o) throws IOException {
        // the format is checked before anything else: a file of another format has other keys
        if (!o.has("format") || Json.int32(o, "format") != FORMAT) throw new IOException("format is not " + FORMAT);
        Json.keys(o, "world.json", "format", "regionShift", "saveSequence", "settings", "lavaLevelY", "clockS", "domains", "heatBudget", "lavaPockets",
                "gasBudgets", "craters", "rafts", "bombs");
        if (Json.int32(o, "regionShift") != Keys.REGION_SHIFT) throw new IOException("regionShift is not " + Keys.REGION_SHIFT);
        WorldFile file = new WorldFile();
        file.saveSequence = Json.integer(o, "saveSequence");
        file.settings = Json.numbers(o, "settings");
        file.lavaLevelY = o.get("lavaLevelY").isJsonNull() ? WorldProfile.UNKNOWN : Json.int32(o, "lavaLevelY");
        file.clockS = Json.number(o, "clockS");
        file.domains = Json.array(o, "domains");
        file.heatBudget = o.get("heatBudget").isJsonNull() ? null : Json.object(o, "heatBudget");
        file.lavaPockets = Json.array(o, "lavaPockets");
        file.gasBudgets = Json.array(o, "gasBudgets");
        file.craters = Json.array(o, "craters");
        file.rafts = Json.array(o, "rafts");
        file.bombs = Json.array(o, "bombs");
        return file;
    }
}
