package me.alex4386.typhon.core.deposit;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.succession.SuccessionConstants;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;

/**
 * The region layer {@code deposit.ground}: what each column keeps of everything that was deposited
 * on it, lava rock and fallen, flowed or thrown material alike ({@link DepositLedger}). An entry
 * describes the floor block at {@code topY} as it is in the world, plus {@link Column#owed} blocks
 * that are booked over it and not written yet.
 */
public final class DepositGround implements RegionLayer<DepositGround.Region> {
    /** What left a layer. */
    public enum Source {
        LAVA, TEPHRA, PDC, AVALANCHE, BALLISTIC,
        /** Laid by a lahar or a flood (products P26b). */
        LAHAR;

        private static final Source[] ALL = values();

        static Source of(int ordinal) {
            return ALL[ordinal];
        }
    }

    /**
     * Layers a column keeps apart; deeper ones merge into the deepest (thicknesses summed, composition
     * and temperature by thickness). A storage bound, not physics: the mod draws the top of the
     * stratigraphy (D10), and what is merged keeps its mass.
     */
    public static final int MAX_LAYERS = 8;
    /** No Y: a field declared for a later step and not set. */
    public static final int NO_Y = Integer.MIN_VALUE;
    /** A layer is not split nearer its edge than this (m): the float rounding of its thickness. Numerical. */
    static final float SPLIT_M = 1e-5f;

    /**
     * One column. Lengths are metres at {@link #blockM}, the block length of the product that
     * deposited last: a product of another scale converts its thickness to a share of a block first.
     *
     * <ul>
     * <li>{@code topY}: Y of the floor block the entry belongs to; the entry is void once the floor is elsewhere;
     * <li>{@code baseY}: Y of the floor block the deposits under {@code topY} stand on: the blocks in
     * (baseY, topY] are deposits, of this column's listed layers;
     * <li>{@code residualM}: deposit on that block thinner than a block, so no block shows it; negative where
     * a block is shown ahead of the deposit (a display thickness, {@link DepositLedger#book}), by what the
     * deposit still lacks of a block;
     * <li>{@code frozenC}, {@code slabM}, {@code frozenAtS}: the top deposit was a slab this thick at this
     * temperature at this time on the world's clock; its temperature since is closed form;
     * <li>{@code heatedS}: how long lava had been heating the ground when it froze (s);
     * <li>{@code silica}: SiO2 of what was deposited last (wt%);
     * <li>{@code lastAtS}: when something was last deposited (the age since then is what succession reads);
     * <li>{@code substrate}: {@code BlockKind} ordinal of the ground the first listed deposit covered;
     * <li>{@code belowWater}: the last deposit settled through standing water;
     * <li>{@code owed}: blocks booked over {@code topY} that are not in the world yet;
     * <li>{@code solubleFKgPerM2}: soluble fluoride on the surface (kg/m², filled by tephra, P7);
     * <li>{@code glassKgPerM2}, {@code hairKgPerM2}: Pele's hair and tears in the tephra that came to rest here, and of it
     * the hair (kg/m², P10);
     * <li>{@code voidBaseY}, {@code voidTopY}: the blocks a drained tube's void is drawn as in the column, lowest and
     * highest (P18), {@link #NO_Y} where none is drawn;
     * <li>{@code voidM}, {@code tubeRoofM}: the height of that void and the thickness of the rock roofing it (m, 0 for
     * none); the roof's top was the column's top when the tube froze, and later deposits lie on it;
     * <li>{@code voidOverM}: what was laid on that roof since (m): the top of the layers, whose weight loads it (P18e);
     * <li>{@code fallTo}, {@code debrisLo}, {@code debrisHi}: a roof that fell in and whose blocks are not all written yet
     * (P18e): the floor the column's top goes down to, a block at a time as each one over it is taken away, and the void's
     * blocks the rubble fills, lowest first; {@link #NO_Y} where none is left to write. Until then {@code residualM} is
     * below the top block by the blocks still to go;
     * <li>{@code underfillM}: lava gone into voids under the column (m, P19);
     * <li>{@code roofAshM}, {@code roofLapilliM}, {@code roofKgPerM2}, {@code roofWaterKgPerM2}, {@code roofFKgPerM2}: tephra
     * lying on a player's roof over this floor (P7): its ash and lapilli thickness (true metres), dry load, the rain
     * held in its pores, and its soluble fluoride;
     * <li>the plants of the column (succession, P25): {@code vegStartS}, when the current succession began (the last
     * disturbance that left no life form standing; −∞: none on record); by life form
     * ({@link me.alex4386.typhon.core.succession.SuccessionConstants}), {@code killedAtS}, when it was last killed here
     * (−∞: never on record), and {@code burialM}, the tephra laid over the ground it lives on since then (true metres,
     * not rescaled with the block length); {@code shownStage}, the life form last written for the column
     * ({@code SHOWN_NONE}: none);
     * <li>the layers, top first: thickness (m), kind, source, silica (wt%), temperature at deposition (°C), time (s).
     * </ul>
     */
    public static final class Column {
        public int topY, baseY;
        public float residualM, blockM = 1, frozenC, slabM, heatedS, silica;
        public double frozenAtS, lastAtS;
        public byte substrate = (byte) BlockKind.OTHER.ordinal();
        public boolean belowWater;
        public int owed;
        public float solubleFKgPerM2;
        public float glassKgPerM2, hairKgPerM2;
        public int voidBaseY = NO_Y, voidTopY = NO_Y;
        public float voidM, tubeRoofM, voidOverM;
        public int fallTo = NO_Y, debrisLo = NO_Y, debrisHi = NO_Y;
        public float underfillM;
        public float roofAshM, roofLapilliM, roofKgPerM2, roofWaterKgPerM2, roofFKgPerM2;
        public double vegStartS = Double.NEGATIVE_INFINITY;
        public final double[] killedAtS = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        public final float[] burialM = new float[SuccessionConstants.FORMS];
        public byte shownStage = SuccessionConstants.SHOWN_NONE;
        int layers;
        float[] thicknessM = new float[1], layerSilica = new float[1], layerC = new float[1];
        byte[] kind = new byte[1], source = new byte[1];
        double[] layerAtS = new double[1];

