package me.alex4386.typhon.core.succession;

import static me.alex4386.typhon.core.succession.SuccessionConstants.ALL;
import static me.alex4386.typhon.core.succession.SuccessionConstants.CRYPTOGAM;
import static me.alex4386.typhon.core.succession.SuccessionConstants.FORMS;
import static me.alex4386.typhon.core.succession.SuccessionConstants.HERB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.SHOWN_NONE;
import static me.alex4386.typhon.core.succession.SuccessionConstants.SHRUB;
import static me.alex4386.typhon.core.succession.SuccessionConstants.TREE;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.store.LayerStore;

/**
 * Vegetation succession in the world (products plan P25c): the {@link Succession} model run over the deposit ledger's
 * columns in loaded chunks, and the stage it reaches written to the blocks.
 *
 * <ul>
 * <li>A chunk that loads is queued; every {@link #SWEEP_STEPS} steps the loaded chunks are queued again. The model is
 * closed form in age, so a chunk that was unloaded for years gets on load the stage one kept loaded has.
 * <li>The distance to survivors comes from a two-pass chamfer transform over the chunk and a margin, read from the
 * ledger's regions in memory. No block is read.
 * <li>A column is written only when its stage passes the one shown ({@link Column#shownStage}), through
 * {@link BlockWriter#ALTER}. Hot ground or acid gas over it ({@code EffectRules.plantsTolerate}) holds it where it is.
 * </ul>
 *
 * <p>Within the engine's share of the tick: a chunk is taken in rows and columns, and resumes on the next step.
 */
public final class SuccessionWorld implements Engine {
    /** What the engine asks of its world. */
    public interface World {
        /** The setting {@code speed.succession}. */
        double speed();

        /** Horizontal block length at a column (m). */
        double metresPerBlock(int x, int z);

        /** Height of block {@code y} above the datum (m); NaN where the world has no scale. */
        double elevationM(int x, int y, int z);

        /** The biome's annual mean air temperature at the datum (°C). */
        double climateC(int x, int z);

        /** Biome downfall 0..1; NaN where it is not known. */
        double downfall(int x, int z);

        /** A cooling of the climate (K): P24's sulfate veil (D31). 0 without one. */
        default double coolingK() {
            return 0;
        }

        /** Whether plants live on the block now: its ground temperature and the gas over it ({@code EffectRules.plantsTolerate}). */
        boolean tolerates(int x, int y, int z);

        /** The world's vertical range, or {@link HostWorld#UNKNOWN}. */
        int minY();

        int maxY();
    }

    /** The engine's share of the world's time slice, among the others' ({@code EngineSet}). An estimate (flag). */
    public static final double SHARE = 0.05;
    /**
     * Steps between two sweeps of the loaded chunks: a minute at 20 ticks a second. Performance, not physics (flag): the
     * stages move over years of physical time.
     */
    public static final int SWEEP_STEPS = 1200;
    /** The widest margin around a chunk the distance to survivors is looked for in (blocks). Performance (flag). */
    public static final int MAX_MARGIN = 24;
    /** Steps an inspected chunk's distances are kept for. */
    static final int INSPECT_STEPS = 20;
    /**
     * The seed of the microsite numbers. The host gives the core no world seed, so every world has the same pattern of
     * microsites (flag).
     */
    public static final long SEED = 0x5ECC_E551_0AL;

    private static final long NO_CHUNK = Long.MIN_VALUE;
    private static final int READY = 0, SCAN = 1, GATHER = 2, FORWARD = 3, BACKWARD = 4, COLUMNS = 5;

    private final DepositLedger ledger;
    private final LayerStore<DepositGround.Region> ground;
    private final BlockWriter writer;
    private final World world;

