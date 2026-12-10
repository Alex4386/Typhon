package me.alex4386.typhon.core.store;

import it.unimi.dsi.fastutil.ints.Int2DoubleMap;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A layer for tests: one double per block, kept only where the world has lava. */
final class CellLayer implements RegionLayer<CellLayer.Region> {
    static final class Region {
        final long key;
        /** Keyed by the block's position in the region: 8 bits each of y, z, x. */
        final Int2DoubleOpenHashMap cells = new Int2DoubleOpenHashMap();

        Region(long key) {
            this.key = key;
        }
    }

    String id = "test.cells";
    int version = 1;
    final List<Long> reconciled = new ArrayList<>();
    int writes, reads;
    /** Regions holding this value are kept in memory. */
    double keep = Double.NaN;

    static int index(int x, int y, int z) {
        return (y & 255) << 16 | (z & 255) << 8 | (x & 255);
    }

    static void put(LayerStore<Region> store, int x, int y, int z, double value) {
        long key = Keys.regionOf(x, y, z);
        store.region(key).cells.put(index(x, y, z), value);
        store.markDirty(key);
    }

    static double get(LayerStore<Region> store, int x, int y, int z) {
        return store.region(Keys.regionOf(x, y, z)).cells.getOrDefault(index(x, y, z), Double.NaN);
    }

    @Override public String id() { return id; }
    @Override public int version() { return version; }
    @Override public Region empty(long regionKey) { return new Region(regionKey); }
    @Override public boolean isEmpty(Region region) { return region.cells.isEmpty(); }
    @Override public boolean keep(Region region) { return region.cells.containsValue(keep); }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        writes++;
        out.writeInt(region.cells.size());
        for (Int2DoubleMap.Entry e : region.cells.int2DoubleEntrySet()) {
            out.writeInt(e.getIntKey());
            out.writeDouble(e.getDoubleValue());
        }
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        reads++;
        Region region = new Region(regionKey);
        int n = in.readInt();
        for (int i = 0; i < n; i++) region.cells.put(in.readInt(), in.readDouble());
        return region;
    }

    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        reconciled.add(sectionKey);
        int baseX = Keys.regionX(region.key) << 8, baseY = Keys.regionY(region.key) << 8, baseZ = Keys.regionZ(region.key) << 8;
        boolean dropped = false;
        for (IntIterator it = region.cells.keySet().iterator(); it.hasNext(); ) {
            int i = it.nextInt();
            int x = baseX + (i & 255), y = baseY + (i >> 16 & 255), z = baseZ + (i >> 8 & 255);
            if (Keys.sectionOf(x, y, z) != sectionKey || world.kind(x, y, z) == BlockKind.LAVA) continue;
            it.remove();
            dropped = true;
        }
        return dropped;
    }
}