        public int layers() {
            return layers;
        }

        /** Layer {@code i}, top first. */
        public float thicknessM(int i) {
            return thicknessM[i];
        }

        public BlockKind kind(int i) {
            return BlockKind.of(kind[i]);
        }

        public Source source(int i) {
            return Source.of(source[i]);
        }

        public float silica(int i) {
            return layerSilica[i];
        }

        public float depositedC(int i) {
            return layerC[i];
        }

        public double depositedAtS(int i) {
            return layerAtS[i];
        }

        /** Thickness of all listed layers (m). */
        public double totalM() {
            double sum = 0;
            for (int i = 0; i < layers; i++) sum += thicknessM[i];
            return sum;
        }

        /**
         * The life forms that have stood on the column since before its current succession began, as a mask: those
         * never killed here on record. Every one is gone after a disturbance that left none standing.
         */
        public int survivors() {
            int mask = 0;
            for (int f = 0; f < SuccessionConstants.FORMS; f++) if (killedAtS[f] == Double.NEGATIVE_INFINITY) mask |= SuccessionConstants.bit(f);
            return mask;
        }

        /**
         * The life forms in {@code killed} die at {@code atS} (a mask): each one's clock starts again and the tephra over
         * it counts from the new ground. Where none is left standing, the current succession begins then. A form shown
         * for the column that dies is no longer shown.
         */
        public void kill(int killed, double atS) {
            killed &= SuccessionConstants.ALL;
            if (killed == 0) return;
            int before = survivors();
            for (int f = 0; f < SuccessionConstants.FORMS; f++) {
                if ((killed & SuccessionConstants.bit(f)) == 0) continue;
                killedAtS[f] = Math.max(killedAtS[f], atS);
                burialM[f] = 0;
            }
            if (killed == SuccessionConstants.ALL || before != 0 && survivors() == 0) vegStartS = Math.max(vegStartS, atS);
            if (shownStage >= 0 && (killed & SuccessionConstants.bit(shownStage)) != 0) shownStage = SuccessionConstants.SHOWN_NONE;
        }

        /**
         * Tephra {@code trueM} thick came down on the column: it adds to what lies over each life form's ground, and a form
         * buried past what it survives ({@link SuccessionConstants#burialKillM}) dies. Answers the forms it killed.
         */
        public int bury(double trueM, double atS) {
            if (!(trueM > 0)) return 0;
            int killed = 0;
            for (int f = 0; f < SuccessionConstants.FORMS; f++) {
                burialM[f] += (float) trueM;
                if (burialM[f] >= SuccessionConstants.burialKillM(f)) killed |= SuccessionConstants.bit(f);
            }
            kill(killed, atS);
            return killed;
        }

