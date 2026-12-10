package me.alex4386.typhon.core.lava;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.lava.LavaCells.Pending;
import me.alex4386.typhon.core.lava.LavaField.Cell;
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
 * <li>The world's lava clock, which the warmth of frozen rock is measured on. It runs from the
 * world's first lava field on, so a world without lava has nothing to save.
 * </ul>
 *
 * With a {@link WorldStore} both tables are region layers of it and survive a restart; without one
 * they live in memory. Used from one thread at a time.
 */
public final class LavaWorld implements WorldReads.Listener {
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
    /** Whether the clock runs: the world has, or had when it was opened, lava data. */
    private boolean started;
    private long ticks, refreshTick = -1;
    private int refreshLeft;
    /** The order frozen cells froze in; above that of every stored cell. */
    long sequence;
    private int pendingCells, adoptCalls;
    private boolean adoptNow;

    /** Since this object was made: ground entries and cells dropped because the blocks no longer matched, and cells of fields that do not exist. */
    public long groundDropped, cellsDropped, orphansDropped;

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
            started = stored.length > 0 || ground.stored().length > 0;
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
        started = true;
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

    /** Physical seconds since the world's first lava; frozen rock cools on this clock. */
    public double clockS() {
        return clockS;
    }

    /**
     * Advances the world's lava clock; call once per host tick with the world's time scale. Also takes
     * up cells read from disk whose sections have loaded since. In a world that never had lava the
     * clock stands still, and nothing of it is saved.
     */
    public void advance(HostWorld world, double seconds) {
        reads.step(++ticks);
        if (started) clockS += seconds;
        if (pendingCells > 0) adopt(world);
    }

    /**
     * Reads again the tiles of terrain whose turn has come ({@link #terrainRefreshTicks}), spread over
     * the ticks of a period. Called by every field's step, on the thread that may touch its chunks;
     * the share of a tick is taken once, whoever calls.
     */
    void refreshTerrain() {
        int period = terrainRefreshTicks;
        if (period <= 0 || reads.tiles() == 0) return;
        if (refreshTick != ticks) {
            refreshTick = ticks;
            refreshLeft = Math.max(2, reads.tiles() / period + 1);
        }
        if (refreshLeft > 0) refreshLeft -= reads.refresh(ticks - period + 1, refreshLeft);
    }

    /**
     * The host loaded a column of sections (or one section of it): stored cells that waited for it
     * are taken up at the next step, and frozen lava that could not be written there is tried again.
     */
    public void columnLoaded(int cx, int cz) {
        if (pendingCells > 0) adoptNow = true;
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
     * frozen lava as it has cooled since, else ambient. Extension point for the heat field,
     * geothermal effects and succession. Reads the column if it is not cached.
     */
    public double rockTemperatureC(int x, int z) {
        Cell cell = columns.get(Keys.column(x, z));
        if (cell != null) return cell.rock < 0 ? cell.t : temperatureC(cell.frozenC, cell.slabM, cell.frozenAt, rock);
        int floor = reads.floorY(x, z, HostWorld.UNKNOWN);
        if (floor == HostWorld.UNKNOWN) return rock.ambientC;
        Ground g = groundAt(x, floor, z);
        return g == null || g == UNVERIFIED ? rock.ambientC : temperatureC(g);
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

    // ---- ground ----

    /** What can hold lava up: anything solid that is not itself shown lava. */
    static boolean ground(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER -> false;
            default -> true;
        };
    }

    double temperatureC(Ground g) {
        return temperatureC(g.frozenC, g.slabM, g.frozenAtS, rock);
    }

    /**
     * A slab of rock {@code slabM} thick that froze at {@code frozenC}, cooling into the ground below:
     * ambient + (frozenC − ambient)·erf(slab / (2√(κ t))).
     */
    double temperatureC(double frozenC, double slabM, double frozenAtS, LavaConfig config) {
        double elapsed = clockS - frozenAtS;
        if (!(elapsed > 0)) return frozenC;
        double diffusivity = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K;
        return config.ambientC + (frozenC - config.ambientC) * erf(slabM / (2 * Math.sqrt(diffusivity * elapsed)));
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
        if (!ground.verify(Keys.sectionOf(x, floorY, z), reads.world())) return UNVERIFIED;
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
        if (oldKey != newKey && ground.region(oldKey).columns.remove(local) != null) ground.markDirty(oldKey);
        LavaGround.Region region = ground.region(newKey);
        Ground g = region.columns.get(local);
        if (g == null) region.columns.put(local, g = new Ground());
        g.topY = topY;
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
     * a call in between costs nothing.
     */
    void adopt(HostWorld world) {
        if (pendingCells == 0) return;
        if (!adoptNow && ++adoptCalls < ADOPT_POLL_CALLS) return;
        adoptNow = false;
        adoptCalls = 0;
        ArrayList<Pending> ready = new ArrayList<>();
        for (int r = unadopted.size() - 1; r >= 0; r--) {
            LavaCells.Region region = unadopted.get(r);
            // verify may drop cells and empty lists: collect the sections first
            long[] sections = region.pending.keySet().toLongArray();
            for (long section : sections) {
                ArrayList<Pending> waiting = region.pending.get(section);
                if (waiting != null && waiting.removeIf(p -> find(p.volcano, p.field) == null)) {
                    int gone = region.pendingCount;
                    region.pendingCount = 0;
                    for (ArrayList<Pending> list : region.pending.values()) region.pendingCount += list.size();
                    gone -= region.pendingCount;
                    pendingCells -= gone;
                    orphansDropped += gone;
                    if (waiting.isEmpty()) region.pending.remove(section);
                    touch(region);
                    if (waiting.isEmpty()) continue;
                }
                if (!cells.verify(section, world)) continue;
                ArrayList<Pending> list = region.pending.remove(section);
                if (list == null) continue;
                region.pendingCount -= list.size();
                ready.addAll(list);
                touch(region);
            }
            if (region.pendingCount == 0) unadopted.remove(r);
        }
        if (ready.isEmpty()) return;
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
    }

    /**
     * Call before {@link WorldStore#save()}: marks the regions whose lava changed since the last save
     * and stores the clock. Nothing happens without a store.
     */
    public void beforeSave() {
        for (LavaCells.Region region : dirtyScan) {
            if (!region.dirty) continue;
            region.dirty = false;
            cells.markDirty(region.key);
        }
        dirtyScan.clear();
        if (store != null && started) store.world().clockS(clockS);
    }
}
