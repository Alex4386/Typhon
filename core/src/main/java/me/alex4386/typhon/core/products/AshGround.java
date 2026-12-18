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
 * wet (kg), the soluble fluoride on it (kg), the clasts' own volume (m³), and the Pele's hair and tears in it (kg, the
 * hair apart; P10). The ash fog reads it (P9).
 *
 * <p>The channels from {@link #BOOK_MASS} on hold what landed and is not booked into the deposit ledger
 * yet (P7, {@link AshDeposits}): its mass, ash and lapilli volume, lapilli mass, wet mass, fluoride,
 * silica × mass, glass and hair; and the lava of the edifice built from eruptions that ran inside sprints (P8, {@link Edifice}):
 * its mass, dense volume and silica × mass. A cell is one chunk (16 blocks), so a chunk takes its share when it is open, and a chunk
 * that is not open keeps it until it loads: the catch-up on load.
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
    /** Channels after the size classes: silica × mass, wet mass, soluble fluoride, clast volume, glass (Pele's hair and tears) and hair mass. */
    public static final int SILICA = TephraFall.CLASSES, WET = SILICA + 1, FLUORIDE = WET + 1, VOLUME = FLUORIDE + 1, GLASS = VOLUME + 1,
            HAIR = GLASS + 1;
    /**
     * Landed and not booked into the ledger yet: mass, ash and lapilli clast volume, lapilli mass, wet mass, fluoride, silica × mass,
     * glass and hair mass; lava mass, volume, silica × mass.
     */
    public static final int BOOK_MASS = HAIR + 1, BOOK_ASH_VOLUME = BOOK_MASS + 1, BOOK_LAPILLI_VOLUME = BOOK_ASH_VOLUME + 1,
            BOOK_LAPILLI_MASS = BOOK_LAPILLI_VOLUME + 1, BOOK_WET = BOOK_LAPILLI_MASS + 1, BOOK_FLUORIDE = BOOK_WET + 1, BOOK_SILICA = BOOK_FLUORIDE + 1,
            BOOK_GLASS = BOOK_SILICA + 1, BOOK_HAIR = BOOK_GLASS + 1, BOOK_LAVA_MASS = BOOK_HAIR + 1, BOOK_LAVA_VOLUME = BOOK_LAVA_MASS + 1, BOOK_LAVA_SILICA = BOOK_LAVA_VOLUME + 1,
            BOOKS = BOOK_LAVA_SILICA - BOOK_MASS + 1, CHANNELS = BOOK_LAVA_SILICA + 1;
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

    /** The cell index in its tile of the chunk {@code cx, cz} (a cell is a chunk). */
    static int cellOfChunk(int cx, int cz) {
        return (cz & AshRaster.SIDE - 1) * AshRaster.SIDE + (cx & AshRaster.SIDE - 1);
    }

    /** What a chunk has to book (kg: tephra and lava) without reading the disk: −1 while its region is not in memory (its read is started). */
    public double toBook(int cx, int cz) {
        int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
        if (!ready(tx, tz)) return -1;
        AshRaster.Tile t = tile(tx, tz);
        if (t == null) return 0;
        int c = cellOfChunk(cx, cz);
        return t.cell(BOOK_MASS, c) + t.cell(BOOK_LAVA_MASS, c);
    }

    /** Tephra in a chunk's cell (kg), or −1 while its region is not in memory. */
    public double massOfChunk(int cx, int cz) {
        int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
        if (!ready(tx, tz)) return -1;
        return massKg(cx << AshRaster.CELL_SHIFT, cz << AshRaster.CELL_SHIFT);
    }

    /**
     * Takes what a chunk has to book into {@code out} ({@link #BOOKS} values from {@link #BOOK_MASS} on) and clears
     * it. The tile's coarse share is spread over its cells first, so the other chunks keep theirs. Ask
     * {@link #toBook} first: the region must be in memory.
     */
    public void takeBooking(int cx, int cz, double[] out) {
        int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
        AshRaster.Tile t = tile(tx, tz);
        java.util.Arrays.fill(out, 0);
        if (t == null) return;
        tileForWrite(tx, tz);
        double[] cells = t.cells(CHANNELS);
        int c = cellOfChunk(cx, cz);
        for (int i = 0; i < BOOKS; i++) {
            int ch = BOOK_MASS + i;
            double coarse = t.coarse[ch];
            if (coarse != 0) {
                for (int k = 0; k < AshRaster.CELLS; k++) cells[ch * AshRaster.CELLS + k] += coarse / AshRaster.CELLS;
                t.coarse[ch] = 0;
            }
            out[i] = cells[ch * AshRaster.CELLS + c];
            cells[ch * AshRaster.CELLS + c] = 0;
        }
    }

    /** Gives back {@code share} of a taking a chunk could not book (it closed meanwhile): it books it when it opens again. */
    public void giveBack(int cx, int cz, double[] taken, double share) {
        if (!(share > 0)) return;
        int tx = cx >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT, tz = cz >> AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
        AshRaster.Tile t = tileForWrite(tx, tz);
        double[] cells = t.cells(CHANNELS);
        int c = cellOfChunk(cx, cz);
        for (int i = 0; i < BOOKS; i++) cells[(BOOK_MASS + i) * AshRaster.CELLS + c] += taken[i] * share;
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
        return 4;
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
                out.writeLong(0);
                out.writeLong(0);
                continue;
            }
            // which channels hold something, coarse and in the cells: the rest is not written
            long coarse = 0, cells = 0;
            for (int c = 0; c < CHANNELS; c++) {
                if (t.coarse[c] != 0) coarse |= 1L << c;
                if (t.cells == null) continue;
                for (int i = 0; i < AshRaster.CELLS; i++) {
                    if (t.cells[c * AshRaster.CELLS + i] != 0) {
                        cells |= 1L << c;
                        break;
                    }
                }
            }
            out.writeLong(coarse | 1L << 63); // the high bit: a tile, even an empty one
            out.writeLong(cells);
            for (int c = 0; c < CHANNELS; c++) if ((coarse & 1L << c) != 0) out.writeDouble(t.coarse[c]);
            for (int c = 0; c < CHANNELS; c++) {
                if ((cells & 1L << c) == 0) continue;
                for (int i = 0; i < AshRaster.CELLS; i++) out.writeDouble(t.cells[c * AshRaster.CELLS + i]);
            }
        }
    }

    /** A save copies the tiles' arrays on the world's thread; the writer encodes them. */
    @Override
    public Payload snapshot(Region r) throws IOException {
        SnapshotPieces pieces = snapshotInPieces(r);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        return pieces.payload();
    }

    /**
     * The copy of a region's tiles, a tile at a time within the save's budget: a region of a wide fall holds
     * thousands of tiles, and copied whole it stalled the save's tick by milliseconds.
     */
    @Override
    public SnapshotPieces snapshotInPieces(Region r) {
        Region frozen = new Region(r.key);
        return new SnapshotPieces() {
            int at;
            long size;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) {
                while (at < TILES) {
                    AshRaster.Tile t = r.tiles[at];
                    if (t == null) {
                        at++;
                        budget.work(0);
                        continue;
                    }
                    AshRaster.Tile copy = t.copy();
                    frozen.tiles[at++] = copy;
                    int values = CHANNELS + (copy.cells == null ? 0 : copy.cells.length);
                    size += 8L * values;
                    // a tile's arrays: some nanoseconds a value
                    budget.work(1 + values / 1024);
                    if (budget.spent()) break;
                }
                return at >= TILES;
            }

            @Override
            public Payload payload() {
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
        };
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        if (Keys.regionY(regionKey) != 0) throw new IOException("an ash region outside region y 0");
        Region r = new Region(regionKey);
        for (int i = 0; i < TILES; i++) {
            long coarse = in.readLong(), cells = in.readLong();
            if (coarse == 0) {
                if (cells != 0) throw new IOException("ash cells without a tile");
                continue;
            }
            if ((coarse & ~(1L << 63)) >>> CHANNELS != 0 || cells >>> CHANNELS != 0) throw new IOException("ash channels out of range");
            AshRaster.Tile t = new AshRaster.Tile(CHANNELS);
            for (int c = 0; c < CHANNELS; c++) if ((coarse & 1L << c) != 0) t.coarse[c] = in.readDouble();
            if (cells != 0) {
                double[] v = t.cells(CHANNELS);
                for (int c = 0; c < CHANNELS; c++) {
                    if ((cells & 1L << c) == 0) continue;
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
