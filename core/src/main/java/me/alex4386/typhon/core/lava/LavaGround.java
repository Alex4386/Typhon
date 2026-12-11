package me.alex4386.typhon.core.lava;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code lava.ground}: what each column keeps of the lava that froze on it. It
 * changes only when frozen lava is written to the world, and an entry always describes blocks that
 * are in the world: the floor at {@code topY} is lava rock with {@code residualM} more on it than
 * the blocks show.
 */
final class LavaGround implements RegionLayer<LavaGround.Region> {
    /**
     * One column.
     *
     * <ul>
     * <li>{@code topY}: Y of the floor block the entry belongs to; the entry is void once the floor is elsewhere;
     * <li>{@code baseY}: Y of the floor block the lava rock under {@code topY} stands on: the blocks
     * in (baseY, topY] are lava rock, of this flow and of the flows under it that were still listed when it froze;
     * <li>{@code residualM}: frozen lava on that block that is thinner than a block, so no block shows it (m);
     * <li>{@code blockM}: the length of a block in the field that left it (m). Fields of other scales
     * read the residual as that share of a block: the ground is the same blocks for all of them;
     * <li>{@code frozenC}, {@code slabM}, {@code frozenAtS}: the rock was a slab this thick at this
     * temperature when it froze, at this time on the world's lava clock: its temperature since is closed form;
     * <li>{@code heatedS}: how long lava had been heating the ground when it froze (s): the ground
     * forgets that in the time it took, and lava arriving meanwhile loses less heat to it;
     * <li>{@code silica}: SiO2 of the lava that froze last (wt%).
     * </ul>
     */
    static final class Ground {
        int topY, baseY;
        float residualM, blockM, frozenC, slabM, heatedS, silica;
        double frozenAtS;
    }

    static final class Region {
        final long key;
        /** By {@link #local}. One entry per column and vertical region. */
        final Int2ObjectOpenHashMap<Ground> columns = new Int2ObjectOpenHashMap<>();

        Region(long key) {
            this.key = key;
        }
    }

    /** Bytes one entry takes in a region file, before compression. */
    static final int ENTRY_BYTES = 42;

    private final LavaWorld lava;

    LavaGround(LavaWorld lava) {
        this.lava = lava;
    }

    static int local(int x, int z) {
        return (z & 255) << 8 | (x & 255);
    }

    @Override
    public String id() {
        return "lava.ground";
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
    public boolean isEmpty(Region region) {
        return region.columns.isEmpty();
    }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        out.writeInt(region.columns.size());
        for (Int2ObjectMap.Entry<Ground> e : region.columns.int2ObjectEntrySet()) {
            Ground g = e.getValue();
            out.writeShort(e.getIntKey());
            out.writeInt(g.topY);
            out.writeInt(g.baseY);
            out.writeFloat(g.residualM);
            out.writeFloat(g.blockM);
            out.writeFloat(g.frozenC);
            out.writeFloat(g.slabM);
            out.writeDouble(g.frozenAtS);
            out.writeFloat(g.heatedS);
            out.writeFloat(g.silica);
        }
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int n = in.readInt();
        if (n < 0 || n > 1 << 16) throw new IOException(n + " columns in a region");
        for (int i = 0; i < n; i++) {
            int local = in.readUnsignedShort();
            Ground g = new Ground();
            g.topY = in.readInt();
            g.baseY = in.readInt();
            g.residualM = in.readFloat();
            g.blockM = in.readFloat();
            g.frozenC = in.readFloat();
            g.slabM = in.readFloat();
            g.frozenAtS = in.readDouble();
            g.heatedS = in.readFloat();
            g.silica = in.readFloat();
            if (g.topY >> Keys.REGION_SHIFT != Keys.regionY(regionKey)) throw new IOException("a column outside its region");
            if (g.baseY > g.topY) throw new IOException("lava rock that ends below its start");
            if (!(g.residualM >= 0) || !(g.blockM > 0) || !Float.isFinite(g.blockM) || !Float.isFinite(g.frozenC) || !(g.slabM >= 0) || !Double.isFinite(g.frozenAtS)
                    || !(g.heatedS >= 0))
                throw new IOException("a column that is not a number");
            region.columns.put(local, g);
        }
        return region;
    }

    /** Rock that is cold again and has nothing left over a block is not worth a line in the file. */
    @Override
    public void beforeSave(Region region) {
        int x0 = Keys.regionX(region.key) << Keys.REGION_SHIFT, z0 = Keys.regionZ(region.key) << Keys.REGION_SHIFT;
        for (ObjectIterator<Int2ObjectMap.Entry<Ground>> it = region.columns.int2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Int2ObjectMap.Entry<Ground> e = it.next();
            Ground g = e.getValue();
            double ambient = lava.ambientC(x0 + (e.getIntKey() & 255), z0 + (e.getIntKey() >> 8));
            if (g.residualM == 0 && lava.temperatureC(g, ambient) - ambient < lava.rock.coldRockK) it.remove();
        }
    }

    /** An entry stays only while its block is still solid ground with nothing solid standing on it. */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        if (region.columns.isEmpty()) return false;
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        boolean dropped = false;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int x = (sx << 4) + dx, z = (sz << 4) + dz, local = local(x, z);
                Ground g = region.columns.get(local);
                if (g == null || g.topY >> 4 != sy) continue;
                boolean stands = LavaWorld.ground(world.kind(x, g.topY, z));
                int above = g.topY + 1;
                // what is over it can only be told where that section is loaded as well
                if (stands && world.loaded(sx, above >> 4, sz)) stands = !LavaWorld.ground(world.kind(x, above, z));
                if (stands) continue;
                region.columns.remove(local);
                lava.groundDropped++;
                dropped = true;
            }
        }
        return dropped;
    }
}
