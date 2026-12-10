package me.alex4386.plugin.typhon.volcano.vent;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.settings.Resolved;
import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Single source of truth for vent configuration nodes.
 * Used by both the in-game command handler and the web API.
 */
public class VolcanoVentConfigNodeManager {

    public enum NodeType { INT, FLOAT, DOUBLE, BOOLEAN, ENUM, STRING }

    public static class NodeInfo {
        public final String key;
        public final NodeType type;
        public final Double min;
        public final Double max;
        public final String[] options;
        /** The setting of the core's registry this node shows on the volcano's layer, or null. */
        public final Setting setting;
        private final Function<VolcanoVent, Object> getter;
        private final BiFunction<VolcanoVent, String, String> setter;

        private NodeInfo(String key, NodeType type, Double min, Double max, String[] options,
                         Function<VolcanoVent, Object> getter,
                         BiFunction<VolcanoVent, String, String> setter, Setting setting) {
            this.setting = setting;
            this.key = key;
            this.type = type;
            this.min = min;
            this.max = max;
            this.options = options;
            this.getter = getter;
            this.setter = setter;
        }

        public Object getValue(VolcanoVent vent) {
            return getter.apply(vent);
        }

        /** Returns null on success, or an error message. */
        public String setValue(VolcanoVent vent, String value) {
            return setter.apply(vent, value);
        }

        /** For a setting: its value with its unit and where it comes from, as one line. Null for other nodes. */
        public String describe(VolcanoVent vent) {
            return setting == null ? null : vent.volcano.core.settings.resolve(setting).describe();
        }

        @SuppressWarnings("unchecked")
        public JSONObject toJson(VolcanoVent vent) {
            JSONObject node = new JSONObject();
            node.put("key", key);
            node.put("type", type.name().toLowerCase());
            node.put("value", getter.apply(vent));
            if (setting != null) {
                // where the value comes from: this volcano, its world, the server, or the built-in default
                Resolved resolved = vent.volcano.core.settings.resolve(setting);
                node.put("source", resolved.source().name().toLowerCase(java.util.Locale.ROOT));
                node.put("inherited", resolved.inherited());
                node.put("pinned", resolved.pinned());
                node.put("unit", setting.unit);
                node.put("description", resolved.describe());
            }
            if (min != null) node.put("min", min);
            if (max != null) node.put("max", max);
            if (options != null) {
                JSONArray opts = new JSONArray();
                for (String opt : options) opts.add(opt);
                node.put("options", opts);
            }
            return node;
        }
    }

    // ── Builder ─────────────────────────────────────────────────────────

    private static class Builder {
        private final String key;
        private final NodeType type;
        private Double min;
        private Double max;
        private String[] options;
        private Function<VolcanoVent, Object> getter;
        private BiFunction<VolcanoVent, String, String> setter;
        private Setting setting;

        Builder(String key, NodeType type) {
            this.key = key;
            this.type = type;
        }

        Builder range(double min, double max) { this.min = min; this.max = max; return this; }
        Builder options(String[] options) { this.options = options; return this; }
        Builder get(Function<VolcanoVent, Object> getter) { this.getter = getter; return this; }
        Builder set(BiFunction<VolcanoVent, String, String> setter) { this.setter = setter; return this; }

        Builder setting(Setting setting) { this.setting = setting; return this; }

        NodeInfo build() {
            return new NodeInfo(key, type, min, max, options, getter, setter, setting);
        }
    }

    private static Builder node(String key, NodeType type) {
        return new Builder(key, type);
    }

    // ── Setter helpers ──────────────────────────────────────────────────

    private static BiFunction<VolcanoVent, String, String> setInt(java.util.function.ObjIntConsumer<VolcanoVent> consumer) {
        return (v, s) -> { consumer.accept(v, Integer.parseInt(s)); return null; };
    }

    private static BiFunction<VolcanoVent, String, String> setFloat(java.util.function.BiConsumer<VolcanoVent, Float> consumer) {
        return (v, s) -> { consumer.accept(v, Float.parseFloat(s)); return null; };
    }

    private static BiFunction<VolcanoVent, String, String> setDouble(java.util.function.BiConsumer<VolcanoVent, Double> consumer) {
        return (v, s) -> { consumer.accept(v, Double.parseDouble(s)); return null; };
    }

    private static BiFunction<VolcanoVent, String, String> setBool(java.util.function.BiConsumer<VolcanoVent, Boolean> consumer) {
        return (v, s) -> { consumer.accept(v, Boolean.parseBoolean(s)); return null; };
    }

    /** What the last successful change of a setting node on this thread warned of; taken by whoever shows it. */
    private static final ThreadLocal<List<String>> WARNINGS = ThreadLocal.withInitial(List::of);

