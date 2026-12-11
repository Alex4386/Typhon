package me.alex4386.typhon.core.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.settings.Resolved;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Listing, showing and setting values: the settings of a layer ({@code /typhon settings ...}), and
 * the settings and nodes of a volcano or vent ({@code set}). One behaviour per key on every path,
 * the web's included: the web's {@code GET|PATCH config} calls the same methods.
 */
public final class Setter {
    private Setter() {}

    /** A value as typed: {@code inherit} (or -1) follows the layer above; toggles take on/off. */
    static double settingValue(Setting s, String text) throws CommandException {
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.equals("inherit")) return Settings.INHERIT;
        if (s.type == Setting.Type.TOGGLE) {
            if (t.equals("on") || t.equals("true")) return 1;
            if (t.equals("off") || t.equals("false")) return 0;
        }
        if (s.type == Setting.Type.CHOICE) {
            int i = s.choiceIndex(t);
            if (i >= 0) return i;
            throw new CommandException(s.key + " is one of " + String.join(", ", s.choices) + ", or inherit; not " + text);
        }
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            throw new CommandException(s.key + " takes " + (s.type == Setting.Type.TOGGLE ? "on or off" : "a number") + " or inherit, not " + text);
        }
    }

    /** One setting as data. */
    static JsonObject json(Resolved r) {
        JsonObject o = new JsonObject();
        Setting s = r.setting();
        o.addProperty("key", s.key);
        o.addProperty("kind", "setting");
        o.addProperty("type", s.type.name().toLowerCase(Locale.ROOT));
        if (r.unresolved()) o.add("value", null);
        else if (s.type == Setting.Type.CHOICE) o.addProperty("value", s.text(r.value())); // by name, as the web's choices list them
        else o.addProperty("value", r.value());
        o.addProperty("min", s.min);
        o.addProperty("max", s.max);
        o.addProperty("unit", s.unit);
        o.addProperty("description", s.description);
        JsonArray choices = new JsonArray();
        for (String c : s.choices) choices.add(c);
        o.add("choices", choices);
        o.addProperty("source", r.source().name().toLowerCase(Locale.ROOT));
        o.addProperty("inherited", r.inherited());
        o.addProperty("pinned", r.pinned());
        o.addProperty("text", r.describe());
        return o;
    }

    /**
     * {@code [key] [value|inherit]} on a settings layer: lists it, shows one, or sets one.
     *
     * @param only the scope a listed setting must allow, or null for all
     */
    public static Reply layer(SettingsLayer layer, String key, String value, BiFunction<Setting, Double, SetResult> set, Setting.Scope only)
            throws CommandException {
        if (key == null) {
            Reply.Builder b = Reply.of().line("Settings of " + layer + " (inherit follows the layer above):");
            JsonArray list = new JsonArray();
            String group = null;
            for (Resolved r : layer.resolveAll()) {
                if (only != null && r.setting().scope.ordinal() < only.ordinal()) continue;
                String g = r.setting().key.substring(0, r.setting().key.indexOf('.'));
                if (!g.equals(group)) b.line("[" + (group = g) + ".*] settings");
                b.line("  " + r.describe());
                list.add(json(r));
            }
            return b.put("settings", list).build();
        }
        Setting s = Settings.byKey(key);
        if (s == null) throw new CommandException("there is no setting named " + key);
        if (value == null) {
            Resolved r = layer.resolve(s);
            return Reply.of().line(r.describe()).line(s.description).put("setting", json(r)).build();
        }
        SetResult result = set.apply(s, settingValue(s, value));
        if (!result.applied()) throw new CommandException(String.join(" ", result.warnings()));
        Resolved r = layer.resolve(s);
        Reply.Builder b = Reply.of().line(r.describe()).put("setting", json(r));
        for (String w : result.warnings()) b.line("Warning: " + w);
        return b.build();
    }

    // ---- a volcano: settings of volcano scope and volcano nodes ----

    /** {@code /volcano <v> set [key] [value|inherit]}. */
    public static Reply volcano(CommandHost host, WorldVolcano v, String key, String value, Sender sender) throws CommandException {
        if (key == null) {
            Reply.Builder b = Reply.of().line("Settings and nodes of " + v.name() + " (inherit follows the layer above):");
            JsonArray list = new JsonArray();
            synchronized (v.world) {
                String group = null;
                for (Resolved r : v.settings.resolveAll()) {
                    if (r.setting().scope != Setting.Scope.VOLCANO) continue;
                    String g = r.setting().key.substring(0, r.setting().key.indexOf('.'));
                    if (!g.equals(group)) b.line("[" + (group = g) + ".*] settings");
                    b.line("  " + r.describe());
                    list.add(json(r));
                }
                listNodes(host, v, null, ConfigNode.Kind.VOLCANO, b, list);
            }
            return b.put("config", list).build();
        }
        ConfigNode node = ConfigNodes.get(ConfigNode.Kind.VOLCANO, key);
        if (node != null) return node(host, v, null, node, value, sender);
        Setting s = Settings.byKey(key);
        if (s == null) throw new CommandException("there is no setting or volcano node named " + key);
        if (s.scope != Setting.Scope.VOLCANO) throw new CommandException(key + " cannot be set per volcano: /typhon settings world " + key);
        Reply reply = layer(v.settings, key, value, (setting, d) -> {
            synchronized (v.world) {
                if (v.rescales(setting, d)) host.beforeRescale(v);
                return v.set(setting, d);
            }
        }, Setting.Scope.VOLCANO);
        if (value != null) host.changed(v);
        return reply;
    }

    /** {@code /volcano <v> vent <vent> set [key] [value|inherit]}. */
    public static Reply vent(CommandHost host, WorldVolcano v, String vent, String key, String value, Sender sender) throws CommandException {
        if (key == null) {
            Reply.Builder b = Reply.of().line("Nodes of vent " + vent + " of " + v.name() + " (inherit follows the volcano):");
            JsonArray list = new JsonArray();
            synchronized (v.world) {
                listNodes(host, v, vent, ConfigNode.Kind.VENT, b, list);
            }
            return b.put("config", list).build();
        }
        ConfigNode node = ConfigNodes.get(ConfigNode.Kind.VENT, key);
        if (node == null) {
            if (Settings.byKey(key) != null || ConfigNodes.get(ConfigNode.Kind.VOLCANO, key) != null)
                throw new CommandException(key + " belongs to the volcano: /volcano " + v.name() + " set " + key);
            throw new CommandException("there is no vent node named " + key);
        }
        return node(host, v, vent, node, value, sender);
    }

    private static void listNodes(CommandHost host, WorldVolcano v, String vent, ConfigNode.Kind kind, Reply.Builder b, JsonArray list) {
        String group = null;
        for (ConfigNode n : ConfigNodes.all(kind)) {
            JsonObject o = nodeJson(host, v, vent, n);
            if (o == null) continue; // a host engine this host does not have
            if (!n.group().equals(group)) b.line("[" + (group = n.group()) + ".*] " + (kind == ConfigNode.Kind.VENT ? "vent" : "volcano") + " nodes");
            b.line("  " + o.get("text").getAsString());
            list.add(o);
        }
    }

    /** One node as data, or null where this host has no engine for it. */
    public static JsonObject nodeJson(CommandHost host, WorldVolcano v, String vent, ConfigNode n) {
        String value;
        boolean set;
        if (n.owner() == ConfigNode.Owner.CORE) {
            value = v.node(vent, n);
            set = v.nodeSet(vent, n);
        } else {
            value = host.node(v, vent, n);
            if (value == null) return null;
            set = true;
        }
        JsonObject o = new JsonObject();
        o.addProperty("key", n.key());
        o.addProperty("kind", n.kind() == ConfigNode.Kind.VENT ? "vent" : "volcano");
        o.addProperty("type", n.type().name().toLowerCase(Locale.ROOT));
        o.addProperty("value", value);
        o.addProperty("min", n.min());
        o.addProperty("max", n.max());
        o.addProperty("unit", n.unit());
        o.addProperty("description", n.description());
        JsonArray choices = new JsonArray();
        n.choices().forEach(choices::add);
        o.add("choices", choices);
        o.addProperty("source", set ? (n.kind() == ConfigNode.Kind.VENT ? "vent" : "volcano") : n.inherits() != null ? "volcano" : "built-in");
        o.addProperty("inherited", !set);
        o.addProperty("pinned", false);
        String where = set ? (n.kind() == ConfigNode.Kind.VENT ? "set on this vent" : "set on this volcano")
                : n.inherits() != null ? "inherited from " + n.inherits() : "built-in default";
        o.addProperty("text", n.key() + " = " + value + (n.unit().isEmpty() || n.type() == ConfigNode.Type.CHOICE || n.type() == ConfigNode.Type.TOGGLE
                || value.equals("auto") ? "" : " " + n.unit()) + " (" + where + ")");
        return o;
    }

    /** Shows or sets one node. */
    static Reply node(CommandHost host, WorldVolcano v, String vent, ConfigNode n, String value, Sender sender) throws CommandException {
        if (value != null) {
            boolean inherit = value.equalsIgnoreCase("inherit");
            if (inherit && (n.inherits() == null || n.kind() == ConfigNode.Kind.VOLCANO))
                throw new CommandException(n.key() + " has nothing to inherit from; give a value");
            String normal = inherit ? null : n.normalise(value);
            if (n == ConfigNodes.ERUPTION_STYLE && v.mode() == ControlMode.MANUAL)
                throw new CommandException("eruption.style belongs to guided mode; in manual mode a start holds lava.supply on the body under the vent");
            if (n.owner() == ConfigNode.Owner.CORE) {
                synchronized (v.world) {
                    v.node(vent, n, normal);
                }
            } else {
                String error = host.setNode(v, vent, n, inherit ? "inherit" : normal, sender);
                if (error != null) throw new CommandException(error);
            }
            host.changed(v);
        }
        JsonObject o;
        synchronized (v.world) {
            o = nodeJson(host, v, vent, n);
        }
        if (o == null) throw new CommandException(n.key() + " is not simulated on this host");
        return Reply.of().line(o.get("text").getAsString()).line(n.description()).put("node", o).build();
    }

    /** Every setting and node of a volcano and every node of each vent, as the web's {@code config} returns them. */
    public static JsonObject config(CommandHost host, WorldVolcano v) {
        JsonObject o = new JsonObject();
        JsonArray volcano = new JsonArray();
        Map<String, JsonArray> vents = new LinkedHashMap<>();
        synchronized (v.world) {
            for (Resolved r : v.settings.resolveAll()) if (r.setting().scope == Setting.Scope.VOLCANO) volcano.add(json(r));
            for (ConfigNode n : ConfigNodes.all(ConfigNode.Kind.VOLCANO)) {
                JsonObject j = nodeJson(host, v, null, n);
                if (j != null) volcano.add(j);
            }
            for (WorldVolcano.Vent vent : v.vents()) {
                JsonArray list = new JsonArray();
                for (ConfigNode n : ConfigNodes.all(ConfigNode.Kind.VENT)) {
                    JsonObject j = nodeJson(host, v, vent.name(), n);
                    if (j != null) list.add(j);
                }
                vents.put(vent.name(), list);
            }
        }
        o.add("volcano", volcano);
        JsonObject vo = new JsonObject();
        vents.forEach(vo::add);
        o.add("vents", vo);
        return o;
    }

    static List<String> keysOf(ConfigNode.Kind kind) {
        return ConfigNodes.all(kind).stream().map(ConfigNode::key).toList();
    }
}
