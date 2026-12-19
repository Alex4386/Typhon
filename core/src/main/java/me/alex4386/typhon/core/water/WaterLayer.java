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
 * cave level, the shallow temperature and the steam flux; and the permeability structure: the
 * fractures projected from {@code stress.cells} and their pore volume, the lava rock and conduit
 * breccia, the silica ledger with its span and pores, seal, alteration and its depth, and the frozen
 * dikes across its faces.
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
        return 3;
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
        float[][] structure = structure(p);
        for (int c = 0; c < p.cells; c++) {
            out.writeDouble(p.head[c]);
            out.writeByte(p.flags[c]);
            out.writeByte(p.topKind[c]);
            out.writeFloat(p.yield[c]);
            out.writeFloat(p.lakeM[c]);
            out.writeInt(p.aquiferY[c]);
            out.writeFloat(p.shallowC[c]);
            out.writeFloat(p.steamFlux[c]);
            for (float[] a : structure) out.writeFloat(a[c]);
        }
    }

    /**
     * A copy of the patch's saved arrays: the world's thread copies, the writer encodes ({@link #write}'s format). The
     * copy of a whole patch (some thirty arrays of up to 65,536 cells) stalled the save's tick by milliseconds, so it is
     * taken an array at a time ({@link #snapshotInPieces}).
     */
    @Override
    public Payload snapshot(WaterPatch p) throws IOException {
        SnapshotPieces pieces = snapshotInPieces(p);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        return pieces.payload();
    }

    @Override
    public SnapshotPieces snapshotInPieces(WaterPatch p) {
        return new SnapshotPieces() {
            final int cells = p.cells;
            final float[][] structure = structure(p);
            final float[][] floats = {p.yield, p.lakeM, p.shallowC, p.steamFlux};
            final int arrays = 4 + floats.length + structure.length;
            byte[] header;
            double[] heads;
            byte[] flags, kinds;
            int[] aquiferY;
            /** The next array to copy, in the order {@link #copy} takes them. */
            int at;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
                if (header == null) {
                    me.alex4386.typhon.core.store.ByteSink head = new me.alex4386.typhon.core.store.ByteSink(256);
                    head.writeInt(p.domain.id);
                    head.writeDouble(p.lastStepS);
                    head.writeByte(p.rate);
                    p.budget.write(head);
                    header = head.toByteArray();
                }
                while (at < arrays) {
                    copy(at++);
                    // an array of a patch: a cell is some nanoseconds
                    budget.work(Math.max(1, cells >> 11));
                    if (budget.spent()) break;
                }
                return at >= arrays;
            }

            private void copy(int i) {
                switch (i) {
                    case 0 -> heads = java.util.Arrays.copyOf(p.head, cells);
                    case 1 -> flags = java.util.Arrays.copyOf(p.flags, cells);
                    case 2 -> kinds = java.util.Arrays.copyOf(p.topKind, cells);
                    case 3 -> aquiferY = java.util.Arrays.copyOf(p.aquiferY, cells);
                    default -> {
                        int f = i - 4;
                        if (f < floats.length) floats[f] = java.util.Arrays.copyOf(floats[f], cells);
                        else structure[f - floats.length] = java.util.Arrays.copyOf(structure[f - floats.length], cells);
                    }
                }
            }

            @Override
            public Payload payload() {
                long size = header.length + (long) cells * (8 + 1 + 1 + 4 * 4 + 4 + 4L * structure.length);
                return new Payload() {
                    @Override
                    public void write(DataOutput out) throws IOException {
                        out.write(header);
                        for (int c = 0; c < cells; c++) {
                            out.writeDouble(heads[c]);
                            out.writeByte(flags[c]);
                            out.writeByte(kinds[c]);
                            out.writeFloat(floats[0][c]);
                            out.writeFloat(floats[1][c]);
                            out.writeInt(aquiferY[c]);
                            out.writeFloat(floats[2][c]);
                            out.writeFloat(floats[3][c]);
                            for (float[] a : structure) out.writeFloat(a[c]);
                        }
                    }

                    @Override
                    public long size() {
                        return size;
                    }
                };
            }
        };
    }

    @Override
    public WaterPatch read(long regionKey, DataInput in) throws IOException {
        Pieces<WaterPatch> pieces = readInPieces(regionKey, in);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        return pieces.region();
    }

    /** A column at a time: a patch holds thousands, and its read after a world opens took milliseconds of the world's thread whole. */
    @Override
    public Pieces<WaterPatch> readInPieces(long regionKey, DataInput in) throws IOException {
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
        float[][] structure = structure(p);
        return new Pieces<>() {
            private int c;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
                while (c < p.cells) {
                    column(p, c, in, structure, kinds);
                    c++;
                    budget.work(1);
                    if (budget.spent()) break;
                }
                return c == p.cells;
            }

            @Override
            public WaterPatch region() {
                return p;
            }
        };
    }

    private static void column(WaterPatch p, int c, DataInput in, float[][] structure, int kinds) throws IOException {
        p.head[c] = in.readDouble();
        p.flags[c] = in.readByte();
        p.topKind[c] = in.readByte();
        p.yield[c] = in.readFloat();
        p.lakeM[c] = in.readFloat();
        p.aquiferY[c] = in.readInt();
        p.shallowC[c] = in.readFloat();
        p.steamFlux[c] = in.readFloat();
        for (float[] a : structure) a[c] = in.readFloat();
        if (!(p.fracX[c] >= 0 && p.fracZ[c] >= 0 && p.fracUp[c] >= 0 && p.seal[c] >= 0 && p.seal[c] <= 1 && p.alteration[c] >= 0
                && p.alteration[c] <= 1 && p.damX[c] >= 0 && p.damZ[c] >= 0 && p.silicaKg[c] >= 0 && p.sealVar[c] >= 0 && p.fracPore[c] >= 0 && !(p.poreM3[c] < 0)))
            throw new IOException("a column of ground structure that cannot be");
        p.fix[c] = Groundwater.fixOf(p.flags[c]);
        if (!Double.isFinite(p.head[c]) || p.topKind[c] < WaterPatch.UNKNOWN_KIND || p.topKind[c] >= kinds || !(p.yield[c] > 0)
                || !(p.steamFlux[c] >= 0))
            throw new IOException("a column of groundwater that cannot be");
    }

    /** The saved arrays of the permeability structure, in their order on disk. */
    private static float[][] structure(WaterPatch p) {
        return new float[][] {p.fracTop, p.fracBottom, p.fracX, p.fracZ, p.fracUp, p.lavaTop, p.lavaBase, p.brecciaTop, p.brecciaBottom, p.seal,
                p.alteration, p.damX, p.damZ, p.damTopX, p.damTopZ, p.silicaKg, p.sealMean, p.sealVar, p.poreM3, p.fracPore, p.alterBottom};
    }

    /** Nothing to compare: the observations that follow a load derive the fixed heads again. */
    @Override
    public boolean reconcile(WaterPatch region, long sectionKey, HostWorld world) {
        return false;
    }
}