    /** Chunks loaded, and the chunks waiting to be gone over, in order. */
    private final LongLinkedOpenHashSet loaded = new LongLinkedOpenHashSet(), queue = new LongLinkedOpenHashSet();
    /** Columns with writes on their way. */
    private final LongOpenHashSet inFlight = new LongOpenHashSet();
    /** Section rows seen loaded, for a host without a vertical range. */
    private int minSy = Integer.MAX_VALUE, maxSy = Integer.MIN_VALUE;
    private int ryMin, ryMax;
    private long steps, sweptAt;
    /** {@link #SWEEP_STEPS}; tests sweep sooner. */
    int sweepSteps = SWEEP_STEPS;

    // the chunk being gone over
    private long current = NO_CHUNK;
    private int phase, row, column;
    private final long[] candidates = new long[4];
    private final Grid grid = new Grid(), inspectGrid = new Grid();
    private long inspectedAt = Long.MIN_VALUE;
    private final Succession.Site site = new Succession.Site();

    /** Chunks gone over, columns written, held by heat or gas, writes refused, and sweeps started. */
    public long chunksDone, columnsWritten, held, refused, sweeps;

    public SuccessionWorld(DepositLedger ledger, BlockWriter writer, World world) {
        this.ledger = ledger;
        this.ground = ledger.store();
        this.writer = writer;
        this.world = world;
        site.seed = SEED;
    }

    // ---- what the host reports ----

    /** A chunk loaded: its columns are gone over first. */
    public void chunkLoaded(int cx, int cz) {
        long key = Keys.column(cx, cz);
        loaded.add(key);
        if (key != current) queue.add(key);
    }

    /** One section loaded (hosts with cubic chunks): its chunk, as {@link #chunkLoaded}. */
    public void sectionLoaded(int sx, int sy, int sz) {
        minSy = Math.min(minSy, sy);
        maxSy = Math.max(maxSy, sy);
        chunkLoaded(sx, sz);
    }

    public void chunkUnloaded(int cx, int cz) {
        long key = Keys.column(cx, cz);
        loaded.remove(key);
        queue.remove(key);
        if (current == key) current = NO_CHUNK;
    }

    /** The receipt of an {@link BlockWriter#ALTER} write: a stage written is the column's shown stage. */
    public void receipt(int x, int y, int z, int op, byte mode, boolean done) {
        if (mode != BlockWriter.MODE_ALTER) return;
        int form = form(Alteration.of(op));
        if (form < 0 || !inFlight.remove(Keys.column(x, z))) return;
        if (!done) {
            refused++;
            return;
        }
        long key = Keys.regionOf(x, y, z);
        DepositGround.Region region = ground.ifLoaded(key);
        Column g = region == null ? null : region.columns.get(DepositGround.local(x, z));
        if (g == null || g.topY != y) return;
        g.shownStage = Succession.advance(g.shownStage, (byte) form);
        ledger.markDirty(key);
        columnsWritten++;
    }

    /** The life form a succession op shows; −1 for the others (and {@link Alteration#SOIL}, which shows none). */
    static int form(Alteration op) {
        return switch (op) {
            case MOSS -> CRYPTOGAM;
            case HERB -> HERB;
            case SHRUB -> SHRUB;
            case TREE -> TREE;
            default -> -1;
        };
    }

    /** The op that shows a life form. */
    static Alteration op(int form) {
        return switch (form) {
            case CRYPTOGAM -> Alteration.MOSS;
            case HERB -> Alteration.HERB;
            case SHRUB -> Alteration.SHRUB;
            default -> Alteration.TREE;
        };
    }

    // ---- the engine ----

    @Override
    public String id() {
        return "succession";
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        steps++;
        ranges();
        if (current == NO_CHUNK && queue.isEmpty() && steps - sweptAt >= sweepSteps && !loaded.isEmpty()) {
            queue.addAll(loaded);
            sweptAt = steps;
            sweeps++;
        }
        // a chunk whose regions are being read goes to the back; each is tried at most once a step
        int tries = queue.size() + 1;
        while (!budget.spent()) {
            if (current == NO_CHUNK) {
                if (queue.isEmpty() || tries-- <= 0) return;
                current = queue.removeFirstLong();
                phase = READY;
            }
            if (!advance(clockS, budget)) return;
        }
    }

