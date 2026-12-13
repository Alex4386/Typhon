package me.alex4386.typhon.core.heat;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code heat.cells}: the sections of the heat field. Per section: the id of its
 * domain, its clock and step class, the tops and climate its background was made with, the
 * materials, the enthalpy as raw floats (bit-exact, so energy is conserved across a save) and, where
 * kept, the peak temperature on a logarithmic byte scale.
 *
 * <p>Nothing is compared with blocks when a region is read: its sections are flagged unverified and
 * ask for a bulk read, which derives their materials again.
 */
final class HeatLayer implements RegionLayer<HeatLayer.Region> {
    static final class Region {
        final long key;
        /** By {@code Keys.sectionInRegion}. */
        final Int2ObjectOpenHashMap<HeatSection> sections = new Int2ObjectOpenHashMap<>();
        boolean dirty;
        /** Sections read and not yet taken up by the field (HeatField.adopt), a few per step; null when none. */
        java.util.ArrayDeque<HeatSection> toAdopt;

        Region(long key) {
            this.key = key;
        }
    }

    private static final int VERIFIED = 1, PEAK = 2;
    /** The peak scale: byte b ≥ 1 is PEAK_MIN_C × PEAK_RATIO^((b − 1) / 254); 0 is "none". */
    private static final double PEAK_MIN_C = 50, PEAK_RATIO = 40;

    private final HeatField field;
    private final Domains domains;

    HeatLayer(HeatField field, Domains domains) {
        this.field = field;
        this.domains = domains;
    }

    static int peakByte(float c) {
        if (!(c >= PEAK_MIN_C)) return 0;
        return (int) Math.clamp(Math.round(Math.log(c / PEAK_MIN_C) / Math.log(PEAK_RATIO) * 254) + 1, 1, 255);
    }

    static float peakC(int b) {
        return b == 0 ? 0 : (float) (PEAK_MIN_C * Math.pow(PEAK_RATIO, (b - 1) / 254.0));
    }

    @Override
    public String id() {
        return "heat.cells";
    }

