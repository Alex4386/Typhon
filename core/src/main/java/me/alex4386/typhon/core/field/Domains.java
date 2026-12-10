package me.alex4386.typhon.core.field;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The table of a world's {@link ScaleDomain}s ({@code domains[]} of world.json). A row is made when a
 * volcano is created or re-scaled, loses its owner when the volcano is deleted, and is dropped when
 * it has no owner and no section refers to it any more.
 */
public final class Domains {
    private final Int2ObjectOpenHashMap<ScaleDomain> byId = new Int2ObjectOpenHashMap<>();
    private final ArrayList<ScaleDomain> rows = new ArrayList<>();
    private int nextId = 1;
    private boolean dirty;

    /** A new domain for a volcano (uid) or for the world itself (0). */
    public ScaleDomain create(long ownerUid, GeoScale scale) {
        ScaleDomain d = new ScaleDomain(nextId++, ownerUid, scale, CellGrid.shiftFor(scale));
        byId.put(d.id, d);
        rows.add(d);
        dirty = true;
        return d;
    }

    public ScaleDomain byId(int id) {
        return byId.get(id);
    }

    /** The newest domain of that owner (a re-scaled volcano has older ones too), or null. */
    public ScaleDomain of(long ownerUid) {
        for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i).ownerUid == ownerUid) return rows.get(i);
        return null;
    }

    /** The newest domain without an owner that has this geometry, or null: the world's own domain is found again by it. */
    public ScaleDomain ownerless(GeoScale scale) {
        for (int i = rows.size() - 1; i >= 0; i--)
            if (rows.get(i).ownerUid == 0 && rows.get(i).scale.equals(scale)) return rows.get(i);
        return null;
    }

    public List<ScaleDomain> all() {
        return java.util.Collections.unmodifiableList(rows);
    }

    /** The volcano is gone: its domains keep their sections and geometry, and nothing else. */
    public void clearOwner(long ownerUid) {
        for (int i = rows.size() - 1; i >= 0; i--) {
            ScaleDomain d = rows.get(i);
            if (d.ownerUid != ownerUid) continue;
            d.ownerUid = 0;
            dirty = true;
            dropIfUnused(d);
        }
    }

    /** A section refers to the domain. */
    public void retain(ScaleDomain d) {
        d.sections++;
        dirty = true;
    }

    /** A section of the domain was freed. */
    public void release(ScaleDomain d) {
        d.sections--;
        dirty = true;
        dropIfUnused(d);
    }

    private void dropIfUnused(ScaleDomain d) {
        if (d.ownerUid != 0 || d.sections > 0) return;
        byId.remove(d.id);
        rows.remove(d);
    }

    /** Whether the table changed since the last {@link #toJson}. */
    public boolean dirty() {
        return dirty;
    }

    public JsonArray toJson() {
        dirty = false;
        JsonArray array = new JsonArray();
        for (ScaleDomain d : rows) {
            JsonObject o = new JsonObject();
            o.addProperty("id", d.id);
            o.addProperty("owner", Long.toHexString(d.ownerUid));
            o.addProperty("horizontal", d.scale.horizontalMetresPerBlock());
            o.addProperty("underground", d.scale.undergroundMetresPerBlock());
            o.addProperty("datumY", d.scale.datumY());
            o.addProperty("volume", d.scale.volumeScale());
            o.addProperty("shift", d.shift);
            o.addProperty("sections", d.sections);
            array.add(o);
        }
        return array;
    }

    public void load(JsonArray array) throws IOException {
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a domain is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "domain", "id", "owner", "horizontal", "underground", "datumY", "volume", "shift", "sections");
            int id = Json.int32(o, "id"), shift = Json.int32(o, "shift"), sections = Json.int32(o, "sections");
            if (id <= 0 || byId.containsKey(id) || shift < 0 || shift > 4 || sections < 0) throw new IOException("a domain that cannot be");
            ScaleDomain d;
            try {
                d = new ScaleDomain(id, Long.parseUnsignedLong(Json.string(o, "owner"), 16),
                        new GeoScale(Json.number(o, "horizontal"), Json.number(o, "underground"), Json.int32(o, "datumY"),
                                Json.number(o, "volume")), shift);
            } catch (IllegalArgumentException bad) {
                throw new IOException("a domain that cannot be: " + bad.getMessage());
            }
            d.sections = sections;
            byId.put(id, d);
            rows.add(d);
            nextId = Math.max(nextId, id + 1);
        }
        dirty = false;
    }
}
