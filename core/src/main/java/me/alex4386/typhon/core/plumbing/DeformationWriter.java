package me.alex4386.typhon.core.plumbing;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * What the ground's deformation has written to each block column, and what it still owes. Kept in the
 * 2D region layer {@code deform.written}, sparse by chunk: per column the offset written in whole
 * blocks (up, east, north), the whole blocks owed, and the step and crack opening that failed patches
 * breaking the surface booked at their trace (m).
 *
 * <p>The displacement a column wants is the {@link Deformation} cell field interpolated bilinearly
 * between the cell centres, plus its trace step. Blocks come in whole only, so a column owes a move
 * on an axis once what it wants differs from what is written by a whole block or more (the move is
 * the whole blocks of the difference, towards zero). What is left, under a block, waits: a field that
 * swings by less than a block either way writes nothing. All three axes use the surface length of a
 * block, the vertical one above the datum.
 *
 * <p>The cells {@code Deformation} changes are taken up as the quads of columns between their
 * centres, and those are scanned again within the step budget; no other column is looked at.
 *
 * <p>The vertical moves owed are made by {@link #drain}, as column moves in the world writer's
 * {@link BlockWriter#MOVE} class ({@link me.alex4386.typhon.core.platform.HostWorld#shiftColumn}).
 * A column whose ground is not ready ({@link Columns}: live lava on it, deposit blocks owed, its
 * floor not read yet) waits, its move still owed. The receipt ({@link #receipt}) books what was
 * moved and tells the {@link DeformationListener}s; a refused move waits until its chunk loads again.
 * The sideways moves owed wait for their writer (P20e).
 */
public final class DeformationWriter {
    /** The surface length of a block at a column (m); 0 where the column has no scale: it owes nothing. */
    public interface Scale {
        double metresPerBlock(int x, int z);
    }

    /** Takes one column that owes a move: the whole blocks owed up, east and north. */
    public interface OwedVisitor {
        void owed(int x, int z, int up, int east, int north);
    }

    /** Where a column's move may start; given by the world that owns the column's blocks. */
    public interface Columns {
        /**
         * The highest block a move of the column may start from, its insertion point looked for from
         * there down: the ground under the deposits ({@code out[0]}), and the column's floor
         * ({@code out[1]}). False: the column waits (live lava on it, deposit blocks owed, its floor not
         * read yet). Called in the simulation step: reads nothing from the world.
         */
        boolean start(int x, int z, int[] out);
    }

    static final int CELL = 1 << Deformation.CELL_SHIFT, HALF = CELL / 2, SIDE = Deformation.SIDE, COLUMNS = CELL * CELL;

    /** One chunk's columns (the cells of {@link Deformation} are chunks), indexed (z &amp; 15) × 16 + (x &amp; 15). */
    static final class Chunk {
        final short[] up = new short[COLUMNS], owedUp = new short[COLUMNS], owedEast = new short[COLUMNS], owedNorth = new short[COLUMNS];
        final byte[] east = new byte[COLUMNS], north = new byte[COLUMNS];
        final float[] stepEast = new float[COLUMNS], stepNorth = new float[COLUMNS], stepUp = new float[COLUMNS], crackM = new float[COLUMNS];

        boolean empty() {
            for (int i = 0; i < COLUMNS; i++)
                if (up[i] != 0 || east[i] != 0 || north[i] != 0 || owedUp[i] != 0 || owedEast[i] != 0 || owedNorth[i] != 0 || stepEast[i] != 0
                        || stepNorth[i] != 0 || stepUp[i] != 0 || crackM[i] != 0) return false;
            return true;
        }
    }

    /** A region's chunks, and the quads whose lower-left cell lies in it that wait for a scan. */
    static final class Region {
        final long key;
        final Chunk[] chunks = new Chunk[SIDE * SIDE];
        final long[] pending = new long[SIDE * SIDE >> 6];
        boolean changed;

        Region(long key) {
            this.key = key;
        }

        boolean empty() {
            for (long bits : pending) if (bits != 0) return false;
            for (Chunk c : chunks) if (c != null) return false;
            return true;
        }
    }

    private static final class Layer implements RegionLayer<Region> {
        @Override
        public String id() {
            return "deform.written";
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
            return r.empty();
        }

        @Override
        public boolean keep(Region r) {
            return true;
        }

        @Override
        public void write(Region r, DataOutput out) throws IOException {
            for (long bits : r.pending) out.writeLong(bits);
            long[] present = new long[SIDE * SIDE >> 6];
            for (int i = 0; i < r.chunks.length; i++) if (r.chunks[i] != null) present[i >> 6] |= 1L << i;
            for (long bits : present) out.writeLong(bits);
            for (Chunk c : r.chunks) {
                if (c == null) continue;
                for (int i = 0; i < COLUMNS; i++) {
                    out.writeShort(c.up[i]);
                    out.writeByte(c.east[i]);
                    out.writeByte(c.north[i]);
                    out.writeShort(c.owedUp[i]);
                    out.writeShort(c.owedEast[i]);
                    out.writeShort(c.owedNorth[i]);
                    out.writeFloat(c.stepEast[i]);
                    out.writeFloat(c.stepNorth[i]);
                    out.writeFloat(c.stepUp[i]);
                    out.writeFloat(c.crackM[i]);
                }
            }
        }

        @Override
        public Region read(long regionKey, DataInput in) throws IOException {
            if (Keys.regionY(regionKey) != 0) throw new IOException("a written deformation outside region y 0");
            Region r = new Region(regionKey);
            for (int k = 0; k < r.pending.length; k++) r.pending[k] = in.readLong();
            long[] present = new long[SIDE * SIDE >> 6];
            for (int k = 0; k < present.length; k++) present[k] = in.readLong();
            for (int i = 0; i < r.chunks.length; i++) {
                if ((present[i >> 6] & 1L << i) == 0) continue;
                Chunk c = r.chunks[i] = new Chunk();
                for (int j = 0; j < COLUMNS; j++) {
                    c.up[j] = in.readShort();
                    c.east[j] = in.readByte();
                    c.north[j] = in.readByte();
                    c.owedUp[j] = in.readShort();
                    c.owedEast[j] = in.readShort();
                    c.owedNorth[j] = in.readShort();
                    c.stepEast[j] = in.readFloat();
                    c.stepNorth[j] = in.readFloat();
                    c.stepUp[j] = in.readFloat();
                    c.crackM[j] = in.readFloat();
                    if (!Float.isFinite(c.stepEast[j]) || !Float.isFinite(c.stepNorth[j]) || !Float.isFinite(c.stepUp[j]) || !Float.isFinite(c.crackM[j]))
                        throw new IOException("a trace step that is not a number");
                }
            }
            return r;
        }

        @Override
        public boolean reconcile(Region region, long sectionKey, HostWorld world) {
            return false;
        }
    }

    private final Deformation field;
    private final Scale scale;
    private final LayerStore<Region> layer;
    private final Long2ObjectOpenHashMap<Region> regions = new Long2ObjectOpenHashMap<>();
    /** Quads that wait for a scan, by their lower-left cell ({@link Keys#column}); each once, as its pending bit says. */
    private final LongArrayFIFOQueue quads = new LongArrayFIFOQueue();
    /** The quad being scanned, and its next row; {@code row} is −1 when none is. */
    private int quadX, quadZ, row = -1;
    /** The field at the quad's four cell centres: east, north, up for (0, 0), (1, 0), (0, 1), (1, 1). */
    private final double[] corners = new double[12];
    private final double[] cell = new double[3];
    /** Where {@link #collect} goes on: the patch, in {@code field.changedPatches}. */
    private int collecting;
    private long owedBlocks;
    private int owedColumns;
    /** Columns scanned, for the tests and the benchmark. */
    public long columnsScanned;

    /** The world's block writer, and where its columns' moves start; null: owed moves are only counted. */
    public BlockWriter writer;
    public Columns columns;
    private final java.util.ArrayList<DeformationListener> listeners = new java.util.ArrayList<>();
    /** Columns that owe a vertical move and wait for a write, in the order they began to wait (Keys.column). */
    private final LongLinkedOpenHashSet owing = new LongLinkedOpenHashSet();
    /** Columns with a move queued and not answered yet: out of {@link #owing} until the answer. */
    private final LongOpenHashSet inFlight = new LongOpenHashSet();
    /** Columns whose move was refused, by chunk (Keys.column of the chunk): tried again when it loads. */
    private final Long2ObjectOpenHashMap<LongArrayList> parked = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet parkedColumns = new LongOpenHashSet();
    private final int[] start = new int[2];
    /** Blocks the columns moved by (sum of |dy|), and moves refused. */
    public long blocksMoved, movesRefused;

    /** Keeps the written offsets of {@code field}'s columns in {@code store} (in memory when null). */
    public DeformationWriter(Deformation field, WorldStore store, Scale scale) {
        this.field = field;
        this.scale = scale;
        Layer l = new Layer();
        layer = store == null ? LayerStore.inMemory(l) : store.layer(l);
        for (long key : layer.stored()) {
            Region r = layer.region(key);
            regions.put(key, r);
            for (int i = 0; i < SIDE * SIDE; i++) {
                if ((r.pending[i >> 6] & 1L << i) == 0) continue;
                quads.enqueue(Keys.column((Keys.regionX(key) << (Keys.REGION_SHIFT - Deformation.CELL_SHIFT)) + (i & SIDE - 1),
                        (Keys.regionZ(key) << (Keys.REGION_SHIFT - Deformation.CELL_SHIFT)) + (i >> (Keys.REGION_SHIFT - Deformation.CELL_SHIFT))));
            }
            for (Chunk c : r.chunks) {
                if (c == null) continue;
                for (int i = 0; i < COLUMNS; i++) {
                    int owed = Math.abs(c.owedUp[i]) + Math.abs(c.owedEast[i]) + Math.abs(c.owedNorth[i]);
                    owedBlocks += owed;
                    if (owed > 0) owedColumns++;
                }
            }
        }
        // the moves owed at the save wait again; one in flight then is owed still
        for (Region r : regions.values()) {
            int baseX = Keys.regionX(r.key) << Keys.REGION_SHIFT, baseZ = Keys.regionZ(r.key) << Keys.REGION_SHIFT;
            for (int k = 0; k < r.chunks.length; k++) {
                Chunk c = r.chunks[k];
                if (c == null) continue;
                for (int i = 0; i < COLUMNS; i++)
                    if (c.owedUp[i] != 0) owing.add(Keys.column(baseX + (k & SIDE - 1) * CELL + (i & CELL - 1), baseZ + k / SIDE * CELL + i / CELL));
            }
        }
        field.writer = this;
    }

    /** Told of every column move made. */
    public void listen(DeformationListener listener) {
        listeners.add(listener);
    }

    private Region region(int cellX, int cellZ, boolean make) {
        long key = Keys.region(cellX >> (Keys.REGION_SHIFT - Deformation.CELL_SHIFT), 0, cellZ >> (Keys.REGION_SHIFT - Deformation.CELL_SHIFT));
        Region r = regions.get(key);
        if (r == null && make) regions.put(key, r = layer.region(key));
        return r;
    }

    private Chunk chunk(int x, int z, boolean make) {
        int cx = x >> Deformation.CELL_SHIFT, cz = z >> Deformation.CELL_SHIFT;
        Region r = region(cx, cz, make);
        if (r == null) return null;
        int i = (cz & SIDE - 1) * SIDE + (cx & SIDE - 1);
        Chunk c = r.chunks[i];
        if (c == null && make) {
            c = r.chunks[i] = new Chunk();
            r.changed = true;
        }
        return c;
    }

    private Region regionOfColumn(int x, int z) {
        return region(x >> Deformation.CELL_SHIFT, z >> Deformation.CELL_SHIFT, false);
    }

    /** The quad with lower-left cell (qx, qz) waits for a scan, once. */
    private void mark(int qx, int qz) {
        Region r = region(qx, qz, true);
        int i = (qz & SIDE - 1) * SIDE + (qx & SIDE - 1);
        if ((r.pending[i >> 6] & 1L << i) != 0) return;
        r.pending[i >> 6] |= 1L << i;
        r.changed = true;
        quads.enqueue(Keys.column(qx, qz));
    }

    /**
     * A trace's step and crack opening booked at a column (m), as {@code Deformation} works off a
     * failed patch that breaks the surface.
     */
    void step(int x, int z, double east, double north, double up, double crackM) {
        Chunk c = chunk(x, z, true);
        int i = index(x, z);
        c.stepEast[i] += (float) east;
        c.stepNorth[i] += (float) north;
        c.stepUp[i] += (float) up;
        c.crackM[i] += (float) crackM;
        regionOfColumn(x, z).changed = true;
        mark((x - HALF) >> Deformation.CELL_SHIFT, (z - HALF) >> Deformation.CELL_SHIFT);
    }

    private static int index(int x, int z) {
        return (z & CELL - 1) * CELL + (x & CELL - 1);
    }

    /**
     * Takes up the cells the field changed since the last look: the four quads round each one, a
     * patch at a time while the budget lasts.
     */
    private void collect(StepBudget budget) {
        java.util.ArrayList<Deformation.Patch> changed = field.changedPatches;
        while (collecting < changed.size() && !budget.spent()) {
            Deformation.Patch p = changed.get(collecting++);
            p.anyChanged = false;
            int baseX = Keys.regionX(p.key) << (Keys.REGION_SHIFT - Deformation.CELL_SHIFT), baseZ = Keys.regionZ(p.key) << (Keys.REGION_SHIFT - Deformation.CELL_SHIFT);
            int cells = 0;
            for (int k = 0; k < p.changed.length; k++) {
                long bits = p.changed[k];
                p.changed[k] = 0;
                while (bits != 0) {
                    int i = (k << 6) + Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    int cx = baseX + (i & SIDE - 1), cz = baseZ + i / SIDE;
                    mark(cx - 1, cz - 1);
                    mark(cx, cz - 1);
                    mark(cx - 1, cz);
                    mark(cx, cz);
                    cells++;
                }
            }
            budget.work(1 + (cells >> 6));
        }
        if (collecting == changed.size()) {
            changed.clear();
            collecting = 0;
        }
    }

    /**
     * Takes up the cells the field changed and scans the quads that wait, a row of 16 columns at a
     * time, while the budget lasts: each column's owed moves follow what it wants and what is written.
     */
    public void scan(StepBudget budget) {
        collect(budget);
        while (!budget.spent()) {
            if (row < 0) {
                if (quads.isEmpty()) return;
                long key = quads.dequeueLong();
                quadX = Keys.columnX(key);
                quadZ = Keys.columnZ(key);
                Region r = region(quadX, quadZ, true);
                int i = (quadZ & SIDE - 1) * SIDE + (quadX & SIDE - 1);
                r.pending[i >> 6] &= ~(1L << i);
                r.changed = true;
                for (int c = 0; c < 4; c++) {
                    field.cell(quadX + (c & 1), quadZ + (c >> 1), cell);
                    corners[3 * c] = cell[0];
                    corners[3 * c + 1] = cell[1];
                    corners[3 * c + 2] = cell[2];
                }
                row = 0;
            }
            scanRow(quadZ * CELL + HALF + row);
            budget.work(1);
            if (++row == CELL) row = -1;
        }
    }

    private void scanRow(int z) {
        int x0 = quadX * CELL + HALF;
        double tz = (z + 0.5 - (quadZ * CELL + HALF)) / CELL;
        double metres = Double.NaN;
        int scaledChunk = Integer.MIN_VALUE;
        for (int x = x0; x < x0 + CELL; x++) {
            if (x >> Deformation.CELL_SHIFT != scaledChunk) {
                scaledChunk = x >> Deformation.CELL_SHIFT;
                metres = scale.metresPerBlock(x, z);
            }
            columnsScanned++;
            if (!(metres > 0)) continue;
            double tx = (x + 0.5 - x0) / CELL;
            double w00 = (1 - tx) * (1 - tz), w10 = tx * (1 - tz), w01 = (1 - tx) * tz, w11 = tx * tz;
            double east = w00 * corners[0] + w10 * corners[3] + w01 * corners[6] + w11 * corners[9];
            double north = w00 * corners[1] + w10 * corners[4] + w01 * corners[7] + w11 * corners[10];
            double up = w00 * corners[2] + w10 * corners[5] + w01 * corners[8] + w11 * corners[11];
            Chunk c = chunk(x, z, false);
            int i = index(x, z);
            int writtenUp = 0, writtenEast = 0, writtenNorth = 0;
            if (c != null) {
                east += c.stepEast[i];
                north += c.stepNorth[i];
                up += c.stepUp[i];
                writtenUp = c.up[i];
                writtenEast = c.east[i];
                writtenNorth = c.north[i];
            }
            int owedUp = owe(up / metres, writtenUp, Short.MIN_VALUE, Short.MAX_VALUE);
            int owedEast = owe(east / metres, writtenEast, Byte.MIN_VALUE, Byte.MAX_VALUE);
            int owedNorth = owe(north / metres, writtenNorth, Byte.MIN_VALUE, Byte.MAX_VALUE);
            if (c == null) {
                if (owedUp == 0 && owedEast == 0 && owedNorth == 0) continue;
                c = chunk(x, z, true);
            }
            if (c.owedUp[i] == owedUp && c.owedEast[i] == owedEast && c.owedNorth[i] == owedNorth) continue;
            setOwed(x, z, c, i, owedUp, owedEast, owedNorth);
            regionOfColumn(x, z).changed = true;
        }
    }

    /**
     * The whole blocks owed on an axis: the difference between what is wanted and what is written,
     * towards zero, once it is a block or more; kept within what the written offset can hold.
     */
    static int owe(double wantedBlocks, int written, int min, int max) {
        double d = wantedBlocks - written;
        if (!(Math.abs(d) >= 1)) return 0;
        long owed = (long) d;
        return (int) Math.max(min - written, Math.min(max - written, owed));
    }

    private void setOwed(int x, int z, Chunk c, int i, int up, int east, int north) {
        if ((c.owedUp[i] != 0) != (up != 0)) {
            long col = Keys.column(x, z);
            if (up == 0) owing.remove(col);
            else if (!inFlight.contains(col) && !parkedColumns.contains(col)) owing.add(col);
        }
        int before = Math.abs(c.owedUp[i]) + Math.abs(c.owedEast[i]) + Math.abs(c.owedNorth[i]);
        int after = Math.abs(up) + Math.abs(east) + Math.abs(north);
        c.owedUp[i] = (short) up;
        c.owedEast[i] = (short) east;
        c.owedNorth[i] = (short) north;
        owedBlocks += after - before;
        if (before == 0 && after > 0) owedColumns++;
        if (before > 0 && after == 0) owedColumns--;
    }

    /**
     * Blocks were moved at a column by the column writer: the written offset takes them and the debt
     * gives them up. What the column wants is unchanged.
     */
    public void wrote(int x, int z, int up, int east, int north) {
        if (up == 0 && east == 0 && north == 0) return;
        Chunk c = chunk(x, z, true);
        int i = index(x, z);
        c.up[i] = (short) (c.up[i] + up);
        c.east[i] = (byte) (c.east[i] + east);
        c.north[i] = (byte) (c.north[i] + north);
        setOwed(x, z, c, i, c.owedUp[i] - up, c.owedEast[i] - east, c.owedNorth[i] - north);
        regionOfColumn(x, z).changed = true;
    }

    // ---- moving the columns ----

    /**
     * Queues the vertical moves owed, a column at a time, while the {@link BlockWriter#MOVE}
     * allowance and the budget last; each column is looked at once per call at most. A move is at
     * most {@link BlockWriter#MOVE_MAX} blocks; the rest stays owed. It is charged the blocks it is
     * expected to set: those between its start and the floor, plus its length. What stands on the
     * floor (plants, builds) is not known here: the flush charges its time for what the move really
     * set. A column that waits goes to the back of the queue. What the allowance did not reach is
     * told to the writer as unmet.
     */
    public void drain(StepBudget budget) {
        if (writer == null || columns == null || owing.isEmpty()) return;
        int allowance = writer.allowance(BlockWriter.MOVE);
        int round = owing.size();
        boolean served = false;
        while (round-- > 0 && !owing.isEmpty() && (!served || !budget.spent())) {
            long col = owing.removeFirstLong();
            budget.work(1);
            int x = Keys.columnX(col), z = Keys.columnZ(col);
            Chunk c = chunk(x, z, false);
            int up = c == null ? 0 : c.owedUp[index(x, z)];
            if (up == 0) continue;
            if (!columns.start(x, z, start)) {
                owing.add(col);
                continue;
            }
            int dy = Math.max(-BlockWriter.MOVE_MAX, Math.min(BlockWriter.MOVE_MAX, up));
            int blocks = Math.max(0, start[1] - start[0]) + Math.abs(dy);
            if (blocks > allowance) {
                owing.addAndMoveToFirst(col);
                break;
            }
            writer.move(x, start[0], z, dy, blocks);
            inFlight.add(col);
            allowance -= blocks;
            served = true;
        }
        if (!owing.isEmpty()) writer.unmet(BlockWriter.MOVE, owing.size());
    }

    /**
     * The receipt of the {@link BlockWriter#MOVE} class: a move made is booked as written and told the
     * listeners; a refused one waits for its chunk to load again.
     */
    public void receipt(int x, int y, int z, int dy, byte mode, boolean done) {
        long col = Keys.column(x, z);
        inFlight.remove(col);
        if (done) {
            blocksMoved += Math.abs(dy);
            wrote(x, z, dy, 0, 0);
            for (int i = 0; i < listeners.size(); i++) listeners.get(i).moved(x, z, y, dy);
        } else {
            movesRefused++;
            long chunk = Keys.column(x >> 4, z >> 4);
            if (parkedColumns.add(col)) {
                LongArrayList list = parked.get(chunk);
                if (list == null) parked.put(chunk, list = new LongArrayList());
                list.add(col);
            }
            owing.remove(col);
            return;
        }
        Chunk c = chunk(x, z, false);
        if (c != null && c.owedUp[index(x, z)] != 0 && !parkedColumns.contains(col)) owing.add(col);
    }

    /** A chunk loaded: the moves refused in it wait for their writes again. */
    public void columnLoaded(int cx, int cz) {
        LongArrayList list = parked.remove(Keys.column(cx, cz));
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) {
            long col = list.getLong(i);
            parkedColumns.remove(col);
            int x = Keys.columnX(col), z = Keys.columnZ(col);
            Chunk c = chunk(x, z, false);
            if (c != null && c.owedUp[index(x, z)] != 0 && !inFlight.contains(col)) owing.add(col);
        }
    }

    /** Columns whose vertical move waits for a write; with a move on its way; refused and waiting for their chunk. */
    public int waitingMoves() {
        return owing.size();
    }

    public int movesInFlight() {
        return inFlight.size();
    }

    public int parkedMoves() {
        return parkedColumns.size();
    }

    /** The whole blocks written up at a column. */
    public int writtenUp(int x, int z) {
        Chunk c = chunk(x, z, false);
        return c == null ? 0 : c.up[index(x, z)];
    }

    /** What a column wants (m): the cell field interpolated between the cell centres, plus its trace step; east, north, up. */
    public void wanted(int x, int z, double[] out) {
        int qx = (x - HALF) >> Deformation.CELL_SHIFT, qz = (z - HALF) >> Deformation.CELL_SHIFT;
        double tx = (x + 0.5 - (qx * CELL + HALF)) / CELL, tz = (z + 0.5 - (qz * CELL + HALF)) / CELL;
        out[0] = out[1] = out[2] = 0;
        for (int c = 0; c < 4; c++) {
            double w = ((c & 1) == 0 ? 1 - tx : tx) * ((c >> 1) == 0 ? 1 - tz : tz);
            field.cell(qx + (c & 1), qz + (c >> 1), cell);
            out[0] += w * cell[0];
            out[1] += w * cell[1];
            out[2] += w * cell[2];
        }
        Chunk ch = chunk(x, z, false);
        if (ch == null) return;
        int i = index(x, z);
        out[0] += ch.stepEast[i];
        out[1] += ch.stepNorth[i];
        out[2] += ch.stepUp[i];
    }

    /** The whole blocks written at a column: up, east, north. */
    public void written(int x, int z, int[] out) {
        Chunk c = chunk(x, z, false);
        int i = index(x, z);
        out[0] = c == null ? 0 : c.up[i];
        out[1] = c == null ? 0 : c.east[i];
        out[2] = c == null ? 0 : c.north[i];
    }

    /** The whole blocks a column owes as of its last scan: up, east, north. */
    public void owed(int x, int z, int[] out) {
        Chunk c = chunk(x, z, false);
        int i = index(x, z);
        out[0] = c == null ? 0 : c.owedUp[i];
        out[1] = c == null ? 0 : c.owedEast[i];
        out[2] = c == null ? 0 : c.owedNorth[i];
    }

    /** The trace step booked at a column (m): east, north, up. */
    public void step(int x, int z, double[] out) {
        Chunk c = chunk(x, z, false);
        int i = index(x, z);
        out[0] = c == null ? 0 : c.stepEast[i];
        out[1] = c == null ? 0 : c.stepNorth[i];
        out[2] = c == null ? 0 : c.stepUp[i];
    }

    /** The crack opening booked at a column by tensile traces running through it (m). */
    public double crackM(int x, int z) {
        Chunk c = chunk(x, z, false);
        return c == null ? 0 : c.crackM[index(x, z)];
    }

    /** Every column that owes a move. Walks every chunk: for the tests and the inspect tool, not for a tick. */
    public void forEachOwed(OwedVisitor visitor) {
        for (Region r : regions.values()) {
            int baseX = Keys.regionX(r.key) << Keys.REGION_SHIFT, baseZ = Keys.regionZ(r.key) << Keys.REGION_SHIFT;
            for (int k = 0; k < r.chunks.length; k++) {
                Chunk c = r.chunks[k];
                if (c == null) continue;
                for (int i = 0; i < COLUMNS; i++) {
                    if (c.owedUp[i] == 0 && c.owedEast[i] == 0 && c.owedNorth[i] == 0) continue;
                    visitor.owed(baseX + (k & SIDE - 1) * CELL + (i & CELL - 1), baseZ + k / SIDE * CELL + i / CELL, c.owedUp[i], c.owedEast[i],
                            c.owedNorth[i]);
                }
            }
        }
    }

    /** Whole blocks owed, all axes and columns. */
    public long owedBlocks() {
        return owedBlocks;
    }

    /** Columns that owe a move. */
    public int owedColumns() {
        return owedColumns;
    }

    /** Quads waiting for a scan, and the one under way. */
    public int pendingQuads() {
        return quads.size() + (row >= 0 ? 1 : 0);
    }

    /**
     * Before a save: the changed cells are taken up, a quad under way goes back to the front of the
     * queue (its scan starts again), and the regions that changed are marked, empty chunks dropped.
     */
    public void beforeSave() {
        collect(StepBudget.unlimited());
        if (row >= 0) {
            Region r = region(quadX, quadZ, true);
            int i = (quadZ & SIDE - 1) * SIDE + (quadX & SIDE - 1);
            r.pending[i >> 6] |= 1L << i;
            r.changed = true;
            quads.enqueueFirst(Keys.column(quadX, quadZ));
            row = -1;
        }
        for (Region r : regions.values()) {
            if (!r.changed) continue;
            r.changed = false;
            for (int i = 0; i < r.chunks.length; i++) if (r.chunks[i] != null && r.chunks[i].empty()) r.chunks[i] = null;
            layer.markDirty(r.key);
        }
    }

    /** A region's payload as a save writes it, for the tests. */
    byte[] encode(long regionKey) throws IOException {
        Region r = regions.get(regionKey);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        if (r != null) layer.layer.write(r, new java.io.DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    /** The keys of the regions held, for the tests. */
    long[] regionKeys() {
        return regions.keySet().toLongArray();
    }
}