    /** The vertical regions a column's entries may be in. */
    private void ranges() {
        int min = world.minY(), max = world.maxY();
        if (min != HostWorld.UNKNOWN && max != HostWorld.UNKNOWN && max > min) {
            ryMin = min >> Keys.REGION_SHIFT;
            ryMax = (max - 1) >> Keys.REGION_SHIFT;
        } else if (minSy <= maxSy) {
            ryMin = minSy >> Keys.REGION_SECTION_SHIFT;
            ryMax = maxSy >> Keys.REGION_SECTION_SHIFT;
        } else {
            ryMin = ryMax = 0;
        }
    }

    /** Goes on with the current chunk; false when the step must end here (budget or writes), the chunk kept. */
    private boolean advance(double clockS, StepBudget budget) {
        int cx = Keys.columnX(current), cz = Keys.columnZ(current);
        switch (phase) {
            case READY -> {
                // a chunk the ledger holds nothing of costs nothing (most of a world)
                if (!holds(cx, cz)) {
                    done();
                    return true;
                }
                // the chunk's own regions, then its columns: only a chunk with one to go over looks around it
                grid.begin(cx, cz, 1);
                grid.margin = 0;
                grid.side = 16;
                grid.x0 = cx << 4;
                grid.z0 = cz << 4;
                budget.work(4);
                if (!regionsReady(grid)) {
                    queue.add(current);
                    current = NO_CHUNK;
                    return true;
                }
                budget.work(32);
                if (!scan(cx, cz)) {
                    done();
                    return true;
                }
                phase = SCAN;
            }
            case SCAN -> {
                grid.begin(cx, cz, metresPerBlock(cx, cz));
                budget.work(4);
                if (!regionsReady(grid)) {
                    queue.add(current);
                    current = NO_CHUNK;
                    return true;
                }
                phase = GATHER;
                row = 0;
            }
            case GATHER -> {
                while (row < grid.side) {
                    if (budget.spent()) return false;
                    gatherRow(grid, row++);
                    budget.work(grid.side);
                }
                phase = FORWARD;
                row = 0;
            }
            case FORWARD -> {
                while (row < grid.side) {
                    if (budget.spent()) return false;
                    grid.forwardRow(row++);
                    budget.work(grid.side / 4 + 1);
                }
                phase = BACKWARD;
                row = grid.side - 1;
            }
            case BACKWARD -> {
                while (row >= 0) {
                    if (budget.spent()) return false;
                    grid.backwardRow(row--);
                    budget.work(grid.side / 4 + 1);
                }
                phase = COLUMNS;
                column = 0;
            }
            case COLUMNS -> {
                while (column < 256) {
                    if ((candidates[column >> 6] & 1L << column) == 0) {
                        column++;
                        continue;
                    }
                    if (budget.spent()) return false;
                    int x = (cx << 4) + (column & 15), z = (cz << 4) + (column >> 4);
                    if (!column(x, z, clockS, budget)) return false;
                    column++;
                }
                done();
            }
            default -> done();
        }
        return true;
    }

    private void done() {
        current = NO_CHUNK;
        chunksDone++;
    }

    private double metresPerBlock(int cx, int cz) {
        double m = world.metresPerBlock((cx << 4) + 8, (cz << 4) + 8);
        return m > 0 ? m : 1;
    }

    /**
     * Whether every region of the grid's area is in memory or surely empty. One on disk is asked for
     * ({@link DepositLedger#ready}) and taken up here once it is read.
     */
    private boolean regionsReady(Grid g) {
        int rx0 = g.x0 >> Keys.REGION_SHIFT, rx1 = (g.x0 + g.side - 1) >> Keys.REGION_SHIFT;
        int rz0 = g.z0 >> Keys.REGION_SHIFT, rz1 = (g.z0 + g.side - 1) >> Keys.REGION_SHIFT;
        boolean all = true;
        for (int ry = ryMin; ry <= ryMax; ry++) {
            for (int rz = rz0; rz <= rz1; rz++) {
                for (int rx = rx0; rx <= rx1; rx++) {
                    long key = Keys.region(rx, ry, rz);
                    if (ground.ifLoaded(key) != null || ground.inMemoryOrEmpty(key)) continue;
                    if (ledger.ready(rx << Keys.REGION_SHIFT, ry << Keys.REGION_SHIFT, rz << Keys.REGION_SHIFT)) ground.region(key);
                    else all = false;
                }
            }
        }
        return all;
    }

