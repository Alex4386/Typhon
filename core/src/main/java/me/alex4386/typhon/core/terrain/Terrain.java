package me.alex4386.typhon.core.terrain;

import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntBinaryOperator;

import static me.alex4386.typhon.core.terrain.TerrainMath.DX;
import static me.alex4386.typhon.core.terrain.TerrainMath.DZ;
import static me.alex4386.typhon.core.terrain.TerrainTile.CELLS;
import static me.alex4386.typhon.core.terrain.TerrainTile.ESTIMATE;
import static me.alex4386.typhon.core.terrain.TerrainTile.EXACT;
import static me.alex4386.typhon.core.terrain.TerrainTile.GENERATOR;
import static me.alex4386.typhon.core.terrain.TerrainTile.OBSERVED;
import static me.alex4386.typhon.core.terrain.TerrainTile.OUTLET;
import static me.alex4386.typhon.core.terrain.TerrainTile.SHIFT;

/**
 * The world's one terrain model: the height of the ground at every column, and what flowing products
 * read from it (products plan, G5). Slope and aspect (Horn 1981), D8 (O'Callaghan &amp; Mark 1984)
 * and D-infinity (Tarboton 1997) flow directions, contributing area, and depressions filled to their
 * spill level with the watershed each column drains to (priority-flood, Barnes, Lehman &amp; Mulla
 * 2014).
 *
 * <h2>Height</h2>
 * Per block column, best first: the floor the world reads hold ({@link TerrainTile#EXACT}); the
 * surface model's observed 4-block cells, interpolated between their centres; the world generator's
 * height where nobody observed the ground ({@code HostWorld.generatorHeight}); the surface model's
 * estimate. A height once exact stays until the column is seen again.
 *
 * <h2>Tiles</h2>
 * The derived fields are held in tiles of 64 × 64 columns, only where a user asked for them
 * ({@link #require}): never a scan of the world. The edge of the held tiles is where water leaves the
 * model. Tiles are immutable once published; an update works on copies and swaps them in when it is
 * done, so {@link #snapshot} is a consistent view at no copy cost.
 *
 * <h2>Updates</h2>
 * A change of height (a floor read or written, a deposit, a surface observation, a tile added) starts
 * a round, budgeted and resumable over ticks. It works from the changed columns only:
 * <ol>
 * <li>the columns that drained through a changed one (its D8 upstream) lose their filled height, and
 *     a priority-flood from what is around them fills them again; lower spill levels are pushed on to
 *     the columns around them. So depressions are refilled only inside the basin a change touches;</li>
 * <li>the flats of the filled ground that touch a change are measured again (steps to their way out);</li>
 * <li>directions are worked out again where the filled ground or a flat changed;</li>
 * <li>the contributing area is recomputed down the old and the new paths of every column whose
 *     receiver changed, and the watershed labels up from them.</li>
 * </ol>
 * Every derived value is a function of the heights alone (minimax fill, breadth-first flat distance,
 * fixed tie order), so an incremental update gives exactly what a full recompute gives.
 *
 * <p>Used under the world lock. Never touches the world: heights come from functions the runtime sets
 * ({@link #sources}).
 */
public final class Terrain extends TerrainView implements Engine, SurfaceModel.Listener {
    /** The engine's share of the world's slice: an estimate (products plan, G5), to tune against the tick guard. */
    public static final double SHARE = 0.1;
    /**
     * Work units one generator height is counted as: an estimate (a column of the noise router takes
     * tens of microseconds; a unit is meant to be one).
     */
    static final int GENERATOR_UNITS = 20;
    private static final short GEN_NOT_ASKED = Short.MIN_VALUE, GEN_UNKNOWN = Short.MIN_VALUE + 1;
    private static final int GEN_SHIFT = 8;

    private final SurfaceModel surface;
    private IntBinaryOperator cachedFloor = (x, z) -> HostWorld.UNKNOWN;
    private IntBinaryOperator generator = (x, z) -> HostWorld.UNKNOWN;
    private IntBinaryOperator datum = (x, z) -> 0;

    /**
     * Generator heights by surface-model cell, per 256-block region: they come from the seed and never change. This map and
     * the sets of tiles are unboxed: a boxed key was made on every look-up, and column keys fell into a few buckets of a
     * {@code HashMap}, whose tree bins asked the key's class for its interfaces (performance, not physics).
     */
    private final Long2ObjectOpenHashMap<short[]> generated = new Long2ObjectOpenHashMap<>();
    /** Tiles asked for and not built yet, in the order asked. */
    private final LongLinkedOpenHashSet wanted = new LongLinkedOpenHashSet();
    /** Tiles being built or built and waiting for a round. */
    private final LongOpenHashSet coming = new LongOpenHashSet();
    private TerrainTile building;
    private int buildNext;
    private final ArrayList<TerrainTile> built = new ArrayList<>();
    /** Heights changed since the last round began: column key → packed height and source. */
    private Long2LongLinkedOpenHashMap pending = changeMap();
    /**
     * The same for columns of tiles still being built, by tile key: taken by the round that adds their tile. Kept by tile
     * so that a round takes its tiles' changes without walking those of every tile still coming (performance, not physics).
     */
    private final Long2ObjectOpenHashMap<Long2LongLinkedOpenHashMap> early = new Long2ObjectOpenHashMap<>();

