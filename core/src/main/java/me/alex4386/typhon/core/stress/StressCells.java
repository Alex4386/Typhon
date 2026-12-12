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
 *   <li>{@code shearSlipM}: shear slip it accumulated, and {@code openingM}: the opening of its tensile
 *   failures (m), kept apart: slip dilates a fracture for good, an elastic opening only while it gapes;</li>
 *   <li>{@code open}: its plane was in tension when it was last tested, so it gapes by its opening; a
 *   closed crack keeps only what slip dilated it by (the groundwater reads this);</li>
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
        public float shearSlipM, openingM;
        public boolean open;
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
    /** Bytes per cell on disk: key, damage, strike, dip, rake, open, slip, opening, six offsets. */
    static final int RECORD = 4 + 4 + 4 + 4 + 4 + 6 * 4;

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
            return 3;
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

        /** The cells as packed copies: the world's thread copies, the writer encodes ({@link #write}'s format). */
        @Override
        public Payload snapshot(Region r) {
            int[] keys = r.cells.keySet().toIntArray();
            java.util.Arrays.sort(keys); // the same file for the same cells
            int n = keys.length;
            int[] damage = new int[n];
            byte[] bytes = new byte[4 * n];
            float[] floats = new float[8 * n];
            for (int i = 0; i < n; i++) {
                Cell c = r.cells.get(keys[i]);
                damage[i] = c.damage;
                bytes[4 * i] = c.strike;
                bytes[4 * i + 1] = c.dip;
                bytes[4 * i + 2] = c.rake;
                bytes[4 * i + 3] = (byte) (c.open ? 1 : 0);
                floats[8 * i] = c.shearSlipM;
                floats[8 * i + 1] = c.openingM;
                System.arraycopy(c.offset, 0, floats, 8 * i + 2, 6);
            }
            return new Payload() {
                @Override
                public void write(DataOutput out) throws IOException {
                    out.writeInt(n);
                    for (int i = 0; i < n; i++) {
                        out.writeInt(keys[i]);
                        out.writeInt(damage[i]);
                        for (int b = 0; b < 4; b++) out.writeByte(bytes[4 * i + b]);
                        for (int f = 0; f < 8; f++) out.writeFloat(floats[8 * i + f]);
                    }
                }

                @Override
                public long size() {
                    return 4 + 44L * n;
                }
            };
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
                out.writeByte(c.open ? 1 : 0);
                out.writeFloat(c.shearSlipM);
                out.writeFloat(c.openingM);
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
                c.open = in.readByte() != 0;
                c.shearSlipM = in.readFloat();
                c.openingM = in.readFloat();
                if (c.damage < 0 || !Float.isFinite(c.shearSlipM) || !Float.isFinite(c.openingM)) throw new IOException("a stress cell that is not a number");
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

    /** Told when a cell's failure record changed (its damage, plane or slip): the block of its origin. */
    @FunctionalInterface
    public interface Listener {
        void changed(int x, int y, int z);
    }

    private final java.util.ArrayList<Listener> listeners = new java.util.ArrayList<>();
    /** The lowest and highest region y any cell was or is stored in: where {@link #column} looks. */
    private int minRegionY = Integer.MAX_VALUE, maxRegionY = Integer.MIN_VALUE;

    /** @param store null keeps the cells in memory */
    public StressCells(WorldStore store) {
        Layer l = new Layer();
        layer = store == null ? LayerStore.inMemory(l) : store.layer(l);
        for (long key : layer.stored()) spans(Keys.regionY(key));
    }

    private void spans(int regionY) {
        minRegionY = Math.min(minRegionY, regionY);
        maxRegionY = Math.max(maxRegionY, regionY);
    }

    public void listen(Listener listener) {
        listeners.add(listener);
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
        spans(y >> Keys.REGION_SHIFT);
        Region r = region(Keys.regionOf(x, y, z));
        layer.markDirty(r.key);
        return r.cells.computeIfAbsent(local(x, y, z), k -> new Cell());
    }

    /** The cell changed: it is written by the next save. */
    void changed(int x, int y, int z) {
        layer.markDirty(Keys.regionOf(x, y, z));
        for (int i = 0; i < listeners.size(); i++) listeners.get(i).changed(x, y, z);
    }

    /**
     * Visits the failed cells (damage above 0) whose origin block is at column x, z, lowest first.
     * Looks at every block layer of the regions any cell was stored in: a hash lookup each.
     */
    public void column(int x, int z, Visitor visitor) {
        for (int ry = minRegionY; ry <= maxRegionY; ry++) {
            Region r = regions.get(Keys.region(x >> Keys.REGION_SHIFT, ry, z >> Keys.REGION_SHIFT));
            if (r == null) {
                long key = Keys.region(x >> Keys.REGION_SHIFT, ry, z >> Keys.REGION_SHIFT);
                if (layer.ifLoaded(key) == null && !storedKey(key)) continue;
                r = region(key);
            }
            if (r.cells.isEmpty()) continue;
            int y0 = ry << Keys.REGION_SHIFT;
            for (int ly = 0; ly < 256; ly++) {
                Cell c = r.cells.get(local(x, y0 + ly, z));
                if (c != null && c.damage > 0) visitor.cell(x, y0 + ly, z, c);
            }
        }
    }

    /** Whether any cell is kept in the 256-block column of regions holding block column x, z (stored or in memory). */
    public boolean anyIn(int x, int z) {
        for (int ry = minRegionY; ry <= maxRegionY; ry++) {
            long key = Keys.region(x >> Keys.REGION_SHIFT, ry, z >> Keys.REGION_SHIFT);
            Region r = regions.get(key);
            if (r != null ? !r.cells.isEmpty() : storedKey(key)) return true;
        }
        return false;
    }

    private it.unimi.dsi.fastutil.longs.LongOpenHashSet storedKeys;

    private boolean storedKey(long key) {
        if (storedKeys == null) storedKeys = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(layer.stored());
        return storedKeys.contains(key);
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
