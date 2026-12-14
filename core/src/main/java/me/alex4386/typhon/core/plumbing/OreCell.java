package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.express.OreTable;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * One entry of {@code ore.cells}: the ore booked to a magma cell when the body it lay in froze
 * ({@code PlumbingWorld.book}). It keeps the segregated sulfide and oxide this cell's ore blocks
 * stand for, in kg, and per {@link OreTable.Mineral} how many blocks are planned and how many were
 * written. Block expression writes the rest once the cell is rock.
 *
 * <p>Kept with the cell's {@link MagmaCells.Section} in {@code magma.cells}, so it lives exactly as
 * long as the cell's section and is read where the pluton is written.
 */
public final class OreCell {
    private static final int N = OreTable.Mineral.values().length;

    public final MetalPhase sulfide = new MetalPhase(), oxide = new MetalPhase();
    public final int[] planned = new int[N], written = new int[N];
    /** Blocks queued and not yet confirmed by a receipt. Not saved: after a reload they are planned again. */
    public final int[] queued = new int[N];

    /** Blocks of a mineral still to be queued. */
    public int pending(OreTable.Mineral m) {
        return Math.max(0, planned[m.ordinal()] - written[m.ordinal()] - queued[m.ordinal()]);
    }

    public int pending() {
        int n = 0;
        for (OreTable.Mineral m : OreTable.Mineral.values()) n += pending(m);
        return n;
    }

    /**
     * Share of a phase that no written block shows: what goes back into a melt that takes the cell
     * again. By block count (flagged: a massive block holds more than a block at a grade).
     */
    public double unwrittenShare(boolean sulfidePhase) {
        int planned = 0, written = 0;
        for (OreTable.Mineral m : OreTable.Mineral.values()) {
            if (m.sulfide() != sulfidePhase) continue;
            planned += this.planned[m.ordinal()];
            written += this.written[m.ordinal()];
        }
        return planned > 0 ? Math.clamp(1 - (double) written / planned, 0, 1) : 1;
    }

    void write(DataOutput out) throws IOException {
        for (int m = 0; m < N; m++) {
            out.writeShort(planned[m]);
            out.writeShort(written[m]);
        }
        phase(out, sulfide);
        phase(out, oxide);
    }

    static OreCell read(DataInput in) throws IOException {
        OreCell c = new OreCell();
        for (int m = 0; m < N; m++) {
            c.planned[m] = in.readUnsignedShort();
            c.written[m] = in.readUnsignedShort();
            if (c.written[m] > c.planned[m]) throw new IOException("more ore written than planned");
        }
        phase(in, c.sulfide);
        phase(in, c.oxide);
        return c;
    }

    private static void phase(DataOutput out, MetalPhase p) throws IOException {
        double[] v = {p.massKg, p.sKg, p.feKg, p.niKg, p.crKg, p.cuKg, p.auKg, p.pgeKg, p.clKg, p.fKg, p.silicateKg, p.formedCKg};
        for (double d : v) out.writeDouble(d);
    }

    private static void phase(DataInput in, MetalPhase p) throws IOException {
        double[] v = new double[12];
        for (int i = 0; i < v.length; i++) {
            v[i] = in.readDouble();
            if (!(v[i] >= 0) || Double.isInfinite(v[i])) throw new IOException("an ore mass that cannot be");
        }
        p.massKg = v[0];
        p.sKg = v[1];
        p.feKg = v[2];
        p.niKg = v[3];
        p.crKg = v[4];
        p.cuKg = v[5];
        p.auKg = v[6];
        p.pgeKg = v[7];
        p.clKg = v[8];
        p.fKg = v[9];
        p.silicateKg = v[10];
        p.formedCKg = v[11];
    }
}
