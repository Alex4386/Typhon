package me.alex4386.typhon.core.geo;

import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code geo.features}: one {@link GeoPatch} per region column, at region y 0. Per
 * patch the id of its domain, the sulfur taken for blocks, and its features: kind, the values it was
 * named at, the anchor, the pool (depth, water blocks, bed, what is under it, the water it holds),
 * the masks of the sulfur crust and its spikes, the cinnabar and the accumulators. The blocks a pool
 * was dug out of are not kept: a retired pool leaves its pit.
 */
final class FeatureLayer implements RegionLayer<GeoPatch> {
    private static final int ANCHOR = 1, POTENT = 2, CRUST = 4, SPIKE = 8, SPIKE2 = 16;

    private final Geothermal geo;
    private final Domains domains;

    FeatureLayer(Geothermal geo, Domains domains) {
        this.geo = geo;
        this.domains = domains;
    }

    @Override
    public String id() {
        return "geo.features";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public GeoPatch empty(long regionKey) {
        return new GeoPatch(regionKey);
    }

    @Override
    public boolean isEmpty(GeoPatch patch) {
        return !patch.allocated() || patch.list.isEmpty() && patch.sulfurTakenKg == 0;
    }

    @Override
    public boolean keep(GeoPatch patch) {
        return geo.keep(patch);
    }

    @Override
    public void write(GeoPatch p, DataOutput out) throws IOException {
        out.writeInt(p.domain.id);
        out.writeDouble(p.sulfurTakenKg);
        out.writeInt(p.list.size());
        // by cell: the file of a state does not depend on the order its features were found in
        for (int c = 0; c < p.cells; c++) {
            Feature f = p.features[c];
            if (f == null) continue;
            out.writeInt(c);
            out.writeByte(f.kind.ordinal());
            out.writeByte((f.anchored ? ANCHOR : 0) | (f.potent ? POTENT : 0) | (f.crust != null ? CRUST : 0) | (f.spike != null ? SPIKE : 0)
                    | (f.spike2 != null ? SPIKE2 : 0));
            out.writeFloat(f.evalC);
            out.writeFloat(f.steamAvg);
            out.writeDouble(f.seenS);
            if (f.anchored) {
                out.writeInt(f.ax);
                out.writeInt(f.ay);
                out.writeInt(f.az);
            }
            out.writeByte(f.depth);
            out.writeByte(f.water);
            out.writeByte(f.under);
            out.writeByte(f.cinnabar);
            out.writeDouble(f.storedWaterKg);
            if (f.crust != null) for (long w : f.crust) out.writeLong(w);
            if (f.spike != null) for (long w : f.spike) out.writeLong(w);
            if (f.spike2 != null) for (long w : f.spike2) out.writeLong(w);
            out.writeFloat(f.puffKg);
            out.writeFloat(f.evapKg);
            out.writeInt(f.acidStage);
        }
    }

    @Override
    public GeoPatch read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("a feature patch outside region y 0");
        GeoPatch p = new GeoPatch(regionKey);
        ScaleDomain domain = domains.byId(in.readInt());
        if (domain == null) throw new IOException("a feature patch of a domain that world.json does not list");
        p.allocate(domain);
        p.sulfurTakenKg = in.readDouble();
        if (!(p.sulfurTakenKg >= 0) || Double.isInfinite(p.sulfurTakenKg)) throw new IOException("sulfur taken that cannot be");
        int count = in.readInt();
        if (count < 0 || count > p.cells) throw new IOException("more features than cells");
        FeatureKind[] kinds = FeatureKind.values();
        for (int i = 0; i < count; i++) {
            int c = in.readInt();
            if (c < 0 || c >= p.cells || p.features[c] != null) throw new IOException("a feature of no cell");
            Feature f = p.make(c);
            int kind = in.readUnsignedByte(), flags = in.readUnsignedByte();
            if (kind >= kinds.length) throw new IOException("a feature of no kind");
            f.kind = kinds[kind];
            f.evalC = in.readFloat();
            f.steamAvg = in.readFloat();
            f.seenS = in.readDouble();
            if (!(f.steamAvg >= 0) || Double.isInfinite(f.seenS)) throw new IOException("a feature that cannot be");
            f.anchored = (flags & ANCHOR) != 0;
            if (f.anchored) {
                f.ax = in.readInt();
                f.ay = in.readInt();
                f.az = in.readInt();
                if (p.cell(f.ax, f.az) != c || f.ax >> 8 != p.px || f.az >> 8 != p.pz) throw new IOException("a feature anchored outside its cell");
            }
            f.depth = in.readUnsignedByte();
            f.water = in.readUnsignedByte();
            f.under = in.readUnsignedByte();
            f.cinnabar = in.readUnsignedByte();
            f.storedWaterKg = in.readDouble();
            if (f.depth > Geothermal.MAX_POOL_DEPTH || f.water >> f.depth != 0 || f.under > Feature.UNDER_LAVA || f.cinnabar > 15
                    || !(f.storedWaterKg >= 0) || Double.isInfinite(f.storedWaterKg) || f.depth > 0 && !f.anchored)
                throw new IOException("a pool that cannot be");
            f.potent = (flags & POTENT) != 0;
            if ((flags & CRUST) != 0) f.crust = mask(p, in);
            if ((flags & SPIKE) != 0) f.spike = mask(p, in);
            if ((flags & SPIKE2) != 0) f.spike2 = mask(p, in);
            f.puffKg = in.readFloat();
            f.evapKg = in.readFloat();
            f.acidStage = in.readInt();
            if (!(f.puffKg >= 0) || !(f.evapKg >= 0) || f.acidStage < 0) throw new IOException("a feature that cannot be");
        }
        p.dirty = false;
        return p;
    }

    private static long[] mask(GeoPatch p, DataInput in) throws IOException {
        long[] bits = new long[p.words];
        for (int w = 0; w < p.words; w++) bits[w] = in.readLong();
        if (p.columns < 64 && bits[0] >>> p.columns != 0) throw new IOException("a sulfur column outside its cell");
        return bits;
    }

    /**
     * The blocks win: a pool whose water, bed or support is not what the patch says loses that part
     * of its state. The sulfur crust is not compared: sulfur that was mined is gone with its block,
     * and the column is not crusted twice.
     */
    @Override
    public boolean reconcile(GeoPatch p, long sectionKey, HostWorld world) {
        if (!p.allocated() || p.list.isEmpty()) return false;
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        boolean dropped = false;
        for (int i = 0; i < p.list.size(); i++) {
            Feature f = p.list.get(i);
            if (f.depth == 0 || f.ax >> 4 != sx || f.az >> 4 != sz) continue;
            for (int level = 0; level < f.depth; level++) {
                int y = f.ay - level;
                if ((f.water & 1 << level) == 0 || y >> 4 != sy || world.kind(f.ax, y, f.az) == BlockKind.WATER) continue;
                f.water &= ~(1 << level);
                dropped = true;
            }
            if (f.potent && f.bedY() >> 4 == sy && world.kind(f.ax, f.bedY(), f.az) != BlockKind.POTENT_SULFUR) {
                f.potent = false;
                dropped = true;
            }
            if (f.under != Feature.UNDER_NONE && f.underY() >> 4 == sy) {
                BlockKind there = world.kind(f.ax, f.underY(), f.az);
                if (there != (f.under == Feature.UNDER_LAVA ? BlockKind.LAVA : BlockKind.MOLTEN_CRUST)) {
                    f.under = Feature.UNDER_NONE;
                    dropped = true;
                }
            }
        }
        return dropped;
    }
}