        /** Whether a void lies in the column under a roof that stands (P18e): a load on the column loads that roof. */
        public boolean roofedVoid() {
            return voidM > 0 && tubeRoofM > 0;
        }

        /** Whether blocks of a roof that fell in are still to be written: the top to take down, or rubble to fill in. */
        public boolean falling() {
            return fallTo != NO_Y || debrisLo != NO_Y;
        }

        /**
         * The layers from {@code fromM} to {@code toM} under the top of the deposit become {@code k}: split where those
         * depths fall inside a layer, so every thickness stays (a roof that fell in is rubble, P18e). Past {@link
         * #MAX_LAYERS} the two deepest merge first, as {@link #push} does.
         */
        void relabel(double fromM, double toM, BlockKind k) {
            if (!(toM > fromM)) return;
            split(fromM);
            split(toM);
            double at = 0;
            for (int i = 0; i < layers; i++) {
                double mid = at + thicknessM[i] / 2;
                if (mid > fromM && mid < toM) kind[i] = (byte) k.ordinal();
                at += thicknessM[i];
            }
        }

        /** Splits the layer {@code depthM} falls inside into the part over it and the part under it. */
        private void split(double depthM) {
            while (true) {
                double at = 0;
                int i = 0;
                for (; i < layers; i++) {
                    if (depthM < at + thicknessM[i]) break;
                    at += thicknessM[i];
                }
                if (i >= layers) return;
                float upper = (float) (depthM - at), lower = thicknessM[i] - upper;
                if (!(upper > SPLIT_M) || !(lower > SPLIT_M)) return;
                if (layers == MAX_LAYERS) {
                    merge(layers - 2, layers - 1);
                    layers--;
                    continue;
                }
                grow(layers + 1);
                int n = layers - i;
                System.arraycopy(thicknessM, i, thicknessM, i + 1, n);
                System.arraycopy(layerSilica, i, layerSilica, i + 1, n);
                System.arraycopy(layerC, i, layerC, i + 1, n);
                System.arraycopy(kind, i, kind, i + 1, n);
                System.arraycopy(source, i, source, i + 1, n);
                System.arraycopy(layerAtS, i, layerAtS, i + 1, n);
                thicknessM[i] = upper;
                thicknessM[i + 1] = lower;
                layers++;
                return;
            }
        }

        /**
         * Takes {@code th} (the column's lengths) off the top of the layers, keeping their order: the top ones go first, and
         * the one it ends in keeps the rest of its thickness. Answers what was taken: at most what is listed.
         */
        float take(float th) {
            float taken = 0;
            while (th > 0 && layers > 0) {
                float t = thicknessM[0];
                if (t > th + SPLIT_M) {
                    thicknessM[0] = t - th;
                    return taken + th;
                }
                taken += t;
                th -= t;
                int n = layers - 1;
                System.arraycopy(thicknessM, 1, thicknessM, 0, n);
                System.arraycopy(layerSilica, 1, layerSilica, 0, n);
                System.arraycopy(layerC, 1, layerC, 0, n);
                System.arraycopy(kind, 1, kind, 0, n);
                System.arraycopy(source, 1, source, 0, n);
                System.arraycopy(layerAtS, 1, layerAtS, 0, n);
                layers = n;
            }
            return taken;
        }

        /** Whether the top listed layer is lava rock. */
        public boolean lavaOnTop() {
            return layers > 0 && source[0] == Source.LAVA.ordinal();
        }

