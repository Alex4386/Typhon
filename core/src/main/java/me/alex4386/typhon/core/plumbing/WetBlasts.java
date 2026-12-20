package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.ints.Int2DoubleAVLTreeMap;
import me.alex4386.typhon.core.products.ExplosionCrater;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A vent's phreatomagmatic state (products plan P14b): the water's work on the magma owed per depth
 * band of its conduit, and the crater its explosions dug. A band is one block row; it fires an
 * explosion each time it owes one explosion's energy.
 */
final class WetBlasts {
    /** Work owed per band (J), by the band's block row: sorted, so that it is gone through in one order. */
    final Int2DoubleAVLTreeMap owed = new Int2DoubleAVLTreeMap();
    final ExplosionCrater crater = new ExplosionCrater();
    /** The deepest explosion so far, below the original ground (m); 0 before the first. */
    double deepestM;
    /** Since this was made: work accrued and work fired as explosions (J), and explosions fired. Not saved. */
    double accruedJ, firedJ;
    long fired;
    /** Room the crater's floor sank by into what the explosions emptied under it (m³), since this was made. Not saved. */
    double sunkM3;
    /** The breccia contained explosions wrote here, as elevations (m); NaN for none. Not saved: one more write after a load. */
    double brecciaTopM = Double.NaN, brecciaBottomM = Double.NaN;

    void accrue(int row, double joules) {
        if (!(joules > 0)) return;
        owed.addTo(row, joules);
        accruedJ += joules;
    }

    JsonObject toJson(String vent) {
        JsonObject o = new JsonObject();
        o.addProperty("vent", vent);
        o.addProperty("radiusM", crater.radiusM);
        o.addProperty("depthM", crater.depthM);
        o.addProperty("deepestM", deepestM);
        JsonArray bands = new JsonArray();
        for (var e : owed.int2DoubleEntrySet()) {
            bands.add(e.getIntKey());
            bands.add(e.getDoubleValue());
        }
        o.add("owed", bands);
        return o;
    }

    static final String[] KEYS = {"vent", "radiusM", "depthM", "deepestM", "owed"};

    static WetBlasts fromJson(JsonObject o) throws IOException {
        Json.keys(o, "phreatomagmatic", KEYS);
        WetBlasts w = new WetBlasts();
        w.crater.radiusM = Json.number(o, "radiusM");
        w.crater.depthM = Json.number(o, "depthM");
        w.deepestM = Json.number(o, "deepestM");
        if (!(w.crater.radiusM >= 0 && w.crater.depthM >= 0 && w.deepestM >= 0)) throw new IOException("a vent's crater below zero");
        JsonArray bands = Json.array(o, "owed");
        if ((bands.size() & 1) != 0) throw new IOException("a vent's owed work is not pairs of band and joules");
        for (int i = 0; i < bands.size(); i += 2) {
            double j = bands.get(i + 1).getAsDouble();
            if (!(j >= 0)) throw new IOException("a band owes work below zero");
            w.owed.put(bands.get(i).getAsInt(), j);
        }
        return w;
    }
}