    /**
     * Whether the ledger may hold an entry of the chunk: a region of it is in memory with entries, or on disk. Reads
     * nothing.
     */
    private boolean holds(int cx, int cz) {
        int rx = cx >> Keys.REGION_SECTION_SHIFT, rz = cz >> Keys.REGION_SECTION_SHIFT;
        for (int ry = ryMin; ry <= ryMax; ry++) {
            long key = Keys.region(rx, ry, rz);
            DepositGround.Region r = ground.ifLoaded(key);
            if (r != null ? !r.columns.isEmpty() : !ground.inMemoryOrEmpty(key)) return true;
        }
        return false;
    }

    /** The entry of a column's surface: the highest of its entries in memory, or null. Reads nothing. */
    Column top(int x, int z) {
        int local = DepositGround.local(x, z), rx = x >> Keys.REGION_SHIFT, rz = z >> Keys.REGION_SHIFT;
        Column best = null;
        for (int ry = ryMin; ry <= ryMax; ry++) {
            DepositGround.Region r = ground.ifLoaded(Keys.region(rx, ry, rz));
            if (r == null || r.columns.isEmpty()) continue;
            Column g = r.columns.get(local);
            if (g != null && (best == null || g.topY > best.topY)) best = g;
        }
        return best;
    }

    /** The highest life form killed on a column and not shown again yet, or −1. */
    private static int wanting(Column g) {
        int killed = ~g.survivors() & ALL;
        if (killed == 0) return -1;
        int highest = 31 - Integer.numberOfLeadingZeros(killed);
        return highest > g.shownStage ? highest : -1;
    }

    /** Marks the chunk's columns that may move on; whether there is one. */
    private boolean scan(int cx, int cz) {
        java.util.Arrays.fill(candidates, 0);
        boolean any = false;
        for (int i = 0; i < 256; i++) {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
            Column g = top(x, z);
            if (g == null || !open(g) || wanting(g) < 0 || inFlight.contains(Keys.column(x, z))) continue;
            candidates[i >> 6] |= 1L << i;
            any = true;
        }
        return any;
    }

    /** Whether a column's top is ground plants can be written on: not under water, its blocks all written. */
    private static boolean open(Column g) {
        return !g.belowWater && g.owed <= 0;
    }

    /** Fills one row of a grid: where each life form still stands (distance 0) and where it does not. */
    private void gatherRow(Grid g, int j) {
        int z = g.z0 + j, base = j * g.side;
        for (int i = 0; i < g.side; i++) {
            Column c = top(g.x0 + i, z);
            // ground the ledger never touched is taken as standing vegetation (flag: water and bare rock included)
            int alive = c == null ? ALL : c.survivors();
            for (int f = HERB; f < FORMS; f++) g.dist[f][base + i] = (alive & SuccessionConstants.bit(f)) != 0 ? 0 : Float.POSITIVE_INFINITY;
        }
    }

