package me.alex4386.typhon.remote.connect;

import java.util.List;
import java.util.Map;

/** A call's leading metadata, from the client's M message: lower-case keys, each with its values. */
public record Metadata(Map<String, List<String>> values) {
    public Metadata {
        values = Map.copyOf(values);
    }

    /** The first value of a key, or null. */
    public String first(String key) {
        List<String> v = values.get(key);
        return v == null || v.isEmpty() ? null : v.getFirst();
    }
}
