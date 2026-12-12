package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * A dike: a vertical blade of magma from the body it left to its tip, {@link #breadthM} wide along
 * its strike. A lateral dike has stopped rising and runs along its strike at its level instead.
 */
public final class Dike extends Sheet {
    public enum State {
        /** Rising. */
        PROPAGATING,
        /** Running along its strike at the level where it stopped rising. */
        LATERAL,
        /** One cell below a surface nobody has seen: it breaks out when the column is first observed. */
        ARRIVING,
        /** Stopped, still molten: retried with new excess each step until it freezes. */
        STALLED_MOLTEN,
        /** Stopped, feeding the sill it opened at its tip. */
        FEEDING_SILL,
        /** Its tip entered a reservoir: a connection between that and the body it left. */
        CONNECTED,
        /** Feeding the conduit it opened at the surface. */
        ERUPTING,
        /** Handed to the cells; the object is dropped. */
        FROZEN
    }

    /** Why a tip stopped. */
    /** Why it stopped rising; {@code TURNED}: the plane it opens in at its tip dips too gently to rise in. */
    public enum Arrest { NONE, TOUGHNESS, NEUTRAL, FROZE, SURFACE, MERGED, TURNED }

    public State state = State.PROPAGATING;
    public Arrest arrest = Arrest.NONE;
    /** The body it left: 0 for the deep source, else a reservoir id. */
    public int feed;
    /** Base and tip: block x and z (fractional), elevation over the datum (m). */
    public double baseX, baseZ, baseM, tipX, tipZ, tipM;
    public double breadthM, openingM, strikeRad;
    /**
     * The plane its tip opens in: strike, and dip (rad, down to the right of the strike, π/2
     * vertical). The tip rises up that dip. The blade is one vertical rectangle between its base and
     * its tip, along {@link #strikeRad}, the strike it started with (flagged: turning the whole blade
     * with its tip would move a body kilometres long at every layer).
     */
    public double tipStrikeRad, dipRad = Math.PI / 2;
    /** Length run along the strike (m), for a lateral dike. */
    public double lateralM;
    public double speedMPerS, stalledS;
    /** Time the tip has not yet risen through (s): a step whose budget ran out leaves the rest of its time to the next. */
    double pendingS;
    /** The sill it feeds, the reservoir it entered, or 0. */
    public int sill, target;

    Dike(int id, Magma composition) {
        super(id, composition);
    }

    public double heightM() {
        return Math.max(0, tipM - baseM);
    }

    /**
     * Where the blade runs along its strike (m) from the line of its base and tip: from −breadth/2 to
     * breadth/2 + lateral, as lateral growth extends one side. Its cells, its dam, its stress and its
     * ground all take this span.
     */
    public double alongMinM() {
        return -breadthM / 2;
    }

    public double alongMaxM() {
        return breadthM / 2 + lateralM;
    }

    /** Block x, z of the middle of the blade: halfway up, and halfway along {@link #alongMinM} to {@link #alongMaxM}. */
    public double middleX(double metresPerBlock) {
        return (baseX + tipX) / 2 + Math.cos(strikeRad) * (alongMinM() + alongMaxM()) / 2 / metresPerBlock;
    }

    public double middleZ(double metresPerBlock) {
        return (baseZ + tipZ) / 2 + Math.sin(strikeRad) * (alongMinM() + alongMaxM()) / 2 / metresPerBlock;
    }

    public boolean molten() {
        return state != State.FROZEN;
    }

    @Override
    public void forEachCell(MagmaCells cells, CellVisitor visitor) {
        forEachCell(Plumbing.domainOf(cells, baseX, baseZ), visitor);
    }

    void forEachCell(ScaleDomain domain, CellVisitor visitor) {
        if (domain == null) return;
        Cells c = new Cells(domain);
        for (long i = 0; i < c.total; i++) c.visit(i, visitor);
    }

    @Override
    FootprintBuilder footprintBuilder(MagmaCells cells) {
        ScaleDomain domain = Plumbing.domainOf(cells, baseX, baseZ);
        Footprint f = new Footprint();
        if (domain == null) return work -> f;
        Cells c = new Cells(domain);
        return builder(c.total, i -> {
            c.visit(i, f::add);
            return true;
        }, f);
    }

    /** The cells of the blade as it is when this is made, numbered along it, then up: {@link #forEachCell}'s order. */
    private final class Cells {
        final int y0, y1, along;
        final long total;
        final double extent, block, share, cos, sin, alongMin, baseX, baseZ, tipX, tipZ;

        Cells(ScaleDomain domain) {
            CellGrid grid = domain.grid;
            y0 = (int) Math.floor(domain.scale.yAtElevation(baseM));
            y1 = Math.max(y0, (int) Math.ceil(domain.scale.yAtElevation(tipM)) - 1);
            extent = breadthM + lateralM;
            block = domain.scale.horizontalMetresPerBlock();
            along = Math.max(1, (int) Math.round(extent / grid.dxM()));
            share = 1.0 / (along * (y1 - y0 + 1));
            cos = Math.cos(strikeRad);
            sin = Math.sin(strikeRad);
            alongMin = alongMinM();
            baseX = Dike.this.baseX;
            baseZ = Dike.this.baseZ;
            tipX = Dike.this.tipX;
            tipZ = Dike.this.tipZ;
            total = (long) along * (y1 - y0 + 1);
        }

        void visit(long i, CellVisitor visitor) {
            int n = y1 - y0 + 1, a = (int) (i / n), y = y0 + (int) (i % n);
            double s = alongMin + (a + 0.5) / along * extent;
            double f = y1 == y0 ? 0 : (double) (y - y0) / (y1 - y0);
            double x = baseX + (tipX - baseX) * f + s * cos / block, z = baseZ + (tipZ - baseZ) * f + s * sin / block;
            visitor.cell((int) Math.floor(x), y, (int) Math.floor(z), share);
        }
    }

    @Override
    public double cellFraction(MagmaCells cells) {
        ScaleDomain domain = Plumbing.domainOf(cells, baseX, baseZ);
        return domain == null ? 0 : Math.min(1, thicknessM() / domain.grid.dxM());
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        write(o);
        o.addProperty("state", state.name());
        o.addProperty("arrest", arrest.name());
        o.addProperty("feed", feed);
        o.addProperty("baseX", baseX);
        o.addProperty("baseZ", baseZ);
        o.addProperty("baseM", baseM);
        o.addProperty("tipX", tipX);
        o.addProperty("tipZ", tipZ);
        o.addProperty("tipM", tipM);
        o.addProperty("breadthM", breadthM);
        o.addProperty("openingM", openingM);
        o.addProperty("strikeRad", strikeRad);
        o.addProperty("tipStrikeRad", tipStrikeRad);
        o.addProperty("dipRad", dipRad);
        o.addProperty("lateralM", lateralM);
        o.addProperty("stalledS", stalledS);
        o.addProperty("pendingS", pendingS);
        o.addProperty("sill", sill);
        o.addProperty("target", target);
        return o;
    }

    static Dike fromJson(JsonObject o) throws IOException {
        double owed = takeOwed(o);
        if (o.has("pendingS")) Json.keys(o, "dike", "id", "magma", "volumeM3", "areaM2", "enthalpyJ", "ageS", "deliveredToS", "deformedM3", "state", "arrest", "feed", "baseX",
                "baseZ", "baseM", "tipX", "tipZ", "tipM", "breadthM", "openingM", "strikeRad", "tipStrikeRad", "dipRad", "lateralM", "stalledS", "pendingS", "sill", "target");
        else Json.keys(o, "dike", "id", "magma", "volumeM3", "areaM2", "enthalpyJ", "ageS", "deliveredToS", "deformedM3", "state", "arrest", "feed", "baseX",
                "baseZ", "baseM", "tipX", "tipZ", "tipM", "breadthM", "openingM", "strikeRad", "tipStrikeRad", "dipRad", "lateralM", "stalledS", "sill", "target");
        Dike d = new Dike(Json.int32(o, "id"), Plumbing.magma(Json.object(o, "magma")));
        d.read(o);
        d.owedJ = owed;
        try {
            d.state = State.valueOf(Json.string(o, "state"));
            d.arrest = Arrest.valueOf(Json.string(o, "arrest"));
        } catch (IllegalArgumentException e) {
            throw new IOException("a dike in a state this version does not know");
        }
        d.feed = Json.int32(o, "feed");
        d.baseX = Json.number(o, "baseX");
        d.baseZ = Json.number(o, "baseZ");
        d.baseM = Json.number(o, "baseM");
        d.tipX = Json.number(o, "tipX");
        d.tipZ = Json.number(o, "tipZ");
        d.tipM = Json.number(o, "tipM");
        d.breadthM = Json.number(o, "breadthM");
        d.openingM = Json.number(o, "openingM");
        d.strikeRad = Json.number(o, "strikeRad");
        d.tipStrikeRad = Json.number(o, "tipStrikeRad");
        d.dipRad = Json.number(o, "dipRad");
        d.lateralM = Json.number(o, "lateralM");
        d.stalledS = Json.number(o, "stalledS");
        if (o.has("pendingS")) {
            d.pendingS = Json.number(o, "pendingS");
            if (!(d.pendingS >= 0) || d.pendingS == Double.POSITIVE_INFINITY) throw new IOException("a dike with a time left that cannot be");
        }
        d.sill = Json.int32(o, "sill");
        d.target = Json.int32(o, "target");
        return d;
    }
}
