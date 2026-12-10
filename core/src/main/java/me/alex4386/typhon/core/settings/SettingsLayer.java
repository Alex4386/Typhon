package me.alex4386.typhon.core.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import me.alex4386.typhon.core.settings.Setting.Apply;
import me.alex4386.typhon.core.settings.Setting.Scope;

/**
 * One layer of settings: only the values overridden here. The chain is built-in defaults (code),
 * global, world, volcano; a value that is not overridden is looked up in the parent on every call,
 * so it follows the parent live. Nothing is copied when a layer is created.
 *
 * <p>The one exception is the pin. A {@link Apply#PINNED} setting defines the geometry a volcano's
 * stored state is in, so {@link #pinAll()} writes the effective values into the volcano when it is
 * created, and later changes above it reach new volcanoes only.
 *
 * <p>Reads are allocation free and safe from any thread; writes belong to one thread at a time.
 */
public final class SettingsLayer {
    /** BUILT_IN is not a layer object: it is what a {@link Resolved} names when nothing overrides. */
    public enum Level { BUILT_IN, GLOBAL, WORLD, VOLCANO }

    public final Level level;
    private final SettingsLayer parent;
    private volatile String name;
    private volatile WorldProfile world;
    /** Overrides by setting ordinal; NaN = not set here. May be shorter than the registry. */
    private volatile double[] values = new double[0];
    /** Pins by setting ordinal (volcano layers only). */
    private volatile double[] pins = new double[0];
    private final List<SettingsLayer> children = new CopyOnWriteArrayList<>();
    private final List<Consumer<Setting>> listeners = new CopyOnWriteArrayList<>();

    /**
     * @param level GLOBAL (no parent), WORLD or VOLCANO (parent of a higher level)
     * @param name shown in listings and warnings: the world or volcano name
     * @param parent the layer above; null only for GLOBAL
     * @param world what is known of the world, or null to use the parent's (a volcano uses its world's)
     */
    public SettingsLayer(Level level, String name, SettingsLayer parent, WorldProfile world) {
        if (level == Level.BUILT_IN) throw new IllegalArgumentException("the built-in defaults are not a layer");
        if (level == Level.GLOBAL ? parent != null : parent == null || parent.level.ordinal() >= level.ordinal())
            throw new IllegalArgumentException("a " + level + " layer cannot sit under "
                    + (parent == null ? "nothing" : parent.level.toString()));
        this.level = level;
        this.name = name;
        this.parent = parent;
        this.world = world;
        if (parent != null) parent.children.add(this);
    }

    public String name() {
        return name;
    }

    public void rename(String name) {
        this.name = name;
    }

    public SettingsLayer parent() {
        return parent;
    }

    /** Removes this layer from its parent (a deleted volcano, an unloaded world). */
    public void detach() {
        if (parent != null) parent.children.remove(this);
    }

    /** What is known of this layer's world; {@link WorldProfile#NONE} above the world layer. */
    public WorldProfile profile() {
        for (SettingsLayer l = this; l != null; l = l.parent) {
            WorldProfile p = l.world;
            if (p != null) return p;
        }
        return WorldProfile.NONE;
    }

    /** Replaces the world profile (the lava level was observed). Derived defaults follow at once. */
    public void profile(WorldProfile world) {
        this.world = world;
        for (Setting s : Settings.all()) if (s.derived) fire(s);
    }

    // ---- reading --------------------------------------------------------------------------------

    /**
     * The effective value here.
     *
     * @throws UnresolvedSettingException when nothing sets it and the default cannot be derived
     */
    public double get(Setting s) {
        double v = getOrNaN(s);
        if (v != v) throw new UnresolvedSettingException(s, describe(), Settings.whyUnresolved(s, this));
        return v;
    }

    /** {@link #get} as a switch. */
    public boolean enabled(Setting s) {
        return get(s) != 0;
    }

    /** The effective value here, or NaN when it is unresolved. */
    public double getOrNaN(Setting s) {
        int i = ordinal(s);
        for (SettingsLayer l = this; l != null; l = l.parent) {
            double v = l.own(i);
            if (v == v) return v;
        }
        return s.builtIn.value(profile(), this);
    }

    /** The value and where it comes from. Never throws: see {@link Resolved#unresolved()}. */
    public Resolved resolve(Setting s) {
        int i = ordinal(s);
        double parentValue = parent != null ? parent.getOrNaN(s) : s.builtIn.value(profile(), this);
        for (SettingsLayer l = this; l != null; l = l.parent) {
            double v = l.own(i);
            if (v == v) return new Resolved(s, v, l.level, l.name, at(l.pins, i) == v && at(l.values, i) != v,
                    l != this, parentValue);
        }
        return new Resolved(s, s.builtIn.value(profile(), this), Level.BUILT_IN, "built-in", false, true,
                parentValue);
    }