    /** A map of changed heights: unboxed, so that a change allocates nothing (performance, not physics). {@link #NO_CHANGE} for none. */
    private static Long2LongLinkedOpenHashMap changeMap() {
        Long2LongLinkedOpenHashMap m = new Long2LongLinkedOpenHashMap();
        m.defaultReturnValue(NO_CHANGE);
        return m;
    }

    /** No packed height is this: a float's bits shifted by 8 stay within 40 bits. */
    private static final long NO_CHANGE = Long.MIN_VALUE;

    private Round round;
    /**
     * The sets of finished rounds, cleared, for the next round: a round's sets grew from a few slots to hundreds of
     * thousands of columns again in every round (performance, not physics).
     */
    private final ArrayList<LongSet> spareSets = new ArrayList<>();
    private int units;
    private byte lastSource;

    /** Statistics: rounds finished, columns a round worked on, generator heights asked. */
    public long rounds, cellsWorked, generatorCalls;

    /** @param surface the surface model of the world: observed heights, and the estimate */
    public Terrain(SurfaceModel surface) {
        super(new Long2ObjectOpenHashMap<>());
        this.surface = surface;
    }

    /**
     * Where heights come from besides the surface model.
     *
     * @param cachedFloor the floor of a column as the world reads hold it, without asking the host; {@link HostWorld#UNKNOWN} where not held
     * @param generator the world generator's floor at a column ({@code HostWorld.generatorHeight}), or {@link HostWorld#UNKNOWN}
     * @param datum the Y the surface model falls back to at a column where it knows nothing
     */
    public void sources(IntBinaryOperator cachedFloor, IntBinaryOperator generator, IntBinaryOperator datum) {
        this.cachedFloor = cachedFloor;
        this.generator = generator;
        this.datum = datum;
    }

    // ---- what users ask ----

    /** Asks for the derived fields over a rectangle of columns (inclusive); tiles not held are built in the coming ticks. */
    public void require(int x0, int z0, int x1, int z1) {
        for (int tz = Math.min(z0, z1) >> SHIFT; tz <= Math.max(z0, z1) >> SHIFT; tz++) {
            for (int tx = Math.min(x0, x1) >> SHIFT; tx <= Math.max(x0, x1) >> SHIFT; tx++) {
                long k = TerrainTile.key(tx, tz);
                if (tiles.containsKey(k) || coming.contains(k) || round != null && round.working.containsKey(k)) continue;
                wanted.add(k);
            }
        }
    }

    /** Whether nothing is waiting: no tile to build, no change to work in, no round going. */
    public boolean settled() {
        return wanted.isEmpty() && building == null && built.isEmpty() && pending.isEmpty() && early.isEmpty() && round == null;
    }

    /** A consistent view of the tiles as they are now, for a solver on another thread. */
    public TerrainView snapshot() {
        return new TerrainView(new Long2ObjectOpenHashMap<>(tiles));
    }

    /**
     * Top of the ground at a column (blocks): the tile's height where one holds it, else worked out now
     * from the sources (asking no generator height that is not known yet).
     */
    public double surfaceY(int x, int z) {
        TerrainTile t = tile(x, z);
        if (t != null) return t.y[TerrainTile.index(x, z)];
        return sample(x, z, false);
    }

    /** {@link #surfaceY}, or NaN where it is only the surface model's estimate. */
    public double knownY(int x, int z) {
        TerrainTile t = tile(x, z);
        if (t != null) {
            int i = TerrainTile.index(x, z);
            return t.source[i] < ESTIMATE ? t.y[i] : Double.NaN;
        }
        float y = sample(x, z, false);
        return lastSource < ESTIMATE ? y : Double.NaN;
    }

