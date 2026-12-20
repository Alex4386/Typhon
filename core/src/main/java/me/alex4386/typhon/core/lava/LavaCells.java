package me.alex4386.typhon.core.lava;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.lava.LavaField.Cell;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;

/**
 * The region layer {@code lava.cells}: the lava that is molten, and the frozen lava whose rock is
 * not in the world yet. A region is that of the cell's floor block. In memory a region lists the
 * cells of every field that are in it; a region read from disk lists them as {@link Pending} until
 * their section has been compared with the blocks and their field has been registered.
 */
final class LavaCells implements RegionLayer<LavaCells.Region> {
    /** A cell read from disk that no field has taken yet. */
    static final class Pending {
        final Cell cell;
        final long volcano;
        final String field;
        /** Its section was compared with the blocks and the cell matched them. */
        boolean checked;
        /** It stood on a frozen cell of its column that was not written yet. */
        final boolean stacked;

        Pending(Cell cell, long volcano, String field, boolean stacked) {
            this.cell = cell;
            this.volcano = volcano;
            this.field = field;
            this.stacked = stacked;
        }
    }

    static final class Region {
        final long key;
        /** Cells of registered fields: molten, or frozen and waiting to be written. */
        final ArrayList<Cell> cells = new ArrayList<>();
        /** Cells read from disk, by the section of their floor block. */
        final Long2ObjectOpenHashMap<ArrayList<Pending>> pending = new Long2ObjectOpenHashMap<>();
        int pendingCount;
        /** Changed since the last save; set through {@link LavaWorld#touch}. */
        boolean dirty;

        Region(long key) {
            this.key = key;
        }

        void add(Cell cell) {
            cell.region = this;
            cell.slot = cells.size();
            cells.add(cell);
        }

        void remove(Cell cell) {
            Cell last = cells.removeLast();
            if (last != cell) {
                cells.set(cell.slot, last);
                last.slot = cell.slot;
            }
            cell.region = null;
        }
    }

    private static final int FLAG_CRUST = 1, FLAG_VENT = 2, FLAG_STACKED = 4;

    private final LavaWorld lava;

    LavaCells(LavaWorld lava) {
        this.lava = lava;
    }

    @Override
    public String id() {
        return "lava.cells";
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
        return region.cells.isEmpty() && region.pendingCount == 0;
    }