    /** {@link #resolve} for every registered setting, in registration order. */
    public List<Resolved> resolveAll() {
        List<Resolved> out = new ArrayList<>();
        for (Setting s : Settings.all()) out.add(resolve(s));
        return out;
    }

    /** Whether this layer itself overrides the setting (a pin is not an override). */
    public boolean overrides(Setting s) {
        double v = at(values, ordinal(s));
        return v == v;
    }

    public boolean pinned(Setting s) {
        double v = at(pins, ordinal(s));
        return v == v;
    }

    // ---- writing --------------------------------------------------------------------------------

    /**
     * Overrides the setting here; {@link Settings#INHERIT} (-1) removes the override so the value
     * follows the parent again.
     *
     * <p>A PINNED setting on a volcano is a re-scale: the pin is replaced (-1 re-pins to what the
     * parent says now) and the result warns that the host has to freeze that volcano's lava first.
     * A PINNED setting on the global or world layer is applied and the result lists the volcanoes
     * that keep their value.
     */
    public SetResult set(Setting s, double value) {
        int i = ordinal(s);
        boolean inherit = value == Settings.INHERIT;
        if (!inherit) {
            if (level.ordinal() - 1 > s.scope.ordinal())
                return SetResult.refused(s.key + " can only be set on the "
                        + (s.scope == Scope.GLOBAL ? "global layer" : "global or world layer"));
            String problem = s.check(value);
            if (problem != null) return SetResult.refused(s.key + " " + problem);
        }
        double before = getOrNaN(s);
        if (level == Level.VOLCANO && pinsHere(s)) {
            if (inherit) {
                if (!pinned(s)) return SetResult.ok(); // nothing pinned yet: it follows the parent anyway
                value = parent.getOrNaN(s);
                if (value != value) return SetResult.refused(s.key + " has no value to inherit: "
                        + new UnresolvedSettingException(s, parent.describe(), Settings.whyUnresolved(s, parent)).getMessage());
            }
            pins = with(pins, i, value);
            if (value == before) return SetResult.ok();
            fire(s);
            return new SetResult(true, List.of(describe() + " is re-scaled: " + s.key + " " + Setting.format(before)
                    + " -> " + Setting.format(value) + ". Its molten lava is frozen and its stored state is read"
                    + " in the new geometry"));
        }
        if (inherit && !overrides(s)) return SetResult.ok();
        values = with(values, i, inherit ? Double.NaN : value);
        double after = getOrNaN(s);
        if (after == before || (after != after && before != before)) return SetResult.ok();
        List<String> warnings = List.of();
        if (s.apply == Apply.PINNED) {
            List<String> kept = new ArrayList<>();
            collectPinned(s, kept);
            if (!kept.isEmpty()) {
                Collections.sort(kept);
                warnings = List.of(kept.size() + " existing volcano" + (kept.size() == 1 ? " keeps its" : "es keep their")
                        + " value (" + String.join(", ", kept) + "); new volcanoes use the new one");
            }
        }
        fire(s);
        return new SetResult(true, warnings);
    }

    /**
     * Writes the effective value of every volcano-pinned setting into this volcano. Called once,
     * when the volcano is created. Nothing is pinned if one of them is unresolved, or is a value the
     * setting does not accept (a derived default is not range-checked where it is derived): what is
     * pinned is written to disk and read back strictly.
     *
     * @throws UnresolvedSettingException when a length or the datum needs an explicit value first
     */
    public void pinAll() {
        requireVolcano();
        double[] next = pins.clone();
        for (Setting s : Settings.all()) {
            if (!pinsHere(s) || pinned(s)) continue;
            double value = get(s);
            String problem = s.check(value);
            if (problem != null)
                throw new UnresolvedSettingException(s, describe(), "what the world gives, " + Setting.format(value) + ", " + problem);
            next = with(next, s.ordinal, value);
        }
        pins = next;
    }

    /** Pins one value. Volcano layers only, volcano-pinned settings only. */
    public void pin(Setting s, double value) {
        requireVolcano();
        if (!pinsHere(s)) throw new IllegalArgumentException(s.key + " is not pinned per volcano");
        String problem = s.check(value);
        if (problem != null) throw new IllegalArgumentException(s.key + " " + problem);
        pins = with(pins, ordinal(s), value);
    }

    /** What to persist as overrides: nothing else of a layer is written. Registration order. */
    public Map<String, Double> overrides() {
        return export(values);
    }

    /** What to persist as pins (volcano layers; empty elsewhere). */
    public Map<String, Double> pins() {
        return export(pins);
    }