    /** The warnings of the last setting change made on this thread (a re-scale froze the lava, ...), once. */
    public static List<String> takeWarnings() {
        List<String> warnings = WARNINGS.get();
        WARNINGS.remove();
        return warnings;
    }

    /**
     * A setting of the core's registry on the volcano's layer: shows the value in effect and where it
     * comes from ({@link NodeInfo#describe}), takes a number or -1 (follow the world again; for a pinned
     * scale: pin what the world says now). A pinned scale is a re-scale: the volcano's lava is frozen first.
     */
    private static NodeInfo settingNode(Setting setting) {
        return node(setting.key, setting.type == Setting.Type.NUMBER ? NodeType.DOUBLE
                : setting.type == Setting.Type.INTEGER ? NodeType.INT : NodeType.BOOLEAN)
                .setting(setting)
                .get(v -> {
                    double value = v.volcano.core.settings.getOrNaN(setting);
                    if (setting.type == Setting.Type.TOGGLE) return value != 0;
                    return Double.isNaN(value) ? null : setting.type == Setting.Type.INTEGER ? (Object) (long) value : (Object) value;
                })
                .set((v, s) -> {
                    double value = setting.type != Setting.Type.TOGGLE ? Double.parseDouble(s)
                            : s.equals("-1") ? Settings.INHERIT : Boolean.parseBoolean(s) ? 1 : 0;
                    // a re-scale freezes the volcano's lava; here, so that it becomes the plugin's rock and is
                    // counted. Only a real one: -1 where the pin already is what the world says changes nothing.
                    boolean rescales;
                    synchronized (v.volcano.runtime()) {
                        rescales = v.volcano.core.rescales(setting, value);
                    }
                    if (rescales) for (VolcanoVent vent : v.volcano.manager.getVents()) vent.lavaFlow.cooldownAll();
                    SetResult result;
                    synchronized (v.volcano.runtime()) {
                        result = v.volcano.core.set(setting, value);
                    }
                    if (!result.applied()) return String.join(" ", result.warnings());
                    WARNINGS.set(result.warnings());
                    return null;
                }).build();
    }

    // ── Node registry ───────────────────────────────────────────────────

    private static final String[] ERUPTION_STYLES;
    private static final String[] VENT_TYPES;
    static {
        VolcanoEruptStyle[] values = VolcanoEruptStyle.values();
        ERUPTION_STYLES = new String[values.length];
        for (int i = 0; i < values.length; i++) ERUPTION_STYLES[i] = values[i].toString();

        VolcanoVentType[] vtValues = VolcanoVentType.values();
        VENT_TYPES = new String[vtValues.length];
        for (int i = 0; i < vtValues.length; i++) VENT_TYPES[i] = vtValues[i].toString();
    }

