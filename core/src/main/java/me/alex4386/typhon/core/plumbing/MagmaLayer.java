package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code magma.cells}: the sections of {@link MagmaCells}. Per section the id of
 * its domain and, per cell, the magma fraction, its composition (with FeO, Ni, Cr, Cu and Au), the sheet share, the melted share
 * of the rock, the reservoir id and the flags.
 *
 * With them what block expression keeps: the share of each cell that froze and is still to be
 * written as plutonic rock and its grain class, the silica and grain of each sheet block, and the masks of the blocks it drew ({@code shown}, {@code mush},
 * {@code sheet}, {@code sheetMush}; one bit per block, written only where a bit is set). Last, the section's entries of
 * {@code ore.cells} ({@link OreCell}).
 *
 * <p>Nothing is compared with blocks when a region is read, and nothing is read in the chunk-load
 * path: block expression asks for a bulk read of each section it has drawn in, and compares when
 * that is served (blocks win against what was written). Until then the section is closed to it.
 */
final class MagmaLayer implements RegionLayer<MagmaLayer.Region> {
    static final class Region {
        final long key;
        final Int2ObjectOpenHashMap<MagmaCells.Section> sections = new Int2ObjectOpenHashMap<>();
        boolean dirty;

        Region(long key) {
            this.key = key;
        }
    }

    private final Domains domains;

    MagmaLayer(Domains domains) {
        this.domains = domains;
    }

    @Override
    public String id() {
        return "magma.cells";
    }

    @Override
    public int version() {
        return 7;
    }

    @Override
    public Region empty(long regionKey) {
        return new Region(regionKey);
    }

    @Override
    public boolean isEmpty(Region region) {
        return region.sections.isEmpty();
    }