    /**
     * Replaces this layer's overrides with the persisted ones. Strict: an unknown key, a value out
     * of range, -1, or a key this layer may not hold fails the whole load and changes nothing.
     */
    public void load(Map<String, Double> overrides) {
        double[] next = new double[0];
        for (Map.Entry<String, Double> e : overrides.entrySet()) {
            Setting s = known(e.getKey(), e.getValue(), false);
            if (level.ordinal() - 1 > s.scope.ordinal())
                throw new IllegalArgumentException(s.key + " cannot be set on a " + level + " layer");
            if (level == Level.VOLCANO && pinsHere(s))
                throw new IllegalArgumentException(s.key + " is a pin of a volcano, not an override");
            next = with(next, s.ordinal, e.getValue());
        }
        values = next;
    }

    /**
     * Replaces this volcano's pins with the persisted ones. As strict as {@link #load}, except that
     * -1 is a value like any other: a pin is never "follow the parent" (a datum can be at Y -1).
     */
    public void loadPins(Map<String, Double> persisted) {
        requireVolcano();
        double[] next = new double[0];
        for (Map.Entry<String, Double> e : persisted.entrySet()) {
            Setting s = known(e.getKey(), e.getValue(), true);
            if (!pinsHere(s)) throw new IllegalArgumentException(s.key + " is not pinned per volcano");
            next = with(next, s.ordinal, e.getValue());
        }
        pins = next;
    }

    /**
     * Calls {@code listener} whenever the effective value of a setting may have changed here: it was
     * set on this layer or on an ancestor that this layer follows for it, or the world profile
     * changed under a derived default. The listener gets the setting that was written; one that
     * cares about a derived setting also watches its inputs.
     */
    public void onChange(Consumer<Setting> listener) {
        listeners.add(listener);
    }

    @Override
    public String toString() {
        return describe();
    }

    // ---- internals ------------------------------------------------------------------------------

    /** "world "overworld"", for messages. */
    String describe() {
        return level.name().toLowerCase(java.util.Locale.ROOT) + " \"" + name + "\"";
    }

    /** Whether this setting is held as a pin by a volcano (a pinned setting a volcano may hold). */
    private static boolean pinsHere(Setting s) {
        return s.apply == Apply.PINNED && s.scope == Scope.VOLCANO;
    }

    private static int ordinal(Setting s) {
        if (s.ordinal < 0) throw new IllegalArgumentException("setting is not registered: " + s.key);
        return s.ordinal;
    }

    private static double at(double[] array, int i) {
        return i < array.length ? array[i] : Double.NaN;
    }

    private double own(int i) {
        double[] a = values;
        if (i < a.length) {
            double v = a[i];
            if (v == v) return v;
        }
        a = pins;
        return i < a.length ? a[i] : Double.NaN;
    }

    /** Copy on write, so a reader on another thread never sees a half-grown array. */
    private static double[] with(double[] array, int i, double value) {
        int length = Math.max(array.length, Math.max(i + 1, Settings.count()));
        double[] next = Arrays.copyOf(array, length);
        if (length > array.length) Arrays.fill(next, array.length, length, Double.NaN);
        next[i] = value;
        return next;
    }

    private static Map<String, Double> export(double[] array) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (int i = 0; i < array.length; i++) if (array[i] == array[i]) out.put(Settings.at(i).key, array[i]);
        return out;
    }

    private static Setting known(String key, Double value, boolean pin) {
        Setting s = Settings.byKey(key);
        if (s == null) throw new IllegalArgumentException("unknown setting: " + key);
        if (value == null) throw new IllegalArgumentException(key + " has no value");
        if (!pin && value == Settings.INHERIT) throw new IllegalArgumentException(key + ": -1 is not stored; leave the key out");
        String problem = s.check(value);
        if (problem != null) throw new IllegalArgumentException(key + " " + problem);
        return s;
    }

    private void requireVolcano() {
        if (level != Level.VOLCANO) throw new IllegalStateException("only a volcano holds pins");
    }

    /** Volcanoes below this layer that follow it for {@code s} and already have their geometry pinned. */
    private void collectPinned(Setting s, List<String> out) {
        for (SettingsLayer child : children) {
            if (child.level == Level.VOLCANO) {
                if (pinsHere(s) ? child.pinned(s) : child.pins().size() > 0) out.add(child.name);
            } else if (!child.overrides(s)) {
                child.collectPinned(s, out);
            }
        }
    }

    private void fire(Setting s) {
        for (Consumer<Setting> listener : listeners) listener.accept(s);
        int i = s.ordinal;
        for (SettingsLayer child : children) {
            double v = child.own(i);
            if (v != v) child.fire(s);
        }
    }
}
