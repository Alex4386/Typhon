package me.alex4386.typhon.core.palette;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.platform.Palette.SilicaClass;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The store {@code palette.cells}: where Typhon placed a vanilla block that does not say what it is
 * (a stand-in, granite for rhyolite), the palette entry it really is, with the id it was placed as.
 * Also entries whose silica class the block loses (ash). See {@code docs/v1/block-palette.md}.
 *
 * <p>Entries are written only from what core places ({@link PaletteWorld#place}), never from host
 * events. Host events only drop them: a block changed by anything else loses its entry
 * ({@code WorldRuntime.blockChanged}), even where the new block has the same id. Each entry also
 * keeps its expected vanilla id and is checked when it is read, for changes no event reports: an
 * entry whose block no longer has that id is dropped. The block world always wins.
 *
 * <p>One region of this layer is read from disk when a column of it loads or a block of it is read,
 * and kept while any of its columns is loaded. Until it is read, blocks read by their id.
 *
 * <p>Used under the world lock, except {@link #expectedId}, which reads the published view from any
 * thread without a lock (the ash form check). The view is at most one publish old.
 */
public final class PaletteCells implements RegionLayer<PaletteCells.Region> {
    public static final String ID = "palette.cells";

    /** One palette entry as it was placed: kind, silica class and the vanilla id it was placed as. Interned. */
    public static final class Cell {
        public final BlockKind kind;
        public final SilicaClass silica;
        public final String vanillaId;
        /** {@link Palette#idNumber} of the id: for this run only. */
        public final int idNumber;

        private Cell(BlockKind kind, SilicaClass silica, String vanillaId) {
            this.kind = kind;
            this.silica = silica;
            this.vanillaId = vanillaId;
            this.idNumber = Palette.idNumber(vanillaId);
        }

        private static final ConcurrentHashMap<String, Cell> INTERNED = new ConcurrentHashMap<>();

        /** The cell, or null for an id the palette does not name (it could never be checked). */
        public static Cell of(BlockKind kind, SilicaClass silica, String vanillaId) {
            if (Palette.idNumber(vanillaId) < 0) return null;
            return INTERNED.computeIfAbsent(kind.name() + '/' + silica.name() + '/' + vanillaId, k -> new Cell(kind, silica, vanillaId));
        }

        /**
         * Whether the block alone would lose something, so the store has to keep it: the id reads
         * back as another kind (a stand-in), or the entry has a silica class the id does not tell.
         */
        public boolean kept() {
            return Palette.natural(vanillaId) != kind || silica != SilicaClass.NONE;
        }

        /** The name the entry has in a host's data (a falling block's): kind and silica class. */
        public String name() {
            return kind.name() + '/' + silica.name();
        }

        /** The entry of a {@link #name}, placed as {@code vanillaId}; null for a name or id this version does not know. */
        public static Cell named(String name, String vanillaId) {
            int slash = name.indexOf('/');
            if (slash < 0) return null;
            try {
                return of(BlockKind.valueOf(name.substring(0, slash)), SilicaClass.valueOf(name.substring(slash + 1)), vanillaId);
            } catch (IllegalArgumentException unknown) {
                return null;
            }
        }

        @Override
        public String toString() {
            return name() + " as " + vanillaId;
        }
    }

    /** Stamps of section changes, unique within a run: what a client was sent is built again only after one. */
    private static final java.util.concurrent.atomic.AtomicLong STAMPS = new java.util.concurrent.atomic.AtomicLong();

    /** Emptied section arrays a region keeps for its next sections: 64 KiB at most. */
    private static final int SPARES = 16;

    /** The entries of one 256³ region. */
    public static final class Region {
        final long key;
        /** The cells the indices name; index 0 is "no entry". At most 255 (a byte per block). */
        final ArrayList<Cell> table = new ArrayList<>();
        /** Per section in the region (Keys.sectionInRegion): a table index per block (Keys.local), or null for none. */
        final byte[][] sections = new byte[Keys.REGION_SECTIONS][];
        final short[] counts = new short[Keys.REGION_SECTIONS];
        /** Per section, a stamp of its last change ({@link #STAMPS}); 0 for a section that never had entries here. In memory only. */
        final long[] stamps = new long[Keys.REGION_SECTIONS];
        int total;
        /**
         * The arrays of the sections that lost their last entry, zeroed, for the next sections that get one: blocks placed
         * and cleared again and again made a new 4 KiB array each time (performance, not physics). At most {@link #SPARES}.
         */
        private final byte[][] spare = new byte[SPARES][];
        private int spares;

        Region(long key) {
            this.key = key;
            table.add(null);
        }

        int index(Cell cell) {
            for (int i = 1; i < table.size(); i++) if (table.get(i) == cell) return i;
            if (table.size() > 255) return -1;
            table.add(cell);
            return table.size() - 1;
        }

        Cell get(int section, int local) {
            byte[] blocks = sections[section];
            return blocks == null ? null : table.get(blocks[local] & 0xFF);
        }

        /** Sets or clears one block; whether anything changed. */
        boolean set(int section, int local, int index) {
            byte[] blocks = sections[section];
            int old = blocks == null ? 0 : blocks[local] & 0xFF;
            if (old == index) return false;
            if (blocks == null) {
                if (spares > 0) {
                    blocks = spare[--spares];
                    spare[spares] = null;
                } else {
                    blocks = new byte[4096];
                }
                sections[section] = blocks;
            }
            blocks[local] = (byte) index;
            stamps[section] = STAMPS.incrementAndGet();
            int delta = (index != 0 ? 1 : 0) - (old != 0 ? 1 : 0);
            counts[section] += delta;
            total += delta;
            if (counts[section] == 0) {
                if (spares < SPARES) {
                    Arrays.fill(blocks, (byte) 0);
                    spare[spares++] = blocks;
                }
                sections[section] = null;
            }
            return true;
        }

        public int entries() {
            return total;
        }
    }

    private final LayerStore<Region> store;
    /** Regions that may have a file: those on disk when the world opened, and every one changed since. */
    private final LongOpenHashSet onDisk = new LongOpenHashSet();
    /** Loaded columns per region column ({@code Keys.column(rx, rz)}): a region with any is kept in memory. */
    private final Long2IntOpenHashMap columns = new Long2IntOpenHashMap();
    /** Regions that may be in memory with stamped sections: what {@link #sectionsNear} walks. */
    private final LongOpenHashSet live = new LongOpenHashSet();
    /** Sections whose view is to be published. */
    private final LongOpenHashSet pending = new LongOpenHashSet();
    /** The published view by region: per section in the region, the expected id number + 1 of each block (0: none). */
    private volatile Long2ObjectOpenHashMap<AtomicReferenceArray<byte[]>> view = new Long2ObjectOpenHashMap<>();
    private byte[] scratchIds = new byte[4096];

    /** Entries dropped because their block was no longer what was placed, since the world opened. */
    public long dropped;

    /** @param worldStore the world's store, or null for a world that keeps nothing (in memory only) */
    public PaletteCells(WorldStore worldStore) {
        this.store = worldStore == null ? LayerStore.inMemory(this) : worldStore.layer(this);
        for (long key : store.stored()) onDisk.add(key);
    }

    public LayerStore<Region> store() {
        return store;
    }

    // ---- the layer ----

    @Override
    public String id() {
        return ID;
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
        return region.total == 0;
    }

    @Override
    public boolean keep(Region region) {
        return columns.get(Keys.column(Keys.regionX(region.key), Keys.regionZ(region.key))) > 0;
    }

    /** A copy of the region's sections: the world's thread copies, the writer packs ({@link #write}). */
    @Override
    public Payload snapshot(Region region) {
        Region copy = new Region(region.key);
        for (int i = 1; i < region.table.size(); i++) copy.table.add(region.table.get(i));
        long size = 3;
        for (int s = 0; s < Keys.REGION_SECTIONS; s++) {
            if (region.sections[s] == null) continue;
            copy.sections[s] = region.sections[s].clone();
            size += 4 + 4096 / 8;
        }
        System.arraycopy(region.counts, 0, copy.counts, 0, region.counts.length);
        long bytes = size;
        return new Payload() {
            @Override
            public void write(DataOutput out) throws IOException {
                PaletteCells.this.write(copy, out);
            }

            @Override
            public long size() {
                return bytes;
            }
        };
    }

    /**
     * Format: the table of the entries in use (kind name, silica class name, vanilla id; no
     * ordinals), then per section with entries its index in the region, a small palette of table
     * indices and the packed local indices (0: no entry), as vanilla packs its section palettes.
     */
    @Override
    public void write(Region region, DataOutput out) throws IOException {
        int[] remap = new int[region.table.size()];
        int used = 0;
        for (int s = 0; s < Keys.REGION_SECTIONS; s++) {
            byte[] blocks = region.sections[s];
            if (blocks == null) continue;
            for (byte b : blocks) if (b != 0 && remap[b & 0xFF] == 0) remap[b & 0xFF] = ++used;
        }
        Cell[] written = new Cell[used + 1];
        for (int i = 1; i < remap.length; i++) if (remap[i] != 0) written[remap[i]] = region.table.get(i);
        out.writeByte(used);
        for (int i = 1; i <= used; i++) {
            out.writeUTF(written[i].kind.name());
            out.writeUTF(written[i].silica.name());
            out.writeUTF(written[i].vanillaId);
        }
        int sections = 0;
        for (short count : region.counts) if (count > 0) sections++;
        out.writeShort(sections);
        int[] local = new int[used + 1];
        int[] palette = new int[used];
        for (int s = 0; s < Keys.REGION_SECTIONS; s++) {
            byte[] blocks = region.sections[s];
            if (blocks == null) continue;
            Arrays.fill(local, 0);
            int n = 0;
            for (byte b : blocks) {
                int file = remap[b & 0xFF];
                if (b != 0 && local[file] == 0) {
                    palette[n] = file;
                    local[file] = ++n;
                }
            }
            out.writeShort(s);
            out.writeByte(n);
            for (int i = 0; i < n; i++) out.writeByte(palette[i]);
            int bits = 32 - Integer.numberOfLeadingZeros(n), perLong = 64 / bits;
            long word = 0;
            int in = 0;
            for (int i = 0; i < 4096; i++) {
                long value = blocks[i] == 0 ? 0 : local[remap[blocks[i] & 0xFF]];
                word |= value << (in++ * bits);
                if (in == perLong) {
                    out.writeLong(word);
                    word = 0;
                    in = 0;
                }
            }
            if (in > 0) out.writeLong(word);
        }
    }

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int used = in.readUnsignedByte();
        // an entry this version does not know (a kind that was removed) is read as no entry
        int[] map = new int[used + 1];
        for (int i = 1; i <= used; i++) {
            Cell cell = Cell.named(in.readUTF() + '/' + in.readUTF(), in.readUTF());
            map[i] = cell == null ? 0 : region.index(cell);
        }
        int sections = in.readUnsignedShort();
        if (sections > Keys.REGION_SECTIONS) throw new IOException(sections + " sections in a region");
        int[] palette = new int[256];
        for (int k = 0; k < sections; k++) {
            int s = in.readUnsignedShort();
            if (s >= Keys.REGION_SECTIONS) throw new IOException("section " + s + " in a region");
            int n = in.readUnsignedByte();
            if (n == 0 || n > used) throw new IOException("a section palette of " + n + " of " + used + " entries");
            for (int i = 1; i <= n; i++) {
                int file = in.readUnsignedByte();
                if (file == 0 || file > used) throw new IOException("entry " + file + " of " + used);
                palette[i] = map[file];
            }
            int bits = 32 - Integer.numberOfLeadingZeros(n), perLong = 64 / bits;
            long mask = (1L << bits) - 1, word = 0;
            int at = perLong;
            for (int i = 0; i < 4096; i++) {
                if (at == perLong) {
                    word = in.readLong();
                    at = 0;
                }
                int value = (int) (word >>> (at++ * bits) & mask);
                if (value > n) throw new IOException("index " + value + " in a palette of " + n);
                if (value != 0 && palette[value] != 0) region.set(s, i, palette[value]);
            }
        }
        return region;
    }

    /** Drops the entries of the section whose block no longer has the expected id. */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        int s = Keys.sectionInRegion(sectionKey);
        if (region.sections[s] == null) return false;
        boolean bulk = world.readPaletteIds(Keys.sectionX(sectionKey), Keys.sectionY(sectionKey), Keys.sectionZ(sectionKey), scratchIds);
        boolean any = false;
        for (int i = 0; i < 4096; i++) {
            byte[] blocks = region.sections[s];
            if (blocks == null) break;
            if (blocks[i] == 0) continue;
            Cell cell = region.table.get(blocks[i] & 0xFF);
            int id = bulk ? scratchIds[i] : world.paletteId((Keys.sectionX(sectionKey) << 4) + Keys.localX(i),
                    (Keys.sectionY(sectionKey) << 4) + Keys.localY(i), (Keys.sectionZ(sectionKey) << 4) + Keys.localZ(i));
            if (id != cell.idNumber) {
                region.set(s, i, 0);
                dropped++;
                any = true;
            }
        }
        if (any) {
            pending.add(sectionKey);
            live.add(region.key);
        }
        return any;
    }

    // ---- regions ----

    /** The region of a block if it has entries in memory or may have them on disk (read now), else null. */
    private Region region(long regionKey) {
        Region region = store.ifLoaded(regionKey);
        if (region != null || !onDisk.contains(regionKey)) return region;
        region = store.region(regionKey);
        live.add(regionKey);
        if (region.total == 0) {
            onDisk.remove(regionKey); // no file, or one set aside
        } else {
            for (int s = 0; s < Keys.REGION_SECTIONS; s++) {
                if (region.sections[s] != null) pending.add(sectionKey(regionKey, s));
            }
        }
        return region;
    }

    private static long sectionKey(long regionKey, int sectionInRegion) {
        int shift = Keys.REGION_SECTION_SHIFT;
        return Keys.section((Keys.regionX(regionKey) << shift) + Keys.localX(sectionInRegion),
                (Keys.regionY(regionKey) << shift) + Keys.localY(sectionInRegion), (Keys.regionZ(regionKey) << shift) + Keys.localZ(sectionInRegion));
    }

    /**
     * The host loaded a column of sections, {@code minSy} to {@code maxSy}: its regions are read if
     * they may have a file, and kept while the column is loaded. Call before the world store
     * reconciles the column, so what is read is checked against the blocks at once.
     */
    public void columnLoaded(int cx, int cz, int minSy, int maxSy) {
        int rx = cx >> Keys.REGION_SECTION_SHIFT, rz = cz >> Keys.REGION_SECTION_SHIFT;
        columns.addTo(Keys.column(rx, rz), 1);
        for (int ry = minSy >> Keys.REGION_SECTION_SHIFT; ry <= maxSy >> Keys.REGION_SECTION_SHIFT; ry++) region(Keys.region(rx, ry, rz));
    }

    public void columnUnloaded(int cx, int cz) {
        long key = Keys.column(cx >> Keys.REGION_SECTION_SHIFT, cz >> Keys.REGION_SECTION_SHIFT);
        if (columns.addTo(key, -1) <= 1) columns.remove(key);
    }

    /** One section loaded (hosts with cubic chunks): its region is read if it may have a file. */
    public void sectionLoaded(int sx, int sy, int sz) {
        region(Keys.regionOfSection(Keys.section(sx, sy, sz)));
    }

    // ---- entries ----

    /** The entry at a block as stored, unchecked; null for none. */
    public Cell get(int x, int y, int z) {
        Region region = region(Keys.regionOf(x, y, z));
        return region == null ? null : region.get(Keys.sectionInRegion(Keys.sectionOf(x, y, z)), Keys.local(x, y, z));
    }

    /**
     * Something was placed at a block as {@code vanillaId}: stores the entry where the block alone
     * would lose it ({@link Cell#kept}), and clears what was there otherwise.
     */
    public void book(int x, int y, int z, BlockKind kind, SilicaClass silica, String vanillaId) {
        Cell cell = vanillaId == null ? null : Cell.of(kind, silica, vanillaId);
        if (cell == null || !cell.kept()) drop(x, y, z);
        else put(x, y, z, cell);
    }

    private void put(int x, int y, int z, Cell cell) {
        long regionKey = Keys.regionOf(x, y, z);
        Region region = store.region(regionKey); // read first: a region written without its file would lose the file
        int index = region.index(cell);
        if (index < 0) return; // more than 255 different entries in one region: the palette has far fewer
        long sectionKey = Keys.sectionOf(x, y, z);
        if (region.set(Keys.sectionInRegion(sectionKey), Keys.local(x, y, z), index)) changed(regionKey, sectionKey);
    }

    /** Clears the entry at a block, if there is one. */
    public void drop(int x, int y, int z) {
        long regionKey = Keys.regionOf(x, y, z);
        Region region = region(regionKey);
        if (region == null) return;
        long sectionKey = Keys.sectionOf(x, y, z);
        if (region.set(Keys.sectionInRegion(sectionKey), Keys.local(x, y, z), 0)) changed(regionKey, sectionKey);
    }

    /** The stamp of the latest change of any entry so far, for {@link #dropUnchangedSince}. Any thread. */
    public static long stamp() {
        return STAMPS.get();
    }

    /**
     * Clears the entry at a block if no entry of its section changed after {@code since} ({@link #stamp}):
     * a host change noted before core booked the block again leaves the new entry. {@link Long#MAX_VALUE}: always.
     */
    public void dropUnchangedSince(int x, int y, int z, long since) {
        long regionKey = Keys.regionOf(x, y, z);
        Region region = region(regionKey);
        if (region == null) return;
        long sectionKey = Keys.sectionOf(x, y, z);
        int s = Keys.sectionInRegion(sectionKey);
        if (region.stamps[s] > since) return;
        if (region.set(s, Keys.local(x, y, z), 0)) changed(regionKey, sectionKey);
    }

    /**
     * A column moved from {@code fromY} by {@code dy} up to {@code topY}, its top before the move
     * ({@link HostWorld#shiftColumn}): the entries move with their blocks; a rise copies the entry of
     * the block at fromY into the gap, a sink loses those of the blocks removed and leaves none over the
     * new top.
     */
    void shift(int x, int z, int fromY, int topY, int dy) {
        if (dy > 0) {
            Cell base = get(x, fromY, z);
            for (int y = topY; y >= fromY; y--) set(x, y + dy, z, get(x, y, z));
            for (int y = fromY; y < fromY + dy; y++) set(x, y, z, base);
        } else if (dy < 0) {
            int d = -dy;
            for (int y = fromY - d + 1; y <= topY - d; y++) set(x, y, z, get(x, y + d, z));
            for (int y = topY - d + 1; y <= topY; y++) drop(x, y, z);
        }
    }

    private void set(int x, int y, int z, Cell cell) {
        if (cell == null) drop(x, y, z);
        else put(x, y, z, cell);
    }

    /** Clears the entry at a block and answers it: a block that leaves (falls) takes its entry along. */
    public Cell take(int x, int y, int z) {
        Cell cell = get(x, y, z);
        if (cell != null) drop(x, y, z);
        return cell;
    }

    private void changed(long regionKey, long sectionKey) {
        live.add(regionKey);
        store.markDirty(regionKey);
        onDisk.add(regionKey);
        pending.add(sectionKey);
    }

    /** The cell core places for a kind by kind alone, by ordinal; null where none is kept. */
    private static final Cell[] PLACED = new Cell[BlockKind.values().length];
    /**
     * The cell core places for a kind and a silica class other than none, by ordinals; null where the palette names no id.
     * Made once: the interning key built per placed block allocated on the serve (performance, not physics).
     */
    private static final Cell[][] PLACED_CLASSED = new Cell[BlockKind.values().length][SilicaClass.values().length];

    static {
        for (BlockKind kind : BlockKind.values()) {
            String id = Palette.placed(kind);
            Cell cell = id == null ? null : Cell.of(kind, SilicaClass.NONE, id);
            PLACED[kind.ordinal()] = cell != null && cell.kept() ? cell : null;
            for (SilicaClass cls : SilicaClass.values()) {
                if (cls == SilicaClass.NONE) continue;
                String classed = Palette.placedId(kind, cls);
                PLACED_CLASSED[kind.ordinal()][cls.ordinal()] = classed == null ? null : Cell.of(kind, cls, classed);
            }
        }
    }

    /**
     * What core placed: one entry per block, from the vanilla id of its kind and silica class
     * ({@code silica}: {@link SilicaClass} ordinals, null for none). A block with a class keeps it here.
     * A host that placed the mod's own blocks ({@code standIns} false) leaves no entry: its blocks
     * read back as their kind (the mod's ash block does not keep its class; flagged in
     * {@link Palette#vanillaOf}). A block the host {@code refused} is left as it is, entry and all.
     */
    void placed(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] silica, boolean[] refused, boolean standIns) {
        for (int i = 0; i < n; i++) {
            if (refused[i]) continue;
            Cell cell = null;
            if (standIns) {
                SilicaClass cls = Palette.silicaClass(silica, i);
                if (cls == SilicaClass.NONE) {
                    cell = PLACED[kinds[i].ordinal()];
                } else {
                    cell = PLACED_CLASSED[kinds[i].ordinal()][cls.ordinal()];
                }
            }
            if (cell == null) drop(xs[i], ys[i], zs[i]);
            else put(xs[i], ys[i], zs[i], cell);
        }
    }

    /**
     * The kind the entry at a block says, checked against the block's id; null where there is no
     * entry, or there was one whose block was changed (it is dropped).
     */
    BlockKind read(int x, int y, int z, HostWorld host) {
        Region region = region(Keys.regionOf(x, y, z));
        if (region == null) return null;
        long sectionKey = Keys.sectionOf(x, y, z);
        int s = Keys.sectionInRegion(sectionKey), local = Keys.local(x, y, z);
        Cell cell = region.get(s, local);
        if (cell == null) return null;
        if (host.paletteId(x, y, z) == cell.idNumber) return cell.kind;
        region.set(s, local, 0);
        changed(region.key, sectionKey);
        dropped++;
        return null;
    }

    /** Puts the checked entries of a section over its bulk read ({@code kinds}: ordinals at Keys.local). */
    void overlay(int sx, int sy, int sz, byte[] kinds, HostWorld host) {
        long sectionKey = Keys.section(sx, sy, sz);
        Region region = region(Keys.regionOfSection(sectionKey));
        if (region == null) return;
        int s = Keys.sectionInRegion(sectionKey);
        if (region.sections[s] == null) return;
        boolean bulk = host.readPaletteIds(sx, sy, sz, scratchIds);
        boolean any = false;
        for (int i = 0; i < 4096; i++) {
            byte[] blocks = region.sections[s];
            if (blocks == null) break;
            if (blocks[i] == 0) continue;
            Cell cell = region.table.get(blocks[i] & 0xFF);
            int id = bulk ? scratchIds[i] : host.paletteId((sx << 4) + Keys.localX(i), (sy << 4) + Keys.localY(i), (sz << 4) + Keys.localZ(i));
            if (id == cell.idNumber) {
                kinds[i] = (byte) cell.kind.ordinal();
            } else {
                region.set(s, i, 0);
                dropped++;
                any = true;
            }
        }
        if (any) changed(region.key, sectionKey);
    }

    // ---- what clients with the mod are sent ----

    /** A section that has, or had, entries: its key and the stamp of its last change. */
    @FunctionalInterface
    public interface StampedSection {
        void accept(long sectionKey, long stamp);
    }

    /**
     * Every section of the regions in memory that has or had entries, whose region column comes
     * within {@code range} of x, z (blocks, horizontally). Under the world lock.
     */
    public void sectionsNear(double x, double z, double range, StampedSection each) {
        for (LongIterator it = live.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            Region region = store.ifLoaded(key);
            if (region == null) {
                it.remove(); // read again, it comes back
                continue;
            }
            int x0 = Keys.regionX(key) << Keys.REGION_SHIFT, z0 = Keys.regionZ(key) << Keys.REGION_SHIFT;
            double dx = Math.clamp(x, x0, x0 + (1 << Keys.REGION_SHIFT)) - x, dz = Math.clamp(z, z0, z0 + (1 << Keys.REGION_SHIFT)) - z;
            if (dx * dx + dz * dz > range * range) continue;
            for (int s = 0; s < Keys.REGION_SECTIONS; s++) if (region.stamps[s] != 0) each.accept(sectionKey(key, s), region.stamps[s]);
        }
    }

    /**
     * The entries of a section as a client shows them: each stored entry that has a mod block, as its
     * vanilla id and that block; entries without one are left out (the vanilla block is all there is).
     * Entries are as stored, unchecked: the client checks the block id itself. Under the world lock.
     */
    public me.alex4386.typhon.core.visual.PaletteSection clientSection(long sectionKey) {
        Region region = store.ifLoaded(Keys.regionOfSection(sectionKey));
        byte[] blocks = region == null ? null : region.sections[Keys.sectionInRegion(sectionKey)];
        java.util.List<me.alex4386.typhon.core.visual.PaletteSection.Entry> entries = new ArrayList<>();
        if (blocks == null) return new me.alex4386.typhon.core.visual.PaletteSection(sectionKey, entries, new long[0]);
        int[] map = new int[region.table.size()];
        Arrays.fill(map, -1);
        byte[] indices = new byte[4096];
        for (int i = 0; i < 4096; i++) {
            int t = blocks[i] & 0xFF;
            if (t == 0) continue;
            if (map[t] < 0) {
                Cell cell = region.table.get(t);
                Palette.Entry entry = Palette.entry(cell.kind, cell.silica);
                String mod = entry == null ? null : entry.modId();
                map[t] = 0;
                if (mod != null) {
                    var e = new me.alex4386.typhon.core.visual.PaletteSection.Entry(cell.vanillaId, mod);
                    int at = entries.indexOf(e);
                    if (at < 0) {
                        entries.add(e);
                        at = entries.size() - 1;
                    }
                    map[t] = at + 1;
                }
            }
            indices[i] = (byte) map[t];
        }
        return me.alex4386.typhon.core.visual.PaletteSection.of(sectionKey, entries, indices);
    }

    // ---- the published view ----

    /**
     * Publishes the sections whose entries changed since the last call. Writer only (under the world
     * lock). Costs nothing when nothing changed. A section published before is written over in place
     * and set again: {@link #expectedId} reads one block, which is the old id or the new one while this
     * runs, and every write is seen once the section is set again.
     */
    public void publish() {
        if (pending.isEmpty()) return;
        Long2ObjectOpenHashMap<AtomicReferenceArray<byte[]>> map = view, grown = null;
        for (LongIterator it = pending.iterator(); it.hasNext(); ) {
            long sectionKey = it.nextLong();
            long regionKey = Keys.regionOfSection(sectionKey);
            Region region = store.ifLoaded(regionKey);
            int s = Keys.sectionInRegion(sectionKey);
            byte[] blocks = region == null ? null : region.sections[s];
            AtomicReferenceArray<byte[]> bucket = (grown != null ? grown : map).get(regionKey);
            byte[] ids = null;
            if (blocks != null) {
                // a section published already is written over where its ids changed, and set again to publish the writes; a
                // new array a change made 4 KiB on every publish of a busy section (performance, not physics)
                byte[] shown = bucket == null ? null : bucket.get(s);
                ids = shown != null ? shown : new byte[4096];
                for (int i = 0; i < 4096; i++) {
                    byte id = blocks[i] == 0 ? 0 : (byte) (region.table.get(blocks[i] & 0xFF).idNumber + 1);
                    if (ids[i] != id) ids[i] = id;
                }
            }
            if (bucket == null) {
                if (ids == null) continue;
                if (grown == null) grown = map.clone();
                grown.put(regionKey, bucket = new AtomicReferenceArray<>(Keys.REGION_SECTIONS));
            }
            bucket.set(s, ids);
        }
        pending.clear();
        if (grown != null) view = grown;
    }

    /**
     * The {@link Palette#idNumber} the published entry at a block expects, or -1 for none. Callable
     * from any thread, no lock: a hash probe and two array reads.
     */
    public int expectedId(int x, int y, int z) {
        Long2ObjectOpenHashMap<AtomicReferenceArray<byte[]>> map = view;
        if (map.isEmpty()) return -1;
        AtomicReferenceArray<byte[]> bucket = map.get(Keys.regionOf(x, y, z));
        if (bucket == null) return -1;
        byte[] ids = bucket.get(Keys.sectionInRegion(Keys.sectionOf(x, y, z)));
        return ids == null ? -1 : (ids[Keys.local(x, y, z)] & 0xFF) - 1;
    }

}
