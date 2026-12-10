package me.alex4386.typhon.core.gas;

import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code gas.surface}: one {@link GasPatch} per region column, at region y 0. Per
 * patch the id of its domain and, each only if the patch holds any: the surface layer's three
 * concentrations, the gas in transit with its depth and owner, the sulfur left in the ground and the
 * acid dose. Masses are raw doubles, so that the gas budget holds across a save.
 */
final class GasLayer implements RegionLayer<GasPatch> {
    private static final int LAYER = 1, TRANSIT = 2, SULFUR = 4, ACID = 8;

    private final GasField field;
    private final Domains domains;

    GasLayer(GasField field, Domains domains) {
        this.field = field;
        this.domains = domains;
    }

    @Override
    public String id() {
        return "gas.surface";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public GasPatch empty(long regionKey) {
        return new GasPatch(regionKey);
    }

    @Override
    public boolean isEmpty(GasPatch patch) {
        return !patch.allocated() || patch.holdsNothing();
    }

    @Override
    public boolean keep(GasPatch patch) {
        return field.keep(patch);
    }

    @Override
    public void write(GasPatch p, DataOutput out) throws IOException {
        out.writeInt(p.domain.id);
        out.writeDouble(p.transitS);
        boolean layer = !p.layerEmpty(), transit = !p.rising.isEmpty();
        out.writeByte((layer ? LAYER : 0) | (transit ? TRANSIT : 0) | (p.sulfur != null ? SULFUR : 0) | (p.acid != null ? ACID : 0));
        if (layer) for (double[] values : p.layer) for (double v : values) out.writeDouble(v);
        if (transit) {
            for (double[] values : p.transit) for (double v : values) out.writeDouble(v);
            for (float v : p.transitDepth) out.writeFloat(v);
            for (long v : p.transitUid) out.writeLong(v);
        }
        if (p.sulfur != null) for (float v : p.sulfur) out.writeFloat(v);
        if (p.acid != null) for (float v : p.acid) out.writeFloat(v);
    }

    @Override
    public GasPatch read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("a gas patch outside region y 0");
        GasPatch p = new GasPatch(regionKey);
        ScaleDomain domain = domains.byId(in.readInt());
        if (domain == null) throw new IOException("a gas patch of a domain that world.json does not list");
        p.allocate(domain);
        p.transitS = in.readDouble();
        if (!Double.isFinite(p.transitS)) throw new IOException("a gas patch that cannot be");
        int flags = in.readUnsignedByte();
        if ((flags & LAYER) != 0) {
            double[][] layer = p.layer();
            for (double[] values : layer) {
                for (int c = 0; c < p.cells; c++) {
                    double v = values[c] = in.readDouble();
                    if (!(v >= 0) || Double.isInfinite(v)) throw new IOException("a gas concentration that cannot be");
                    if (v > 0) p.include(c % p.n, c / p.n);
                }
            }
        }
        if ((flags & TRANSIT) != 0) {
            double[][] transit = p.transit();
            for (double[] values : transit) {
                for (int c = 0; c < p.cells; c++) {
                    values[c] = in.readDouble();
                    if (!(values[c] >= 0) || Double.isInfinite(values[c])) throw new IOException("gas in transit that cannot be");
                }
            }
            for (int c = 0; c < p.cells; c++) {
                p.transitDepth[c] = in.readFloat();
                if (!(p.transitDepth[c] >= 0)) throw new IOException("gas in transit from no depth");
            }
            for (int c = 0; c < p.cells; c++) p.transitUid[c] = in.readLong();
            for (int c = 0; c < p.cells; c++) if (transit[0][c] + transit[1][c] + transit[2][c] > 0) p.rising.add(c);
        }
        if ((flags & SULFUR) != 0) {
            float[] sulfur = p.sulfur();
            for (int c = 0; c < p.cells; c++) if (!((sulfur[c] = in.readFloat()) >= 0)) throw new IOException("a sulfur deposit that cannot be");
        }
        if ((flags & ACID) != 0) {
            float[] acid = p.acid();
            for (int c = 0; c < p.cells; c++) if (!((acid[c] = in.readFloat()) >= 0)) throw new IOException("an acid dose that cannot be");
        }
        return p;
    }

    /** Nothing to compare: gas is not in blocks. */
    @Override
    public boolean reconcile(GasPatch region, long sectionKey, HostWorld world) {
        return false;
    }
}