    /**
     * One column: its stage now, and the writes that show it where it passed the one shown.
     *
     * @return false when the writes of this tick are used up: the column is tried again on the next step
     */
    private boolean column(int x, int z, double nowS, StepBudget budget) {
        Column g = top(x, z);
        long col = Keys.column(x, z);
        if (g == null || !open(g) || wanting(g) < 0 || inFlight.contains(col)) return true;
        byte shown = g.shownStage;
        double speed = world.speed();
        fill(g, x, z, grid);
        // the clocks at the deaths: an upper bound of the stage, as the ground's heat only starts them later
        for (int f = 0; f < FORMS; f++) site.startS[f] = g.killedAtS[f];
        budget.work(2);
        if (Succession.stage(site, nowS, speed) <= shown) return true;
        Succession.fromColumn(g, ledger.diffusivity(), ledger.ambientC(x, z), site);
        budget.work(8);
        byte target = Succession.advance(shown, Succession.stage(site, nowS, speed));
        if (target <= shown) return true;
        if (!world.tolerates(x, g.topY, z)) {
            held++;
            return true;
        }
        // the soil comes with the first vascular plants: herbs and shrubs need it (P25 plan correction 5)
        int n = target >= HERB && shown < HERB ? 2 : 1;
        if (writer == null) {
            g.shownStage = target;
            ledger.markDirty(Keys.regionOf(x, g.topY, z));
            columnsWritten++;
            return true;
        }
        if (writer.allowance(BlockWriter.ALTER) < n) {
            writer.unmet(BlockWriter.ALTER, n);
            return false;
        }
        if (n == 2) writer.alter(BlockWriter.ALTER, x, g.topY, z, Alteration.SOIL.ordinal());
        writer.alter(BlockWriter.ALTER, x, g.topY, z, op(target).ordinal());
        inFlight.add(col);
        return true;
    }

    /** The model's site of a column, but the clocks: climate, substrate and distances from {@code g}. */
    private void fill(Column c, int x, int z, Grid g) {
        site.x = x;
        site.z = z;
        site.substrate = Succession.Substrate.of(c);
        site.downfall = world.downfall(x, z);
        double elevation = world.elevationM(x, c.topY + 1, z);
        site.climate(world.climateC(x, z), elevation == elevation ? elevation : 0, world.coolingK());
        site.sourceM[CRYPTOGAM] = Double.POSITIVE_INFINITY;
        for (int f = HERB; f < FORMS; f++) site.sourceM[f] = g.distanceM(f, x, z);
    }

    @Override
    public void blockChanged(int x, int y, int z) {}

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {}

    @Override
    public void sectionUnloaded(long sectionKey) {}

    @Override
    public void beforeSave() {}

    @Override
    public EngineStats stats() {
        return new EngineStats(0, 0, queue.size() + (current == NO_CHUNK ? 0 : 1), loaded.size(), 0, 0, columnsWritten, inFlight.size());
    }

    /** The plants overlay's value at a column: its stage shown + 1 (0 bare, 4 trees), NaN where nothing was killed. Reads nothing. */
    public double shownValue(int x, int z) {
        ranges();
        Column g = top(x, z);
        return g == null || g.survivors() == ALL ? Double.NaN : g.shownStage + 1;
    }

    /** Chunks waiting to be gone over, the one under way included. */
    public int queued() {
        return queue.size() + (current == NO_CHUNK ? 0 : 1);
    }

    /** Columns with writes on their way. */
    public int inFlight() {
        return inFlight.size();
    }

    // ---- inspect ----

    /** What holds a column's plants where they are. */
    public enum Hold {
        /** Nothing: they grow, or show all they can. */
        NONE,
        /** Nothing was killed here: the plants are the world's. */
        NOTHING_KILLED,
        /** The column lies under water. */
        UNDER_WATER,
        /** Blocks of its deposit are still to be written. */
        OWED,
        /** Its chunk is not loaded. */
        NOT_LOADED,
        /** The ledger's regions around it are being read. */
        READING,
        /** A write is on its way. */
        WRITING,
        /** The deposit is still warmer than the next life form settles on. */
        WARM_DEPOSIT,
        /** No seedlings yet: the years after the ground opened before the first vascular plants. */
        SEEDLING_LAG,
        /** Hot ground or acid gas over it now. */
        HOT_OR_SOUR,
        /** The growing season is too short or too cold for the next life form (the tree line). */
        CLIMATE
    }