    @Override
    public int version() {
        return 1;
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
        return field.keep(region);
    }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        out.writeInt(region.sections.size());
        for (Int2ObjectMap.Entry<HeatSection> e : region.sections.int2ObjectEntrySet()) {
            HeatSection sec = e.getValue();
            writeSection(out, e.getIntKey(), sec.domain.id, sec.lastStepS, sec.rate, sec.materialVerified, sec.surfC, sec.top, sec.mat, sec.h, sec.peakC);
        }
    }

    private static void writeSection(DataOutput out, int index, int domain, double lastStepS, byte rate, boolean verified, double surfC, short[] tops,
                                     byte[] mat, float[] h, float[] peakC) throws IOException {
        out.writeShort(index);
        out.writeInt(domain);
        out.writeDouble(lastStepS);
        out.writeByte(rate);
        out.writeByte((verified ? VERIFIED : 0) | (peakC != null ? PEAK : 0));
        out.writeDouble(surfC);
        for (short top : tops) out.writeShort(top);
        out.write(mat);
        // the floats in one piece, big-endian raw bits as writeInt wrote them
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(h.length * 4);
        bytes.asFloatBuffer().put(h);
        out.write(bytes.array());
        if (peakC != null) for (float peak : peakC) out.writeByte(peakByte(peak));
    }

    /** A copy of each section's arrays: the world's thread copies, the writer encodes. */
    @Override
    public Payload snapshot(Region region) {
        int n = region.sections.size(), i = 0;
        int[] index = new int[n], domain = new int[n];
        double[] lastStepS = new double[n], surfC = new double[n];
        byte[] rate = new byte[n];
        boolean[] verified = new boolean[n];
        short[][] tops = new short[n][];
        byte[][] mat = new byte[n][];
        float[][] h = new float[n][], peakC = new float[n][];
        long size = 4;
        for (Int2ObjectMap.Entry<HeatSection> e : region.sections.int2ObjectEntrySet()) {
            HeatSection sec = e.getValue();
            index[i] = e.getIntKey();
            domain[i] = sec.domain.id;
            lastStepS[i] = sec.lastStepS;
            surfC[i] = sec.surfC;
            rate[i] = sec.rate;
            verified[i] = sec.materialVerified;
            tops[i] = sec.top.clone();
            mat[i] = sec.mat.clone();
            h[i] = sec.h.clone();
            peakC[i] = sec.peakC != null ? sec.peakC.clone() : null;
            size += 24 + 2L * tops[i].length + 5L * h[i].length + (peakC[i] != null ? h[i].length : 0);
            i++;
        }
        long bytes = size;
        return new Payload() {
            @Override
            public void write(DataOutput out) throws IOException {
                out.writeInt(n);
                for (int k = 0; k < n; k++) writeSection(out, index[k], domain[k], lastStepS[k], rate[k], verified[k], surfC[k], tops[k], mat[k], h[k], peakC[k]);
            }

            @Override
            public long size() {
                return bytes;
            }
        };
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Pieces<Region> pieces = readInPieces(regionKey, in);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        return pieces.region();
    }

    /** A section at a time: a region holds up to thousands of them, and takes milliseconds to read whole. */
    @Override
    public Pieces<Region> readInPieces(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int n = in.readInt();
        if (n < 0 || n > Keys.REGION_SECTIONS) throw new IOException(n + " sections in a region");
        return new Pieces<>() {
            private int s;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
                while (s < n) {
                    HeatSection sec = readSection(region, in);
                    s++;
                    budget.work(1 + (sec.h.length >> 6));
                    if (budget.spent()) break;
                }
                return s == n;
            }

            @Override
            public Region region() {
                return region;
            }
        };
    }

    private HeatSection readSection(Region region, DataInput in) throws IOException {
        long regionKey = region.key;
        int rx = Keys.regionX(regionKey) << Keys.REGION_SECTION_SHIFT, ry = Keys.regionY(regionKey) << Keys.REGION_SECTION_SHIFT,
                rz = Keys.regionZ(regionKey) << Keys.REGION_SECTION_SHIFT;
        int kinds = me.alex4386.typhon.core.platform.BlockKind.values().length;
        int index = in.readUnsignedShort();
        if (index >= Keys.REGION_SECTIONS || region.sections.containsKey(index)) throw new IOException("a section twice, or outside its region");
        ScaleDomain domain = domains.byId(in.readInt());
        if (domain == null) throw new IOException("a section of a domain that world.json does not list");
        long key = Keys.section(rx + Keys.localX(index), ry + Keys.localY(index), rz + Keys.localZ(index));
        HeatSection sec = new HeatSection(key, domain);
        sec.lastStepS = in.readDouble();
        sec.rate = in.readByte();
        int flags = in.readUnsignedByte();
        sec.surfC = in.readDouble();
        if (!Double.isFinite(sec.lastStepS) || !Double.isFinite(sec.surfC) || sec.rate < HeatField.MIN_RATE || sec.rate > HeatField.MAX_RATE)
            throw new IOException("a section that cannot be");
        for (int c = 0; c < sec.top.length; c++) sec.top[c] = in.readShort();
        in.readFully(sec.mat);
        for (byte kind : sec.mat) if (kind < 0 || kind >= kinds) throw new IOException("a material this version does not know");
        byte[] raw = new byte[sec.h.length * 4];
        in.readFully(raw);
        java.nio.ByteBuffer.wrap(raw).asFloatBuffer().get(sec.h);
        for (float h : sec.h) if (!Float.isFinite(h)) throw new IOException("an enthalpy that is not a number");
        if ((flags & PEAK) != 0) {
            sec.peakC = new float[sec.h.length];
            for (int i = 0; i < sec.h.length; i++) sec.peakC[i] = peakC(in.readUnsignedByte());
        }
        field.background(sec);
        region.sections.put(index, sec);
        return sec;
    }

    /** Nothing in the load path: the field asks for a bulk read of each section, and blocks win there. */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        return false;
    }
}