        /**
         * Adds a layer on top: into the top one where it is the same product (source, kind and
         * silica class), else as a new one; past {@link #MAX_LAYERS} the two deepest merge.
         */
        void push(float th, BlockKind k, Source src, float silicaWt, float tempC, double atS) {
            if (!(th > 0)) return;
            if (layers > 0 && source[0] == src.ordinal() && kind[0] == k.ordinal()
                    && me.alex4386.typhon.core.platform.Palette.SilicaClass.of(layerSilica[0]) == me.alex4386.typhon.core.platform.Palette.SilicaClass.of(silicaWt)) {
                float sum = thicknessM[0] + th;
                layerSilica[0] = (layerSilica[0] * thicknessM[0] + silicaWt * th) / sum;
                layerC[0] = (layerC[0] * thicknessM[0] + tempC * th) / sum;
                thicknessM[0] = sum;
                layerAtS[0] = Math.max(layerAtS[0], atS);
                return;
            }
            if (layers == MAX_LAYERS) {
                int a = layers - 2, b = layers - 1;
                merge(a, b);
                layers--;
            }
            grow(layers + 1);
            System.arraycopy(thicknessM, 0, thicknessM, 1, layers);
            System.arraycopy(layerSilica, 0, layerSilica, 1, layers);
            System.arraycopy(layerC, 0, layerC, 1, layers);
            System.arraycopy(kind, 0, kind, 1, layers);
            System.arraycopy(source, 0, source, 1, layers);
            System.arraycopy(layerAtS, 0, layerAtS, 1, layers);
            thicknessM[0] = th;
            kind[0] = (byte) k.ordinal();
            source[0] = (byte) src.ordinal();
            layerSilica[0] = silicaWt;
            layerC[0] = tempC;
            layerAtS[0] = atS;
            layers++;
        }

        /** Layer {@code b} (under {@code a}) merges into {@code a}, which keeps the kind and source of the thicker. */
        private void merge(int a, int b) {
            float sum = thicknessM[a] + thicknessM[b];
            if (!(sum > 0)) sum = Float.MIN_VALUE;
            if (thicknessM[b] > thicknessM[a]) {
                kind[a] = kind[b];
                source[a] = source[b];
            }
            layerSilica[a] = (layerSilica[a] * thicknessM[a] + layerSilica[b] * thicknessM[b]) / sum;
            layerC[a] = (layerC[a] * thicknessM[a] + layerC[b] * thicknessM[b]) / sum;
            layerAtS[a] = Math.max(layerAtS[a], layerAtS[b]);
            thicknessM[a] = thicknessM[a] + thicknessM[b];
        }

        private void grow(int n) {
            if (thicknessM.length >= n) return;
            int size = Math.min(MAX_LAYERS, Math.max(n, thicknessM.length * 2));
            thicknessM = Arrays.copyOf(thicknessM, size);
            layerSilica = Arrays.copyOf(layerSilica, size);
            layerC = Arrays.copyOf(layerC, size);
            kind = Arrays.copyOf(kind, size);
            source = Arrays.copyOf(source, size);
            layerAtS = Arrays.copyOf(layerAtS, size);
        }

        /** The column's lengths change to another block length: each stays the same share of a block. */
        void rescale(double toBlockM) {
            if (!(toBlockM > 0) || toBlockM == blockM) return;
            float f = (float) (toBlockM / blockM);
            residualM *= f;
            slabM *= f;
            underfillM *= f;
            voidM *= f;
            tubeRoofM *= f;
            voidOverM *= f;
            for (int i = 0; i < layers; i++) thicknessM[i] *= f;
            blockM = (float) toBlockM;
        }

        /**
         * The listed layer at {@code depthM} under the top of the deposit (residual included), or the
         * deepest where the depth is below all of them; −1 where there are none.
         */
        int layerAt(double depthM) {
            double at = 0;
            for (int i = 0; i < layers; i++) {
                at += thicknessM[i];
                if (depthM < at) return i;
            }
            return layers - 1;
        }
    }

    public static final class Region {
        final long key;
        /**
         * By {@link #local}. One entry per column and vertical region. Read it here; change it through {@link #put},
         * {@link #remove} and {@link #owe}, which keep {@link #owedColumns}.
         */
        public final Int2ObjectOpenHashMap<Column> columns = new Int2ObjectOpenHashMap<>();
        /**
         * Columns with owed blocks, kept as they change: a save asks every region in memory, and counting them there
         * walked tens of thousands of columns in the save's tick (performance, not physics).
         */
        private int owedColumns;

        Region(long key) {
            this.key = key;
        }

        /** The region's key. */
        public long key() {
            return key;
        }

        /** Puts a column at {@code local}; answers the one it replaced, or null. */
        public Column put(int local, Column g) {
            Column there = columns.put(local, g);
            if (there != null && owing(there)) owedColumns--;
            if (owing(g)) owedColumns++;
            return there;
        }

        /** Takes the column at {@code local} out; answers it, or null. */
        public Column remove(int local) {
            Column g = columns.remove(local);
            if (g != null && owing(g)) owedColumns--;
            return g;
        }

