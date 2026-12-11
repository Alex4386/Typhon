package me.alex4386.typhon.core.settings;

/**
 * The answer to "what is this setting here, and why".
 *
 * @param value the effective value; NaN when it is unresolved (see {@link #unresolved()})
 * @param source the layer the value comes from; BUILT_IN for the default
 * @param sourceName the name of that layer ("built-in" for the default)
 * @param pinned the volcano holds the value it was created with (or was re-scaled to)
 * @param inherited the value does not come from the layer asked
 * @param parentValue what the layer above says now (the built-in default for the top layer); NaN if unresolved
 */
public record Resolved(Setting setting, double value, SettingsLayer.Level source, String sourceName,
                       boolean pinned, boolean inherited, double parentValue) {
    /** No explicit value anywhere and the default cannot be derived: an admin has to set it. */
    public boolean unresolved() {
        return Double.isNaN(value);
    }

    /** A pinned value that the parent no longer agrees with. */
    public boolean differsFromParent() {
        return !Double.isNaN(parentValue) && parentValue != value;
    }

    /** One line for a listing, e.g. {@code scale.time = 3.6 s/tick (inherited from global "global")}. */
    public String describe() {
        String head = setting.key + " = " + setting.text(value)
                + (unresolved() || setting.type == Setting.Type.TOGGLE || setting.type == Setting.Type.CHOICE ? "" : " " + setting.unit);
        String where = source.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        String tail;
        if (unresolved()) tail = "needs an explicit value";
        else if (pinned) tail = "pinned on this volcano";
        else if (source == SettingsLayer.Level.BUILT_IN) tail = "built-in default";
        else if (inherited) tail = "inherited from " + where + " \"" + sourceName + "\"";
        else tail = "set on this " + where;
        if (!inherited && !unresolved() && differsFromParent())
            tail += "; parent says " + setting.text(parentValue);
        return head + " (" + tail + ")";
    }
}