    private static final Map<String, NodeInfo> NODES;
    static {
        Map<String, NodeInfo> m = new LinkedHashMap<>();

        // ── erupt ──
        m.put("erupt:style", node("erupt:style", NodeType.ENUM).options(ERUPTION_STYLES)
                .get(v -> v.erupt != null && v.erupt.getStyle() != null ? v.erupt.getStyle().toString() : "UNKNOWN")
                .set((v, s) -> {
                    VolcanoEruptStyle style = VolcanoEruptStyle.getVolcanoEruptStyle(s);
                    if (style == null) return "Unknown eruption style: " + s;
                    v.erupt.setStyle(style);
                    v.erupt.autoConfig();
                    return null;
                }).build());

        // ── lavaflow ──
        // effusion rate of a manual eruption (m³/s); 0 or less = the typical rate of the eruption style
        m.put("lavaflow:supply", node("lavaflow:supply", NodeType.DOUBLE)
                .get(v -> v.lavaFlow != null ? v.lavaFlow.settings.supplyM3PerS : 0.0)
                .set(setDouble((v, d) -> v.lavaFlow.settings.supplyM3PerS = d)).build());

        m.put("lavaflow:silicateLevel", node("lavaflow:silicateLevel", NodeType.DOUBLE).range(0.3, 0.9)
                .get(v -> v.lavaFlow != null ? v.lavaFlow.settings.silicateLevel : 0.0)
                .set(setDouble((v, d) -> v.lavaFlow.settings.silicateLevel = Math.min(0.9, Math.max(0.3, d)))).build());

        m.put("lavaflow:gasContent", node("lavaflow:gasContent", NodeType.DOUBLE).range(0.0, 1.0)
                .get(v -> v.lavaFlow != null ? v.lavaFlow.settings.gasContent : 0.0)
                .set(setDouble((v, d) -> v.lavaFlow.settings.gasContent = Math.min(1.0, Math.max(0.0, d)))).build());

        m.put("lavaflow:usePouredLava", node("lavaflow:usePouredLava", NodeType.BOOLEAN)
                .get(v -> v.lavaFlow != null && v.lavaFlow.settings.usePouredLava)
                .set(setBool((v, b) -> v.lavaFlow.settings.usePouredLava = b)).build());

        m.put("lavaflow:allowPickUp", node("lavaflow:allowPickUp", NodeType.BOOLEAN)
                .get(v -> v.lavaFlow != null && v.lavaFlow.settings.allowPickUp)
                .set(setBool((v, b) -> v.lavaFlow.settings.allowPickUp = b)).build());

        // ── bombs ──
        m.put("bombs:explosionPower:min", node("bombs:explosionPower:min", NodeType.FLOAT)
                .get(v -> v.bombs != null ? v.bombs.minBombPower : 0f)
                .set(setFloat((v, f) -> v.bombs.minBombPower = f)).build());

        m.put("bombs:explosionPower:max", node("bombs:explosionPower:max", NodeType.FLOAT)
                .get(v -> v.bombs != null ? v.bombs.maxBombPower : 0f)
                .set(setFloat((v, f) -> v.bombs.maxBombPower = f)).build());

        m.put("bombs:radius:min", node("bombs:radius:min", NodeType.INT)
                .get(v -> v.bombs != null ? v.bombs.minBombRadius : 0)
                .set(setInt((v, i) -> v.bombs.minBombRadius = i)).build());

        m.put("bombs:radius:max", node("bombs:radius:max", NodeType.INT)
                .get(v -> v.bombs != null ? v.bombs.maxBombRadius : 0)
                .set(setInt((v, i) -> v.bombs.maxBombRadius = i)).build());

        m.put("bombs:delay", node("bombs:delay", NodeType.INT)
                .get(v -> v.bombs != null ? v.bombs.bombDelay : 0)
                .set(setInt((v, i) -> v.bombs.bombDelay = i)).build());

        m.put("bombs:baseY", node("bombs:baseY", NodeType.INT)
                .get(v -> v.bombs != null ? v.bombs.baseY : 0)
                .set((v, s) -> {
                    if ("reset".equalsIgnoreCase(s)) v.bombs.resetBaseY();
                    else v.bombs.baseY = Integer.parseInt(s);
                    return null;
                }).build());

        // ── explosion ──
        m.put("explosion:bombs:min", node("explosion:bombs:min", NodeType.INT)
                .get(v -> v.explosion != null ? v.explosion.settings.minBombCount : 0)
                .set(setInt((v, i) -> v.explosion.settings.minBombCount = i)).build());

        m.put("explosion:bombs:max", node("explosion:bombs:max", NodeType.INT)
                .get(v -> v.explosion != null ? v.explosion.settings.maxBombCount : 0)
                .set(setInt((v, i) -> v.explosion.settings.maxBombCount = i)).build());

        m.put("explosion:scheduler:size", node("explosion:scheduler:size", NodeType.INT)
                .get(v -> v.explosion != null ? v.explosion.settings.explosionSize : 0)
                .set(setInt((v, i) -> v.explosion.settings.explosionSize = i)).build());

        m.put("explosion:scheduler:damagingSize", node("explosion:scheduler:damagingSize", NodeType.INT)
                .get(v -> v.explosion != null ? v.explosion.settings.damagingExplosionSize : 0)
                .set(setInt((v, i) -> v.explosion.settings.damagingExplosionSize = i)).build());

        // ── vent ──
        m.put("vent:craterRadius", node("vent:craterRadius", NodeType.INT)
                .get(v -> v.craterRadius)
                .set((v, s) -> { v.setRadius(Integer.parseInt(s)); v.flushCache(); return null; }).build());

        m.put("vent:type", node("vent:type", NodeType.ENUM).options(VENT_TYPES)
                .get(v -> v.getType() != null ? v.getType().toString() : "UNKNOWN")
                .set((v, s) -> { v.setType(VolcanoVentType.fromString(s)); v.flushCache(); return null; }).build());

        m.put("vent:fissureLength", node("vent:fissureLength", NodeType.INT)
                .get(v -> v.fissureLength)
                .set((v, s) -> { v.fissureLength = Integer.parseInt(s); v.flushCache(); return null; }).build());

        m.put("vent:fissureAngle", node("vent:fissureAngle", NodeType.DOUBLE)
                .get(v -> v.fissureAngle)
                .set((v, s) -> { v.fissureAngle = Double.parseDouble(s); v.flushCache(); return null; }).build());

        // ── succession ──
        m.put("succession:enable", node("succession:enable", NodeType.BOOLEAN)
                .get(v -> v.enableSuccession)
                .set(setBool((v, b) -> v.enableSuccession = b)).build());

        m.put("succession:probability", node("succession:probability", NodeType.DOUBLE)
                .get(v -> v.successionProbability)
                .set(setDouble((v, d) -> v.successionProbability = d)).build());

        m.put("succession:treeProbability", node("succession:treeProbability", NodeType.DOUBLE)
                .get(v -> v.successionTreeProbability)
                .set(setDouble((v, d) -> v.successionTreeProbability = d)).build());

        // ── ash ──i
        m.put("ash:fullPyroclasticFlowProbability", node("ash:fullPyroclasticFlowProbability", NodeType.DOUBLE)
                .get(v -> v.fullPyroclasticFlowProbability)
                .set(setDouble((v, d) -> v.fullPyroclasticFlowProbability = d)).build());

        // ── magma system and scale (one per volcano, reachable through any of its vents) ──
        m.put("autostart:enable", node("autostart:enable", NodeType.BOOLEAN)
                .get(v -> v.volcano.autoStart.canAutoStart())
                .set(setBool((v, b) -> v.volcano.autoStart.setEnabled(b))).build());

        m.put("magma:supplySilicaWt", node("magma:supplySilicaWt", NodeType.DOUBLE).range(40, 78)
                .get(v -> v.volcano.autoStart.supply().silicaWt())
                .set(setDouble((v, d) -> {
                    v.volcano.autoStart.tune();
                    Magma s = v.volcano.autoStart.supply();
                    v.volcano.autoStart.setSupplyMagma(Math.clamp(d, 40, 78), s.temperatureC(), s.waterWt());
                })).build());

        m.put("magma:supplyTemperatureC", node("magma:supplyTemperatureC", NodeType.DOUBLE)
                .get(v -> v.volcano.autoStart.supply().temperatureC())
                .set(setDouble((v, d) -> {
                    v.volcano.autoStart.tune();
                    Magma s = v.volcano.autoStart.supply();
                    v.volcano.autoStart.setSupplyMagma(s.silicaWt(), d, s.waterWt());
                })).build());

        m.put("magma:supplyWaterWt", node("magma:supplyWaterWt", NodeType.DOUBLE).range(0, 10)
                .get(v -> v.volcano.autoStart.supply().waterWt())
                .set(setDouble((v, d) -> {
                    v.volcano.autoStart.tune();
                    Magma s = v.volcano.autoStart.supply();
                    v.volcano.autoStart.setSupplyMagma(s.silicaWt(), s.temperatureC(), Math.clamp(d, 0, 10));
                })).build());

        // every numeric field of MagmaSystemConfig, named as in the code (the name carries the unit)
        for (Field field : VolcanoAutoStart.tunables()) {
            String key = "magma:" + field.getName();
            m.put(key, node(key, NodeType.DOUBLE)
                    .get(v -> {
                        try {
                            return field.getDouble(v.volcano.autoStart.driver.config);
                        } catch (IllegalAccessException e) {
                            return null;
                        }
                    })
                    .set((v, s) -> {
                        try {
                            field.setDouble(v.volcano.autoStart.tune(), Double.parseDouble(s));
                            return null;
                        } catch (IllegalAccessException e) {
                            return e.getMessage();
                        }
                    }).build());
        }

        // every setting of the core's registry that a volcano may hold, under its registry key
        for (Setting setting : Settings.all()) {
            if (setting.scope == Setting.Scope.VOLCANO) m.put(setting.key, settingNode(setting));
        }

        NODES = Collections.unmodifiableMap(m);
    }

    // ── Public API ──────────────────────────────────────────────────────

    public static Map<String, NodeInfo> getAll() {
        return NODES;
    }

    public static List<String> getKeys() {
        return List.copyOf(NODES.keySet());
    }

    public static NodeInfo getInfo(String key) {
        return NODES.get(key);
    }

    public static Object getValue(VolcanoVent vent, String key) {
        NodeInfo info = NODES.get(key);
        return info != null ? info.getValue(vent) : null;
    }

    public static String setValue(VolcanoVent vent, String key, String value) {
        NodeInfo info = NODES.get(key);
        if (info == null) return "Unknown config node: " + key;
        return info.setValue(vent, value);
    }

    public static JSONObject toJson(VolcanoVent vent, String key) {
        NodeInfo info = NODES.get(key);
        if (info == null) return null;
        return info.toJson(vent);
    }

    @SuppressWarnings("unchecked")
    public static JSONArray allToJson(VolcanoVent vent) {
        JSONArray arr = new JSONArray();
        for (NodeInfo info : NODES.values()) {
            try {
                arr.add(info.toJson(vent));
            } catch (Exception ignored) {}
        }
        return arr;
    }
}