    /** What the inspect tool shows of a column's plants. Reused: fill it with {@link #inspect}. */
    public static final class Report {
        /** Whether the column has plants on record (an entry that killed some). */
        public boolean known;
        /** The stage shown and the one the model gives now ({@link SuccessionConstants#SHOWN_NONE} for bare ground). */
        public byte shown = SHOWN_NONE, computed = SHOWN_NONE;
        /** Cover of each life form (0..1); 1 for a form still standing. */
        public final double[] cover = new double[FORMS];
        /** Effective years since the first clock started (speed.succession included); NaN without one. */
        public double ageYears = Double.NaN;
        /** Distance to the nearest surviving vascular plants (m); +∞ for none within the margin. */
        public double sourceM = Double.NaN;
        /** How far the growing season is above what trees need (K); below 0 no tree stands. */
        public double treelineK = Double.NaN;
        public Hold hold = Hold.NONE;
    }

    /**
     * The plants of the column at {@code x, z}, into {@code out}: what the engine would compute for it now, with the
     * distances of its chunk (kept for {@link #INSPECT_STEPS} steps). Reads nothing from the world.
     */
    public Report inspect(int x, int z, double nowS, Report out) {
        out.known = false;
        out.shown = out.computed = SHOWN_NONE;
        java.util.Arrays.fill(out.cover, Double.NaN);
        out.ageYears = out.sourceM = out.treelineK = Double.NaN;
        out.hold = Hold.NOTHING_KILLED;
        ranges();
        Column g = top(x, z);
        if (g == null || g.survivors() == ALL) return out;
        out.known = true;
        out.shown = g.shownStage;
        int cx = x >> 4, cz = z >> 4;
        long chunk = Keys.column(cx, cz);
        if (inspectGrid.chunk != chunk || steps - inspectedAt >= INSPECT_STEPS) {
            inspectGrid.begin(cx, cz, metresPerBlock(cx, cz));
            if (!regionsReady(inspectGrid)) {
                out.hold = Hold.READING;
                return out;
            }
            for (int j = 0; j < inspectGrid.side; j++) gatherRow(inspectGrid, j);
            for (int j = 0; j < inspectGrid.side; j++) inspectGrid.forwardRow(j);
            for (int j = inspectGrid.side - 1; j >= 0; j--) inspectGrid.backwardRow(j);
            inspectGrid.chunk = chunk;
            inspectedAt = steps;
        }
        double speed = world.speed();
        fill(g, x, z, inspectGrid);
        Succession.fromColumn(g, ledger.diffusivity(), ledger.ambientC(x, z), site);
        out.computed = Succession.stage(site, nowS, speed);
        double first = Double.POSITIVE_INFINITY, nearest = Double.POSITIVE_INFINITY;
        for (int f = 0; f < FORMS; f++) {
            out.cover[f] = Succession.cover(f, site, nowS, speed);
            if (site.startS[f] != Double.NEGATIVE_INFINITY) first = Math.min(first, site.startS[f]);
            if (f >= HERB) nearest = Math.min(nearest, site.sourceM[f]);
        }
        out.ageYears = first < Double.POSITIVE_INFINITY ? speed * (nowS - first) / SuccessionConstants.YEAR_S : Double.POSITIVE_INFINITY;
        out.sourceM = nearest;
        out.treelineK = Succession.treelineMarginK(site);
        out.hold = hold(g, x, z, nowS, speed, out);
        return out;
    }

    /** Why a column shows no more than it does. */
    private Hold hold(Column g, int x, int z, double nowS, double speed, Report r) {
        if (g.belowWater) return Hold.UNDER_WATER;
        if (g.owed > 0) return Hold.OWED;
        if (!loaded.contains(Keys.column(x >> 4, z >> 4))) return Hold.NOT_LOADED;
        if (inFlight.contains(Keys.column(x, z))) return Hold.WRITING;
        if (r.computed > r.shown && !world.tolerates(x, g.topY, z)) return Hold.HOT_OR_SOUR;
        if (wanting(g) < 0) return Hold.NONE;
        // the lowest killed form above the one shown, the next that could come
        int want = -1;
        for (int f = Math.max(0, g.shownStage + 1); f < FORMS && want < 0; f++) if (site.startS[f] != Double.NEGATIVE_INFINITY) want = f;
        if (want < 0) return Hold.NONE;
        if (site.startS[want] > nowS) return Hold.WARM_DEPOSIT;
        if (speed * (nowS - site.startS[want]) / SuccessionConstants.YEAR_S <= SuccessionConstants.lagYears(want)) return Hold.SEEDLING_LAG;
        if (Succession.climateFactor(want, site) <= 0 || want == TREE && r.treelineK < 0) return Hold.CLIMATE;
        return Hold.NONE;
    }

