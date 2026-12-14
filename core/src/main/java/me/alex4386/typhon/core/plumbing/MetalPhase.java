package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A mass of metal that left a melt as a phase of its own: sulfide liquid, magnetite, magmatic fluid,
 * or what erupted. Kept in kg, so that the books of a body close: what its pool lost is here.
 */
public final class MetalPhase {
    /** kg of the phase, and of the elements in it. */
    public double massKg, sKg, feKg, niKg, crKg, cuKg, auKg, pgeKg, clKg, fKg;
    /** kg of silicate melt the phase came to equilibrium with (the R factor is this over {@link #massKg}). */
    public double silicateKg;
    /** Σ kg × °C at which the phase formed: its mean temperature is this over {@link #massKg}. */
    public double formedCKg;

    public boolean empty() {
        return !(massKg > 0) && !(cuKg > 0) && !(auKg > 0) && !(clKg > 0) && !(fKg > 0) && !(feKg > 0);
    }

    /** Silicate melt per kg of the phase: the cumulative R factor of Campbell &amp; Naldrett (1979). */
    public double rFactor() {
        return massKg > 0 ? silicateKg / massKg : 0;
    }

    public double meanFormedC() {
        return massKg > 0 ? formedCKg / massKg : Double.NaN;
    }

    /** Adds {@code o} times {@code scale}. */
    public void add(MetalPhase o, double scale) {
        massKg += o.massKg * scale;
        sKg += o.sKg * scale;
        feKg += o.feKg * scale;
        niKg += o.niKg * scale;
        crKg += o.crKg * scale;
        cuKg += o.cuKg * scale;
        auKg += o.auKg * scale;
        pgeKg += o.pgeKg * scale;
        clKg += o.clKg * scale;
        fKg += o.fKg * scale;
        silicateKg += o.silicateKg * scale;
        formedCKg += o.formedCKg * scale;
    }

    public void add(MetalPhase o) {
        add(o, 1);
    }

    /** Takes a share (0..1) out of this phase and returns it. */
    public MetalPhase take(double share) {
        MetalPhase part = new MetalPhase();
        share = Math.clamp(share, 0, 1);
        if (share == 0) return part;
        part.add(this, share);
        add(this, -share);
        if (share == 1) clear();
        return part;
    }

    public void clear() {
        massKg = sKg = feKg = niKg = crKg = cuKg = auKg = pgeKg = clKg = fKg = silicateKg = formedCKg = 0;
    }

    private static final String[] KEYS = {"massKg", "sKg", "feKg", "niKg", "crKg", "cuKg", "auKg", "pgeKg", "clKg", "fKg", "silicateKg", "formedCKg"};

    JsonObject toJson() {
        double[] v = {massKg, sKg, feKg, niKg, crKg, cuKg, auKg, pgeKg, clKg, fKg, silicateKg, formedCKg};
        JsonObject o = new JsonObject();
        for (int i = 0; i < KEYS.length; i++) o.addProperty(KEYS[i], v[i]);
        return o;
    }

    static MetalPhase fromJson(JsonObject o) throws IOException {
        Json.keys(o, "metal phase", KEYS);
        MetalPhase p = new MetalPhase();
        p.massKg = Json.number(o, "massKg");
        p.sKg = Json.number(o, "sKg");
        p.feKg = Json.number(o, "feKg");
        p.niKg = Json.number(o, "niKg");
        p.crKg = Json.number(o, "crKg");
        p.cuKg = Json.number(o, "cuKg");
        p.auKg = Json.number(o, "auKg");
        p.pgeKg = Json.number(o, "pgeKg");
        p.clKg = Json.number(o, "clKg");
        p.fKg = Json.number(o, "fKg");
        p.silicateKg = Json.number(o, "silicateKg");
        p.formedCKg = Json.number(o, "formedCKg");
        return p;
    }
}
