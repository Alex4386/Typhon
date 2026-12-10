package me.alex4386.typhon.core.command;

import java.util.LinkedHashMap;
import java.util.Map;

/** The values a command was given, by argument name. */
public final class Args {
    private final LinkedHashMap<String, Object> values = new LinkedHashMap<>();

    void put(String name, Object value) {
        values.put(name, value);
    }

    public boolean has(String name) {
        return values.get(name) != null;
    }

    @SuppressWarnings("unchecked")
    public <T> T get(String name) {
        return (T) values.get(name);
    }

    @SuppressWarnings("unchecked")
    public <T> T get(String name, T otherwise) {
        Object v = values.get(name);
        return v == null ? otherwise : (T) v;
    }

    public double number(String name, double otherwise) {
        Object v = values.get(name);
        return v instanceof Number n ? n.doubleValue() : otherwise;
    }

    public String word(String name) {
        Object v = values.get(name);
        return v == null ? null : v.toString();
    }

    Map<String, Object> all() {
        return values;
    }

    Args copy() {
        Args a = new Args();
        a.values.putAll(values);
        return a;
    }
}
