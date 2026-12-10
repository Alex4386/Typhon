package me.alex4386.typhon.core.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Strict JSON for the store's files: an object must hold exactly the keys its reader names, with
 * the types it expects. A missing or unknown key fails the read; nothing is defaulted or ignored.
 * Engines use the same helpers for their own sections of {@code volcano.json}.
 */
public final class Json {
    private Json() {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    public static byte[] bytes(JsonObject object) {
        return (GSON.toJson(object) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** The text {@link #bytes} encodes. */
    public static String bytesAsString(JsonObject object) {
        return GSON.toJson(object) + "\n";
    }

    public static JsonObject parse(byte[] bytes) throws IOException {
        try {
            JsonElement e = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!e.isJsonObject()) throw new IOException("not a JSON object");
            return e.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IOException("not JSON: " + e.getMessage());
        }
    }

    /** Fails unless the object holds exactly these keys. */
    public static void keys(JsonObject object, String where, String... keys) throws IOException {
        for (String key : keys) if (!object.has(key)) throw new IOException(where + ": \"" + key + "\" is missing");
        if (object.size() != keys.length) {
            outer:
            for (String present : object.keySet()) {
                for (String key : keys) if (key.equals(present)) continue outer;
                throw new IOException(where + ": unknown key \"" + present + "\"");
            }
        }
    }

    private static JsonPrimitive primitive(JsonObject object, String key) throws IOException {
        JsonElement e = object.get(key);
        if (e == null) throw new IOException("\"" + key + "\" is missing");
        if (!e.isJsonPrimitive()) throw new IOException("\"" + key + "\" is not a value");
        return e.getAsJsonPrimitive();
    }

    public static double number(JsonObject object, String key) throws IOException {
        JsonPrimitive p = primitive(object, key);
        if (!p.isNumber()) throw new IOException("\"" + key + "\" is not a number");
        double value = p.getAsDouble();
        if (!Double.isFinite(value)) throw new IOException("\"" + key + "\" is not finite");
        return value;
    }

    public static long integer(JsonObject object, String key) throws IOException {
        double value = number(object, key);
        if (value != Math.rint(value) || Math.abs(value) > 1L << 53) throw new IOException("\"" + key + "\" is not an integer");
        return (long) value;
    }

    public static int int32(JsonObject object, String key) throws IOException {
        long value = integer(object, key);
        if (value != (int) value) throw new IOException("\"" + key + "\" is out of range");
        return (int) value;
    }

    public static boolean bool(JsonObject object, String key) throws IOException {
        JsonPrimitive p = primitive(object, key);
        if (!p.isBoolean()) throw new IOException("\"" + key + "\" is not true or false");
        return p.getAsBoolean();
    }

    public static String string(JsonObject object, String key) throws IOException {
        JsonPrimitive p = primitive(object, key);
        if (!p.isString()) throw new IOException("\"" + key + "\" is not a string");
        return p.getAsString();
    }

    public static JsonObject object(JsonObject object, String key) throws IOException {
        JsonElement e = object.get(key);
        if (e == null || !e.isJsonObject()) throw new IOException("\"" + key + "\" is not an object");
        return e.getAsJsonObject();
    }

    public static JsonArray array(JsonObject object, String key) throws IOException {
        JsonElement e = object.get(key);
        if (e == null || !e.isJsonArray()) throw new IOException("\"" + key + "\" is not a list");
        return e.getAsJsonArray();
    }

    /** An object of numbers, in file order: setting overrides and pins. */
    public static Map<String, Double> numbers(JsonObject object, String key) throws IOException {
        JsonObject o = object(object, key);
        Map<String, Double> map = new LinkedHashMap<>();
        for (String k : o.keySet()) map.put(k, number(o, k));
        return map;
    }

    public static JsonObject numbers(Map<String, Double> map) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, Double> e : map.entrySet()) {
            if (!Double.isFinite(e.getValue())) throw new IllegalArgumentException(e.getKey() + " is not finite");
            o.addProperty(e.getKey(), e.getValue());
        }
        return o;
    }
}
