package me.alex4386.typhon.core.settings;

/**
 * One tunable. Registered once in {@link Settings}; engines of later stages register their own.
 * A setting has no value of its own: values live in {@link SettingsLayer}s.
 */
public final class Setting {
    /** A toggle is 0 or 1; an integer has no fraction (a block Y); a choice is the index of one of {@link #choices}. */
    public enum Type { NUMBER, INTEGER, TOGGLE, CHOICE }

    /**
     * LIVE: read at the start of every step, a change is felt on the next one. PINNED: defines the
     * geometry a volcano's stored state is in, so a volcano keeps the value it was created with.
     */
    public enum Apply { LIVE, PINNED }

    /** The lowest layer that may override the setting. */
    public enum Scope { GLOBAL, WORLD, VOLCANO }

    /** The built-in default: a constant, or derived from the world and from other settings. */
    public interface Derivation {
        /**
         * @param world what is known of the world of the layer asked; every field may be unknown
         * @param at the layer asked, for defaults that depend on other settings
         * @return the default, or NaN when it cannot be derived here
         */
        double value(WorldProfile world, SettingsLayer at);
    }

    public final String key;
    public final Type type;
    public final Apply apply;
    public final Scope scope;
    /** Valid range of an explicit value, both ends included. */
    public final double min, max;
    public final String unit, description;
    public final Derivation builtIn;
    /** True when the built-in default depends on the world or on other settings. */
    public final boolean derived;
    /** The built-in default as text, for listings and the docs ("10", "auto: sea level"). */
    public final String defaultText;
    /** The names of a CHOICE's values, by index; empty for other types. */
    public final java.util.List<String> choices;

    /** Index into every layer's value array; set by {@link Settings#register}. */
    int ordinal = -1;

    private Setting(String key, Type type, Apply apply, Scope scope, double min, double max, String unit,
                    String description, Derivation builtIn, boolean derived, String defaultText) {
        this(key, type, apply, scope, min, max, unit, description, builtIn, derived, defaultText, java.util.List.of());
    }

    private Setting(String key, Type type, Apply apply, Scope scope, double min, double max, String unit,
                    String description, Derivation builtIn, boolean derived, String defaultText, java.util.List<String> choices) {
        if (key == null || !key.matches("[a-z][A-Za-z0-9]*(\\.[a-z][A-Za-z0-9]*)+"))
            throw new IllegalArgumentException("setting key must look like group.name: " + key);
        if (!(min <= max)) throw new IllegalArgumentException(key + ": empty range");
        this.key = key;
        this.type = type;
        this.apply = apply;
        this.scope = scope;
        this.min = min;
        this.max = max;
        this.unit = unit;
        this.description = description;
        this.builtIn = builtIn;
        this.derived = derived;
        this.defaultText = defaultText;
        this.choices = java.util.List.copyOf(choices);
    }

    /** A number with a constant default. */
    public static Setting number(String key, Apply apply, Scope scope, double min, double max, double builtIn,
                                 String unit, String description) {
        Setting s = new Setting(key, Type.NUMBER, apply, scope, min, max, unit, description,
                (world, at) -> builtIn, false, format(builtIn));
        String problem = s.check(builtIn);
        if (problem != null) throw new IllegalArgumentException(key + ": default " + problem);
        return s;
    }

    /** A number or integer whose default is derived; {@code defaultText} says how, starting with "auto". */
    public static Setting derived(String key, Type type, Apply apply, Scope scope, double min, double max,
                                  Derivation builtIn, String defaultText, String unit, String description) {
        if (type == Type.TOGGLE) throw new IllegalArgumentException(key + ": a toggle has a constant default");
        return new Setting(key, type, apply, scope, min, max, unit, description, builtIn, true, defaultText);
    }

    /** An on/off switch. Always LIVE. */
    public static Setting toggle(String key, Scope scope, boolean builtIn, String description) {
        double value = builtIn ? 1 : 0;
        return new Setting(key, Type.TOGGLE, Apply.LIVE, scope, 0, 1, "toggle", description,
                (world, at) -> value, false, builtIn ? "1 (on)" : "0 (off)");
    }

    /**
     * One of a list of named values, stored as its index. Its default is the first; {@code defaultText}
     * says what that first value means.
     */
    public static Setting choice(String key, Apply apply, Scope scope, java.util.List<String> choices, String defaultText, String description) {
        if (choices.isEmpty()) throw new IllegalArgumentException(key + ": a choice needs values");
        return new Setting(key, Type.CHOICE, apply, scope, 0, choices.size() - 1, "choice", description, (world, at) -> 0, false,
                defaultText, choices);
    }

    /** The index of a CHOICE's value of that name (any case), or -1. */
    public int choiceIndex(String name) {
        for (int i = 0; i < choices.size(); i++) if (choices.get(i).equalsIgnoreCase(name.trim())) return i;
        return -1;
    }

    /** A value as shown: a choice's name, otherwise {@link #format}. */
    public String text(double value) {
        if (type == Type.CHOICE && value == Math.rint(value) && value >= 0 && value < choices.size()) return choices.get((int) value);
        return format(value);
    }

    /** Why {@code value} is not acceptable as an explicit value, or null when it is. */
    public String check(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "must be a finite number";
        if (type == Type.TOGGLE && value != 0 && value != 1) return "must be 0 or 1";
        if (type == Type.CHOICE && (value != Math.rint(value) || value < 0 || value >= choices.size())) return "must be one of " + String.join(", ", choices);
        if (type == Type.INTEGER && value != Math.rint(value)) return "must be a whole number";
        if (value < min || value > max) return "must be between " + format(min) + " and " + format(max);
        return null;
    }

    /** A value without a trailing ".0", as hosts print it. */
    public static String format(double value) {
        if (Double.isNaN(value)) return "unresolved";
        if (value == Math.rint(value) && Math.abs(value) < 1e15) return Long.toString((long) value);
        return Double.toString(value);
    }

    @Override
    public String toString() {
        return key;
    }
}
