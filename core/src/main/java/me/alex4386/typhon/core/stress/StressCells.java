package me.alex4386.typhon.core.stress;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * What failure left in the rock, per heat-grid cell (layer {@code stress.cells}): sparse, only the
 * cells that failed or took load from a neighbour that failed. A cell is keyed by its origin block
 * (the lowest x, y and z of it). It holds:
 *
 * <ul>
 *   <li>{@code damage}: failures it had, up to 255. A damaged cell has lost its cohesion and tensile
 *   strength and slips on its plane by friction alone ({@link Seismicity}).</li>
 *   <li>its plane: strike and dip, one byte each, and the rake of its last slip (one byte; 255 for an
 *   opening crack);</li>
 *   <li>{@code slipM}: slip and opening it accumulated (m);</li>
 *   <li>{@code offset}: the stress its own failures took off it and its neighbours' failures put on it
 *   (6 components, Pa, tension positive, as {@link StressTensor}). The stress field is a sum of closed
 *   forms of the bodies; this is what the cascade changed on top of it.</li>
 * </ul>
 */
public final class StressCells {
    /** One cell. Angles are stored in a byte each; read them through the methods. */
    public static final class Cell {
        public int damage;
        byte strike, dip, rake = (byte) TENSILE;
        public float slipM;
        public final float[] offset = new float[6];

        public double strikeRad() {
            return (strike & 255) * (2 * Math.PI / 256);
        }

        public double dipRad() {
            return (dip & 255) * (Math.PI / 2 / 255);
        }

        /** NaN for an opening crack. */
        public double rakeRad() {
            int r = rake & 255;
            return r == TENSILE ? Double.NaN : r * (2 * Math.PI / 254) - Math.PI;
        }

        void plane(double strikeRad, double dipRad, double rakeRad) {
            strike = (byte) Math.floorMod(Math.round(strikeRad / (2 * Math.PI) * 256), 256);
            dip = (byte) Math.clamp(Math.round(dipRad / (Math.PI / 2) * 255), 0, 255);
            rake = (byte) (rakeRad == rakeRad ? Math.floorMod(Math.round((rakeRad + Math.PI) / (2 * Math.PI) * 254), 254) : TENSILE);
        }

        void offset(StressTensor out) {
            out.ee = offset[0];
            out.nn = offset[1];
            out.uu = offset[2];
            out.en = offset[3];
            out.eu = offset[4];
            out.nu = offset[5];
        }

        void addOffset(StressTensor t, double k) {
            offset[0] += (float) (k * t.ee);
            offset[1] += (float) (k * t.nn);
            offset[2] += (float) (k * t.uu);
            offset[3] += (float) (k * t.en);
            offset[4] += (float) (k * t.eu);
            offset[5] += (float) (k * t.nu);
        }
    }

    static final int TENSILE = 255;
    /** Bytes per cell on disk: key, damage, strike, dip, rake, slip, six offsets. */
    static final int RECORD = 4 + 4 + 4 + 6 * 4;

    static final class Region {
        final long key;
        final Int2ObjectOpenHashMap<Cell> cells = new Int2ObjectOpenHashMap<>();

        Region(long key) {
            this.key = key;
        }
    }

    private static final class Layer implements RegionLayer<Region> {
        @Override
        public String id() {
            return "stress.cells";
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
        public boolean isEmpty(Region r) {
            return r.cells.isEmpty();
        }

        @Override
        public boolean keep(Region r) {
            return true;
        }

        @Override
        public void write(Region r, DataOutput out) throws IOException {
            int[] keys = r.cells.keySet().toIntArray();
            java.util.Arrays.sort(keys); // the same file for the same cells
            out.writeInt(keys.length);
            for (int k : keys) {
                Cell c = r.cells.get(k);
                out.writeInt(k);
                out.writeInt(c.damage);
                out.writeByte(c.strike);
                out.writeByte(c.dip);
                out.writeByte(c.rake);
                out.writeByte(0);
                out.writeFloat(c.slipM);
                for (float f : c.offset) out.writeFloat(f);
            }
        }

        @Override
        public Region read(long regionKey, DataInput in) throws IOException {
            Region r = new Region(regionKey);
            int n = in.readInt();
            if (n < 0 || n > 1 << 24) throw new IOException("a stress region of " + n + " cells");
            for (int i = 0; i < n; i++) {
                int k = in.readInt();
                if ((k & ~0xFFFFFF) != 0) throw new IOException("a stress cell outside its region");
                Cell c = new Cell();
                c.damage = in.readInt();
                c.strike = in.readByte();
                c.dip = in.readByte();
                c.rake = in.readByte();
                in.readByte();
                c.slipM = in.readFloat();
                if (c.damage < 0 || !Float.isFinite(c.slipM)) throw new IOException("a stress cell that is not a number");
                for (int j = 0; j < 6; j++) {
                    c.offset[j] = in.readFloat();
                    if (!Float.isFinite(c.offset[j])) throw new IOException("a stress offset that is not a number");
                }
                r.cells.put(k, c);
            }
            return r;
        }

        @Override
        public boolean reconcile(Region region, long sectionKey, HostWorld world) {
            return false; // nothing in the blocks says where rock broke
        }
    }

    private final LayerStore<Region> layer;
    /** Regions in use: the store keeps them ({@link Layer#keep}), this map finds them without a lookup in it. */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Region> regions = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /** @param store null keeps the cells in memory */
    public StressCells(WorldStore store) {
        Layer l = new Layer();
        layer = store == null ? LayerStore.inMemory(l) : store.layer(l);
    }

    private static int local(int x, int y, int z) {
        return (y & 255) << 16 | (z & 255) << 8 | (x & 255);
    }

    private Region region(long key) {
        Region r = regions.get(key);
        if (r == null) regions.put(key, r = layer.region(key));
        return r;
    }

    /** The cell whose origin block is x, y, z, or null where nothing failed there. */
    public Cell get(int x, int y, int z) {
        return region(Keys.regionOf(x, y, z)).cells.get(local(x, y, z));
    }

    Cell make(int x, int y, int z) {
        Region r = region(Keys.regionOf(x, y, z));
        layer.markDirty(r.key);
        return r.cells.computeIfAbsent(local(x, y, z), k -> new Cell());
    }

    /** The cell changed: it is written by the next save. */
    void changed(int x, int y, int z) {
        layer.markDirty(Keys.regionOf(x, y, z));
    }

    /** Visits every cell, stored or in memory, in the order of their keys: for tests and dumps. */
    public void forEach(Visitor visitor) {
        for (long key : layer.stored()) region(key);
        long[] keys = regions.keySet().toLongArray();
        java.util.Arrays.sort(keys);
        for (long key : keys) {
            Region r = regions.get(key);
            int rx = Keys.regionX(key) << Keys.REGION_SHIFT, ry = Keys.regionY(key) << Keys.REGION_SHIFT, rz = Keys.regionZ(key) << Keys.REGION_SHIFT;
            int[] locals = r.cells.keySet().toIntArray();
            java.util.Arrays.sort(locals);
            for (int k : locals) visitor.cell(rx + (k & 255), ry + (k >>> 16 & 255), rz + (k >>> 8 & 255), r.cells.get(k));
        }
    }

    public interface Visitor {
        void cell(int x, int y, int z, Cell cell);
    }
}
