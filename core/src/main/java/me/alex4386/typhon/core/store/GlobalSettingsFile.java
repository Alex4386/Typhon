package me.alex4386.typhon.core.store;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The server-wide setting overrides as a JSON file, for hosts that have no configuration format of
 * their own to put them in: {@code {"format": 1, "settings": {"scale.time": 0.05}}}. Only overrides
 * are in it; as strict as every other file.
 */
public final class GlobalSettingsFile {
    public static final int FORMAT = 1;

    private GlobalSettingsFile() {}

    /**
     * Reads the overrides into the global layer. No file: nothing is overridden. A file that is not
     * exactly one of this format, or names a setting this version does not know, is set aside.
     */
    public static void load(Path file, SettingsLayer global, StoreIo io) {
        try {
            byte[] bytes = io.read(file);
            if (bytes == null) return;
            JsonObject o = Json.parse(bytes);
            if (!o.has("format") || Json.int32(o, "format") != FORMAT) throw new IOException("format is not " + FORMAT);
            Json.keys(o, file.getFileName().toString(), "format", "settings");
            global.load(Json.numbers(o, "settings"));
        } catch (IOException | RuntimeException e) {
            io.setAside(file, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** Writes the global layer's overrides (queued on the writer, atomic). */
    public static void save(Path file, SettingsLayer global, StoreIo io) {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.add("settings", Json.numbers(global.overrides()));
        byte[] bytes = Json.bytes(o);
        io.write(file, () -> bytes);
    }
}
