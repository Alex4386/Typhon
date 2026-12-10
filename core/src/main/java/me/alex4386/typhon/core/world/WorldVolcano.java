package me.alex4386.typhon.core.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.store.VolcanoRecord;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * One volcano of a world while the world is loaded: its {@code volcano.json} ({@link #record}) and
 * the live objects that file describes. Made by {@link WorldRuntime#create} or read by
 * {@link WorldRuntime#open}; used from the runtime's thread.
 */
public final class WorldVolcano {
    public final WorldRuntime world;
    /** uid, name, vent and {@code enabled}; the other sections are written from the live objects at each save. */
    public final VolcanoRecord record;
    /** The volcano layer: its pinned geometry and what it overrides of its world's settings. */
    public final SettingsLayer settings;
    /** The conduit coefficients and the books of what the host still has to place. */
    public final EruptionDriver driver;
    /** The magma: site, source, dikes, sills, conduits. */
    public final Plumbing plumbing;
    private GeoScale scale;
    /** The geometry field sections around this volcano are allocated in. */
    private ScaleDomain domain;
    /** volcano.json as last handed to the store, to write it only when it changed. */
    private String saved;
    boolean deleted;

    /** A new volcano: pins what its world says now. */
    WorldVolcano(WorldRuntime world, VolcanoRecord record) {
        this.world = world;
        this.record = record;
        this.driver = new EruptionDriver();
        this.settings = new SettingsLayer(SettingsLayer.Level.VOLCANO, record.name, world.settings, null);
        try {
            settings.pinAll();
            scale = GeoScale.resolve(settings);
        } catch (RuntimeException e) {
            settings.detach();
            throw e;
        }
        domain = world.domains.create(record.uid, scale);
        domain.follow(settings);
        plumbing = plumbing();
    }

    private Plumbing plumbing() {
        Plumbing p = new Plumbing(world.plumbing, record.uid, settings, () -> domain, driver.config, record.ventX, record.ventY, record.ventZ,
                Plumbing.defaultSupply());
        p.enabled = record.enabled;
        p.onFlank = this::flank;
        return p;
    }

    /** A dike broke out on the flank: the volcano has a vent there from now on. */
    private void flank(PlumbingEvent.FlankBreakout e) {
        record.vents.add(new VolcanoRecord.Vent(e.ventName(), e.x(), e.y(), e.z(), VolcanoRecord.Vent.FISSURE, e.strikeRad(), e.lengthBlocks(),
                VolcanoRecord.Vent.FLANK));
    }

    public ControlMode mode() {
        return plumbing.mode();
    }

    /**
     * Sets who supplies magma and opens conduits. Nothing of the fields is reset.
     *
     * @return the vents whose conduit closed (going to dynamics closes those a user's flux feeds)
     */
    public List<String> mode(ControlMode mode) {
        return plumbing.mode(mode);
    }

    /** Pauses or resumes the volcano: while it is not enabled its plumbing is not stepped (the heat in the ground keeps relaxing). */
    public void enabled(boolean enabled) {
        record.enabled = enabled;
        plumbing.enabled = enabled;
    }

    /** A volcano read from its file. Strict: anything this version does not know fails the load. */
    WorldVolcano(WorldRuntime world, VolcanoRecord record, boolean read) throws IOException {
        this.world = world;
        this.record = record;
        this.driver = new EruptionDriver();
        this.settings = new SettingsLayer(SettingsLayer.Level.VOLCANO, record.name, world.settings, null);
        ArrayList<LavaField> made = new ArrayList<>();
        try {
            settings.load(record.settings);
            settings.loadPins(record.pins);
            scale = GeoScale.resolve(settings);
            driver.load(record.magma);
            for (JsonElement e : record.lava) {
                if (!e.isJsonObject()) throw new IOException("a lava field is not an object");
                JsonObject o = e.getAsJsonObject();
                String id = LavaField.savedId(o);
                JsonObject origin = Json.object(o, "origin");
                if (world.lava.find(record.uid, id) != null) throw new IOException("two lava fields named \"" + id + "\"");
                LavaField field = world.lava.field(record.uid, id, new LavaConfig(), scale, settings,
                        Json.int32(origin, "x"), Json.int32(origin, "z"));
                made.add(field);
                field.restore(o);
                // No host knows a restored field's sources (this one may never have run the volcano, or
                // not from these columns): they end here, and the host sets what erupts now. What was
                // waiting at a vent still comes out.
                field.endSupply();
            }
        } catch (IOException | RuntimeException e) {
            settings.detach();
            for (LavaField field : made) world.lava.remove(field);
            throw e instanceof IOException io ? io : new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        domain = world.domains.of(record.uid);
        if (domain == null || !domain.scale.equals(scale)) domain = world.domains.create(record.uid, scale);
        domain.follow(settings);
        Plumbing p = plumbing();
        try {
            p.load(record.plumbing);
            p.mode = record.mode.equals("dynamics") ? ControlMode.DYNAMICS : ControlMode.MANUAL;
        } catch (IOException | RuntimeException e) {
            world.plumbing.remove(p);
            settings.detach();
            for (LavaField field : made) world.lava.remove(field);
            throw e instanceof IOException io ? io : new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        plumbing = p;
        saved = Json.bytesAsString(toJson());
    }

    public long uid() {
        return record.uid;
    }

    public String name() {
        return record.name;
    }

    /** The pinned geometry. Time is not in it: {@code scale.time} is read from {@link #settings} at every step. */
    public GeoScale scale() {
        return scale;
    }

    /**
     * The geometry field sections around this volcano are allocated in. A re-scale gives the volcano a
     * new one; sections claimed before keep the old, and their heat.
     */
    public ScaleDomain domain() {
        return domain;
    }

    /** The lava field of that id (a vent's name), or null if the volcano has none yet. */
    public LavaField lava(String id) {
        return world.lava.find(record.uid, id);
    }

    /**
     * The lava field of that id, made on first use. After a re-scale ({@link #set} of a pinned
     * setting) a field that still holds rock for closed columns keeps the geometry it was made in:
     * the caller compares {@code field.scale} with {@link #scale()}, feeds it nothing and steps it
     * until it is empty, when this method replaces it.
     */
    public LavaField lava(String id, LavaConfig config, int originX, int originZ) {
        LavaField field = world.lava.find(record.uid, id);
        if (field != null && !field.scale.equals(scale)) {
            LavaField.Stats stats = field.stats();
            if (stats.cells() > 0 || stats.waitingCells() > 0) return field;
            world.lava.remove(field);
            field = null;
        }
        return field != null ? field : world.lava.field(record.uid, id, config, scale, settings, originX, originZ);
    }

    /** Every lava field of this volcano. */
    public List<LavaField> lavaFields() {
        List<LavaField> fields = new ArrayList<>();
        for (LavaField field : world.lava.fields()) if (field.volcano == record.uid) fields.add(field);
        return fields;
    }

    /**
     * Forgets a field that holds nothing any more (a deleted vent).
     *
     * @return false, and nothing happens, while it still holds lava or rock to write
     */
    public boolean dropLava(String id) {
        LavaField field = world.lava.find(record.uid, id);
        if (field == null) return true;
        LavaField.Stats stats = field.stats();
        if (stats.cells() > 0 || stats.waitingCells() > 0) return false;
        world.lava.remove(field);
        return true;
    }

    /**
     * Forgets a field whatever it holds (its vent is deleted). Freeze it first: lava it still holds
     * is let go as it stands, and is vanilla lava from then on.
     */
    public void removeLava(String id) {
        LavaField field = world.lava.find(record.uid, id);
        if (field != null) world.lava.remove(field);
    }

    /**
     * Sets one of this volcano's settings ({@link Settings#INHERIT} follows the world again). A
     * pinned setting is a re-scale: every lava field of the volcano is frozen first, as the stored
     * state is read in the new geometry from then on.
     */
    public SetResult set(Setting setting, double value) {
        boolean rescale = setting.apply == Setting.Apply.PINNED && setting.scope == Setting.Scope.VOLCANO;
        if (rescales(setting, value)) {
            for (LavaField field : lavaFields()) field.freezeAll(world.world);
            plumbing.freeze(); // its sheets and bodies were laid out in the old geometry
        }
        SetResult result = settings.set(setting, value);
        if (rescale && result.applied()) {
            GeoScale now = GeoScale.resolve(settings);
            if (!now.equals(scale)) {
                scale = now;
                domain = world.domains.create(record.uid, scale);
                domain.follow(settings);
            }
        }
        return result;
    }

    /**
     * Whether {@link #set} with these arguments would change the volcano's geometry, and so freeze
     * its lava: a pinned setting, a value that is accepted, and one that differs from the value in
     * effect. {@link Settings#INHERIT} counts as what the world says now, so it re-scales only where
     * the pin is not that already. A host that has to do something of its own before a re-scale asks this first.
     */
    public boolean rescales(Setting setting, double value) {
        if (setting.apply != Setting.Apply.PINNED || setting.scope != Setting.Scope.VOLCANO) return false;
        if (value != Settings.INHERIT && setting.check(value) != null) return false; // refused: nothing happens
        double before = settings.getOrNaN(setting);
        double after = value == Settings.INHERIT ? settings.parent().getOrNaN(setting) : value;
        return after == after && after != before;
    }

    /** The section a host or later engine keeps in {@code engines}, or null. */
    public JsonObject engine(String id) {
        JsonElement e = record.engines.get(id);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    public void engine(String id, JsonObject state) {
        if (state == null) record.engines.remove(id);
        else record.engines.add(id, state);
    }

    private JsonObject toJson() {
        record.settings = settings.overrides();
        record.pins = settings.pins();
        record.mode = plumbing.mode() == ControlMode.DYNAMICS ? "dynamics" : "manual";
        record.plumbing = plumbing.toJson();
        record.magma = driver.save();
        JsonArray lava = new JsonArray();
        for (LavaField field : lavaFields()) lava.add(field.save());
        record.lava = lava;
        return record.toJson();
    }

    /** The file is not what was last handed to the store (its write failed): the next {@link #sync} says so. */
    void unsaved() {
        saved = null;
    }

    /** Brings the record up to date; true if the file has to be written. */
    boolean sync() {
        String now = Json.bytesAsString(toJson());
        if (now.equals(saved)) return false;
        saved = now;
        return true;
    }

    @Override
    public String toString() {
        return "volcano \"" + record.name + "\"";
    }
}
