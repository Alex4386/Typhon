package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * The region layer {@code ash.ground}: the tephra that fell on the world, as an {@link AshRaster} of
 * {@link #CHANNELS} channels per cell (products plan P6). Per cell: the mass of each size class (kg), and
 * with it the silica (kg·wt%, so the mass-weighted silica is {@code SILICA / mass}), the mass that fell
 * wet (kg), the soluble fluoride on it (kg) and the clasts' own volume (m³). The block writes, roof loads
 * and the ash fog read it (P7, P9); this step only fills it.
 *
 * <p>Mass, not thickness: vents of different scales may share a cell. A deposit's thickness is its
 * clast volume over the packing and the cell's area at the reader's scale.
 *
 * <p>One stored region per {@value #SIDE_BLOCKS} × {@value #SIDE_BLOCKS} block columns (32 × 32 tiles), keyed
 * at region y 0 by those coarse coordinates: a fall spreads thin ash over tens of kilometres, and 256-block
 * regions made hundreds of files a save (a storage choice, flagged). Only the channels that hold something
 * are written. Used on the world's thread only.
 */
public final class AshGround implements RegionLayer<AshGround.Region> {
    /** Channels after the size classes: silica × mass, wet mass, soluble fluoride, clast volume. */
    public static final int SILICA = TephraFall.CLASSES, WET = SILICA + 1, FLUORIDE = WET + 1, VOLUME = FLUORIDE + 1, CHANNELS = VOLUME + 1;
    /** Blocks per stored region's side, as a shift; tiles per side and per region. */
    static final int SHIFT = 11, SIDE_BLOCKS = 1 << SHIFT, TILES_PER_SIDE = 1 << SHIFT - AshRaster.TILE_SHIFT, TILES = TILES_PER_SIDE * TILES_PER_SIDE;

    public static final class Region {
        final long key;
        final AshRaster.Tile[] tiles = new AshRaster.Tile[TILES];

        Region(long key) {
            this.key = key;
        }
    }

    private final LayerStore<Region> regions;
    /** Regions written in this session, in order: what {@link #total} sums. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet written = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();

    /** @param store null keeps the layer in memory */
    public AshGround(WorldStore store) {
        regions = store == null ? LayerStore.inMemory(this) : store.layer(this);
    }

    public static long regionOfTile(int tx, int tz) {
        int shift = SHIFT - AshRaster.TILE_SHIFT;
        return Keys.region(tx >> shift, 0, tz >> shift);
    }

    static int index(int tx, int tz) {
        return (tz & TILES_PER_SIDE - 1) * TILES_PER_SIDE + (tx & TILES_PER_SIDE - 1);
    }

    /** Whether the tile's region can be used now without waiting for the disk; starts its read if not. */
    public boolean ready(int tx, int tz) {
        return regions.request(regionOfTile(tx, tz));
    }

    /** The tile at tile coordinates, made if missing; marks its region dirty. Ask {@link #ready} first. */
    AshRaster.Tile tileForWrite(int tx, int tz) {
        long rk = regionOfTile(tx, tz);
        Region r = regions.region(rk);
        int i = index(tx, tz);
        if (r.tiles[i] == null) r.tiles[i] = new AshRaster.Tile(CHANNELS);
        regions.markDirty(rk);
        written.add(rk);
        return r.tiles[i];
    }

    /** The tile at tile coordinates, or null. Reads the region from disk if it is not in memory. */
    public AshRaster.Tile tile(int tx, int tz) {
        return regions.region(regionOfTile(tx, tz)).tiles[index(tx, tz)];
    }

    /** A channel's amount in the cell holding block column x, z (kg, kg·wt% or m³). */
    public double cell(int channel, int x, int z) {
        AshRaster.Tile t = tile(x >> AshRaster.TILE_SHIFT, z >> AshRaster.TILE_SHIFT);
        if (t == null) return 0;
        return t.cell(channel, (z >> AshRaster.CELL_SHIFT & AshRaster.SIDE - 1) * AshRaster.SIDE + (x >> AshRaster.CELL_SHIFT & AshRaster.SIDE - 1));
    }

    /** Tephra in the cell holding block column x, z (kg). */
    public double massKg(int x, int z) {
        AshRaster.Tile t = tile(x >> AshRaster.TILE_SHIFT, z >> AshRaster.TILE_SHIFT);
        if (t == null) return 0;
        int c = (z >> AshRaster.CELL_SHIFT & AshRaster.SIDE - 1) * AshRaster.SIDE + (x >> AshRaster.CELL_SHIFT & AshRaster.SIDE - 1);
        double sum = 0;
        for (int k = 0; k < TephraFall.CLASSES; k++) sum += t.cell(k, c);
        return sum;
    }

    /** Sum of a channel over the regions written in this session that are in memory (tests and books). */
    public double total(int channel) {
        double sum = 0;
        for (long key : written) {
            Region r = regions.ifLoaded(key);
            if (r == null) continue;
            for (AshRaster.Tile t : r.tiles) if (t != null) sum += t.total(channel);
        }
        return sum;
    }

    public LayerStore<Region> store() {
        return regions;
    }

    // ---- the layer ----

    @Override
    public String id() {
        return "ash.ground";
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
        for (AshRaster.Tile t : r.tiles) if (t != null) return false;
        return true;
    }

    @Override
    public void write(Region r, DataOutput out) throws IOException {
        for (AshRaster.Tile t : r.tiles) {
            if (t == null) {
                out.writeInt(0);
                out.writeInt(0);
                continue;
            }
            // which channels hold something, coarse and in the cells: the rest is not written
            int coarse = 0, cells = 0;
            for (int c = 0; c < CHANNELS; c++) {
                if (t.coarse[c] != 0) coarse |= 1 << c;
                if (t.cells == null) continue;
                for (int i = 0; i < AshRaster.CELLS; i++) {
                    if (t.cells[c * AshRaster.CELLS + i] != 0) {
                        cells |= 1 << c;
                        break;
                    }
                }
            }
            out.writeInt(coarse | 1 << 31); // the high bit: a tile, even an empty one
            out.writeInt(cells);
            for (int c = 0; c < CHANNELS; c++) if ((coarse & 1 << c) != 0) out.writeDouble(t.coarse[c]);
            for (int c = 0; c < CHANNELS; c++) {
                if ((cells & 1 << c) == 0) continue;
                for (int i = 0; i < AshRaster.CELLS; i++) out.writeDouble(t.cells[c * AshRaster.CELLS + i]);
            }
        }
    }

    /** A save copies the tiles' arrays on the world's thread; the writer encodes them. */
    @Override
    public Payload snapshot(Region r) {
        AshRaster.Tile[] copy = new AshRaster.Tile[TILES];
        long size = 0;
        for (int i = 0; i < TILES; i++) {
            if (r.tiles[i] == null) continue;
            copy[i] = r.tiles[i].copy();
            size += 8L * (CHANNELS + (copy[i].cells == null ? 0 : copy[i].cells.length));
        }
        Region frozen = new Region(r.key);
        System.arraycopy(copy, 0, frozen.tiles, 0, TILES);
        long bytes = size + TILES;
        return new Payload() {
            @Override
            public void write(DataOutput out) throws IOException {
                AshGround.this.write(frozen, out);
            }

            @Override
            public long size() {
                return bytes;
            }
        };
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("an ash region outside region y 0");
        Region r = new Region(regionKey);
        for (int i = 0; i < TILES; i++) {
            int coarse = in.readInt(), cells = in.readInt();
            if (coarse == 0) {
                if (cells != 0) throw new IOException("ash cells without a tile");
                continue;
            }
            if ((coarse & ~(1 << 31)) >>> CHANNELS != 0 || cells >>> CHANNELS != 0) throw new IOException("ash channels out of range");
            AshRaster.Tile t = new AshRaster.Tile(CHANNELS);
            for (int c = 0; c < CHANNELS; c++) if ((coarse & 1 << c) != 0) t.coarse[c] = in.readDouble();
            if (cells != 0) {
                double[] v = t.cells(CHANNELS);
                for (int c = 0; c < CHANNELS; c++) {
                    if ((cells & 1 << c) == 0) continue;
                    for (int k = 0; k < AshRaster.CELLS; k++) v[c * AshRaster.CELLS + k] = in.readDouble();
                }
            }
            r.tiles[i] = t;
        }
        return r;
    }

    /** Nothing to compare with the blocks: the raster is what fell, the blocks are P7's. */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        return false;
    }
}
