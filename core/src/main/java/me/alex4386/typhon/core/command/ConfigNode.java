package me.alex4386.typhon.core.command;

import java.util.List;
import java.util.Locale;

/**
 * A per-volcano or per-vent value that is not a setting: what the site supplies, a vent's own
 * magma and manual flux, and the switches of the host engines. Settings and nodes share one key space
 * under {@code set}: a group prefix (the text before the first dot) belongs to exactly one kind.
 *
 * @param kind whether a volcano or each vent has it
 * @param owner where the value lives: the core's volcano file, or a host engine
 * @param inherits what the node follows while it is not set on a vent ({@code magma.silica} follows
 *     {@code source.silica}); null for none
 * @param defaultText the built-in value as text
 */
public record ConfigNode(String key, Type type, double min, double max, String unit, String description, Kind kind, Owner owner,
                         List<String> choices, String inherits, String defaultText) {
    /** NUMBER and INTEGER take a number; TOGGLE on or off; CHOICE one of {@link #choices}; AUTO a number or "auto". */
    public enum Type { NUMBER, INTEGER, TOGGLE, CHOICE, AUTO }

    public enum Kind { VOLCANO, VENT }

    /** CORE: kept in the volcano file and read by the core. HOST: kept by a host engine (the Paper plugin's). */
    public enum Owner { CORE, HOST }

    public ConfigNode {
        choices = choices == null ? List.of() : List.copyOf(choices);
        if (!key.matches("[a-z][A-Za-z0-9]*([.][a-z][A-Za-z0-9]*)+")) throw new IllegalArgumentException("node key must look like group.name: " + key);
    }

    /** The group prefix: the text before the first dot. */
    public String group() {
        return key.substring(0, key.indexOf('.'));
    }

    /**
     * The value as stored, or why it is not acceptable.
     *
     * @return the normalised value text; throws with the reason
     */
    public String normalise(String value) throws CommandException {
        String v = value.trim();
        switch (type) {
            case TOGGLE -> {
                String l = v.toLowerCase(Locale.ROOT);
                if (l.equals("on") || l.equals("true") || l.equals("1")) return "on";
                if (l.equals("off") || l.equals("false") || l.equals("0")) return "off";
                throw new CommandException(key + " is on or off, not " + value);
            }
            case CHOICE -> {
                for (String c : choices) if (c.equalsIgnoreCase(v)) return c;
                throw new CommandException(key + " is one of " + String.join(", ", choices) + "; not " + value);
            }
            case AUTO -> {
                if (v.equalsIgnoreCase("auto")) return "auto";
                return number(v);
            }
            default -> {
                return number(v);
            }
        }
    }

    private String number(String v) throws CommandException {
        double d;
        try {
            d = Double.parseDouble(v);
        } catch (NumberFormatException e) {
            throw new CommandException(key + " takes a number" + (type == Type.AUTO ? " or auto" : "") + ", not " + v);
        }
        if (!Double.isFinite(d)) throw new CommandException(key + " takes a finite number");
        if (type == Type.INTEGER && d != Math.rint(d)) throw new CommandException(key + " takes a whole number");
        if (d < min || d > max)
            throw new CommandException(key + " must be between " + fmt(min) + " and " + fmt(max) + (unit.isEmpty() ? "" : " " + unit));
        return fmt(d);
    }

    /** A number without a trailing ".0". */
    public static String fmt(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        return Double.toString(d);
    }

    /** Usage of a value: {@code <wt%>}, {@code on|off}, {@code hawaiian|...}. */
    public String valueUsage() {
        return switch (type) {
            case TOGGLE -> "on|off";
            case CHOICE -> String.join("|", choices);
            case AUTO -> "<" + (unit.isEmpty() ? "number" : unit) + ">|auto";
            default -> "<" + (unit.isEmpty() ? "number" : unit) + ">";
        };
    }
}