        /** Changes the blocks a column of this region owes by {@code delta}. */
        void owe(Column g, int delta) {
            boolean before = owing(g);
            g.owed += delta;
            changed(g, before);
        }

        /** Blocks a column owes: deposit blocks over its top, or those of a roof that fell in ({@link Column#falling}). */
        static boolean owing(Column g) {
            return g.owed > 0 || g.falling();
        }

        /** A column of the region that {@link #owing} said {@code before} of may have changed whether it owes blocks. */
        void changed(Column g, boolean before) {
            boolean after = owing(g);
            if (before != after) owedColumns += after ? 1 : -1;
        }

        /** Whether a column of the region owes blocks. */
        boolean owesBlocks() {
            return owedColumns > 0;
        }
    }

    /** Entries dropped by {@link #reconcile} because the blocks no longer matched, since this object was made. */
    long dropped;
    /** Deposit thickness (m) those entries listed: booked, and no longer in the ledger. */
    double droppedM;

    DepositGround() {}

    public static int local(int x, int z) {
        return (z & 255) << 8 | (x & 255);
    }

    @Override
    public String id() {
        return "deposit.ground";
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
        return region.columns.isEmpty();
    }

    @Override
    public void write(Region region, DataOutput out) throws IOException {
        out.writeInt(region.columns.size());
        for (Int2ObjectMap.Entry<Column> e : region.columns.int2ObjectEntrySet()) write(region.key, e.getIntKey(), e.getValue(), out);
    }

    /** Writes one column; one {@link #read} would refuse is not written (the region stays dirty and the error is logged). */
    private static void write(long regionKey, int local, Column g, DataOutput out) throws IOException {
        String bad = problem(regionKey, g, g.layers);
        if (bad != null) throw new IOException(bad);
        out.writeShort(local);
        out.writeInt(g.topY);
        out.writeInt(g.baseY);
        out.writeFloat(g.residualM);
        out.writeFloat(g.blockM);
        out.writeFloat(g.frozenC);
        out.writeFloat(g.slabM);
        out.writeDouble(g.frozenAtS);
        out.writeFloat(g.heatedS);
        out.writeFloat(g.silica);
        out.writeDouble(g.lastAtS);
        out.writeByte(g.substrate);
        out.writeBoolean(g.belowWater);
        out.writeInt(g.owed);
        out.writeFloat(g.solubleFKgPerM2);
        out.writeFloat(g.glassKgPerM2);
        out.writeFloat(g.hairKgPerM2);
        out.writeInt(g.voidBaseY);
        out.writeInt(g.voidTopY);
        out.writeFloat(g.voidM);
        out.writeFloat(g.tubeRoofM);
        out.writeFloat(g.voidOverM);
        out.writeInt(g.fallTo);
        out.writeInt(g.debrisLo);
        out.writeInt(g.debrisHi);
        out.writeFloat(g.underfillM);
        out.writeFloat(g.roofAshM);
        out.writeFloat(g.roofLapilliM);
        out.writeFloat(g.roofKgPerM2);
        out.writeFloat(g.roofWaterKgPerM2);
        out.writeFloat(g.roofFKgPerM2);
        out.writeDouble(g.vegStartS);
        for (int f = 0; f < SuccessionConstants.FORMS; f++) {
            out.writeDouble(g.killedAtS[f]);
            out.writeFloat(g.burialM[f]);
        }
        out.writeByte(g.shownStage);
        out.writeByte(g.layers);
        for (int i = 0; i < g.layers; i++) {
            out.writeFloat(g.thicknessM[i]);
            out.writeByte(g.kind[i]);
            out.writeByte(g.source[i]);
            out.writeFloat(g.layerSilica[i]);
            out.writeFloat(g.layerC[i]);
            out.writeDouble(g.layerAtS[i]);
        }
    }

