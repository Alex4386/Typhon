package me.alex4386.typhon.core.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code volcano.json}: one volcano as it is kept in its world's folder, the same on both hosts.
 * The store reads and writes the envelope strictly; the sections {@link #magma}, {@link #lava} and
 * {@link #engines} belong to the engines, which read them just as strictly (with {@link Json}).
 */
public final class VolcanoRecord {
    /** 5: the plumbing's metals carry {@code fWt}, its site {@code halogens}, and it may hold a {@code campaign} (products G2, G10). */
    public static final int FORMAT = 5;

    /** What region data refers to, so that a rename touches no region. Never 0. */
    public long uid;
    public String name;
    public int ventX, ventY, ventZ;
    /** Name of the main vent ({@link #ventX}): "main" until a user makes another vent the main one. */
    public String ventName = "main";
    public boolean enabled;
    /** The volcano layer's overrides ({@code SettingsLayer.overrides()}). */
    public Map<String, Double> settings = new LinkedHashMap<>();
    /** The pinned geometry ({@code SettingsLayer.pins()}). */
    public Map<String, Double> pins = new LinkedHashMap<>();
    /** A vent of the volcano: the main one first, then those a user added and those a dike opened on the flank. */
    public record Vent(String name, int x, int y, int z, String shape, double angle, int length, String origin) {
        public static final String CRATER = "crater", FISSURE = "fissure", MAIN = "main", USER = "user", FLANK = "flank";
    }

    /** {@code "dynamics"}, {@code "guided"} or {@code "manual"}: who supplies magma and who starts eruptions. */
    public String mode = "manual";
    /** Vents beyond the main one ({@link #ventX}); the main vent is written first into {@code vents[]}. */
    public List<Vent> vents = new ArrayList<>();
    /** The plumbing: site, source, sheets, conduits, reservoirs, budget, holds, sprint; written by {@code Plumbing}. */
    public JsonObject plumbing = new JsonObject();
    /** {@code {config, state}}: the conduit coefficients and the driver's books; written by the eruption driver. */
    public JsonObject magma = new JsonObject();
    /** One object per lava field: {@code {field id, origin, clock, totals, sources}}; written by the lava engine. */
    public JsonArray lava = new JsonArray();
    /** The config nodes kept by the core, per vent: {@code {"vents": {name: {key: value}}}}; a node not set there is inherited. */
    public JsonObject nodes = emptyNodes();
    /** Extension point: one object per later engine, keyed by its id. */
    public JsonObject engines = new JsonObject();

    private static final SecureRandom RANDOM = new SecureRandom();

    private static JsonObject emptyNodes() {
        JsonObject o = new JsonObject();
        o.add("vents", new JsonObject());
        return o;
    }

    /** A new volcano with a fresh uid. */
    public static VolcanoRecord create(String name, int ventX, int ventY, int ventZ) {
        VolcanoRecord r = new VolcanoRecord();
        do r.uid = RANDOM.nextLong(); while (r.uid == 0);
        r.name = name;
        r.ventX = ventX;
        r.ventY = ventY;
        r.ventZ = ventZ;
        r.enabled = true;
        return r;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("uid", String.format("%016x", uid));
        o.addProperty("name", name);
        JsonObject vent = new JsonObject();
        vent.addProperty("x", ventX);
        vent.addProperty("y", ventY);
        vent.addProperty("z", ventZ);
        vent.addProperty("name", ventName);
        o.add("vent", vent);
        o.addProperty("enabled", enabled);
        o.addProperty("mode", mode);
        JsonArray list = new JsonArray();
        for (Vent v : vents) {
            JsonObject e = new JsonObject();
            e.addProperty("name", v.name());
            e.addProperty("x", v.x());
            e.addProperty("y", v.y());
            e.addProperty("z", v.z());
            e.addProperty("shape", v.shape());
            e.addProperty("angle", v.angle());
            e.addProperty("length", v.length());
            e.addProperty("origin", v.origin());
            list.add(e);
        }
        o.add("vents", list);
        o.add("plumbing", plumbing);
        o.add("settings", Json.numbers(settings));
        o.add("pins", Json.numbers(pins));
        o.add("magma", magma);
        o.add("lava", lava);
        o.add("nodes", nodes);
        o.add("engines", engines);
        return o;
    }

    public static VolcanoRecord fromJson(JsonObject o) throws IOException {
        if (!o.has("format") || Json.int32(o, "format") != FORMAT) throw new IOException("format is not " + FORMAT);
        Json.keys(o, "volcano.json", "format", "uid", "name", "vent", "enabled", "mode", "vents", "plumbing", "settings", "pins", "magma", "lava", "nodes", "engines");
        VolcanoRecord r = new VolcanoRecord();
        String uid = Json.string(o, "uid");
        try {
            if (uid.length() != 16) throw new NumberFormatException();
            r.uid = Long.parseUnsignedLong(uid, 16);
        } catch (NumberFormatException e) {
            throw new IOException("\"uid\" is not 16 hex digits");
        }
        if (r.uid == 0) throw new IOException("\"uid\" is zero");
        r.name = Json.string(o, "name");
        JsonObject vent = Json.object(o, "vent");
        Json.keys(vent, "vent", "x", "y", "z", "name");
        r.ventName = Json.string(vent, "name");
        r.ventX = Json.int32(vent, "x");
        r.ventY = Json.int32(vent, "y");
        r.ventZ = Json.int32(vent, "z");
        r.enabled = Json.bool(o, "enabled");
        r.mode = Json.string(o, "mode");
        if (!r.mode.equals("manual") && !r.mode.equals("guided") && !r.mode.equals("dynamics"))
            throw new IOException("\"mode\" is none of dynamics, guided and manual");
        for (com.google.gson.JsonElement e : Json.array(o, "vents")) {
            if (!e.isJsonObject()) throw new IOException("a vent is not an object");
            JsonObject v = e.getAsJsonObject();
            Json.keys(v, "vent", "name", "x", "y", "z", "shape", "angle", "length", "origin");
            r.vents.add(new Vent(Json.string(v, "name"), Json.int32(v, "x"), Json.int32(v, "y"), Json.int32(v, "z"), Json.string(v, "shape"),
                    Json.number(v, "angle"), Json.int32(v, "length"), Json.string(v, "origin")));
        }
        r.plumbing = Json.object(o, "plumbing");
        r.settings = Json.numbers(o, "settings");
        r.pins = Json.numbers(o, "pins");
        r.magma = Json.object(o, "magma");
        r.lava = Json.array(o, "lava");
        r.nodes = Json.object(o, "nodes");
        Json.keys(r.nodes, "nodes", "vents");
        for (var e : Json.object(r.nodes, "vents").entrySet()) {
            if (!e.getValue().isJsonObject()) throw new IOException("the nodes of vent \"" + e.getKey() + "\" are not an object");
            for (var n : e.getValue().getAsJsonObject().entrySet()) {
                if (!n.getValue().isJsonPrimitive() || !n.getValue().getAsJsonPrimitive().isString())
                    throw new IOException("node \"" + n.getKey() + "\" of vent \"" + e.getKey() + "\" is not text");
            }
        }
        r.engines = Json.object(o, "engines");
        return r;
    }
}