    /**
     * The gradient of the ground at a column by Horn's (1981) differences over neighbours {@code run}
     * blocks away: ∂y/∂x and ∂y/∂z (rise per run) into {@code out}. A neighbour only estimated counts as
     * the centre. False (and nothing written) where the centre itself is only estimated.
     */
    public boolean gradient(int x, int z, int run, double[] out) {
        double c = knownY(x, z);
        if (!(c == c)) return false;
        double[] w = new double[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                double v = dx == 0 && dz == 0 ? c : knownY(x + dx * run, z + dz * run);
                w[(dz + 1) * 3 + dx + 1] = v == v ? v : c;
            }
        }
        TerrainMath.horn(w, run, out);
        return true;
    }

    /** Sine of the slope at a column over neighbours {@code run} blocks away (Horn 1981), NaN where the ground is only estimated. */
    public double sinSlope(int x, int z, int run) {
        double[] g = new double[2];
        if (!gradient(x, z, run, g)) return Double.NaN;
        double s = TerrainMath.slope(g[0], g[1]);
        return s / Math.sqrt(1 + s * s);
    }

    /**
     * Sine of the steepest descent from a column to its eight neighbours {@code run} blocks away (the
     * D8 rule at a spacing): where something poured out at the column would go first. 0 where nothing
     * around is lower, NaN where the column is only estimated; neighbours only estimated are passed over.
     */
    public double sinDescent(int x, int z, int run) {
        double here = knownY(x, z);
        if (!(here == here)) return Double.NaN;
        double best = 0;
        for (int d = 0; d < 8; d++) {
            double there = knownY(x + TerrainMath.DX[d] * run, z + TerrainMath.DZ[d] * run);
            double drop = here - there;
            if (!(drop > 0)) continue;
            best = Math.max(best, drop / Math.hypot(TerrainMath.LENGTH[d] * run, drop));
        }
        return best;
    }

    // ---- heights ----

    /** Height of a column from the sources; sets {@link #lastSource}. */
    private float sample(int x, int z, boolean ask) {
        int f = cachedFloor.applyAsInt(x, z);
        if (f != HostWorld.UNKNOWN) {
            lastSource = EXACT;
            return f + 1;
        }
        // bilinear between the centres of the surface model's cells, which sit at 4k + 2
        int half = SurfaceModel.CELL >> 1, bx = x - half, bz = z - half;
        int cx = bx >> SurfaceModel.SHIFT, cz = bz >> SurfaceModel.SHIFT;
        int rx = bx & SurfaceModel.CELL - 1, rz = bz & SurfaceModel.CELL - 1;
        byte worst = OBSERVED;
        double sum = 0;
        for (int j = 0; j < 2; j++) {
            int wz = j == 0 ? SurfaceModel.CELL - rz : rz;
            if (wz == 0) continue;
            for (int i = 0; i < 2; i++) {
                int wx = i == 0 ? SurfaceModel.CELL - rx : rx;
                if (wx == 0) continue;
                sum += (double) wx * wz * centre(cx + i, cz + j, ask);
                worst = (byte) Math.max(worst, lastSource);
            }
        }
        lastSource = worst;
        return (float) (sum / (SurfaceModel.CELL * SurfaceModel.CELL));
    }

    /** Height at the centre of a surface-model cell; sets {@link #lastSource}. */
    private int centre(int cx, int cz, boolean ask) {
        int x = (cx << SurfaceModel.SHIFT) + (SurfaceModel.CELL >> 1), z = (cz << SurfaceModel.SHIFT) + (SurfaceModel.CELL >> 1);
        if (surface.observed(x, z)) {
            lastSource = OBSERVED;
            return surface.topY(x, z, 0) + 1;
        }
        int g = generated(x, z, ask);
        if (g != HostWorld.UNKNOWN) {
            lastSource = GENERATOR;
            return g + 1;
        }
        lastSource = ESTIMATE;
        return surface.topY(x, z, datum.applyAsInt(x, z)) + 1;
    }

    /** The generator's floor at a column, asked once per surface-model cell and kept; {@link HostWorld#UNKNOWN} if not known. */
    private int generated(int x, int z, boolean ask) {
        long rk = Keys.column(x >> GEN_SHIFT, z >> GEN_SHIFT);
        short[] cells = generated.get(rk);
        int i = (z >> SurfaceModel.SHIFT & 63) << 6 | (x >> SurfaceModel.SHIFT & 63);
        short g = cells == null ? GEN_NOT_ASKED : cells[i];
        if (g == GEN_NOT_ASKED) {
            if (!ask) return HostWorld.UNKNOWN;
            if (cells == null) {
                generated.put(rk, cells = new short[64 * 64]);
                Arrays.fill(cells, GEN_NOT_ASKED);
            }
            int y = generator.applyAsInt(x, z);
            generatorCalls++;
            units += GENERATOR_UNITS;
            g = cells[i] = y == HostWorld.UNKNOWN || y <= GEN_UNKNOWN || y > Short.MAX_VALUE ? GEN_UNKNOWN : (short) y;
        }
        return g == GEN_UNKNOWN ? HostWorld.UNKNOWN : g;
    }

    // ---- what changes the ground ----

    /** The floor of a column is known exactly (read or written by the core, or a deposit's top). */
    public void floor(int x, int z, int floorY) {
        if (floorY == HostWorld.UNKNOWN) return;
        change(x, z, floorY + 1, EXACT);
    }

    private void change(int x, int z, float y, byte source) {
        long tk = TerrainTile.key(x >> SHIFT, z >> SHIFT);
        long k = Keys.column(x, z);
        long packed = (long) Float.floatToRawIntBits(y) << 8 | source & 0xFF;
        TerrainTile t = tiles.get(tk);
        if (t == null && (round == null || !round.working.containsKey(tk))) {
            if (coming.contains(tk)) {
                Long2LongLinkedOpenHashMap m = early.get(tk);
                if (m == null) early.put(tk, m = changeMap());
                m.put(k, packed);
            }
            return;
        }
        if (t != null && round == null && !pending.containsKey(k)) {
            int i = TerrainTile.index(x, z);
            if (t.y[i] == y && t.source[i] == source) return;
        }
        pending.put(k, packed);
    }

    /** The tile holding a column in any state (published, worked on, built or being built), or null. */
    private TerrainTile anyTile(long tk) {
        if (round != null) {
            TerrainTile w = round.working.get(tk);
            if (w != null) return w;
        }
        TerrainTile t = tiles.get(tk);
        if (t != null) return t;
        if (building != null && TerrainTile.key(building.tx, building.tz) == tk) return building;
        for (TerrainTile b : built) if (TerrainTile.key(b.tx, b.tz) == tk) return b;
        return null;
    }

    /** A surface-model cell was observed: the columns interpolated from its centre are worked out again. */
    @Override
    public void surfaceChanged(int x, int z, int oldTopY, int topY) {
        if (tiles.isEmpty() && coming.isEmpty() && round == null) return;
        int r = SurfaceModel.CELL - 1;
        for (int bz = z - r; bz <= z + r; bz++) {
            for (int bx = x - r; bx <= x + r; bx++) {
                long tk = TerrainTile.key(bx >> SHIFT, bz >> SHIFT);
                TerrainTile t = anyTile(tk);
                if (t == null) continue;
                int i = TerrainTile.index(bx, bz);
                if (t == building && i >= buildNext) continue; // sampled when the builder gets there
                long k = Keys.column(bx, bz);
                long p = pending.get(k);
                if (p == NO_CHANGE) {
                    Long2LongLinkedOpenHashMap m = early.get(tk);
                    if (m != null) p = m.get(k);
                }
                byte now = p != NO_CHANGE ? (byte) (p & 0xFF) : t.source[i];
                if (now == EXACT) continue;
                float y = sample(bx, bz, false);
                change(bx, bz, y, lastSource);
            }
        }
    }

    @Override
    public void climateChanged(int chunkX, int chunkZ) {}

    // ---- the engine ----

    @Override
    public String id() {
        return "terrain";
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        build(budget);
        while (!budget.spent()) {
            if (round == null) {
                if (built.isEmpty() && pending.isEmpty()) return;
                round = new Round();
            }
            if (!round.step(budget)) return;
            round = null;
            rounds++;
        }
    }

    /** Samples the heights of the tiles asked for, cell by cell. */
    private void build(StepBudget budget) {
        while (!budget.spent()) {
            if (building == null) {
                if (wanted.isEmpty()) return;
                long k = wanted.firstLong();
                int tx = (int) (k >> 32), tz = (int) k;
                int x0 = tx << SHIFT, z0 = tz << SHIFT, x1 = x0 + TerrainTile.SIZE + SurfaceModel.CELL, z1 = z0 + TerrainTile.SIZE + SurfaceModel.CELL;
                x0 -= SurfaceModel.CELL;
                z0 -= SurfaceModel.CELL;
                // what the surface model knows there must not be waiting on the disk: its read starts now, the tile waits a tick
                if (surface.onDisk(x0, z0) | surface.onDisk(x1, z0) | surface.onDisk(x0, z1) | surface.onDisk(x1, z1)) return;
                wanted.removeFirstLong();
                coming.add(k);
                building = new TerrainTile(tx, tz);
                buildNext = 0;
            }
            int i = buildNext;
            int x = building.tx << SHIFT | i & TerrainTile.SIZE - 1, z = building.tz << SHIFT | i >> SHIFT;
            building.y[i] = sample(x, z, true);
            building.source[i] = lastSource;
            budget.work(1 + units);
            units = 0;
            if (++buildNext == CELLS) {
                built.add(building);
                building = null;
            }
        }
    }

    @Override
    public void blockChanged(int x, int y, int z) {} // the world reads drop the column; its floor comes back through floor()

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {}

    @Override
    public void sectionUnloaded(long sectionKey) {}

    @Override
    public void beforeSave() {} // derived: nothing is saved

    @Override
    public EngineStats stats() {
        int working = round == null ? 0 : round.size();
        return new EngineStats(0, 0, working, tiles.size() * CELLS, 0, 0, 0, wanted.size() * CELLS);
    }

    // ---- a round of updates ----

    private static final int PREPARE_TILES = 0, PREPARE_CHANGES = 1, INVALIDATE = 2, SEED = 3, FLOOD = 4, NEAR = 5, FLATS = 6,
            DIRECTIONS = 7, OLD_PATHS = 8, WRITE = 9, NEW_PATHS = 10, AREA_COUNT = 11, AREA = 12, LABEL_COLLECT = 13,
            LABEL_ROOTS = 14, LABEL = 15, PUBLISH = 16;

    /** One update: the changes taken when it began, worked in on copies of the tiles, published at once at the end. */
    private final class Round {
        /** The sets this round took ({@link #set}), given back when it is published. */
        private final ArrayList<LongSet> sets = new ArrayList<>();
        final Long2ObjectOpenHashMap<TerrainTile> working = new Long2ObjectOpenHashMap<>();
        private final ArrayList<TerrainTile> fresh;
        /** The heights changed before the round began, taken whole: copied out, a large round's stalled its first step. */
        private final Long2LongLinkedOpenHashMap before;
        /** What changed in the new tiles while they were built, a map a tile, worked in after {@link #before}. */
        private final ArrayList<Long2LongLinkedOpenHashMap> earlier = new ArrayList<>();
        private int earlierAt;
        private ObjectIterator<Long2LongMap.Entry> changes;
        private final LongSet newTiles = set();
        /** Columns whose height, source or place at the edge changed, or that are new. */
        private final LongSet changed = set();
        /** Columns that lost their filled height (the changed ones and what drained through them). */
        private final LongSet invalid = set();
        /** Columns whose filled height was written, with the value they had. */
        private final LongSet touched = set();
        private float[] oldFilled = new float[64];
        private final LongSet seeded = set();
        private final FloatHeap heap = new FloatHeap();
        private final LongSet near = set(), done = set(), flatChanged = set();
        private final LongSet comp = set();
        private int[] compDist = new int[64], queue = new int[64];
        private int compPhase, compAt, queueHead, queueTail;
        private final LongSet dirs = set();
        private byte[] newD8 = new byte[64];
        private float[] newDinf = new float[64];
        private final LongSet moved = set(), dirty = set(), labels = set();
        private int[] indegree, ready;
        private int readyHead, readyTail;
        private long walk = NONE;
        private int phase, at, sub;

        private long readKey = Long.MIN_VALUE;
        private TerrainTile readTile;
        private final float[] fn = new float[8];
        private final int[] flatN = new int[8];
        private final boolean[] held = new boolean[8];
        private final double[] window = new double[9], grad = new double[2];

        Round() {
            fresh = new ArrayList<>(built);
            built.clear();
            for (TerrainTile t : fresh) {
                long k = TerrainTile.key(t.tx, t.tz);
                working.put(k, t);
                newTiles.add(k);
                coming.remove(k);
            }
            // what changed in the new tiles while they were built comes along
            for (TerrainTile t : fresh) {
                Long2LongLinkedOpenHashMap m = early.remove(TerrainTile.key(t.tx, t.tz));
                if (m != null) earlier.add(m);
            }
            before = pending;
            changes = before.long2LongEntrySet().fastIterator();
            pending = changeMap();
        }

        int size() {
            return invalid.size() + dirty.size() + labels.size();
        }

        /** An empty set: a finished round's if there is one. */
        private LongSet set() {
            LongSet set = spareSets.isEmpty() ? new LongSet() : spareSets.removeLast();
            sets.add(set);
            return set;
        }

        // -- cells --

        TerrainTile read(int x, int z) {
            long k = TerrainTile.key(x >> SHIFT, z >> SHIFT);
            if (k == readKey) return readTile;
            TerrainTile t = working.get(k);
            if (t == null) t = tiles.get(k);
            readKey = k;
            readTile = t;
            return t;
        }

        TerrainTile write(int x, int z) {
            long k = TerrainTile.key(x >> SHIFT, z >> SHIFT);
            TerrainTile t = working.get(k);
            if (t == null) {
                t = tiles.get(k).copy();
                working.put(k, t);
                if (readKey == k) readTile = t;
            }
            return t;
        }

        boolean holds(int x, int z) {
            return read(x, z) != null;
        }

        boolean edge(int x, int z) {
            int lx = x & TerrainTile.SIZE - 1, lz = z & TerrainTile.SIZE - 1;
            if (lx > 0 && lx < TerrainTile.SIZE - 1 && lz > 0 && lz < TerrainTile.SIZE - 1) return false;
            for (int d = 0; d < 8; d++) if (!holds(x + DX[d], z + DZ[d])) return true;
            return false;
        }

        float filled(int x, int z) {
            return read(x, z).filled[TerrainTile.index(x, z)];
        }

        void setFilled(int x, int z, float f) {
            write(x, z).filled[TerrainTile.index(x, z)] = f;
        }

        /** Records the filled height a column had before this round first wrote it. */
        void touch(long k, float old) {
            if (touched.add(k)) {
                int i = touched.size() - 1;
                if (i == oldFilled.length) oldFilled = Arrays.copyOf(oldFilled, i * 2);
                oldFilled[i] = old;
            }
        }

        boolean newTile(int x, int z) {
            return newTiles.contains(TerrainTile.key(x >> SHIFT, z >> SHIFT));
        }

        int receiverDir(int x, int z) {
            return read(x, z).d8[TerrainTile.index(x, z)];
        }

        /** Adds a column and its held neighbours to a set. */
        void withNeighbours(LongSet set, int x, int z) {
            set.add(Keys.column(x, z));
            for (int d = 0; d < 8; d++) if (holds(x + DX[d], z + DZ[d])) set.add(Keys.column(x + DX[d], z + DZ[d]));
        }

        // -- the phases; true when the round is published --

        boolean step(StepBudget budget) {
            while (!budget.spent()) {
                switch (phase) {
                    case PREPARE_TILES -> prepareTiles(budget);
                    case PREPARE_CHANGES -> prepareChanges(budget);
                    case INVALIDATE -> invalidate(budget);
                    case SEED -> seed(budget);
                    case FLOOD -> flood(budget);
                    case NEAR -> near(budget);
                    case FLATS -> flats(budget);
                    case DIRECTIONS -> directions(budget);
                    case OLD_PATHS -> paths(budget, OLD_PATHS);
                    case WRITE -> writeDirections(budget);
                    case NEW_PATHS -> paths(budget, NEW_PATHS);
                    case AREA_COUNT -> areaCount(budget);
                    case AREA -> area(budget);
                    case LABEL_COLLECT -> labelCollect(budget);
                    case LABEL_ROOTS -> labelRoots(budget);
                    case LABEL -> label(budget);
                    case PUBLISH -> {
                        for (TerrainTile t : working.values()) t.published = true;
                        tiles.putAll(working);
                        cellsWorked += invalid.size() + dirty.size() + labels.size();
                        for (LongSet set : sets) {
                            set.clear();
                            spareSets.add(set);
                        }
                        return true;
                    }
                    default -> throw new IllegalStateException("phase " + phase);
                }
            }
            return false;
        }

        private void next() {
            phase++;
            at = 0;
            sub = 0;
        }

        /** Every column of a new tile is changed, and so are the columns next to it that were at the edge. */
        private void prepareTiles(StepBudget budget) {
            while (!budget.spent()) {
                if (sub >= fresh.size()) {
                    next();
                    return;
                }
                TerrainTile t = fresh.get(sub);
                int x = t.tx << SHIFT | at & TerrainTile.SIZE - 1, z = t.tz << SHIFT | at >> SHIFT;
                changed.add(Keys.column(x, z));
                int lx = x & TerrainTile.SIZE - 1, lz = z & TerrainTile.SIZE - 1;
                if (lx == 0 || lz == 0 || lx == TerrainTile.SIZE - 1 || lz == TerrainTile.SIZE - 1) {
                    for (int d = 0; d < 8; d++) {
                        int nx = x + DX[d], nz = z + DZ[d];
                        if (holds(nx, nz) && !newTile(nx, nz)) changed.add(Keys.column(nx, nz));
                    }
                }
                budget.work(1);
                if (++at == CELLS) {
                    at = 0;
                    sub++;
                }
            }
        }

        private void prepareChanges(StepBudget budget) {
            while (!budget.spent()) {
                if (!changes.hasNext()) {
                    if (earlierAt == earlier.size()) {
                        next();
                        return;
                    }
                    changes = earlier.get(earlierAt++).long2LongEntrySet().fastIterator();
                    continue;
                }
                Long2LongMap.Entry e = changes.next();
                long k = e.getLongKey(), v = e.getLongValue();
                budget.work(1);
                // a column changed in before as well keeps that change
                if (earlierAt > 0 && before.containsKey(k)) continue;
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                TerrainTile t = read(x, z);
                if (t == null) continue;
                int i = TerrainTile.index(x, z);
                float y = Float.intBitsToFloat((int) (v >> 8));
                byte s = (byte) v;
                if (t.y[i] == y && t.source[i] == s) continue;
                t = write(x, z);
                t.y[i] = y;
                t.source[i] = s;
                changed.add(k);
            }
        }

        /** The changed columns and everything upstream of them by the old D8 lose their filled height. */
        private void invalidate(StepBudget budget) {
            while (!budget.spent()) {
                if (sub == 0) {
                    if (at >= changed.size()) {
                        sub = 1;
                        at = 0;
                        continue;
                    }
                    invalid.add(changed.get(at++));
                    budget.work(1);
                    continue;
                }
                if (at >= invalid.size()) {
                    next();
                    return;
                }
                long k = invalid.get(at++);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                touch(k, filled(x, z));
                setFilled(x, z, Float.POSITIVE_INFINITY);
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    TerrainTile n = read(nx, nz);
                    if (n != null && n.d8[TerrainTile.index(nx, nz)] == TerrainMath.opposite(d)) invalid.add(Keys.column(nx, nz));
                }
                budget.work(2);
            }
        }

        /** The priority-flood starts from the edge columns that lost their height and from every column around them. */
        private void seed(StepBudget budget) {
            while (!budget.spent()) {
                if (at >= invalid.size()) {
                    next();
                    return;
                }
                long k = invalid.get(at++);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                if (edge(x, z)) {
                    float y = read(x, z).y[TerrainTile.index(x, z)];
                    setFilled(x, z, y);
                    heap.push(y, k);
                }
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    long nk = Keys.column(nx, nz);
                    if (!holds(nx, nz) || invalid.contains(nk) || !seeded.add(nk)) continue;
                    heap.push(filled(nx, nz), nk);
                }
                budget.work(2);
            }
        }

        /** Minimax: a column's filled height is the lowest, over all ways out, of the highest ground on the way. */
        private void flood(StepBudget budget) {
            while (!budget.spent()) {
                if (heap.isEmpty()) {
                    next();
                    return;
                }
                float f = heap.topPriority();
                long k = heap.topKey();
                heap.pop();
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                budget.work(2);
                if (filled(x, z) != f) continue; // stale
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    TerrainTile n = read(nx, nz);
                    if (n == null) continue;
                    int i = TerrainTile.index(nx, nz);
                    float c = Math.max(n.y[i], f);
                    if (!(c < n.filled[i])) continue;
                    long nk = Keys.column(nx, nz);
                    touch(nk, n.filled[i]);
                    setFilled(nx, nz, c);
                    heap.push(c, nk);
                }
            }
        }

        /** The columns whose flat or direction may have changed: those whose filled height or ground changed, and their neighbours. */
        private void near(StepBudget budget) {
            while (!budget.spent()) {
                if (sub == 0) {
                    if (at >= touched.size()) {
                        sub = 1;
                        at = 0;
                        continue;
                    }
                    long k = touched.get(at);
                    int x = Keys.columnX(k), z = Keys.columnZ(k);
                    if (filled(x, z) != oldFilled[at] || changed.contains(k)) withNeighbours(near, x, z);
                    at++;
                } else {
                    if (at >= changed.size()) {
                        next();
                        return;
                    }
                    long k = changed.get(at++);
                    withNeighbours(near, Keys.columnX(k), Keys.columnZ(k));
                }
                budget.work(1);
            }
        }

        /**
         * The flats (8-connected columns of the same filled height) that hold a column near a change:
         * each column's steps to the nearest column of the flat that has a lower neighbour or is at the
         * edge, breadth first.
         */
        private void flats(StepBudget budget) {
            while (!budget.spent()) {
                switch (compPhase) {
                    case 0 -> { // the next column near a change that no flat measured yet
                        if (at >= near.size()) {
                            next();
                            return;
                        }
                        long k = near.get(at++);
                        if (done.contains(k)) continue;
                        comp.clear();
                        comp.add(k);
                        compAt = 0;
                        compPhase = 1;
                    }
                    case 1 -> { // the flat, breadth first
                        if (compAt >= comp.size()) {
                            if (compDist.length < comp.size()) compDist = new int[Integer.highestOneBit(comp.size()) * 2];
                            if (queue.length < comp.size()) queue = new int[compDist.length];
                            Arrays.fill(compDist, 0, comp.size(), -1);
                            queueHead = queueTail = 0;
                            compAt = 0;
                            compPhase = 2;
                            continue;
                        }
                        long k = comp.get(compAt++);
                        int x = Keys.columnX(k), z = Keys.columnZ(k);
                        float f = filled(x, z);
                        for (int d = 0; d < 8; d++) {
                            int nx = x + DX[d], nz = z + DZ[d];
                            TerrainTile n = read(nx, nz);
                            if (n != null && n.filled[TerrainTile.index(nx, nz)] == f) comp.add(Keys.column(nx, nz));
                        }
                        budget.work(1);
                    }
                    case 2 -> { // its ways out: a lower neighbour, or the edge
                        if (compAt >= comp.size()) {
                            compPhase = 3;
                            continue;
                        }
                        int ci = compAt++;
                        long k = comp.get(ci);
                        int x = Keys.columnX(k), z = Keys.columnZ(k);
                        if (wayOut(x, z)) {
                            compDist[ci] = 0;
                            queue[queueTail++] = ci;
                        }
                        budget.work(1);
                    }
                    case 3 -> { // steps from them
                        if (queueHead >= queueTail) {
                            compAt = 0;
                            compPhase = 4;
                            continue;
                        }
                        int ci = queue[queueHead++];
                        long k = comp.get(ci);
                        int x = Keys.columnX(k), z = Keys.columnZ(k);
                        for (int d = 0; d < 8; d++) {
                            int ni = comp.indexOf(Keys.column(x + DX[d], z + DZ[d]));
                            if (ni < 0 || compDist[ni] >= 0) continue;
                            compDist[ni] = compDist[ci] + 1;
                            queue[queueTail++] = ni;
                        }
                        budget.work(1);
                    }
                    default -> { // written
                        if (compAt >= comp.size()) {
                            compPhase = 0;
                            continue;
                        }
                        int ci = compAt++;
                        long k = comp.get(ci);
                        done.add(k);
                        int x = Keys.columnX(k), z = Keys.columnZ(k);
                        int dist = Math.max(0, compDist[ci]);
                        if (read(x, z).flat[TerrainTile.index(x, z)] != dist) {
                            write(x, z).flat[TerrainTile.index(x, z)] = dist;
                            flatChanged.add(k);
                        }
                        budget.work(1);
                    }
                }
            }
        }

        private boolean wayOut(int x, int z) {
            float f = filled(x, z);
            for (int d = 0; d < 8; d++) {
                TerrainTile n = read(x + DX[d], z + DZ[d]);
                if (n == null) return true;
                if (n.filled[TerrainTile.index(x + DX[d], z + DZ[d])] < f) return true;
            }
            return false;
        }

        /** Directions (and slope and aspect) of the columns near a change or a changed flat; those whose receiver moved are noted. */
        private void directions(StepBudget budget) {
            while (!budget.spent() && sub < 2) {
                LongSet from = sub == 0 ? near : flatChanged;
                if (at >= from.size()) {
                    if (++sub == 2) {
                        newD8 = new byte[Math.max(1, dirs.size())];
                        newDinf = new float[Math.max(1, dirs.size())];
                    }
                    at = 0;
                    continue;
                }
                long k = from.get(at++);
                if (sub == 0) dirs.add(k);
                else withNeighbours(dirs, Keys.columnX(k), Keys.columnZ(k));
                budget.work(1);
            }
            while (!budget.spent()) {
                if (at >= dirs.size()) {
                    next();
                    return;
                }
                int di = at++;
                long k = dirs.get(di);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                local(x, z);
                TerrainTile t = read(x, z);
                int i = TerrainTile.index(x, z);
                byte d = TerrainMath.d8(t.filled[i], t.flat[i], fn, flatN, held);
                newD8[di] = d;
                newDinf[di] = (float) TerrainMath.dinf(t.filled[i], fn, held, d);
                // slope and aspect of the ground itself
                float y = t.y[i];
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        TerrainTile n = read(x + dx, z + dz);
                        window[(dz + 1) * 3 + dx + 1] = n == null ? y : n.y[TerrainTile.index(x + dx, z + dz)];
                    }
                }
                TerrainMath.horn(window, 1, grad);
                float slope = (float) TerrainMath.slope(grad[0], grad[1]), aspect = (float) TerrainMath.aspect(grad[0], grad[1]);
                if (t.slope[i] != slope || Float.floatToRawIntBits(t.aspect[i]) != Float.floatToRawIntBits(aspect)) {
                    t = write(x, z);
                    t.slope[i] = slope;
                    t.aspect[i] = aspect;
                }
                if (d != t.d8[i] || newTile(x, z)) moved.add(k);
                budget.work(3);
            }
        }

        /** The filled heights and flats of a column's neighbours into {@link #fn}, {@link #flatN}, {@link #held}. */
        private void local(int x, int z) {
            for (int d = 0; d < 8; d++) {
                int nx = x + DX[d], nz = z + DZ[d];
                TerrainTile n = read(nx, nz);
                held[d] = n != null;
                if (n == null) continue;
                int i = TerrainTile.index(nx, nz);
                fn[d] = n.filled[i];
                flatN[d] = n.flat[i];
            }
        }

        /** Marks down the paths (old D8 before the write, new after) of the columns whose receiver moved: their area is worked out again. */
        private void paths(StepBudget budget, int which) {
            while (!budget.spent()) {
                if (walk == NONE) {
                    if (at >= moved.size()) {
                        next();
                        return;
                    }
                    long k = moved.get(at++);
                    dirty.add(k);
                    walk = k;
                }
                int x = Keys.columnX(walk), z = Keys.columnZ(walk);
                int d = receiverDir(x, z);
                budget.work(1);
                if (d < 0) {
                    walk = NONE;
                    continue;
                }
                long r = Keys.column(x + DX[d], z + DZ[d]);
                walk = holds(x + DX[d], z + DZ[d]) && dirty.add(r) ? r : NONE;
            }
        }

        private void writeDirections(StepBudget budget) {
            while (!budget.spent()) {
                if (at >= dirs.size()) {
                    next();
                    return;
                }
                int di = at++;
                long k = dirs.get(di);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                TerrainTile t = read(x, z);
                int i = TerrainTile.index(x, z);
                if (t.d8[i] != newD8[di] || Float.floatToRawIntBits(t.dinf[i]) != Float.floatToRawIntBits(newDinf[di])) {
                    t = write(x, z);
                    t.d8[i] = newD8[di];
                    t.dinf[i] = newDinf[di];
                }
                budget.work(1);
            }
        }

        /** How many marked donors each marked column waits for. */
        private void areaCount(StepBudget budget) {
            if (sub == 0) {
                indegree = new int[Math.max(1, dirty.size())];
                ready = new int[Math.max(1, dirty.size())];
                readyHead = readyTail = 0;
                sub = 1;
            }
            while (!budget.spent()) {
                if (at >= dirty.size()) {
                    if (sub == 1) {
                        sub = 2;
                        at = 0;
                        continue;
                    }
                    next();
                    return;
                }
                int ci = at++;
                long k = dirty.get(ci);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                if (sub == 1) {
                    int d = receiverDir(x, z);
                    if (d >= 0) {
                        int ri = dirty.indexOf(Keys.column(x + DX[d], z + DZ[d]));
                        if (ri >= 0) indegree[ri]++;
                    }
                } else if (indegree[ci] == 0) {
                    ready[readyTail++] = ci;
                }
                budget.work(1);
            }
        }

        /** Area of the marked columns, donors before receivers. */
        private void area(StepBudget budget) {
            while (!budget.spent()) {
                if (readyHead >= readyTail) {
                    next();
                    return;
                }
                int ci = ready[readyHead++];
                long k = dirty.get(ci);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                int a = 1;
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    TerrainTile n = read(nx, nz);
                    if (n == null) continue;
                    int i = TerrainTile.index(nx, nz);
                    if (n.d8[i] == TerrainMath.opposite(d)) a += n.area[i];
                }
                TerrainTile t = read(x, z);
                int i = TerrainTile.index(x, z);
                if (t.area[i] != a) write(x, z).area[i] = a;
                int d = t.d8[i];
                if (d >= 0) {
                    int ri = dirty.indexOf(Keys.column(x + DX[d], z + DZ[d]));
                    if (ri >= 0 && --indegree[ri] == 0) ready[readyTail++] = ri;
                }
                budget.work(2);
            }
        }

        /** Everything upstream of a column whose receiver moved takes the label of its new outlet. */
        private void labelCollect(StepBudget budget) {
            while (!budget.spent()) {
                if (sub == 0) {
                    if (at >= moved.size()) {
                        sub = 1;
                        at = 0;
                        continue;
                    }
                    labels.add(moved.get(at++));
                    budget.work(1);
                    continue;
                }
                if (at >= labels.size()) {
                    next();
                    return;
                }
                long k = labels.get(at++);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    TerrainTile n = read(nx, nz);
                    if (n != null && n.d8[TerrainTile.index(nx, nz)] == TerrainMath.opposite(d)) labels.add(Keys.column(nx, nz));
                }
                budget.work(1);
            }
        }

        /** The marked columns whose receiver is not marked take their label first; then their donors, down the queue. */
        private void labelRoots(StepBudget budget) {
            if (sub == 0) {
                ready = new int[Math.max(1, labels.size())];
                readyHead = readyTail = 0;
                sub = 1;
            }
            while (!budget.spent()) {
                if (at >= labels.size()) {
                    next();
                    return;
                }
                int ci = at++;
                long k = labels.get(ci);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                int d = receiverDir(x, z);
                if (d < 0 || !labels.contains(Keys.column(x + DX[d], z + DZ[d]))) ready[readyTail++] = ci;
                budget.work(1);
            }
        }

        private void label(StepBudget budget) {
            while (!budget.spent()) {
                if (readyHead >= readyTail) {
                    next();
                    return;
                }
                int ci = ready[readyHead++];
                long k = labels.get(ci);
                int x = Keys.columnX(k), z = Keys.columnZ(k);
                TerrainTile t = read(x, z);
                int i = TerrainTile.index(x, z);
                int d = t.d8[i];
                long b = d < 0 ? k : read(x + DX[d], z + DZ[d]).basin[TerrainTile.index(x + DX[d], z + DZ[d])];
                if (t.basin[i] != b) write(x, z).basin[i] = b;
                for (int e = 0; e < 8; e++) {
                    int nx = x + DX[e], nz = z + DZ[e];
                    TerrainTile n = read(nx, nz);
                    if (n == null || n.d8[TerrainTile.index(nx, nz)] != TerrainMath.opposite(e)) continue;
                    int ni = labels.indexOf(Keys.column(nx, nz));
                    if (ni >= 0) ready[readyTail++] = ni;
                }
                budget.work(2);
            }
        }
    }
}
