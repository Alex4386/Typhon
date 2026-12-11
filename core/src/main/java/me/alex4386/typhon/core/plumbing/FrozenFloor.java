package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * The segregated floor masses of a body that is gone (it locked up or froze, and merged into no
 * other), left at its floor cell. Until ore is booked to {@code ore.cells} (palette note, step 12)
 * this is the ledger: a body that melts that cell again takes the masses back into its melt.
 */
public final class FrozenFloor {
    public final int x, y, z;
    public final MetalPhase sulfide, oxide;

    FrozenFloor(int x, int y, int z, MetalPhase sulfide, MetalPhase oxide) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.sulfide = sulfide;
        this.oxide = oxide;
    }

    /** What a body leaves: its floor masses. What still floated in it is the caller's (it froze where it was, disseminated). */
    static FrozenFloor of(Reservoir r) {
        MetalPhase sulfide = r.sulfide.take(1), oxide = r.oxide.take(1);
        return new FrozenFloor(r.floorX, r.floorY, r.floorZ, sulfide, oxide);
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        o.add("sulfide", sulfide.toJson());
        o.add("oxide", oxide.toJson());
        return o;
    }

    static FrozenFloor fromJson(JsonObject o) throws IOException {
        Json.keys(o, "frozen floor", "x", "y", "z", "sulfide", "oxide");
        return new FrozenFloor(Json.int32(o, "x"), Json.int32(o, "y"), Json.int32(o, "z"), MetalPhase.fromJson(Json.object(o, "sulfide")),
                MetalPhase.fromJson(Json.object(o, "oxide")));
    }
}
