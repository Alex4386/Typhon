package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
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
        while (c.next()) visitor.cell(c.x, c.y, c.z, c.share);
    }

    @Override
    FootprintBuilder footprintBuilder(MagmaCells cells) {
        ScaleDomain domain = Plumbing.domainOf(cells, baseX, baseZ);
        Footprint f = new Footprint();
        if (domain == null) return work -> f;
        Cells c = new Cells(domain);
        return work -> {
            for (int k = 1; c.next(); k++) {
                f.add(c.x, c.y, c.z, c.share);
                work.work(1);
                if ((k & 15) == 0 && work.spent()) return null;
            }
            return f;
        };
    }

    /**
     * The cells of the blade as it is when this is made, a row of cells at a time from its base up:
     * {@link #forEachCell}'s order. In each row the blade's trace is followed through the cell grid
     * (Amanatides &amp; Woo 1987), and each cell it crosses gets the share of the blade's area in it:
     * the length of the trace in the cell over the whole trace, over the rows. (Samples a cell apart
     * along the strike put two samples in some cells and none in others wherever the strike is not
     * along an axis, so a uniform blade gave its heat and magma to every few cells twice over.)
     */
    private final class Cells {
        final int y0, y1, size;
        final double lengthB, rowShare, cos, sin, startB, baseX, baseZ, tipX, tipZ;
        /** The cell just visited: a block of it (where the trace's stretch in it is halfway), its row, its share. */
        int x, y, z;
        double share;
        private int cx, cz, dirX, dirZ;
        private double t, nextX, nextZ, stepX, stepZ, px, pz;
        private boolean open;

        Cells(ScaleDomain domain) {
            y0 = (int) Math.floor(domain.scale.yAtElevation(baseM));
            y1 = Math.max(y0, (int) Math.ceil(domain.scale.yAtElevation(tipM)) - 1);
            size = 1 << domain.grid.shift;
            double block = domain.scale.horizontalMetresPerBlock();
            lengthB = (breadthM + lateralM) / block;
            rowShare = 1.0 / (y1 - y0 + 1);
            cos = Math.cos(strikeRad);
            sin = Math.sin(strikeRad);
            startB = alongMinM() / block;
            baseX = Dike.this.baseX;
            baseZ = Dike.this.baseZ;
            tipX = Dike.this.tipX;
            tipZ = Dike.this.tipZ;
            y = y0 - 1;
        }

        /** The row's trace begins: where it starts (blocks), the cell it starts in, and its length to the first boundary on each axis. */
        private void row() {
            double f = y1 == y0 ? 0 : (double) (y - y0) / (y1 - y0);
            px = baseX + (tipX - baseX) * f + startB * cos;
            pz = baseZ + (tipZ - baseZ) * f + startB * sin;
            cx = Math.floorDiv((int) Math.floor(px), size);
            cz = Math.floorDiv((int) Math.floor(pz), size);
            dirX = cos >= 0 ? 1 : -1;
            dirZ = sin >= 0 ? 1 : -1;
            stepX = Math.abs(cos) < 1e-12 ? Double.POSITIVE_INFINITY : size / Math.abs(cos);
            stepZ = Math.abs(sin) < 1e-12 ? Double.POSITIVE_INFINITY : size / Math.abs(sin);
            nextX = dirX > 0 ? ((cx + 1) * size - px) / size * stepX : (px - cx * size) / size * stepX;
            nextZ = dirZ > 0 ? ((cz + 1) * size - pz) / size * stepZ : (pz - cz * size) / size * stepZ;
            t = 0;
            open = true;
        }

        /** Moves to the next cell the blade crosses; false once the blade is done. */
        boolean next() {
            while (true) {
                if (!open) {
                    if (y >= y1) return false;
                    y++;
                    row();
                    if (!(lengthB > 0)) {
                        // a blade with no length: the cell it starts in holds the row
                        x = (int) Math.floor(px);
                        z = (int) Math.floor(pz);
                        share = rowShare;
                        open = false;
                        return true;
                    }
                }
                double from = t, exit = Math.min(lengthB, Math.min(nextX, nextZ));
                int atX = cx, atZ = cz;
                if (exit >= lengthB) open = false;
                else {
                    if (nextX <= exit) {
                        cx += dirX;
                        nextX += stepX;
                    }
                    if (nextZ <= exit) {
                        cz += dirZ;
                        nextZ += stepZ;
                    }
                }
                t = exit;
                if (!(exit > from)) continue; // the trace only touches this cell at a corner
                double mid = (from + exit) / 2;
                x = (int) Math.clamp((long) Math.floor(px + mid * cos), atX * size, atX * size + size - 1);
                z = (int) Math.clamp((long) Math.floor(pz + mid * sin), atZ * size, atZ * size + size - 1);
                share = (exit - from) / lengthB * rowShare;
                return true;
            }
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