    /**
     * A region of a wide deposit (a steam blast's ejecta, a cone) holds tens of thousands of columns:
     * serialised whole, its snapshot stalled the save's tick by milliseconds. It is taken a column at a
     * time instead, into pages written out by the writer.
     */
    @Override
    public SnapshotPieces snapshotInPieces(Region region) {
        int[] locals = region.columns.keySet().toIntArray();
        java.util.ArrayList<byte[]> pages = new java.util.ArrayList<>();
        return new SnapshotPieces() {
            int at, taken;
            long size;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
                me.alex4386.typhon.core.store.ByteSink out = new me.alex4386.typhon.core.store.ByteSink(1 << 14);
                try {
                    while (at < locals.length) {
                        Column g = region.columns.get(locals[at++]);
                        if (g != null) {
                            write(region.key, locals[at - 1], g, out);
                            taken++;
                        }
                        // a column, its fields and layers: about a microsecond
                        budget.work(1);
                        if (budget.spent()) break;
                    }
                } finally {
                    byte[] page = out.toByteArray();
                    pages.add(page);
                    size += page.length;
                }
                return at >= locals.length;
            }

            @Override
            public Payload payload() {
                int n = taken;
                long bytes = 4 + size;
                return new Payload() {
                    @Override
                    public void write(DataOutput to) throws IOException {
                        to.writeInt(n);
                        for (byte[] page : pages) to.write(page);
                    }

                    @Override
                    public long size() {
                        return bytes;
                    }
                };
            }
        };
    }

    private static final int KINDS = BlockKind.values().length, SOURCES = Source.values().length;

    @Override
    public Region read(long regionKey, DataInput in) throws IOException {
        Pieces<Region> pieces = readInPieces(regionKey, in);
        pieces.step(me.alex4386.typhon.core.job.StepBudget.unlimited());
        return pieces.region();
    }

    /**
     * A column at a time: a region of a wide deposit holds tens of thousands of columns, and its read
     * after a world opens took up to 22 ms of the world's thread whole.
     */
    @Override
    public Pieces<Region> readInPieces(long regionKey, DataInput in) throws IOException {
        Region region = new Region(regionKey);
        int n = in.readInt();
        if (n < 0 || n > 1 << 16) throw new IOException(n + " columns in a region");
        return new Pieces<>() {
            private int i;

            @Override
            public boolean step(me.alex4386.typhon.core.job.StepBudget budget) throws IOException {
                while (i < n) {
                    readColumn(region, in);
                    i++;
                    // a column, its fields and layers: about a microsecond, as its snapshot
                    budget.work(1);
                    if (budget.spent()) break;
                }
                return i == n;
            }

            @Override
            public Region region() {
                return region;
            }
        };
    }

    private static void readColumn(Region region, DataInput in) throws IOException {
        long regionKey = region.key;
        int local = in.readUnsignedShort();
        Column g = new Column();
        g.topY = in.readInt();
        g.baseY = in.readInt();
        g.residualM = in.readFloat();
        g.blockM = in.readFloat();
        g.frozenC = in.readFloat();
        g.slabM = in.readFloat();
        g.frozenAtS = in.readDouble();
        g.heatedS = in.readFloat();
        g.silica = in.readFloat();
        g.lastAtS = in.readDouble();
        g.substrate = in.readByte();
        g.belowWater = in.readBoolean();
        g.owed = in.readInt();
        g.solubleFKgPerM2 = in.readFloat();
        g.glassKgPerM2 = in.readFloat();
        g.hairKgPerM2 = in.readFloat();
        g.voidBaseY = in.readInt();
        g.voidTopY = in.readInt();
        g.voidM = in.readFloat();
        g.tubeRoofM = in.readFloat();
        g.voidOverM = in.readFloat();
        g.fallTo = in.readInt();
        g.debrisLo = in.readInt();
        g.debrisHi = in.readInt();
        g.underfillM = in.readFloat();
        g.roofAshM = in.readFloat();
        g.roofLapilliM = in.readFloat();
        g.roofKgPerM2 = in.readFloat();
        g.roofWaterKgPerM2 = in.readFloat();
        g.roofFKgPerM2 = in.readFloat();
        g.vegStartS = in.readDouble();
        for (int f = 0; f < SuccessionConstants.FORMS; f++) {
            g.killedAtS[f] = in.readDouble();
            g.burialM[f] = in.readFloat();
        }
        g.shownStage = in.readByte();
        int layers = in.readUnsignedByte();
        if (layers > MAX_LAYERS) throw new IOException(layers + " layers in a column");
        g.grow(Math.max(1, layers));
        for (int l = 0; l < layers; l++) {
            g.thicknessM[l] = in.readFloat();
            g.kind[l] = in.readByte();
            g.source[l] = in.readByte();
            g.layerSilica[l] = in.readFloat();
            g.layerC[l] = in.readFloat();
            g.layerAtS[l] = in.readDouble();
        }
        g.layers = layers;
        String bad = problem(regionKey, g, layers);
        if (bad != null) throw new IOException(bad);
        region.put(local, g);
    }

    /**
     * What makes a column one {@link #read} refuses, or null: the writer and the reader ask the same
     * question, so nothing is written that cannot be read back.
     */
    static String problem(long regionKey, Column g, int layers) {
        if (layers < 0 || layers > MAX_LAYERS) return layers + " layers in a column";
        for (int l = 0; l < layers; l++) {
            if (g.kind[l] < 0 || g.kind[l] >= KINDS || g.source[l] < 0 || g.source[l] >= SOURCES || !(g.thicknessM[l] >= 0))
                return "a layer that is not one";
        }
        if (g.topY >> Keys.REGION_SHIFT != Keys.regionY(regionKey)) return "a column outside its region";
        if (g.baseY > g.topY) return "deposits that end below their start";
        if (g.substrate < 0 || g.substrate >= KINDS || g.owed < 0) return "a column that is not one";
        if (g.fallTo != NO_Y && g.fallTo >= g.topY || (g.debrisLo == NO_Y) != (g.debrisHi == NO_Y) || g.debrisLo > g.debrisHi)
            return "a fallen roof that is not one";
        // the blocks a fallen roof still takes away stand over the residual
        int falling = g.fallTo == NO_Y ? 0 : g.topY - g.fallTo;
        if (!(g.residualM >= -g.blockM * (1 + falling)) || !(g.voidOverM >= 0) || !(g.blockM > 0) || !Float.isFinite(g.blockM) || !Float.isFinite(g.frozenC) || !(g.slabM >= 0)
                || !Double.isFinite(g.frozenAtS) || !(g.heatedS >= 0) || !Double.isFinite(g.lastAtS) || !(g.solubleFKgPerM2 >= 0)
                || !(g.glassKgPerM2 >= 0) || !(g.hairKgPerM2 >= 0)
                || !(g.underfillM >= 0) || !(g.voidM >= 0) || !(g.tubeRoofM >= 0) || !(g.roofAshM >= 0) || !(g.roofLapilliM >= 0) || !(g.roofKgPerM2 >= 0)
                || !(g.roofWaterKgPerM2 >= 0) || !(g.roofFKgPerM2 >= 0))
            return "a column that is not a number";
        if (!time(g.vegStartS) || g.shownStage < SuccessionConstants.SHOWN_NONE || g.shownStage >= SuccessionConstants.FORMS)
            return "plants that are not a column's";
        for (int f = 0; f < SuccessionConstants.FORMS; f++)
            if (!time(g.killedAtS[f]) || !(g.burialM[f] >= 0) || !Float.isFinite(g.burialM[f])) return "plants that are not a column's";
        return null;
    }

    /** A time on the world's clock, or −∞ for none on record. */
    private static boolean time(double s) {
        return Double.isFinite(s) || s == Double.NEGATIVE_INFINITY;
    }

    /**
     * A region with owed blocks stays in memory, and is listed as active at a save: its columns are
     * queued again when the world opens ({@link DepositLedger}), and the ledger never reads it from
     * disk while it writes them. Nothing is pruned before a save: every entry's layers are the
     * stratigraphy the mod draws (owner decision 10).
     */
    @Override
    public boolean keep(Region region) {
        return region.owesBlocks();
    }

    /** An entry stays only while its block is still solid ground with nothing solid standing on it. */
    @Override
    public boolean reconcile(Region region, long sectionKey, HostWorld world) {
        if (region.columns.isEmpty()) return false;
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        boolean any = false;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int x = (sx << 4) + dx, z = (sz << 4) + dz, local = local(x, z);
                Column g = region.columns.get(local);
                if (g == null || g.topY >> 4 != sy) continue;
                boolean stands = DepositLedger.solid(world.kind(x, g.topY, z));
                int above = g.topY + 1;
                // what is over it can only be told where that section is loaded as well
                if (stands && world.loaded(sx, above >> 4, sz)) stands = !DepositLedger.solid(world.kind(x, above, z));
                if (stands) continue;
                region.remove(local);
                drop(g);
                any = true;
            }
        }
        return any;
    }

    /** An entry leaves the ledger because the world no longer shows it. */
    void drop(Column g) {
        dropped++;
        droppedM += g.totalM();
    }
}
