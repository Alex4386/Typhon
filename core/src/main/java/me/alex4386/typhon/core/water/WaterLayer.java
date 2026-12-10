package me.alex4386.typhon.core.water;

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
 * The region layer {@code water.columns}: one {@link WaterPatch} per region column, at region y 0.
 * Per patch: the id of its domain, its clock and step class, its budget; per column of cells the head
 * (as a raw double, so that the water budget holds across a save), the flags, the kind of the surface
 * block, the specific yield the storage is counted with, the level of standing water, the flooded
 * cave level, the shallow temperature and the steam flux.
 *
 * <p>Nothing is compared with blocks when a region is read: what holds a head at a level (surface
 * water, flooded caves) is derived again from the observations that follow.
 */
final class WaterLayer implements RegionLayer<WaterPatch> {
    private final Groundwater water;
    private final Domains domains;

    WaterLayer(Groundwater water, Domains domains) {
        this.water = water;
        this.domains = domains;
    }

    @Override
    public String id() {
        return "water.columns";
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public WaterPatch empty(long regionKey) {
        return new WaterPatch(regionKey);
    }

    @Override
    public boolean isEmpty(WaterPatch patch) {
        return !patch.allocated();
    }

    @Override
    public boolean keep(WaterPatch patch) {
        return water.keep(patch);
    }

    @Override
    public void write(WaterPatch p, DataOutput out) throws IOException {
        out.writeInt(p.domain.id);
        out.writeDouble(p.lastStepS);
        out.writeByte(p.rate);
        p.budget.write(out);
        for (int c = 0; c < p.cells; c++) {
            out.writeDouble(p.head[c]);
            out.writeByte(p.flags[c]);
            out.writeByte(p.topKind[c]);
            out.writeFloat(p.yield[c]);
            out.writeFloat(p.lakeM[c]);
            out.writeInt(p.aquiferY[c]);
            out.writeFloat(p.shallowC[c]);
            out.writeFloat(p.steamFlux[c]);
        }
    }

    @Override
    public WaterPatch read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("a water patch outside region y 0");
        WaterPatch p = new WaterPatch(regionKey);
        ScaleDomain domain = domains.byId(in.readInt());
        if (domain == null) throw new IOException("a water patch of a domain that world.json does not list");
        p.allocate(domain);
        p.lastStepS = in.readDouble();
        p.rate = in.readByte();
        if (!Double.isFinite(p.lastStepS) || p.rate < Groundwater.MIN_RATE || p.rate > Groundwater.MAX_RATE) throw new IOException("a water patch that cannot be");
        p.budget.read(in);
        int kinds = BlockKind.values().length;
        for (int c = 0; c < p.cells; c++) {
            p.head[c] = in.readDouble();
            p.flags[c] = in.readByte();
            p.topKind[c] = in.readByte();
            p.yield[c] = in.readFloat();
            p.lakeM[c] = in.readFloat();
            p.aquiferY[c] = in.readInt();
            p.shallowC[c] = in.readFloat();
            p.steamFlux[c] = in.readFloat();
            p.fix[c] = Groundwater.fixOf(p.flags[c]);
            if (!Double.isFinite(p.head[c]) || p.topKind[c] < WaterPatch.UNKNOWN_KIND || p.topKind[c] >= kinds || !(p.yield[c] > 0)
                    || !(p.steamFlux[c] >= 0))
                throw new IOException("a column of groundwater that cannot be");
        }
        return p;
    }

    /** Nothing to compare: the observations that follow a load derive the fixed heads again. */
    @Override
    public boolean reconcile(WaterPatch region, long sectionKey, HostWorld world) {
        return false;
    }
}
