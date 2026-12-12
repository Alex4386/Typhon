package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * One stretch of a fissure along its strike, one heat cell long: a slot of its own width with its
 * own wall rock. The segments of a fissure share the driving pressure; each carries flow as its
 * width cubed over the viscosity of its magma, and widens or freezes by its own wall heat balance
 * ({@link ConduitState#flow}).
 */
public final class Segment {
    /** Block x, z of its middle (fractional). */
    public final double x, z;
    /** Its length along the strike (m). */
    public final double lengthM;
    /** Temperature of its wall rock halfway down the conduit when it opened (°C). */
    public final double wallC;
    /** Opening of the slot (m). */
    public double widthM;
    /**
     * Viscosity of the feed's magma over that of the magma in this segment, as it last flowed: 1 for
     * magma as hot as it came, less as the segment's flow cooled it (Wylie et al. 1999).
     */
    public double fluidity = 1;

    Segment(double x, double z, double lengthM, double wallC, double widthM) {
        this.x = x;
        this.z = z;
        this.lengthM = lengthM;
        this.wallC = wallC;
        this.widthM = widthM;
    }

    public int blockX() {
        return (int) Math.floor(x);
    }

    public int blockZ() {
        return (int) Math.floor(z);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("x", x);
        o.addProperty("z", z);
        o.addProperty("lengthM", lengthM);
        o.addProperty("wallC", wallC);
        o.addProperty("widthM", widthM);
        o.addProperty("fluidity", fluidity);
        return o;
    }

    static Segment fromJson(JsonObject o) throws IOException {
        Json.keys(o, "segment", "x", "z", "lengthM", "wallC", "widthM", "fluidity");
        Segment s = new Segment(Json.number(o, "x"), Json.number(o, "z"), Json.number(o, "lengthM"), Json.number(o, "wallC"), Json.number(o, "widthM"));
        s.fluidity = Json.number(o, "fluidity");
        return s;
    }
}