    /** Cells point at their region, pending cells exist nowhere else, and a change still has to reach the store. */
    @Override
    public boolean keep(Region region) {
        return region.dirty || !isEmpty(region);
    }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        Pieces pieces = new Pieces(region);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        pieces.payload().write(out);
    }

    /**
     * A region of a wide lava field holds tens of thousands of cells: serialised whole, its snapshot
     * stalled the save's tick by milliseconds. It is taken a cell at a time instead. The world's thread
     * only copies each cell's state into a page; the writer sorts them and writes the file
     * ({@link #write}'s format).
     */
    @Override
    public SnapshotPieces snapshotInPieces(Region region) {
        return new Pieces(region);
    }

    /** A region taken a cell at a time ({@link #snapshotInPieces}); {@link #write} takes it whole the same way. */
    private static final class Pieces implements SnapshotPieces {
        /** The cells of registered fields and those read from disk, as they were when the save took the region. */
        private final Cell[] cells;
        private final Pending[] pending;
        private int at;
        /** Each cell's record, without its field: written into {@link #page} from {@link #start}. */
        private final me.alex4386.typhon.core.store.ByteSink page = new me.alex4386.typhon.core.store.ByteSink(1 << 14);
        private final int[] start;
        /** Each cell's sort key ({@link #ORDER}) and field, the field by the order this snapshot met them in. */
        private final long[] key;
        private final int[] field;
        private final java.util.ArrayList<Pending> fields = new java.util.ArrayList<>();
        private final java.util.HashMap<FieldKey, Integer> fieldIndex = new java.util.HashMap<>();

        private record FieldKey(long volcano, String field) {}

        Pieces(Region region) {
            cells = region.cells.toArray(new Cell[0]);
            java.util.ArrayList<Pending> read = new java.util.ArrayList<>(region.pendingCount);
            for (ArrayList<Pending> list : region.pending.values()) read.addAll(list);
            pending = read.toArray(new Pending[0]);
            int n = cells.length + pending.length;
            start = new int[n + 1];
            key = new long[n];
            field = new int[n];
        }

        @Override
        public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
            int n = key.length;
            while (at < n) {
                Pending p;
                if (at < cells.length) {
                    Cell cell = cells[at];
                    p = new Pending(cell, cell.field.volcano, cell.field.id, cell.below != null);
                } else {
                    p = pending[at - cells.length];
                }
                Integer f = fieldIndex.get(new FieldKey(p.volcano, p.field));
                if (f == null) {
                    f = fields.size();
                    fields.add(p);
                    fieldIndex.put(new FieldKey(p.volcano, p.field), f);
                }
                field[at] = f;
                key[at] = p.cell.rock >= 0 ? p.cell.seq : Long.MAX_VALUE;
                start[at] = page.size();
                writeCell(p, page);
                start[++at] = page.size();
                // a cell's record: about a microsecond
                budget.work(1);
                if (budget.spent()) break;
            }
            return at >= n;
        }

        @Override
        public Payload payload() {
            byte[] bytes = page.toByteArray();
            int n = key.length;
            long size = 2 + 4 + bytes.length + 2L * n + fields.size() * 32L;
            return new Payload() {
                @Override
                public void write(DataOutput out) throws IOException {
                    // frozen cells first, in the order they froze (a column's rock is written oldest first), then the molten
                    // ones; cells of one key keep the order they were taken in
                    Integer[] order = new Integer[n];
                    for (int i = 0; i < n; i++) order[i] = i;
                    java.util.Arrays.sort(order, Comparator.comparingLong(i -> key[i]));
                    // fields are numbered in the order the sorted cells meet them
                    int[] number = new int[fields.size()];
                    java.util.Arrays.fill(number, -1);
                    ArrayList<Pending> numbered = new ArrayList<>();
                    for (Integer i : order) {
                        if (number[field[i]] >= 0) continue;
                        number[field[i]] = numbered.size();
                        numbered.add(fields.get(field[i]));
                    }
                    out.writeShort(numbered.size());
                    for (Pending f : numbered) {
                        out.writeLong(f.volcano);
                        out.writeUTF(f.field);
                    }
                    out.writeInt(n);
                    for (Integer i : order) {
                        out.writeShort(number[field[i]]);
                        out.write(bytes, start[i], start[i + 1] - start[i]);
                    }
                }

                @Override
                public long size() {
                    return size;
                }
            };
        }
    }

    /** A cell's record without its field. */
    private static void writeCell(Pending p, DataOutput out) throws IOException {
        Cell c = p.cell;
        out.writeByte(c.x);
        out.writeByte(c.z);
        out.writeInt(c.base);
        out.writeInt(c.water);
        out.writeInt(c.shown);
        out.writeInt(c.rock);
        out.writeByte((c.shownKind == BlockKind.MOLTEN_CRUST ? FLAG_CRUST : 0) | (c.vent ? FLAG_VENT : 0)
                | (p.stacked ? FLAG_STACKED : 0));
        out.writeDouble(c.veneer);
        out.writeDouble(c.h);
        out.writeDouble(c.t);
        out.writeDouble(c.crust);
        out.writeDouble(c.silica);
        out.writeDouble(c.age);
        out.writeDouble(c.groundC);
        out.writeDouble(c.groundSlabM);
        // a sleeping cell is cooled lazily: the time it has not been cooled over is part of its state
        out.writeDouble(c.rock >= 0 ? 0 : c.field != null ? c.field.uncooled(c) : c.uncooled);
        out.writeFloat(c.crystals);
        out.writeFloat(c.porosity);
        out.writeDouble(c.roof);
        out.writeDouble(c.voidRoofPa);
        if (c.rock >= 0) {
            out.writeDouble(c.residual);
            out.writeDouble(c.frozenC);
            out.writeDouble(c.slabM);
            out.writeDouble(c.frozenAt);
            out.writeLong(c.seq);
            out.writeInt(c.voidLo);
            out.writeInt(c.voidHi);
        }
    }

    /** Frozen cells by the order they froze, then the molten ones. */
    static final Comparator<Pending> ORDER = Comparator.comparingLong(p -> p.cell.rock >= 0 ? p.cell.seq : Long.MAX_VALUE);

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int fieldCount = in.readUnsignedShort();
        long[] volcano = new long[fieldCount];
        String[] field = new String[fieldCount];
        for (int f = 0; f < fieldCount; f++) {
            volcano[f] = in.readLong();
            field[f] = in.readUTF();
        }
        int n = in.readInt();
        if (n < 0) throw new IOException(n + " cells in a region");
        int x0 = Keys.regionX(regionKey) << Keys.REGION_SHIFT, z0 = Keys.regionZ(regionKey) << Keys.REGION_SHIFT;
        for (int i = 0; i < n; i++) {
            int f = in.readUnsignedShort();
            if (f >= fieldCount) throw new IOException("a cell of no field");
            int x = x0 + in.readUnsignedByte(), z = z0 + in.readUnsignedByte();
            int base = in.readInt(), water = in.readInt(), shown = in.readInt(), rock = in.readInt();
            int flags = in.readUnsignedByte();
            Cell c = new Cell(x, z, base, water, in.readDouble());
            c.shown = shown;
            c.rock = rock;
            c.shownKind = (flags & FLAG_CRUST) != 0 ? BlockKind.MOLTEN_CRUST : BlockKind.LAVA;
            c.vent = (flags & FLAG_VENT) != 0;
            c.h = in.readDouble();
            c.t = in.readDouble();
            c.crust = in.readDouble();
            c.silica = in.readDouble();
            c.age = in.readDouble();
            c.groundC = in.readDouble();
            c.groundSlabM = in.readDouble();
            c.uncooled = in.readDouble();
            c.crystals = in.readFloat();
            c.porosity = in.readFloat();
            c.roof = in.readDouble();
            c.voidRoofPa = in.readDouble();
            if (rock >= 0) {
                c.residual = in.readDouble();
                c.frozenC = in.readDouble();
                c.slabM = in.readDouble();
                c.frozenAt = in.readDouble();
                c.seq = in.readLong();
                c.voidLo = in.readInt();
                c.voidHi = in.readInt();
                // what freezes from now on froze later: it sorts after every stored cell
                if (c.seq >= lava.sequence) lava.sequence = c.seq + 1;
            }
            if (base >> Keys.REGION_SHIFT != Keys.regionY(regionKey)) throw new IOException("a cell outside its region");
            if (water < 0 || shown < 0 || rock < -1 || !(c.h >= 0) || !(c.crust >= 0)
                    || !(c.uncooled >= 0) || !(c.crystals >= 0 && c.crystals <= 1) || !(c.porosity >= 0 && c.porosity < 1)
                    || !(c.roof >= 0) || c.roof > 0 && !(c.h - c.crust < c.roof) || Double.isNaN(c.voidRoofPa)
                    || (c.voidLo < 0 ? c.voidHi != -1 || c.voidLo != -1 : c.voidHi < c.voidLo || c.voidHi >= Math.max(1, rock) || c.roof <= 0)
                    || !Double.isFinite(c.h + c.t + c.crust + c.silica + c.age + c.groundC + c.groundSlabM + c.veneer + c.uncooled
                            + c.residual + c.frozenC + c.slabM + c.frozenAt + c.roof))
                throw new IOException("a cell that is not a number");
            region.pending.computeIfAbsent(Keys.sectionOf(x, base, z), k -> new ArrayList<>())
                    .add(new Pending(c, volcano[f], field[f], (flags & FLAG_STACKED) != 0));
            region.pendingCount++;
        }
        lava.read(region);
        return region;
    }

    /**
     * A cell stays only if the world still shows it: its floor is solid (unless it stands on frozen lava
     * that was not written either) and the blocks it shows are lava. What does not match is dropped; the
     * blocks are left as they are.
     */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        ArrayList<Pending> list = region.pending.get(sectionKey);
        if (list == null) return false;
        boolean dropped = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            Pending p = list.get(i);
            if (p.checked) continue;
            if (matches(p, world)) {
                p.checked = true;
                continue;
            }
            list.remove(i);
            region.pendingCount--;
            lava.dropped(p);
            dropped = true;
        }
        if (list.isEmpty()) region.pending.remove(sectionKey);
        return dropped;
    }

    private static boolean matches(Pending p, HostWorld world) {
        Cell c = p.cell;
        int sx = c.x >> 4, sz = c.z >> 4;
        if (!p.stacked && !LavaWorld.ground(world.kind(c.x, c.base, c.z))) return false;
        for (int i = 1; i <= Math.max(1, c.shown); i++) {
            int y = c.base + i;
            if (!world.loaded(sx, y >> 4, sz)) break; // cannot be told: the part that can be was
            BlockKind kind = world.kind(c.x, y, c.z);
            if (i <= c.shown ? kind != BlockKind.LAVA && kind != BlockKind.MOLTEN_CRUST
                    : !p.stacked && LavaWorld.ground(kind)) return false;
        }
        return true;
    }
}
