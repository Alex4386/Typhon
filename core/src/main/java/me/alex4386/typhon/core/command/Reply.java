package me.alex4386.typhon.core.command;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * What a command answers: lines for chat and the console, and the same facts as data for remote
 * clients and tests. One executor makes both, so they cannot disagree.
 *
 * @param ok false when the command did nothing (refused, not found, infeasible)
 */
public record Reply(List<String> lines, JsonObject data, boolean ok) {
    public Reply {
        lines = List.copyOf(lines);
    }

    public static Reply error(String message) {
        JsonObject data = new JsonObject();
        data.addProperty("error", message);
        return new Reply(List.of(message), data, false);
    }

    /** A reply of a command that did what it was asked. */
    public static Builder of() {
        return new Builder(true);
    }

    /** A reply of a command that did nothing. */
    public static Builder refused() {
        return new Builder(false);
    }

    /** Collects lines and data. */
    public static final class Builder {
        private final ArrayList<String> lines = new ArrayList<>();
        private final JsonObject data = new JsonObject();
        private boolean ok;

        private Builder(boolean ok) {
            this.ok = ok;
        }

        public Builder line(String line) {
            lines.add(line);
            return this;
        }

        public Builder line(String format, Object... args) {
            lines.add(String.format(java.util.Locale.ROOT, format, args));
            return this;
        }

        public Builder lines(List<String> more) {
            lines.addAll(more);
            return this;
        }

        public JsonObject data() {
            return data;
        }

        public Builder put(String key, String value) {
            data.addProperty(key, value);
            return this;
        }

        public Builder put(String key, Number value) {
            if (value instanceof Double d && !Double.isFinite(d)) data.addProperty(key, d.isNaN() ? null : d > 0 ? "Infinity" : "-Infinity");
            else data.addProperty(key, value);
            return this;
        }

        public Builder put(String key, boolean value) {
            data.addProperty(key, value);
            return this;
        }

        public Builder put(String key, com.google.gson.JsonElement value) {
            data.add(key, value);
            return this;
        }

        public Builder failed() {
            ok = false;
            return this;
        }

        public Reply build() {
            return new Reply(lines, data, ok);
        }
    }
}
