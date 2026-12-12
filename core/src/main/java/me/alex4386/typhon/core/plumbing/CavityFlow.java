package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * Magma that left a body through a breach into a cave or tunnel: the blocks it filled, one by one.
 * Like a dike or a sill it is far smaller than a cell where it starts, so it keeps its own volume
 * and enthalpy (a tongue of lava in a cold tunnel is not at the mean temperature of its cell), loses
 * heat to the cells its blocks are in by the half-space solution, and is handed to those cells when
 * it has frozen. Block expression draws it and feeds it ({@code express.Breach}).
 */
public final class CavityFlow extends Sheet {
    /** What feeds it: a reservoir, a dike or a sill, by id. */
    public static final int RESERVOIR = 0, DIKE = 1, SILL = 2;

    public final int feedKind, feedId;
    /** The blocks it fills, packed with {@link #pack}. */
    public final LongArrayList blocks = new LongArrayList();
    /** Top area of one of its blocks (m²): what a block adds to the face the flow cools through. */
    public double blockAreaM2;

    CavityFlow(int id, Magma composition, int feedKind, int feedId) {
        super(id, composition);
        this.feedKind = feedKind;
        this.feedId = feedId;
    }

    /**
     * A block position in one long: y in the top 12 bits (signed, so longs compare lowest block
     * first, below zero too), then 26 bits each of x and z: the whole of a 30 million block world.
     */
    public static long pack(int x, int y, int z) {
        return (long) y << 52 | (x & 0x3ffffffL) << 26 | z & 0x3ffffffL;
    }

    public static int x(long packed) {
        return (int) (packed << 12 >> 38);
    }

    public static int y(long packed) {
        return (int) (packed >> 52);
    }

    public static int z(long packed) {
        return (int) (packed << 38 >> 38);
    }

    /** A block was filled with {@code m3} of the feed's magma. */
    public void fill(long block, double m3, Magma magma, MagmaCells cells) {
        add(m3, magma, cells);
        blocks.add(block);
        areaM2 = blocks.size() * blockAreaM2;
    }

    @Override
    public void forEachCell(MagmaCells cells, CellVisitor visitor) {
        int n = blocks.size();
        for (int i = 0; i < n; i++) {
            long b = blocks.getLong(i);
            visitor.cell(x(b), y(b), z(b), 1.0 / n);
        }
    }

    /** Never thick enough to be cells while it is molten: it ends by freezing. */
    @Override
    public double cellFraction(MagmaCells cells) {
        return 0;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        write(o);
        o.addProperty("feedKind", feedKind);
        o.addProperty("feedId", feedId);
        o.addProperty("blockAreaM2", blockAreaM2);
        JsonArray list = new JsonArray();
        for (int i = 0; i < blocks.size(); i++) list.add(blocks.getLong(i));
        o.add("blocks", list);
        return o;
    }

    static CavityFlow fromJson(JsonObject o) throws IOException {
        double owed = takeOwed(o);
        Json.keys(o, "cavity flow", "id", "magma", "volumeM3", "areaM2", "enthalpyJ", "ageS", "deliveredToS", "deformedM3", "feedKind", "feedId",
                "blockAreaM2", "blocks");
        CavityFlow f = new CavityFlow(Json.int32(o, "id"), Plumbing.magma(Json.object(o, "magma")), Json.int32(o, "feedKind"), Json.int32(o, "feedId"));
        f.read(o);
        f.owedJ = owed;
        f.blockAreaM2 = Json.number(o, "blockAreaM2");
        for (JsonElement e : Json.array(o, "blocks")) f.blocks.add(e.getAsLong());
        return f;
    }

    /** The domain its blocks are in, or null while it has none. */
    ScaleDomain domain(MagmaCells cells) {
        return blocks.isEmpty() ? null : cells.domainAt(x(blocks.getLong(0)), z(blocks.getLong(0)));
    }
}
