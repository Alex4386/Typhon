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
        return 3;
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
        // frozen cells first, in the order they froze: a column's rock is written oldest first
        ArrayList<Pending> all = new ArrayList<>(region.cells.size() + region.pendingCount);
        for (Cell cell : region.cells) all.add(new Pending(cell, cell.field.volcano, cell.field.id, cell.below != null));
        for (ArrayList<Pending> list : region.pending.values()) all.addAll(list);
        all.sort(ORDER);

        ArrayList<Pending> fields = new ArrayList<>();
        int[] fieldOf = new int[all.size()];
        for (int i = 0; i < all.size(); i++) {
            Pending p = all.get(i);
            int f = 0;
            while (f < fields.size() && !(fields.get(f).volcano == p.volcano && fields.get(f).field.equals(p.field))) f++;
            if (f == fields.size()) fields.add(p);
            fieldOf[i] = f;
        }
        out.writeShort(fields.size());
        for (Pending f : fields) {
            out.writeLong(f.volcano);
            out.writeUTF(f.field);
        }
        out.writeInt(all.size());
        for (int i = 0; i < all.size(); i++) {
            Pending p = all.get(i);
            Cell c = p.cell;
            out.writeShort(fieldOf[i]);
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
            if (c.rock >= 0) {
                out.writeDouble(c.residual);
                out.writeDouble(c.frozenC);
                out.writeDouble(c.slabM);
                out.writeDouble(c.frozenAt);
                out.writeLong(c.seq);
            }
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
            if (rock >= 0) {
                c.residual = in.readDouble();
                c.frozenC = in.readDouble();
                c.slabM = in.readDouble();
                c.frozenAt = in.readDouble();
                c.seq = in.readLong();
                // what freezes from now on froze later: it sorts after every stored cell
                if (c.seq >= lava.sequence) lava.sequence = c.seq + 1;
            }
            if (base >> Keys.REGION_SHIFT != Keys.regionY(regionKey)) throw new IOException("a cell outside its region");
            if (water < 0 || shown < 0 || rock < -1 || !(c.h >= 0) || !(c.crust >= 0) || !(c.veneer >= 0)
                    || !(c.uncooled >= 0) || !(c.crystals >= 0 && c.crystals <= 1) || !(c.porosity >= 0 && c.porosity < 1)
                    || !Double.isFinite(c.h + c.t + c.crust + c.silica + c.age + c.groundC + c.groundSlabM + c.veneer + c.uncooled
                            + c.residual + c.frozenC + c.slabM + c.frozenAt))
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