    /** The name of a stage. */
    public static String stageName(int stage) {
        return switch (stage) {
            case CRYPTOGAM -> "moss";
            case HERB -> "herbs";
            case SHRUB -> "shrubs";
            case TREE -> "trees";
            default -> "bare";
        };
    }

    // ---- the distance to survivors ----

    /**
     * Distances (m) to the nearest column where each vascular life form still stands, over a chunk and a margin around
     * it: a two-pass chamfer transform with steps of one block and √2 blocks (Borgefors 1986), within 8 % of the straight
     * distance (flag). Beyond the margin there is none: the seed rain is the far plateau (flag). Arrays reused.
     */
    static final class Grid {
        static final int MAX_SIDE = 16 + 2 * MAX_MARGIN;
        int side, margin, x0, z0;
        double stepM;
        long chunk = NO_CHUNK;
        final float[][] dist = new float[FORMS][];

        Grid() {
            for (int f = HERB; f < FORMS; f++) dist[f] = new float[MAX_SIDE * MAX_SIDE];
        }

        /**
         * The margin at a block length: three e-foldings of the trees' seed rain ({@link SuccessionConstants#TREE_REACH_M}),
         * at most {@link #MAX_MARGIN} blocks.
         */
        static int margin(double metresPerBlock) {
            return (int) Math.clamp(Math.ceil(3 * SuccessionConstants.TREE_REACH_M / metresPerBlock), 2, MAX_MARGIN);
        }

        void begin(int cx, int cz, double metresPerBlock) {
            stepM = metresPerBlock;
            margin = margin(metresPerBlock);
            side = 16 + 2 * margin;
            x0 = (cx << 4) - margin;
            z0 = (cz << 4) - margin;
            chunk = NO_CHUNK;
        }

        void forwardRow(int j) {
            float a = (float) stepM, b = (float) (stepM * Math.sqrt(2));
            for (int f = HERB; f < FORMS; f++) {
                float[] d = dist[f];
                int base = j * side, up = base - side;
                for (int i = 0; i < side; i++) {
                    float v = d[base + i];
                    if (v == 0) continue;
                    if (i > 0) v = Math.min(v, d[base + i - 1] + a);
                    if (j > 0) {
                        v = Math.min(v, d[up + i] + a);
                        if (i > 0) v = Math.min(v, d[up + i - 1] + b);
                        if (i < side - 1) v = Math.min(v, d[up + i + 1] + b);
                    }
                    d[base + i] = v;
                }
            }
        }

        void backwardRow(int j) {
            float a = (float) stepM, b = (float) (stepM * Math.sqrt(2));
            for (int f = HERB; f < FORMS; f++) {
                float[] d = dist[f];
                int base = j * side, down = base + side;
                for (int i = side - 1; i >= 0; i--) {
                    float v = d[base + i];
                    if (v == 0) continue;
                    if (i < side - 1) v = Math.min(v, d[base + i + 1] + a);
                    if (j < side - 1) {
                        v = Math.min(v, d[down + i] + a);
                        if (i < side - 1) v = Math.min(v, d[down + i + 1] + b);
                        if (i > 0) v = Math.min(v, d[down + i - 1] + b);
                    }
                    d[base + i] = v;
                }
            }
        }

        /** The distance at a column of the chunk (m); +∞ beyond the margin. */
        double distanceM(int form, int x, int z) {
            int i = x - x0, j = z - z0;
            if (i < 0 || j < 0 || i >= side || j >= side) return Double.POSITIVE_INFINITY;
            float d = dist[form][j * side + i];
            return d <= margin * stepM * (1 + 1e-6) ? d : Double.POSITIVE_INFINITY;
        }
    }
}
