package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.job.StepBudget;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.lava.LavaCells.Pending;
import me.alex4386.typhon.core.lava.LavaField.Cell;
import me.alex4386.typhon.core.heat.HeatSink;
import me.alex4386.typhon.core.heat.HeatSource;
import me.alex4386.typhon.core.lava.LavaGround.Ground;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.world.WorldReads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The lava of one world: what every {@link LavaField} in it shares.
 *
 * <ul>
 * <li>The column table: for each column that holds lava, its topmost cell, molten or frozen and not
 * yet written as rock. A column holds the lava of one field at a time, so "is this column taken" and
 * {@link #holds} are one lookup, whatever the number of fields.
 * <li>The ground table ({@code lava.ground}): what a column keeps of the lava that froze on it,
 * the thickness no block shows and how warm the rock still is.
 * <li>The heat its lava gives to the ground: the lava's own half-space loss stays the only model of
 * that cooling, and the joules it takes are handed to the world's heat field ({@link HeatSource}),
 * so the energy is booked once.
 * </ul>
 *
 * Frozen rock cools on the world's physical clock, which the world's runtime owns and sets here
 * ({@link #clock}); a lava world used on its own (tests, tools) runs it with {@link #advance}.
 *
 * With a {@link WorldStore} both tables are region layers of it and survive a restart; without one
 * they live in memory. Used from one thread at a time.
 */
public final class LavaWorld implements WorldReads.Listener, HeatSource {
    /** The air temperature over a column (°C). */
    public interface Ambient {
        double at(int x, int z);
    }

    public final WorldReads reads;
    /** The constants frozen rock cools by where no field is asked: ambient, ground diffusivity, {@code coldRockK}. */
    public final LavaConfig rock = new LavaConfig();

    final Long2ObjectOpenHashMap<Cell> columns = new Long2ObjectOpenHashMap<>();
    final LayerStore<LavaGround.Region> ground;
    final LayerStore<LavaCells.Region> cells;
    private final WorldStore store;
    private final ArrayList<LavaField> fields = new ArrayList<>();
    /** Regions that still list cells no field has taken. */
    private final ArrayList<LavaCells.Region> unadopted = new ArrayList<>();
    private final ArrayList<LavaCells.Region> dirtyScan = new ArrayList<>();

    /**
     * Host ticks ({@link #advance} calls) after which a cached tile of terrain is read again: the safety
     * net for hosts that cannot report every block change (commands, other plugins). Tiles take their
     * turns a few per tick, and only a column that really changed wakes the lava beside it.
     * 0 = never, for a host that reports every change.
     */
    public int terrainRefreshTicks = 200;
    /** {@link #adopt} looks at every waiting section when one may have loaded, and otherwise once in this many calls. */
    private static final int ADOPT_POLL_CALLS = 200;

    private double clockS;
    /** The clock is advanced here ({@link #advance}) and not by a world's runtime, which then also stores it. */
    private boolean ownClock;
    private long ticks, refreshTick = -1;
    /**
     * The air temperature where no {@link #ambient} is set: a lava world on its own has no climate.
     * A world's runtime sets {@link #ambient} to its biome climate instead.
     */
    public double defaultAmbientC = 25;
    /** Where the air temperature comes from; null: {@link #defaultAmbientC}. */
    public Ambient ambient;
    /** The world's heat field, for the temperature of rock that something other than lava has warmed; null: none. */
    public HeatSink heat;
    /** Cells whose lava gave heat to the ground that is not handed to the heat field yet, and heat of cells that are gone. */
    private final ArrayList<Cell> owing = new ArrayList<>();
    private int[] goneX = new int[16], goneY = new int[16], goneZ = new int[16];
    private double[] goneJ = new double[16];
    private int gone;
    private final it.unimi.dsi.fastutil.longs.LongArrayList delivered = new it.unimi.dsi.fastutil.longs.LongArrayList();
    private int refreshLeft;
    /** The order frozen cells froze in; above that of every stored cell. */
    long sequence;
    private int pendingCells, adoptCalls;
    private boolean adoptNow;
    /** Chunks that loaded while stored cells waited: where a host with region threads adopts. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet adoptChunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** Since this object was made: ground entries and cells dropped because the blocks no longer matched, and cells of fields that do not exist. */
    public long groundDropped, cellsDropped, orphansDropped;

    /**
     * The block writer of the world's runtime, or null for a lava world used on its own. With a writer
     * the fields are stepped by the runtime's lava engine ({@link LavaField#advance}), read terrain
     * from the cached reads only and queue their blocks here; without, {@link LavaField#step} reads
     * and writes the world itself.
     */
    public me.alex4386.typhon.core.engine.BlockWriter writer;
    /** Where the blocks the fields hold are published for listeners on other threads, or null. */
    public me.alex4386.typhon.core.field.FieldView view;

    /** Told of every block a field's queued write put in the world: for a host that keeps books per vent. */
    public interface Written {
        void block(int x, int y, int z, BlockKind kind);
    }

    public Written onWritten;
    /** Queued lava writes that were refused when their chunk was flushed: molten cells are drawn again, rock is lost. */
    public long refusedMolten, refusedRock;
    /** Sections whose stored ground could not be compared with the blocks while the fields stepped: done when the world is next served. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet unverifiedGround = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** The receipt of the lava class of the world's writer. */
    public void receipt(int x, int y, int z, int kind, byte mode, boolean done) {
        if (done) {
            if (onWritten != null) onWritten.block(x, y, z, KINDS[kind]);
            return;
        }
        for (Cell cell = columns.get(Keys.column(x, z)); cell != null; cell = cell.below) {
            if (cell.rock < 0 && y > cell.base && y <= cell.base + Math.max(1, cell.shown)) {
                refusedMolten++;
                cell.field.refused(cell);
                return;
            }
        }
        refusedRock++;
    }

    private static final BlockKind[] KINDS = BlockKind.values();

    /** A cell shows {@code to} blocks where it showed {@code from}: the blocks held change with it. */
    void held(Cell cell, int from, int to) {
        if (view == null || from == to) return;
        for (int i = Math.min(from, to) + 1; i <= Math.max(from, to); i++)
            view.hold(me.alex4386.typhon.core.field.FieldView.HOLD_LAVA, cell.x, cell.base + i, cell.z, to > from);
    }

    /** Says that a ground lookup met a section whose data cannot be used yet. */
    static final Ground UNVERIFIED = new Ground();

    /** A world whose lava is kept in memory only. */
    public LavaWorld(WorldReads reads) {
        this(reads, null);
    }

    /**
     * A world whose lava is kept in {@code store}: the layers {@code lava.cells} and {@code lava.ground}
     * and the clock in world.json. Cells found on disk wait for their fields: register every field
     * ({@link #field}) before the first {@link #advance} or {@link LavaField#step}.
     */
    public LavaWorld(WorldReads reads, WorldStore store) {
        this.reads = reads;
        this.store = store;
        LavaGround groundLayer = new LavaGround(this);
        LavaCells cellLayer = new LavaCells(this);
        if (store == null) {
            ground = LayerStore.inMemory(groundLayer);
            cells = LayerStore.inMemory(cellLayer);
        } else {
            ground = store.layer(groundLayer);
            cells = store.layer(cellLayer);
            clockS = store.world().clockS();
            // lava in flight is little and has to be found without knowing where it is: read it all now
            long[] stored = cells.stored();
            for (long key : stored) cells.region(key);
        }
        reads.listen(this);
    }

    // ---- fields ----

    /**
     * The lava field of one vent, made on first use.
     *
     * @param volcano uid of the volcano ({@code VolcanoRecord.uid}); with {@code id} it names the field in region files
     * @param id the field's name inside its volcano (the vent's)
     * @param scale the volcano's pinned geometry
     * @param settings the volcano's settings layer, read live for {@code scale.lavaDisplayThickness}
     * @param originX,originZ the vent: what {@link LavaField.Stats#lengthM} is measured from
     */
    public LavaField field(long volcano, String id, LavaConfig config, GeoScale scale, SettingsLayer settings,
            int originX, int originZ) {
        for (LavaField field : fields) if (field.volcano == volcano && field.id.equals(id)) return field;
        LavaField field = new LavaField(this, volcano, id, config, scale, settings, originX, originZ);
        fields.add(field);
        for (LavaCells.Region region : unadopted) {
            for (ArrayList<Pending> list : region.pending.values()) {
                for (Pending p : list) if (p.volcano == volcano && p.field.equals(id)) field.expect(p.cell, 1);
            }
        }
        return field;
    }

    /** The field of that name, or null. */
    public LavaField find(long volcano, String id) {
        for (LavaField field : fields) if (field.volcano == volcano && field.id.equals(id)) return field;
        return null;
    }

    public List<LavaField> fields() {
        return Collections.unmodifiableList(fields);
    }

    /**
     * Forgets a field (its volcano or vent is gone). Lava it still holds is dropped as it is: freeze
     * it first ({@link LavaField#freezeAll}) or its blocks stay in the world as vanilla lava.
     */
    public void remove(LavaField field) {
        if (!fields.remove(field)) return;
        field.abandon();
    }

    // ---- the clock ----

    /** The world's physical clock (s); frozen rock cools on it. */
    public double clockS() {
        return clockS;
    }

    /**
     * One host tick passed and the world's clock stands at {@code clockS}: what a world's runtime
     * calls. Touches nothing of the world.
     */
    public void clock(double clockS) {
        reads.step(++ticks);
        this.clockS = clockS;
    }

    /**
     * For a lava world used on its own: advances the clock by {@code seconds} and takes up cells read
     * from disk whose sections have loaded since. Call once per host tick, on a thread that may read the world.
     */
    public void advance(HostWorld world, double seconds) {
        ownClock = true;
        clock(clockS + seconds);
        if (pendingCells > 0) adopt(world);
    }

    /** The air temperature over a column (°C). */
    public double ambientC(int x, int z) {
        return ambient == null ? defaultAmbientC : ambient.at(x, z);
    }

    /** The warmer of {@code readoutC} and the heat field's rock cell at a block. */
    double heatC(int x, int y, int z, double readoutC) {
        return heat == null ? readoutC : Math.max(readoutC, heat.temperatureC(x, y, z));
    }

    /** Temperature of the heat field's rock cell at a block (°C); the air temperature where the world has no heat field. */
    double rockCellC(int x, int y, int z) {
        return heat == null ? ambientC(x, z) : heat.temperatureC(x, y, z);
    }

    // ---- the heat the lava gives to the ground ----

    /** A cell's lava lost {@code joules} to the ground under it. Kept only where a heat field takes it. */
    void owe(Cell cell, double joules) {
        if (heat == null || !(joules > 0)) return;
        cell.groundJ += joules;
        if (cell.owes) return;
        cell.owes = true;
        owing.add(cell);
    }

    /** Hands over what the lava lost to the ground since the last call: each column's joules to the rock cell under it. */
    @Override
    public void deliver(double fromS, double toS, HeatSink sink) {
        delivered.clear();
        long last = Long.MIN_VALUE;
        for (int i = 0; i < owing.size(); i++) {
            Cell cell = owing.get(i);
            cell.owes = false;
            if (cell.groundJ == 0) continue; // handed over when the cell left the tables
            sink.addJ(cell.x, cell.base, cell.z, cell.groundJ);
            cell.groundJ = 0;
            long key = Keys.sectionOf(cell.x, cell.base, cell.z);
            if (key != last) delivered.add(last = key);
        }
        owing.clear();
        for (int i = 0; i < gone; i++) {
            sink.addJ(goneX[i], goneY[i], goneZ[i], goneJ[i]);
            long key = Keys.sectionOf(goneX[i], goneY[i], goneZ[i]);
            if (key != last) delivered.add(last = key);
        }
        gone = 0;
    }

    @Override
    public boolean owes() {
        return !owing.isEmpty() || gone > 0;
    }

    /** The sections under the columns that delivered heat at the last {@link #deliver}. */
    @Override
    public void sections(java.util.function.LongConsumer sectionKeys) {
        for (int i = 0; i < delivered.size(); i++) sectionKeys.accept(delivered.getLong(i));
    }

    /** A column under lava, or under a slab that is not written as rock yet, loses nothing to the air through the heat field: the lava books that loss. */
    @Override
    public boolean covers(int x, int z) {
        return columns.containsKey(Keys.column(x, z));
    }

    @Override
    public boolean coversAny() {
        return !columns.isEmpty();
    }

    /** Heat this world's lava still owes the heat field (J). */
    public double owedJ() {
        double sum = 0;
        for (Cell cell : owing) sum += cell.groundJ;
        for (int i = 0; i < gone; i++) sum += goneJ[i];
        return sum;
    }

    /**
     * Reads again the tiles of terrain whose turn has come ({@link #terrainRefreshTicks}), spread over
     * the ticks of a period. Called by every field's step, on the thread that may touch its chunks;
     * the share of a tick is taken once, whoever calls.
     */
    public void refreshTerrain() {
        refreshTerrain(null);
    }

    /**
     * {@link #refreshTerrain()} within a budget (null: none): a tile at least, then tile by tile while
     * the budget lasts. Tiles not read again this tick are the oldest, and so the first of the next.
     */
    public void refreshTerrain(StepBudget budget) {
        int period = terrainRefreshTicks;
        if (period <= 0 || reads.tiles() == 0) return;
        if (refreshTick != ticks) {
            refreshTick = ticks;
            refreshLeft = Math.max(2, reads.tiles() / period + 1);
        }
        if (budget == null) {
            if (refreshLeft > 0) refreshLeft -= reads.refresh(ticks - period + 1, refreshLeft);
            return;
        }
        while (refreshLeft > 0) {
            int done = reads.refresh(ticks - period + 1, 1);
            if (done == 0) break;
            refreshLeft -= done;
            budget.work(TILE_WORK);
            if (budget.spent()) break;
        }
    }

    /** Work units of reading a tile again: one probe of 256 columns, about a microsecond each. */
    private static final int TILE_WORK = 256;

    /**
     * The host loaded a column of sections (or one section of it): stored cells that waited for it
     * are taken up at the next step, and frozen lava that could not be written there is tried again.
     */
    public void columnLoaded(int cx, int cz) {
        if (pendingCells > 0) {
            adoptNow = true;
            if (writer != null) adoptChunks.add(Keys.column(cx, cz));
        }
        for (int i = 0; i < fields.size(); i++) fields.get(i).unpark(cx, cz);
    }

    // ---- what others ask ----

    /**
     * Whether the block is one a field put in the world as lava (LAVA or MOLTEN_CRUST) and has not
     * written as rock yet: the host keeps vanilla's fluid rules off exactly these.
     */
    public boolean holds(int x, int y, int z) {
        for (Cell cell = columns.get(Keys.column(x, z)); cell != null; cell = cell.below) {
            if (y > cell.base && y <= cell.base + cell.shown) return true;
        }
        return false;
    }

    /** Whether any field holds lava on this column, molten or waiting to be written as rock. */
    public boolean taken(int x, int z) {
        return columns.containsKey(Keys.column(x, z));
    }

    /** The field whose lava is on this column, or null. */
    public LavaField fieldAt(int x, int z) {
        Cell cell = columns.get(Keys.column(x, z));
        return cell == null ? null : cell.field;
    }

    /** Columns that hold lava of any field. */
    public int columns() {
        return columns.size();
    }

    /** Cells read from disk that wait for their section to load. */
    public int pendingCells() {
        return pendingCells;
    }

    /**
     * Temperature of the surface rock of a column (°C): the lava standing there if any, else the
     * frozen lava as it has cooled since, else ambient. This is the read-out within the heat field's
     * cell of where the heat of a slab sits; the energy itself is the heat field's. Reads the column if it is not cached.
     */
    public double rockTemperatureC(int x, int z) {
        Cell cell = columns.get(Keys.column(x, z));
        double ambient = ambientC(x, z);
        if (cell != null) return cell.rock < 0 ? cell.t : temperatureC(cell.frozenC, cell.slabM, cell.frozenAt, rock, ambient);
        int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
        if (floor == HostWorld.UNKNOWN) return ambient;
        Ground g = groundAt(x, floor, z);
        return g == null || g == UNVERIFIED ? ambient : temperatureC(g, ambient);
    }

    /**
     * Frozen lava on the floor of a column that no block shows (m, at the block length of the field
     * that left it); 0 where there is none.
     */
    public double residualM(int x, int z) {
        Cell cell = columns.get(Keys.column(x, z));
        if (cell != null) return cell.rock >= 0 ? cell.residual : cell.veneer;
        int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
        if (floor == HostWorld.UNKNOWN) return 0;
        Ground g = groundAt(x, floor, z);
        return g == null || g == UNVERIFIED ? 0 : g.residualM;
    }

    /**
     * The lava rock of a column as {@code lava.ground} lists it: the Y of its top block and of the floor
     * block under it in {@code out}. 1 where there is lava rock, 0 where none is listed, −1 where the
     * column is not cached or its stored ground not verified yet. Never reads the world.
     */
    public int lavaRock(int x, int z, int[] out) {
        if (!reads.cached(x, z)) return -1;
        int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
        if (floor == HostWorld.UNKNOWN) return -1;
        Ground g = groundAt(x, floor, z);
        if (g == UNVERIFIED) return -1;
        if (g == null) return 0;
        out[0] = g.topY;
        out[1] = g.baseY;
        return 1;
    }

    // ---- ground ----

    /** What can hold lava up: anything solid that is not itself shown lava. */
    static boolean ground(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER, SULFUR_SPIKE, CHARRED_WOOD -> false;
            case BASALT, ANDESITE, RHYOLITE, SCORIA, ASH, OBSIDIAN, ROCK, DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL,
                    CLAY, ICE, SNOW, GABBRO, DIORITE, GRANITE, ORE, SULFUR, POTENT_SULFUR, CINNABAR, TUFF, HYALOCLASTITE,
                    DACITE, PILLOW, DOLERITE, MICRODIORITE, GRANODIORITE, MICROGRANITE, HORNFELS, QUARTZITE, MAGNETITE_ORE,
                    DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE, DEEPSLATE_CHROMITE_ORE, COPPER_ORE,
                    DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE, MASSIVE_ORE, ARGILLIC, PUMICE, RED_SCORIA, DEBRIS -> true;
        };
    }

    double temperatureC(Ground g, double ambientC) {
        return temperatureC(g.frozenC, g.slabM, g.frozenAtS, rock, ambientC);
    }

    /**
     * A slab of rock {@code slabM} thick that froze at {@code frozenC}, cooling into the ground below:
     * ambient + (frozenC − ambient)·erf(slab / (2√(κ t))).
     */
    double temperatureC(double frozenC, double slabM, double frozenAtS, LavaConfig config, double ambientC) {
        double elapsed = clockS - frozenAtS;
        if (!(elapsed > 0)) return frozenC;
        double diffusivity = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K;
        return ambientC + (frozenC - ambientC) * erf(slabM / (2 * Math.sqrt(diffusivity * elapsed)));
    }

    /** Abramowitz and Stegun 7.1.26, good to 1.5e-7. */
    static double erf(double x) {
        if (x < 0) return -erf(-x);
        if (x > 6) return 1;
        double t = 1 / (1 + 0.3275911 * x);
        double poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))));
        return 1 - poly * Math.exp(-x * x);
    }

    /**
     * The ground entry of the column whose floor is at {@code floorY}: null if there is none,
     * {@link #UNVERIFIED} if the stored data of that section cannot be used yet. An entry left from
     * another floor height is dropped.
     */
    Ground groundAt(int x, int floorY, int z) {
        long regionKey = Keys.regionOf(x, floorY, z);
        long section = Keys.sectionOf(x, floorY, z);
        if (reads.deferred()) {
            // the simulation step: the blocks are compared when the world is next served
            if (!ground.verified(section)) {
                unverifiedGround.add(section);
                return UNVERIFIED;
            }
        } else if (!ground.verify(section, reads.world())) {
            return UNVERIFIED;
        }
        LavaGround.Region region = ground.region(regionKey);
        if (region.columns.isEmpty()) return null;
        int local = LavaGround.local(x, z);
        Ground g = region.columns.get(local);
        if (g == null) return null;
        if (g.topY != floorY) {
            region.columns.remove(local);
            ground.markDirty(regionKey);
            groundDropped++;
            return null;
        }
        return g;
    }

    /** A frozen cell's rock is in the world: the column's ground is what it left. */
    private void deposit(Cell cell) {
        int topY = cell.base + cell.rock;
        long oldKey = Keys.regionOf(cell.x, cell.base, cell.z), newKey = Keys.regionOf(cell.x, topY, cell.z);
        int local = LavaGround.local(cell.x, cell.z);
        Ground under = ground.region(oldKey).columns.get(local);
        // lava rock that is still listed goes on down under this flow's
        int baseY = under != null && under.topY == cell.base ? under.baseY : cell.base;
        if (oldKey != newKey && ground.region(oldKey).columns.remove(local) != null) ground.markDirty(oldKey);
        LavaGround.Region region = ground.region(newKey);
        Ground g = region.columns.get(local);
        if (g == null) region.columns.put(local, g = new Ground());
        g.topY = topY;
        g.baseY = baseY;
        g.residualM = (float) cell.residual;
        g.blockM = (float) cell.field.scale.metresPerBlock();
        g.frozenC = (float) cell.frozenC;
        g.slabM = (float) cell.slabM;
        g.frozenAtS = cell.frozenAt;
        g.heatedS = (float) cell.age;
        g.silica = (float) cell.silica;
        ground.markDirty(newKey);
    }

    // ---- cells ----

    LavaCells.Region cellRegion(int x, int y, int z) {
        return cells.region(Keys.regionOf(x, y, z));
    }

    /** A cell region changed; the next save writes it. */
    void touch(LavaCells.Region region) {
        if (region.dirty) return;
        region.dirty = true;
        dirtyScan.add(region);
    }

    /** A frozen cell was written to the world as {@code topKind} on top: it leaves the tables. */
    void written(Cell cell, BlockKind topKind) {
        deposit(cell);
        reads.update(cell.x, cell.z, cell.base + cell.rock, Math.max(0, cell.water - cell.rock), topKind);
        release(cell);
        wakeAround(cell.x, cell.z);
    }

    /** Takes a cell out of the column table and its region. */
    void release(Cell cell) {
        held(cell, cell.shown, 0);
        long key = Keys.column(cell.x, cell.z);
        Cell top = columns.get(key);
        if (top == cell) {
            if (cell.below == null) columns.remove(key);
            else columns.put(key, cell.below);
        } else {
            for (Cell c = top; c != null; c = c.below) {
                if (c.below == cell) {
                    c.below = cell.below;
                    break;
                }
            }
        }
        cell.below = null;
        if (cell.groundJ != 0) {
            // the cell leaves: what it still owes the heat field is kept by position
            if (gone == goneJ.length) {
                int size = gone * 2;
                goneX = java.util.Arrays.copyOf(goneX, size);
                goneY = java.util.Arrays.copyOf(goneY, size);
                goneZ = java.util.Arrays.copyOf(goneZ, size);
                goneJ = java.util.Arrays.copyOf(goneJ, size);
            }
            goneX[gone] = cell.x;
            goneY[gone] = cell.base;
            goneZ[gone] = cell.z;
            goneJ[gone++] = cell.groundJ;
            cell.groundJ = 0;
        }
        if (cell.region != null) {
            LavaCells.Region region = cell.region;
            region.remove(cell);
            touch(region);
        }
    }

    /** Wakes the sleeping cells on and around a column, of every field. */
    void wakeAround(int x, int z) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                Cell cell = columns.get(Keys.column(x + dx, z + dz));
                if (cell != null && cell.asleep) cell.field.wake(cell);
            }
        }
    }

    @Override
    public void columnInvalidated(int x, int z) {
        if (!columns.isEmpty()) wakeAround(x, z);
    }

    @Override
    public void tileInvalidated(int cx, int cz) {
        if (columns.isEmpty()) return;
        int x0 = (cx << 4) - 1, z0 = (cz << 4) - 1;
        for (int z = z0; z < z0 + 18; z++) {
            for (int x = x0; x < x0 + 18; x++) {
                Cell cell = columns.get(Keys.column(x, z));
                if (cell != null && cell.asleep) cell.field.wake(cell);
            }
        }
    }

    // ---- persistence ----

    /** A cell region was read from disk. */
    void read(LavaCells.Region region) {
        if (region.pendingCount == 0) return;
        unadopted.add(region);
        pendingCells += region.pendingCount;
        adoptNow = true;
    }

    /** Reconcile found a stored cell that the blocks no longer show. */
    void dropped(Pending p) {
        pendingCells--;
        LavaField field = find(p.volcano, p.field);
        if (field == null) {
            orphansDropped++;
            return;
        }
        cellsDropped++;
        field.expect(p.cell, -1);
        field.lost(p.cell);
    }

    /**
     * Hands the cells read from disk to their fields, where their section is loaded and still shows
     * them. A cell whose field is not registered is dropped at once, loaded or not: its volcano no
     * longer exists. The waiting sections are looked at when the host said one loaded
     * ({@link #columnLoaded}) and, in case that was missed, once in {@value #ADOPT_POLL_CALLS} calls:
     * a call in between costs nothing. All of it at once: a lava world used on its own, and tests.
     */
    public void adopt(HostWorld world) {
        adopt(world, me.alex4386.typhon.core.job.StepBudget.unlimited());
    }

    /**
     * {@link #adopt(HostWorld)} within a budget: chunk by chunk, each chunk's sections verified and
     * their cells adopted in one piece (so a stacked cell never comes before the cell under it), and
     * the chunks not reached left for the next call. A stored flow of 10⁵ cells is taken up over many
     * serves, never in one.
     */
    public void adopt(HostWorld world, me.alex4386.typhon.core.job.StepBudget budget) {
        adoptChunks.clear();
        verifyGround(world, true, 0, budget);
        if (pendingCells == 0) {
            adoptPlan.clear();
            return;
        }
        if (adoptPlan.isEmpty()) {
            if (!adoptNow && ++adoptCalls < ADOPT_POLL_CALLS) return;
            adoptNow = false;
            adoptCalls = 0;
            // the waiting sections, by chunk: the plan this and the next calls work off
            for (LavaCells.Region region : unadopted) {
                for (long section : region.pending.keySet().toLongArray()) {
                    long chunk = Keys.column(Keys.sectionX(section), Keys.sectionZ(section));
                    ArrayList<SectionRef> refs = adoptPlan.get(chunk);
                    if (refs == null) adoptPlan.put(chunk, refs = new ArrayList<>());
                    refs.add(new SectionRef(region, section));
                }
            }
        }
        while (!adoptPlan.isEmpty() && !budget.spent()) {
            ArrayList<SectionRef> refs = adoptPlan.removeFirst();
            budget.work(1 + adoptSections(world, refs));
        }
    }

    /** A waiting section of a stored cell region. */
    private record SectionRef(LavaCells.Region region, long section) {}

    /** Chunks whose waiting sections the next budgeted calls of {@link #adopt(HostWorld, me.alex4386.typhon.core.job.StepBudget)} look at, in order. */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<ArrayList<SectionRef>> adoptPlan =
            new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>();

    /**
     * {@link #adopt(HostWorld)} for one chunk, by the thread that owns it: only sections of that chunk
     * are read. For hosts where no thread owns the whole world; {@link #pendingChunks} names the chunks.
     */
    public void adopt(HostWorld world, int chunkX, int chunkZ) {
        long chunk = Keys.column(chunkX, chunkZ);
        boolean loaded = adoptChunks.remove(chunk);
        if (!loaded && unverifiedGround.isEmpty()) return;
        verifyGround(world, false, chunk, me.alex4386.typhon.core.job.StepBudget.unlimited());
        if (pendingCells == 0) return;
        ArrayList<SectionRef> refs = new ArrayList<>();
        for (LavaCells.Region region : unadopted)
            for (long section : region.pending.keySet().toLongArray())
                if (Keys.column(Keys.sectionX(section), Keys.sectionZ(section)) == chunk) refs.add(new SectionRef(region, section));
        adoptSections(world, refs);
    }

    /** Chunks where stored lava or stored frozen ground waits to be compared with the world. */
    public void pendingChunks(java.util.function.LongConsumer chunkKeys) {
        for (long chunk : adoptChunks) chunkKeys.accept(chunk);
        for (long section : unverifiedGround) {
            long chunk = Keys.column(Keys.sectionX(section), Keys.sectionZ(section));
            if (!adoptChunks.contains(chunk)) chunkKeys.accept(chunk);
        }
    }

    private void verifyGround(HostWorld world, boolean all, long chunk, me.alex4386.typhon.core.job.StepBudget budget) {
        if (unverifiedGround.isEmpty()) return;
        for (var it = unverifiedGround.iterator(); it.hasNext() && !budget.spent(); ) {
            long section = it.nextLong();
            if (!all && Keys.column(Keys.sectionX(section), Keys.sectionZ(section)) != chunk) continue;
            if (ground.verify(section, world)) it.remove();
            budget.work(4);
        }
    }

    /**
     * Verifies the given waiting sections (one chunk's) and hands the cells of those that match to
     * their fields, in the order they froze.
     *
     * @return cells adopted or dropped: the work done
     */
    private int adoptSections(HostWorld world, ArrayList<SectionRef> refs) {
        ArrayList<Pending> ready = new ArrayList<>();
        int work = 0;
        for (SectionRef ref : refs) {
            LavaCells.Region region = ref.region();
            long section = ref.section();
            ArrayList<Pending> waiting = region.pending.get(section);
            if (waiting == null) continue; // taken up or dropped since the plan was made
            work += waiting.size();
            if (waiting.removeIf(p -> find(p.volcano, p.field) == null)) {
                int gone = region.pendingCount;
                region.pendingCount = 0;
                for (ArrayList<Pending> list : region.pending.values()) region.pendingCount += list.size();
                gone -= region.pendingCount;
                pendingCells -= gone;
                orphansDropped += gone;
                if (waiting.isEmpty()) region.pending.remove(section);
                touch(region);
                if (waiting.isEmpty()) {
                    if (region.pendingCount == 0) unadopted.remove(region);
                    continue;
                }
            }
            if (!cells.verify(section, world)) continue;
            ArrayList<Pending> list = region.pending.remove(section);
            if (list == null) continue;
            region.pendingCount -= list.size();
            ready.addAll(list);
            touch(region);
            if (region.pendingCount == 0) unadopted.remove(region);
        }
        if (ready.isEmpty()) return work;
        ready.sort(LavaCells.ORDER);
        for (Pending p : ready) {
            pendingCells--;
            LavaField field = find(p.volcano, p.field);
            if (field == null) {
                orphansDropped++;
                continue;
            }
            field.expect(p.cell, -1);
            if (!field.adopt(p.cell, p.stacked)) {
                cellsDropped++;
                field.lost(p.cell);
            }
        }
        return work;
    }

    /**
     * Call before {@link WorldStore#save()}: marks the regions whose lava changed since the last save
     * and, for a lava world used on its own, stores the clock (a world's runtime stores its own). Nothing happens without a store.
     */
    public void beforeSave() {
        for (LavaCells.Region region : dirtyScan) {
            if (!region.dirty) continue;
            region.dirty = false;
            cells.markDirty(region.key);
        }
        dirtyScan.clear();
        if (store != null && ownClock) store.world().clockS(clockS);
    }
}