    @Override
    public boolean keep(Region region) {
        return true; // the plumbing holds references into every region it has
    }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        out.writeInt(region.sections.size());
        for (Int2ObjectMap.Entry<MagmaCells.Section> e : region.sections.int2ObjectEntrySet()) {
            MagmaCells.Section sec = e.getValue();
            out.writeShort(e.getIntKey());
            writeCells(sec, out);
            writeOre(sec, out);
        }
    }

    /** A copy of each section (the ore as bytes): the world's thread copies, the writer encodes. */
    @Override
    public Payload snapshot(Region region) throws IOException {
        int n = region.sections.size(), i = 0;
        int[] index = new int[n];
        MagmaCells.Section[] copies = new MagmaCells.Section[n];
        byte[][] ore = new byte[n][];
        long size = 4;
        for (Int2ObjectMap.Entry<MagmaCells.Section> e : region.sections.int2ObjectEntrySet()) {
            MagmaCells.Section sec = e.getValue();
            index[i] = e.getIntKey();
            copies[i] = new MagmaCells.Section(sec);
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(64);
            java.io.DataOutputStream to = new java.io.DataOutputStream(bytes);
            writeOre(sec, to);
            to.flush();
            ore[i] = bytes.toByteArray();
            size += 6 + 56L * sec.m.length + ore[i].length;
            i++;
        }
        long bytes = size;
        return new Payload() {
            @Override
            public void write(DataOutput out) throws IOException {
                out.writeInt(n);
                for (int k = 0; k < n; k++) {
                    out.writeShort(index[k]);
                    writeCells(copies[k], out);
                    out.write(ore[k]);
                }
            }

            @Override
            public long size() {
                return bytes;
            }
        };
    }

    private static void writeCells(MagmaCells.Section sec, DataOutput out) throws IOException {
        out.writeInt(sec.domain.id);
        for (int i = 0; i < sec.m.length; i++) {
            out.writeFloat(sec.m[i]);
            out.writeFloat(sec.silica[i]);
            out.writeFloat(sec.h2o[i]);
            out.writeFloat(sec.co2[i]);
            out.writeFloat(sec.sulfur[i]);
            out.writeFloat(sec.feo[i]);
            out.writeFloat(sec.ni[i]);
            out.writeFloat(sec.cr[i]);
            out.writeFloat(sec.cu[i]);
            out.writeFloat(sec.au[i]);
            out.writeFloat(sec.sheetM[i]);
            out.writeFloat(sec.melted[i]);
            out.writeShort(sec.body[i]);
            out.writeByte(sec.flags[i]);
            out.writeFloat(sec.pluton[i]);
            out.writeByte(sec.grain[i]);
        }
        mask(out, sec.shown);
        mask(out, sec.mush);
        mask(out, sec.sheet);
        mask(out, sec.sheetMush);
        out.writeBoolean(sec.sheetSilica != null);
        if (sec.sheetSilica != null) {
            for (int b = 0; b < 4096; b++) {
                out.writeFloat(sec.sheetSilica[b]);
                out.writeByte(sec.sheetGrain[b]);
                out.writeByte(sec.sheetAxis[b]);
            }
        }
    }

    private static void writeOre(MagmaCells.Section sec, DataOutput out) throws IOException {
        out.writeShort(sec.ore == null ? 0 : sec.ore.size());
        if (sec.ore != null) {
            for (Int2ObjectMap.Entry<OreCell> o : sec.ore.int2ObjectEntrySet()) {
                out.writeShort(o.getIntKey());
                o.getValue().write(out);
            }
        }
    }

    private static void mask(DataOutput out, long[] bits) throws IOException {
        boolean any = false;
        if (bits != null) for (long b : bits) any |= b != 0;
        out.writeBoolean(any);
        if (any) for (long b : bits) out.writeLong(b);
    }

    private static long[] mask(DataInput in) throws IOException {
        if (!in.readBoolean()) return null;
        long[] bits = new long[64];
        for (int i = 0; i < 64; i++) bits[i] = in.readLong();
        return bits;
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int n = in.readInt();
        if (n < 0 || n > Keys.REGION_SECTIONS) throw new IOException(n + " sections in a region");
        int rx = Keys.regionX(regionKey) << Keys.REGION_SECTION_SHIFT, ry = Keys.regionY(regionKey) << Keys.REGION_SECTION_SHIFT,
                rz = Keys.regionZ(regionKey) << Keys.REGION_SECTION_SHIFT;
        for (int s = 0; s < n; s++) {
            int index = in.readUnsignedShort();
            if (index >= Keys.REGION_SECTIONS || region.sections.containsKey(index)) throw new IOException("a section twice, or outside its region");
            ScaleDomain domain = domains.byId(in.readInt());
            if (domain == null) throw new IOException("a magma section of a domain that world.json does not list");
            MagmaCells.Section sec = new MagmaCells.Section(
                    Keys.section(rx + Keys.localX(index), ry + Keys.localY(index), rz + Keys.localZ(index)), domain);
            for (int i = 0; i < sec.m.length; i++) {
                sec.m[i] = in.readFloat();
                sec.silica[i] = in.readFloat();
                sec.h2o[i] = in.readFloat();
                sec.co2[i] = in.readFloat();
                sec.sulfur[i] = in.readFloat();
                sec.feo[i] = in.readFloat();
                sec.ni[i] = in.readFloat();
                sec.cr[i] = in.readFloat();
                sec.cu[i] = in.readFloat();
                sec.au[i] = in.readFloat();
                if (!(sec.feo[i] >= 0 && sec.ni[i] >= 0 && sec.cr[i] >= 0 && sec.cu[i] >= 0 && sec.au[i] >= 0)) throw new IOException("metals that cannot be");
                sec.sheetM[i] = in.readFloat();
                sec.melted[i] = in.readFloat();
                sec.body[i] = in.readShort();
                sec.flags[i] = in.readByte();
                sec.pluton[i] = in.readFloat();
                if (!(sec.pluton[i] >= 0 && sec.pluton[i] <= 1)) throw new IOException("a magma cell that cannot be");
                sec.grain[i] = in.readByte();
                if (sec.grain[i] < 0 || sec.grain[i] > IgneousRock.Grain.values().length) throw new IOException("a grain class that cannot be");
                if (!(sec.m[i] >= 0 && sec.m[i] <= 1) || !(sec.sheetM[i] >= 0) || !(sec.melted[i] >= 0 && sec.melted[i] <= 1)
                        || !Float.isFinite(sec.silica[i]) || !Float.isFinite(sec.h2o[i]) || !Float.isFinite(sec.co2[i]) || !Float.isFinite(sec.sulfur[i]))
                    throw new IOException("a magma cell that cannot be");
                if (sec.m[i] > 0 || sec.sheetM[i] > 0) sec.used++;
            }
            sec.shown = mask(in);
            sec.mush = mask(in);
            sec.sheet = mask(in);
            sec.sheetMush = mask(in);
            if (in.readBoolean()) {
                sec.sheetSilica = new float[4096];
                sec.sheetGrain = new byte[4096];
                sec.sheetAxis = new byte[4096];
                for (int b = 0; b < 4096; b++) {
                    sec.sheetSilica[b] = in.readFloat();
                    sec.sheetGrain[b] = in.readByte();
                    sec.sheetAxis[b] = in.readByte();
                    if (!Float.isFinite(sec.sheetSilica[b]) || sec.sheetGrain[b] < 0 || sec.sheetGrain[b] > IgneousRock.Grain.values().length
                            || sec.sheetAxis[b] < HostWorld.AXIS_Y || sec.sheetAxis[b] > HostWorld.AXIS_Z)
                        throw new IOException("a sheet block that cannot be");
                }
            }
            int ores = in.readUnsignedShort();
            if (ores > sec.m.length) throw new IOException(ores + " ore cells in a section");
            for (int o = 0; o < ores; o++) {
                int i = in.readUnsignedShort();
                if (i >= sec.m.length) throw new IOException("an ore cell outside its section");
                if (sec.ore == null) sec.ore = new Int2ObjectOpenHashMap<>();
                if (sec.ore.put(i, OreCell.read(in)) != null) throw new IOException("an ore cell twice");
            }
            region.sections.put(index, sec);
        }
        return region;
    }

    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        return false;
    }
}
