package me.alex4386.typhon.core.water;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.Hydrothermal;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;

import java.util.Arrays;
import java.util.function.IntSupplier;

/**
 * The groundwater of one world: a water table per column of cells, flowing downhill (Dupuit, unconfined),
 *
 * <pre>S_y ∂h/∂t = ∇·(T ∇h) + R − boiled − springs − conduits</pre>
 *
 * with the transmissivity T the hydraulic conductivity summed over the saturated depth: the kind of
 * the surface block down to {@code water.weatheredDepth}, the generic crust below it, falling off
 * with depth as the crust's permeability does.
 *
 * <p>What holds a head, in this order: surface water that is a body (a cluster of at least
 * {@code water.minBodyCells} wet 4 × 4 block cells) holds it at its surface; a flooded cave with air
 * over the water holds it at that level, one with rock over the water only from below; everything
 * else starts at an estimate from the terrain and relaxes under recharge from the biome's downfall.
 * A column whose floor was never observed keeps its estimate until it is.
 *
 * <p>The solver is explicit and in flux form: every face moves what the heads at the start of a
 * step drive, in steps no longer than the stability limit, so it conserves water exactly and its
 * steady state is that of the equation. A patch that hardly changes lengthens the time between its
 * looks and is advanced by a few steps at each; so is one that is looked at late. Patches
 * exist only where heat lies in the ground or something withdraws water. Groundwater exists in the
 * simulation only: nothing here writes a block.
 *
 * <p>The hydrothermal column operator ({@link Hydrothermal}) runs from a patch's step over the heat
 * cells under it. Used under the world lock.
 */
public final class Groundwater implements Engine, Hydrothermal.Water, Hydrothermal.Columns, SurfaceModel.Listener {
    /** What is over a column (°C): the air temperature the shallow balance uses. */
    public interface Air {
        double airC(int x, int z);
    }

    public static final double WATER_DENSITY = Hydrothermal.WATER_DENSITY;
    static final double YEAR_S = 365.25 * 86400;
    /** Specific yield where the surface material is not known. */
    public static final double UNKNOWN_YIELD = 0.1;
    /** Biome downfall where the climate of a column was never read. */
    public static final double UNKNOWN_DOWNFALL = 0.5;
    /** A patch whose heads all moved less than this (m) in a step doubles its step. */
    public static final double QUIET_M = 1e-3;
    /** Share of the explicit stability limit S_y dx² / Σ T_face a step uses. */
    static final double STABILITY = 0.5;
    static final byte MIN_RATE = -6, MAX_RATE = 40;
    /** A patch with heat under it steps at least this often (2^12 s): how late the onset of boiling can be noticed. */
    static final byte HEATED_RATE = 12;
    /** Most base steps of time a patch is advanced by in one step, however long it slept. */
    static final int STEPS_PER_LOOK = 4;
    /** A region stays in memory while its patch steps at least this often (s). */
    static final double KEEP_AWAKE_S = 86_400;
    /** A cached transmissivity is computed again when the head moved this far (m) from where it was computed. */
    static final double TRANS_M = 0.25;
    private static final byte FREE = 0, HELD = 1, FAR = 2;
    /** Whether the ground beyond an edge without a neighbouring patch exchanges water with it. Tests close the edges. */
    public boolean farField = true;
    /** {@link #QUIET_M} as used; tests that follow a patch all the way to its steady state set 0. */
    public double quietM = QUIET_M;

    /** What holds a cell's head, from its saved flags. */
    static byte fixOf(byte flags) {
        return (flags & WaterPatch.ASSUMED) != 0 ? FAR : (flags & (WaterPatch.FIXED_SURFACE | WaterPatch.FIXED_AQUIFER)) != 0 ? HELD : FREE;
    }
    private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};

    private final SurfaceModel surface;
    private final Domains domains;
    private final HeatField.DomainAt domainAt;
    private final SettingsLayer settings;
    private final HeatField heat;
    public final Hydrothermal hydrothermal;
    private final LayerStore<WaterPatch> layer;
    private IntSupplier bottomY = () -> HostWorld.UNKNOWN;
    private Air air;
    private FieldView view;

    private final Long2ObjectOpenHashMap<WaterPatch> patches = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet known = new LongOpenHashSet();
    private final LongArrayFIFOQueue toLoad = new LongArrayFIFOQueue();
    private final LongOpenHashSet wanted = new LongOpenHashSet();
    private long lastKey = Long.MIN_VALUE;
    private WaterPatch lastPatch;
    private WaterPatch[] heap = new WaterPatch[16];
    private int heapSize;
    private double clockS, lagS, skippedS;
    private long steps, cellSteps;

    // settings as of this step
    private double weatheredM = Double.NaN, initialDepthM = Double.NaN, rainMPerS = Double.NaN, reservoirM = 10;
    private int minBody = -1;
    private static final double CRUST_K = RockTable.hydraulicConductivity(BlockKind.ROCK);
    /** The depth where the crust's curve falls below the conductivity of stone, and the curve's value at 1 km. */
    private static final double CRUST_TURN_M = RockTable.depthOfConductivity(CRUST_K), CRUST_AT_1KM = RockTable.conductivityAtDepth(1000);

    // scratch
    private double[] before = new double[0], old = new double[0];
    private byte[] memo = new byte[0];
    private final LongArrayList bfs = new LongArrayList();
    private final LongOpenHashSet seen = new LongOpenHashSet();
    private WaterPatch stepping;
    private double steppingDt;
    private boolean steamed;
    private boolean anyStale;
    private int hydroWork;

    /**
     * @param heat the field whose cells the hydrothermal operator works on; null runs the groundwater alone
     * @param settings the world layer
     * @param store null keeps the groundwater in memory
     */
    public Groundwater(SurfaceModel surface, Domains domains, HeatField.DomainAt domainAt, SettingsLayer settings, HeatField heat,
                       WorldStore store) {
        this.surface = surface;
        this.domains = domains;
        this.domainAt = domainAt;
        this.settings = settings;
        this.heat = heat;
        this.hydrothermal = heat == null ? null : new Hydrothermal(heat, settings);
        this.air = surface::climateC;
        WaterLayer waterLayer = new WaterLayer(this, domains);
        if (store == null) {
            layer = LayerStore.inMemory(waterLayer);
        } else {
            layer = store.layer(waterLayer);
            // every region on disk is known and read when asked for; only those active at the last save are read now
            for (long key : layer.stored()) known.add(key);
            for (long key : layer.activeStored()) if (known.contains(key)) toLoad.enqueue(key);
        }
        surface.listen(this);
        if (heat != null) heat.onSection(this::heatAt);
    }

    /** The Y of the lowest layer of rock, where the aquifer ends; {@link HostWorld#UNKNOWN} if the world has none. */
    public void bottomY(IntSupplier bottomY) {
        this.bottomY = bottomY;
    }

    public void air(Air air) {
        this.air = air;
    }

    /** The lock-free view the shallow temperatures are written to; null: none. */
    public void view(FieldView view) {
        this.view = view;
    }

    @Override
    public String id() {
        return "water";
    }

    // ---- patches ----

    private static long key(int x, int z) {
        return Keys.region(x >> Keys.REGION_SHIFT, 0, z >> Keys.REGION_SHIFT);
    }

    /** The patch holding a block column if the groundwater has one there; reads its region if that is on disk only. */
    public WaterPatch patch(int x, int z) {
        return patch(key(x, z));
    }

    private WaterPatch patch(long key) {
        if (key == lastKey) return lastPatch;
        WaterPatch p = patches.get(key);
        if (p == null && !known.isEmpty() && known.contains(key)) p = load(key);
        else if (p != null) layer.touch(key); // read through this map: not idle to the store
        lastKey = key;
        lastPatch = p;
        return p;
    }

    private WaterPatch load(long key) {
        WaterPatch p = layer.region(key);
        if (!p.allocated()) {
            known.remove(key);
            return null;
        }
        adopt(p);
        return p;
    }

    private void adopt(WaterPatch p) {
        patches.put(p.key, p);
        patchesChanged++;
        lastKey = Long.MIN_VALUE;
        p.stale = anyStale = true;
        Arrays.fill(p.faceS, p.lastStepS);
        link(p);
        for (int d = 0; d < 4; d++) if (p.link[d] != null) p.faceS[d] = p.link[d].faceS[d ^ 1];
        p.dueS = nextDue(p.lastStepS, p.rate);
        push(p);
    }

    /** Makes the patch over a block column exist. Null where the world has no geometry there. */
    public WaterPatch claim(int x, int z) {
        long key = key(x, z);
        WaterPatch p = patch(key);
        if (p != null) return p;
        int cx = (x >> 8 << 8) + 128, cz = (z >> 8 << 8) + 128;
        ScaleDomain domain = domainAt.at(cx, cz);
        if (domain == null) return null;
        readSettings();
        p = layer.region(key);
        p.allocate(domain);
        domains.retain(domain);
        patches.put(key, p);
        patchesChanged++;
        known.add(key);
        lastKey = Long.MIN_VALUE;
        p.lastStepS = clockS;
        Arrays.fill(p.faceS, clockS);
        link(p);
        for (int d = 0; d < 4; d++) if (p.link[d] != null) p.faceS[d] = p.link[d].faceS[d ^ 1] = Math.max(clockS, p.link[d].lastStepS);
        derive(p, true);
        p.rate = baseRate(p);
        p.dueS = nextDue(clockS, p.rate);
        push(p);
        touch(p);
        return p;
    }

    private void link(WaterPatch p) {
        for (int d = 0; d < 4; d++) {
            WaterPatch nb = patches.get(Keys.region(p.px + DX[d], 0, p.pz + DZ[d]));
            p.link[d] = nb;
            if (nb != null) nb.link[d ^ 1] = p;
        }
    }

    private void unlink(WaterPatch p) {
        for (int d = 0; d < 4; d++) {
            if (p.link[d] != null) p.link[d].link[d ^ 1] = null;
            p.link[d] = null;
        }
        if (p.heapSlot >= 0) remove(p);
        patches.remove(p.key);
        patchesChanged++;
        lastKey = Long.MIN_VALUE;
    }

    private void touch(WaterPatch p) {
        p.dirty = true;
    }

    /** Counts every change to the set of patches in memory (one claimed, read or dropped). */
    private long patchesChanged;

    public long patchesChanged() {
        return patchesChanged;
    }

    /** Patches in memory. */
    public int patchCount() {
        return patches.size();
    }

    public Iterable<WaterPatch> patches() {
        return patches.values();
    }

    /** A heat section came to be: the groundwater over it has to exist and look. */
    private void heatAt(long sectionKey) {
        wanted.add(Keys.region(Keys.sectionX(sectionKey) >> Keys.REGION_SECTION_SHIFT, 0, Keys.sectionZ(sectionKey) >> Keys.REGION_SECTION_SHIFT));
    }

    // ---- what a cell is made of ----

    private void readSettings() {
        double weathered = settings.get(Settings.WATER_WEATHERED_DEPTH), depth = settings.get(Settings.WATER_INITIAL_DEPTH);
        double rain = settings.get(Settings.WATER_RAIN_MAX) / YEAR_S;
        int body = (int) settings.get(Settings.WATER_MIN_BODY_CELLS);
        reservoirM = settings.get(Settings.GEO_RESERVOIR_DEPTH);
        if (weathered == weatheredM && depth == initialDepthM && rain == rainMPerS && body == minBody) return;
        weatheredM = weathered;
        initialDepthM = depth;
        rainMPerS = rain;
        minBody = body;
        for (WaterPatch p : patches.values()) p.stale = anyStale = true;
    }

    /**
     * Conductivity summed over depth (m²/s) of the generic crust between two depths below the ground
     * ({@code toM} may be +∞): the table value of stone down to where the crust's curve falls below it,
     * that curve from there on.
     */
    static double crustTransmissivity(double fromM, double toM) {
        if (!(toM > fromM)) return 0;
        double turn = CRUST_TURN_M, sum = 0;
        if (fromM < turn) sum += CRUST_K * (Math.min(toM, turn) - fromM);
        double lo = Math.max(fromM, turn);
        if (toM > lo) sum += CRUST_AT_1KM * 1000 / 2.2 * (Math.pow(lo / 1000, -2.2) - (toM == Double.POSITIVE_INFINITY ? 0 : Math.pow(toM / 1000, -2.2)));
        return sum;
    }

    /** Depth of the aquifer's base under a surface (m): down to the bottom of the world, +∞ where the world has none. */
    private double baseDepth(GeoScale scale, double surfaceM) {
        int floor = bottomY.getAsInt();
        return floor == HostWorld.UNKNOWN ? Double.POSITIVE_INFINITY : Math.max(0, surfaceM - scale.elevationM(floor));
    }

    /** Transmissivity (m²/s, unscaled) of a column whose table is {@code depthM} below its surface. */
    double transmissivity(double kTop, double tDeep, double depthM, double baseM) {
        double weathered = Math.min(weatheredM, baseM);
        if (depthM < weathered) return kTop * (weathered - Math.max(0, depthM)) + tDeep;
        // above the turn of the crust's curve the stone between the weathered zone and the table is simply missing from tDeep
        if (depthM < CRUST_TURN_M && depthM < baseM) return Math.max(0, tDeep - CRUST_K * (depthM - weathered));
        return crustTransmissivity(depthM, baseM);
    }

    /** Recharge (m/s, unscaled): the biome's precipitation, as much of it as the ground takes in. */
    private double recharge(int x, int z, double kTop) {
        double downfall = surface.downfall(x, z);
        double rain = (downfall == downfall ? downfall : UNKNOWN_DOWNFALL) * rainMPerS;
        return rain > 0 ? rain * Math.min(1, kTop / rain) : 0;
    }

    /**
     * The head a column starts with (m above the datum): {@code water.initialDepth} below a subdued
     * copy of the terrain. How closely the table follows the terrain is the ratio of Haitjema and
     * Mitchell-Bruker (2005), R L² / (8 T d): where recharge is large against what the ground can
     * carry away over the patch the table follows the relief, where the ground is permeable it lies
     * flat at the datum.
     */
    double initialHead(double surfaceM, double rechargeMPerS, double fullTransmissivity, double patchM) {
        double f = 1;
        if (fullTransmissivity > 0 && surfaceM > 0) {
            double ratio = rechargeMPerS * patchM * patchM / (8 * fullTransmissivity * Math.max(1, surfaceM));
            f = ratio / (1 + ratio);
        }
        return Math.min(surfaceM, f * surfaceM) - initialDepthM;
    }

    /** The initial head of a column nobody holds: the estimate with the generic crust at the surface. */
    private double estimate(ScaleDomain domain, int x, int z) {
        readSettings();
        double surfaceM = domain.scale.elevationM(surface.topY(x, z, domain.scale.datumY()) + 1), base = baseDepth(domain.scale, surfaceM);
        double weathered = Math.min(weatheredM, base), tDeep = crustTransmissivity(weathered, base);
        return initialHead(surfaceM, recharge(x, z, CRUST_K), CRUST_K * weathered + tDeep, 256 * domain.scale.horizontalMetresPerBlock());
    }

    /**
     * Derives what a patch's cells are made of from the surface model, the observed kinds and the
     * settings, and which of them are held. A cell whose floor is observed for the first time is
     * seated at its initial head; every change of what is stored is booked.
     */
    private void derive(WaterPatch p, boolean fresh) {
        GeoScale scale = p.domain.scale;
        int datum = scale.datumY();
        double patchM = 256 * scale.horizontalMetresPerBlock();
        for (int c = 0; c < p.cells; c++) {
            int x = p.x(c), z = p.z(c);
            double surfaceM = scale.elevationM(surface.topY(x, z, datum) + 1), base = baseDepth(scale, surfaceM);
            double weathered = Math.min(weatheredM, base);
            int kind = p.topKind[c];
            double kTop = kind == WaterPatch.UNKNOWN_KIND ? CRUST_K : RockTable.hydraulicConductivity(kind);
            double yield = kind == WaterPatch.UNKNOWN_KIND || !(RockTable.porosity(kind) > 0) ? UNKNOWN_YIELD : RockTable.porosity(kind);
            p.surfM[c] = (float) surfaceM;
            p.kTop[c] = (float) kTop;
            p.tDeep[c] = (float) crustTransmissivity(weathered, base);
            p.recharge[c] = (float) recharge(x, z, kTop);
            boolean observed = surface.observed(x, z), assumed = (p.flags[c] & WaterPatch.ASSUMED) != 0;
            if (fresh) {
                p.yield[c] = (float) yield;
                p.inv[c] = 1 / (p.yield[c] * p.dxM * p.dxM);
                p.head[c] = initialHead(surfaceM, p.recharge[c], kTop * weathered + p.tDeep[c], patchM);
                p.flags[c] = observed ? 0 : WaterPatch.ASSUMED;
                p.fix[c] = observed ? FREE : FAR;
                if (observed) p.budget.seatedKg += mass(p, c);
                continue;
            }
            if (p.fix[c] == FREE && (float) yield != p.yield[c]) {
                // the same head in ground that holds another amount of water
                // each yield is a float, their difference is taken in double: a float difference is rounded, and the budget would not close
                p.budget.seatedKg += WATER_DENSITY * ((double) (float) yield - (double) p.yield[c]) * p.areaM2 * p.head[c];
            }
            p.yield[c] = (float) yield;
            p.inv[c] = 1 / (p.yield[c] * p.dxM * p.dxM);
            if (assumed && observed) {
                p.flags[c] &= ~WaterPatch.ASSUMED;
                p.head[c] = initialHead(surfaceM, p.recharge[c], kTop * weathered + p.tDeep[c], patchM);
            } else if (assumed) {
                p.head[c] = initialHead(surfaceM, p.recharge[c], kTop * weathered + p.tDeep[c], patchM);
            }
        }
        Arrays.fill(p.transHead, Float.NaN);
        p.transDirty = true;
        classify(p);
        for (int d = 0; d < 4; d++) {
            for (int i = 0; i < p.n; i++) {
                int c = edgeCell(p, d, i), x = p.x(c) + DX[d] * (1 << p.shift), z = p.z(c) + DZ[d] * (1 << p.shift);
                p.far[d * p.n + i] = (float) estimate(p.domain, x, z);
            }
        }
        p.stableS = stability(p);
        p.stale = false;
        touch(p);
    }

    private static int edgeCell(WaterPatch p, int d, int i) {
        return switch (d) {
            case 0 -> i * p.n;
            case 1 -> i * p.n + p.n - 1;
            case 2 -> i;
            default -> (p.n - 1) * p.n + i;
        };
    }

    private double mass(WaterPatch p, int c) {
        return WATER_DENSITY * p.yield[c] * p.areaM2 * p.head[c];
    }

    /** Decides for every cell what holds its head: surface water, a flooded cave, the estimate, or nothing. */
    private void classify(WaterPatch p) {
        GeoScale scale = p.domain.scale;
        // 4 × 4 block surface cells of the patch: 0 not looked at, 1 part of a water body, 2 not
        if (memo.length < 64 * 64) memo = new byte[64 * 64];
        Arrays.fill(memo, 0, 64 * 64, (byte) 0);
        int perSide = Math.max(1, (1 << p.shift) >> SurfaceModel.SHIFT), ox = p.px << 6, oz = p.pz << 6;
        for (int c = 0; c < p.cells; c++) {
            int x = p.x(c), z = p.z(c);
            byte flags = (byte) (p.flags[c] & (WaterPatch.ASSUMED | WaterPatch.AQUIFER_EXACT));
            byte fix = FREE;
            double level = Double.NaN;
            if ((flags & WaterPatch.ASSUMED) != 0) {
                fix = FAR;
                level = p.head[c];
            } else {
                int cx0 = ((p.px << 8) + ((c % p.n) << p.shift)) >> SurfaceModel.SHIFT, cz0 = ((p.pz << 8) + ((c / p.n) << p.shift)) >> SurfaceModel.SHIFT;
                int wet = 0;
                for (int dz = 0; dz < perSide; dz++) for (int dx = 0; dx < perSide; dx++) if (body(cx0 + dx, cz0 + dz, ox, oz)) wet++;
                if (2 * wet >= perSide * perSide) {
                    flags |= WaterPatch.FIXED_SURFACE;
                    fix = HELD;
                    // the level that was seen; where only the wet floor is known, the datum over a floor below it, one block of water elsewhere
                    level = p.lakeM[c] == p.lakeM[c] ? p.lakeM[c] : Math.max(0, scale.elevationM(surface.topY(x, z, scale.datumY()) + 2));
                } else if (p.aquiferY[c] != WaterPatch.NO_AQUIFER) {
                    level = scale.elevationM(p.aquiferY[c] + 1);
                    if ((flags & WaterPatch.AQUIFER_EXACT) != 0) {
                        flags |= WaterPatch.FIXED_AQUIFER;
                        fix = HELD;
                    } else {
                        flags |= WaterPatch.AQUIFER_FLOOR;
                    }
                }
            }
            byte was = p.fix[c];
            if (was == FREE && fix != FREE) p.budget.seatedKg -= mass(p, c);
            if (fix == HELD) p.head[c] = level;
            if (was != FREE && fix == FREE) p.budget.seatedKg += mass(p, c);
            p.fix[c] = fix;
            p.flags[c] = flags;
        }
    }

    private boolean wetCell(int cx, int cz) {
        return surface.wet((cx << SurfaceModel.SHIFT) + (SurfaceModel.CELL >> 1), (cz << SurfaceModel.SHIFT) + (SurfaceModel.CELL >> 1));
    }

    /** Whether a 4 × 4 block surface cell is part of a connected cluster of at least {@code water.minBodyCells} wet cells. */
    private boolean body(int cx, int cz, int ox, int oz) {
        int mx = cx - ox, mz = cz - oz;
        boolean inside = (mx | mz) >= 0 && mx < 64 && mz < 64;
        if (inside && memo[mz << 6 | mx] != 0) return memo[mz << 6 | mx] == 1;
        boolean is;
        if (!wetCell(cx, cz)) {
            is = false;
            if (inside) memo[mz << 6 | mx] = 2;
            return false;
        }
        bfs.clear();
        seen.clear();
        bfs.add(Keys.column(cx, cz));
        seen.add(Keys.column(cx, cz));
        for (int at = 0; at < bfs.size() && seen.size() < minBody; at++) {
            long key = bfs.getLong(at);
            int x = Keys.columnX(key), z = Keys.columnZ(key);
            for (int d = 0; d < 4 && seen.size() < minBody; d++) {
                int nx = x + DX[d], nz = z + DZ[d];
                long nk = Keys.column(nx, nz);
                if (seen.contains(nk) || !wetCell(nx, nz)) continue;
                seen.add(nk);
                bfs.add(nk);
            }
        }
        is = seen.size() >= minBody;
        // everything reached is connected to this cell: it shares the answer
        for (int i = 0; i < bfs.size(); i++) {
            long key = bfs.getLong(i);
            int x = Keys.columnX(key) - ox, z = Keys.columnZ(key) - oz;
            if ((x | z) >= 0 && x < 64 && z < 64) memo[z << 6 | x] = (byte) (is ? 1 : 2);
        }
        return is;
    }

    // ---- observations ----

    @Override
    public void surfaceChanged(int x, int z, int oldTopY, int topY) {
        if (patches.isEmpty()) return;
        WaterPatch p = patches.get(key(x, z));
        if (p != null) stale(p);
        // a body of water, and the initial heads beyond an edge, reach across patches
        int lx = x & 255, lz = z & 255, reach = Math.max(16, minBody << SurfaceModel.SHIFT);
        if (lx < reach) staleAt(x - 256, z);
        if (lx >= 256 - reach) staleAt(x + 256, z);
        if (lz < reach) staleAt(x, z - 256);
        if (lz >= 256 - reach) staleAt(x, z + 256);
    }

    private void staleAt(int x, int z) {
        WaterPatch p = patches.get(key(x, z));
        if (p != null) stale(p);
    }

    private void stale(WaterPatch p) {
        p.stale = anyStale = true;
        wake(p);
    }

    @Override
    public void climateChanged(int chunkX, int chunkZ) {
        if (patches.isEmpty()) return;
        WaterPatch p = patches.get(key(chunkX << 4, chunkZ << 4));
        if (p != null) stale(p);
    }

    /**
     * The floor of a block column was read from the world, with its kind and the water standing on
     * it. Only the column a surface cell is observed through counts; the surface model has been told already.
     */
    public void observed(int x, int z, int floorY, int water, byte surfaceKind) {
        if (patches.isEmpty() || !SurfaceModel.representative(x, z) || floorY == HostWorld.UNKNOWN) return;
        WaterPatch p = patches.get(key(x, z));
        if (p == null) return;
        float level = water > 0 ? (float) p.domain.scale.elevationM(floorY + 1 + water) : Float.NaN;
        int x0 = x & ~(SurfaceModel.CELL - 1), z0 = z & ~(SurfaceModel.CELL - 1), step = 1 << p.shift;
        boolean changed = false;
        for (int dz = 0; dz < SurfaceModel.CELL; dz += Math.min(step, SurfaceModel.CELL)) {
            for (int dx = 0; dx < SurfaceModel.CELL; dx += Math.min(step, SurfaceModel.CELL)) {
                int c = p.cell(x0 + dx, z0 + dz);
                if (!RockTable.isVoid(surfaceKind) && p.topKind[c] != surfaceKind) {
                    p.topKind[c] = surfaceKind;
                    changed = true;
                }
                if (Float.compare(p.lakeM[c], level) == 0) continue;
                p.lakeM[c] = level;
                changed = true;
            }
        }
        if (changed) stale(p);
    }

    /**
     * What a bulk read of a section found under the floors of its 256 block columns: the Y of the
     * highest water block ({@link HostWorld#UNKNOWN}: none), and whether air lies over it (an exact
     * water surface) or rock (the head is at least that high).
     */
    public void aquifers(long sectionKey, int[] waterY, boolean[] exact) {
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        WaterPatch p = patches.get(key(sx << 4, sz << 4));
        if (p == null) return;
        int size = 1 << p.shift;
        boolean changed = false;
        for (int z0 = 0; z0 < 16; z0 += size) {
            for (int x0 = 0; x0 < 16; x0 += size) {
                int best = HostWorld.UNKNOWN;
                boolean bestExact = false;
                for (int dz = 0; dz < size; dz++) {
                    for (int dx = 0; dx < size; dx++) {
                        int i = (z0 + dz) << 4 | x0 + dx;
                        if (waterY[i] == HostWorld.UNKNOWN || best != HostWorld.UNKNOWN && waterY[i] < best) continue;
                        bestExact = waterY[i] == best ? bestExact | exact[i] : exact[i];
                        best = waterY[i];
                    }
                }
                int c = p.cell((sx << 4) + x0, (sz << 4) + z0), held = p.aquiferY[c];
                boolean here = held != WaterPatch.NO_AQUIFER && held >> 4 == sy;
                if (best != HostWorld.UNKNOWN && (held == WaterPatch.NO_AQUIFER || here || best > held)) {
                    boolean wasExact = (p.flags[c] & WaterPatch.AQUIFER_EXACT) != 0;
                    if (held == best && wasExact == bestExact) continue;
                    p.aquiferY[c] = best;
                    p.flags[c] = (byte) (bestExact ? p.flags[c] | WaterPatch.AQUIFER_EXACT : p.flags[c] & ~WaterPatch.AQUIFER_EXACT);
                    changed = true;
                } else if (best == HostWorld.UNKNOWN && here) {
                    p.aquiferY[c] = WaterPatch.NO_AQUIFER; // the cave was drained
                    p.flags[c] &= ~WaterPatch.AQUIFER_EXACT;
                    changed = true;
                }
            }
        }
        if (changed) stale(p);
    }

    @Override
    public void blockChanged(int x, int y, int z) {
        // surfaces arrive through the surface model, caves through the observer
    }

    /** A bulk read: the kind of the surface block of every column of cells whose floor lies in the section. */
    @Override
    public void sectionObserved(long sectionKey, byte[] kinds) {
        if (patches.isEmpty()) return;
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        WaterPatch p = patches.get(key(sx << 4, sz << 4));
        if (p == null) return;
        int size = 1 << p.shift, half = size >> 1, datum = p.domain.scale.datumY();
        boolean changed = false;
        for (int z0 = 0; z0 < 16; z0 += size) {
            for (int x0 = 0; x0 < 16; x0 += size) {
                int x = (sx << 4) + x0 + half, z = (sz << 4) + z0 + half;
                if (!surface.observed(x, z)) continue;
                int top = surface.topY(x, z, datum);
                if (top >> 4 != sy) continue;
                byte kind = kinds[Keys.local(x, top, z)];
                if (RockTable.isVoid(kind)) continue; // the surface model is ahead of or behind this read
                int c = p.cell(x, z);
                if (p.topKind[c] == kind) continue;
                p.topKind[c] = kind;
                changed = true;
            }
        }
        if (changed) stale(p);
    }

    @Override
    public void sectionUnloaded(long sectionKey) {
        // nothing: the groundwater does not depend on loaded sections
    }

    // ---- reading ----

    /** Head of the water table at a block column (m above the datum): the patch's, else the initial estimate; NaN where the world has no geometry. */
    @Override
    public double headM(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p != null) return p.head[p.cell(x, z)];
        ScaleDomain domain = domainAt.at(x, z);
        return domain == null ? Double.NaN : estimate(domain, x, z);
    }

    private double floorM(ScaleDomain domain, int x, int z) {
        return domain.scale.elevationM(surface.topY(x, z, domain.scale.datumY()) + 1);
    }

    private ScaleDomain domainOf(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p != null ? p.domain : domainAt.at(x, z);
    }

    /** Depth of the water table under the floor of a block column (m); 0 where it stands at or over the ground, NaN where unknown. */
    public double tableDepthM(int x, int z) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null) return Double.NaN;
        return Math.max(0, floorM(domain, x, z) - headM(x, z));
    }

    /** Liquid saturation of the ground at a block: 1 well below the table, 0 well above, a ramp of {@code geo.reservoirDepth} either side of it. */
    public double saturation(int x, int y, int z) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null) return 0;
        double above = domain.scale.elevationM(y + 0.5) - headM(x, z);
        return Math.clamp(0.5 - above / (2 * reservoirM), 0, 1);
    }

    /** Boiling point of water at a block (°C): under the head of the table over it, or at the air pressure of its height above the table. */
    public double boilingPointC(int x, int y, int z) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null) return 100;
        double elevation = domain.scale.elevationM(y + 0.5), table = Math.min(headM(x, z), floorM(domain, x, z));
        return table > elevation ? WaterSaturation.boilingPointC(table - elevation, table)
                : WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(elevation));
    }

    /** The shallow state of a column: its temperature (NaN where nothing warms it), saturation and steam flux. */
    public void shallow(int x, int z, Shallow out) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        out.shallowC = Double.NaN;
        out.steamFluxKgPerM2S = 0;
        if (p != null) {
            int c = p.cell(x, z);
            out.shallowC = p.shallowC[c];
            out.steamFluxKgPerM2S = p.steamFlux[c];
        }
        double depth = tableDepthM(x, z);
        out.saturation = depth == depth ? Shallow.saturation(reservoirM, depth) : 0;
    }

    /** Temperature of the shallow ground of a column (°C), or NaN where nothing has warmed it. */
    public double shallowC(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null ? Double.NaN : p.shallowC[p.cell(x, z)];
    }

    /** Steam leaving the ground at a column (kg/m²/s). */
    public double steamFluxKgPerM2S(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null ? 0 : p.steamFlux[p.cell(x, z)];
    }

    /** Water running off at a column where the water table reaches the ground (kg/m²/s over the patch's last step): a spring. */
    public double springKgPerM2S(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null ? 0 : p.spring[p.cell(x, z)];
    }

    /** Told of a column of cells whose shallow temperature or steam changed, at a block in its middle. Called while the engine steps. */
    public interface ShallowListener {
        void shallowChanged(int x, int z);
    }

    private ShallowListener shallowListener;

    public void listen(ShallowListener listener) {
        this.shallowListener = listener;
    }

    private java.util.function.LongConsumer patchListener = key -> {};

    /** Told of the key of each patch after it stepped: its heads changed. Called while the engine steps. */
    public void onPatchStepped(java.util.function.LongConsumer listener) {
        this.patchListener = listener;
    }

    /** {@code geo.reservoirDepth}: the depth of the shallow ground (m). */
    public double reservoirDepthM() {
        readSettings();
        return reservoirM;
    }

    /** Cell flags of the column ({@link WaterPatch#FIXED_SURFACE} and the rest); 0 where no patch is. */
    public int flags(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null ? 0 : p.flags[p.cell(x, z)] & (WaterPatch.FIXED_SURFACE | WaterPatch.FIXED_AQUIFER | WaterPatch.AQUIFER_FLOOR | WaterPatch.ASSUMED);
    }

    /** Hydraulic conductivity (m/s, with the hydrothermal speed) of the ground of a column at a depth below its surface. */
    public double conductivity(int x, int z, double depthM) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        ScaleDomain domain = p != null ? p.domain : domainAt.at(x, z);
        if (domain == null) return 0;
        readSettings();
        double top = p != null ? p.kTop[p.cell(x, z)] : CRUST_K;
        return (depthM < weatheredM ? top : Math.min(CRUST_K, RockTable.conductivityAtDepth(depthM))) * domain.hydrothermalSpeed();
    }

    /**
     * Conductivity (m/s, unscaled) of the path from a depth up to the surface of a column, as a fluid
     * crossing its layers in series meets it: length over the summed resistance.
     */
    public double pathConductivity(int x, int z, double depthM) {
        if (!(depthM > 0)) return 0;
        readSettings();
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        double top = p != null ? p.kTop[p.cell(x, z)] : CRUST_K, weathered = Math.min(weatheredM, depthM);
        if (!(top > 0)) return 0;
        double resistance = weathered / top, turn = RockTable.depthOfConductivity(CRUST_K);
        if (depthM > weathered) {
            double to = Math.min(depthM, turn);
            if (to > weathered) resistance += (to - weathered) / CRUST_K;
            double lo = Math.max(weathered, turn);
            if (depthM > lo) resistance += 1000 / (RockTable.conductivityAtDepth(1000) * 4.2) * (Math.pow(depthM / 1000, 4.2) - Math.pow(lo / 1000, 4.2));
        }
        return depthM / resistance;
    }

    /**
     * Length (m) of water-filled rock below its boiling point that gas rising from a depth under a
     * column passes: the saturated part of its path, less what the last hydrothermal pass found boiling.
     */
    public double scrubLengthM(int x, int z, double depthM) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null) return 0;
        double floor = floorM(domain, x, z), table = Math.min(headM(x, z), floor);
        double wet = Math.max(0, table - (floor - depthM));
        WaterPatch p = patch(key(x, z));
        if (p != null) wet -= p.boilingM[p.cell(x, z)];
        return Math.max(0, wet);
    }

    /** Darcy flow (m³/s) from the column of cells at block column a to the adjacent one at b; 0 where they are not neighbours in one patch. */
    public double darcyM3PerS(long columnA, long columnB) {
        int xa = Keys.columnX(columnA), za = Keys.columnZ(columnA), xb = Keys.columnX(columnB), zb = Keys.columnZ(columnB);
        WaterPatch p = patch(key(xa, za));
        if (p == null || p != patch(key(xb, zb))) return 0;
        int a = p.cell(xa, za), b = p.cell(xb, zb), d = Math.abs(a - b);
        if (d != 1 && d != p.n) return 0;
        refresh(p, a);
        refresh(p, b);
        double ta = p.trans[a], tb = p.trans[b];
        if (!(ta > 0 && tb > 0)) return 0;
        return 2 * ta * tb / (ta + tb) * p.domain.hydrothermalSpeed() * (p.head[a] - p.head[b]) * p.domain.scale.volumeScale();
    }

    /**
     * Water flowing into an open conduit at a column (kg/s): Hvorslev's shape factor for a cylinder
     * of the wetted length, 2πL / ln(L/2r + √(1 + (L/2r)²)), times the conductivity at that depth and
     * the head of the table over the middle of the wetted length. The caller withdraws what it takes.
     */
    public double conduitInflowKgPerS(int x, int z, double topM, double bottomM, double radiusM) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null || !(radiusM > 0)) return 0;
        double head = headM(x, z), top = Math.min(topM, head), length = top - bottomM;
        if (!(length > 0)) return 0;
        double middle = (top + bottomM) / 2, a = length / (2 * radiusM);
        double shape = 2 * Math.PI * length / Math.log(a + Math.sqrt(1 + a * a));
        return WATER_DENSITY * shape * conductivity(x, z, floorM(domain, x, z) - middle) * (head - middle);
    }

    /**
     * Takes water out of the ground at a column: its head falls by what its storage gives. Makes the
     * patch exist. From a cell held at a water level the water comes out of that level.
     */
    public void withdrawKg(int x, int z, double kg, WaterBudget.Use use) {
        if (!(kg > 0)) return;
        WaterPatch p = claim(x, z);
        if (p == null) return;
        take(p, p.cell(x, z), kg, use);
        wake(p);
    }

    /**
     * Gives water back to the ground at a column: a pool that drains. Booked against what pools took.
     * Into a cell held at a water level the water goes into that level.
     */
    public void returnKg(int x, int z, double kg) {
        if (!(kg > 0)) return;
        WaterPatch p = claim(x, z);
        if (p == null) return;
        int c = p.cell(x, z);
        p.budget.poolsKg -= kg;
        if (p.fix[c] == HELD) p.budget.fixedKg -= kg;
        else if (p.fix[c] == FAR) p.budget.edgeKg -= kg;
        else p.head[c] += kg / (WATER_DENSITY * p.yield[c] * p.areaM2);
        touch(p);
        wake(p);
    }

    private void take(WaterPatch p, int c, double kg, WaterBudget.Use use) {
        switch (use) {
            case BOILING -> p.budget.boiledKg += kg;
            case CONDUIT -> p.budget.conduitKg += kg;
            case POOL -> p.budget.poolsKg += kg;
        }
        if (p.fix[c] == HELD) p.budget.fixedKg += kg;
        else if (p.fix[c] == FAR) p.budget.edgeKg += kg;
        else p.head[c] -= kg / (WATER_DENSITY * p.yield[c] * p.areaM2);
        touch(p);
    }

    /** The budget of the patch of that key ({@code Keys.region(x >> 8, 0, z >> 8)}), or null. */
    public WaterBudget budget(long patchKey) {
        WaterPatch p = patch(patchKey);
        return p == null ? null : p.budget;
    }

    /** Water the free cells of a patch store (kg, counted from the datum). */
    public double storedKg(WaterPatch p) {
        double sum = 0;
        for (int c = 0; c < p.cells; c++) if (p.fix[c] == FREE) sum += (double) p.yield[c] * p.head[c];
        return sum * WATER_DENSITY * p.areaM2;
    }

    /** The budgets of every patch in memory added up, and what their cells store against it: {stored, expected, flows}. */
    public double[] balanceKg() {
        WaterBudget sum = new WaterBudget();
        double stored = 0;
        for (WaterPatch p : patches.values()) {
            sum.add(p.budget);
            stored += storedKg(p);
        }
        return new double[] {stored, sum.expectedKg(), sum.flowsKg()};
    }

    public WaterBudget totalBudget() {
        WaterBudget sum = new WaterBudget();
        for (WaterPatch p : patches.values()) sum.add(p.budget);
        return sum;
    }

    // ---- stepping ----

    @Override
    public void step(double clockS, StepBudget stepBudget) {
        this.clockS = clockS;
        readSettings();
        while (!toLoad.isEmpty() && !stepBudget.spent()) {
            long key = toLoad.dequeueLong();
            if (!patches.containsKey(key)) load(key);
            stepBudget.work(StepBudget.SAMPLE);
        }
        if (!wanted.isEmpty()) {
            for (long key : wanted) {
                WaterPatch p = claim(Keys.regionX(key) << 8, Keys.regionZ(key) << 8);
                if (p != null) wake(p);
            }
            wanted.clear();
        }
        if (anyStale) {
            // what was learned of the ground since the last step counts from now on, whenever the patch is due
            anyStale = false;
            for (WaterPatch p : patches.values()) {
                if (!p.stale) continue;
                if (stepBudget.spent()) {
                    anyStale = true;
                    continue;
                }
                derive(p, false);
                wake(p);
                stepBudget.work(1 + (p.cells >> 4));
            }
        }
        while (heapSize > 0 && heap[0].dueS <= clockS && !stepBudget.spent()) {
            WaterPatch p = heap[0];
            double dt = p.stepS();
            step(p, Math.max(p.dueS, Math.floor(clockS / dt) * dt));
            patchListener.accept(p.key);
            stepBudget.work(1 + (p.cells >> 6) + hydroWork);
            sift(p);
        }
        lagS = heapSize > 0 && heap[0].dueS < clockS ? clockS - heap[0].dueS : 0;
    }

    private static double nextDue(double afterS, int rate) {
        double dt = Math.scalb(1.0, rate);
        return (Math.floor(afterS / dt) + 1) * dt;
    }

    /** The patch looks again at its base step: something changed that it has to follow. */
    private void wake(WaterPatch p) {
        if (p.heapSlot < 0) return;
        byte base = baseRate(p);
        if (p.rate > base) p.rate = base;
        double due = nextDue(Math.max(p.lastStepS, clockS - p.stepS()), p.rate);
        if (due < p.dueS) {
            p.dueS = due;
            sift(p);
        }
    }

    private byte baseRate(WaterPatch p) {
        double sigma = p.domain.hydrothermalSpeed();
        double dt = sigma > 0 ? p.stableS / sigma : Double.POSITIVE_INFINITY;
        byte heated = heatedRate(p);
        if (!(dt < Double.POSITIVE_INFINITY)) return p.heated ? heated : MAX_RATE;
        byte rate = (byte) Math.clamp(Math.getExponent(dt), MIN_RATE, MAX_RATE);
        return p.heated && rate > heated ? heated : rate;
    }

    /** {@link #HEATED_RATE} on the clock of a patch whose transport runs faster than the world's. */
    private static byte heatedRate(WaterPatch p) {
        double sigma = p.domain.hydrothermalSpeed();
        return (byte) Math.clamp(HEATED_RATE - (sigma > 1 ? Math.getExponent(sigma) : 0), MIN_RATE, MAX_RATE);
    }

    /** Brings the cached transmissivity of a cell up to its head. */
    private void refresh(WaterPatch p, int c) {
        double h = p.head[c];
        if (Math.abs(h - p.transHead[c]) <= TRANS_M) return; // false for NaN: computed
        double surfaceM = p.surfM[c];
        p.trans[c] = (float) transmissivity(p.kTop[c], p.tDeep[c], surfaceM - Math.min(h, surfaceM), baseDepth(p.domain.scale, surfaceM));
        p.transHead[c] = (float) h;
        p.transDirty = true;
    }

    private void step(WaterPatch p, double t1) {
        if (p.stale) derive(p, false);
        double sigma = p.domain.hydrothermalSpeed();
        // A patch that lengthened its step because nothing moved is advanced by at most four base steps
        // of each longer one: in a steady state the rest changes nothing, and nothing is booked for it.
        double whole = t1 - p.lastStepS, most = STEPS_PER_LOOK * Math.scalb(1.0, baseRate(p)), span = Math.min(whole, most);
        // a patch at its base step that is looked at late loses the rest: said in the statistics
        if (whole > most && p.rate <= baseRate(p)) skippedS += whole - most;
        int cells = p.cells, n = p.n;
        if (before.length < cells) before = new double[cells];
        System.arraycopy(p.head, 0, before, 0, cells);
        if (span > 0 && sigma > 0) {
            double[] head = p.head;
            double stable = p.stableS = stability(p), rain = 0, time = span * sigma;
            // explicit steps no longer than the stability limit: every face moves what the heads at the
            // start of the step drive, so the steady state is that of the equation and no water is lost
            int parts = stable < Double.POSITIVE_INFINITY ? Math.max(1, (int) Math.ceil(time / stable)) : 1;
            double part = time / parts;
            if (old.length < cells) old = new double[cells];
            float[] gx = p.gx, gz = p.gz, recharge = p.recharge, yield = p.yield;
            byte[] fix = p.fix;
            double[] old = this.old;
            for (int k = 0; k < parts; k++) {
                System.arraycopy(head, 0, old, 0, cells);
                for (int c = 0; c < cells; c++) {
                    if (fix[c] == FREE && recharge[c] != 0) {
                        head[c] += recharge[c] * part / yield[c];
                        rain += recharge[c] * part;
                    }
                    double g = gx[c];
                    if (g != 0) flux(p, c, c + 1, g * (old[c] - old[c + 1]) * part);
                    g = gz[c];
                    if (g != 0) flux(p, c, c + n, g * (old[c] - old[c + n]) * part);
                }
            }
            p.budget.rainKg += rain * WATER_DENSITY * p.areaM2;
            for (int d = 0; d < 4; d++) {
                WaterPatch nb = p.link[d];
                double since = Math.min(t1 - p.faceS[d], most);
                if (nb == null) {
                    if (since > 0 && farField) beyond(p, d, since * sigma);
                    p.faceS[d] = t1;
                } else if (p.rate > nb.rate || p.rate == nb.rate && (d & 1) == 0) {
                    if (since > 0) exchange(p, nb, d, since);
                    p.faceS[d] = nb.faceS[d ^ 1] = t1;
                }
            }
            // a flooded cave under rock holds the head up; the ground surface lets what rises above it run off
            double raised = 0, seeped = 0;
            GeoScale scale = p.domain.scale;
            for (int c = 0; c < cells; c++) {
                if (p.fix[c] != FREE) continue;
                if ((p.flags[c] & WaterPatch.AQUIFER_FLOOR) != 0) {
                    double level = scale.elevationM(p.aquiferY[c] + 1);
                    if (head[c] < level) {
                        raised += (level - head[c]) * p.yield[c];
                        head[c] = level;
                    }
                }
                if (head[c] > p.surfM[c]) {
                    seeped += (head[c] - p.surfM[c]) * p.yield[c];
                    p.spring[c] = (float) ((head[c] - p.surfM[c]) * p.yield[c] * WATER_DENSITY / span);
                    head[c] = p.surfM[c];
                } else if (p.spring[c] != 0) {
                    p.spring[c] = 0;
                }
            }
            p.budget.fixedKg += raised * WATER_DENSITY * p.areaM2;
            p.budget.springKg += seeped * WATER_DENSITY * p.areaM2;
        }
        double limit = span > 0 ? hydrothermal(p, span) : Double.POSITIVE_INFINITY;
        double moved = 0;
        for (int c = 0; c < cells; c++) moved = Math.max(moved, Math.abs(p.head[c] - before[c]));
        p.moved = moved;
        p.lastStepS = t1;
        steps++;
        cellSteps += cells;
        byte base = baseRate(p);
        if (limit < Double.POSITIVE_INFINITY) base = (byte) Math.clamp(Math.min(base, Math.getExponent(limit)), MIN_RATE, MAX_RATE);
        // a patch that hardly moves doubles its step; one that moves goes back to its base step
        if (moved < quietM && !steamed && limit == Double.POSITIVE_INFINITY && span > 0) {
            byte longest = p.heated ? heatedRate(p) : MAX_RATE;
            p.rate = (byte) Math.min(Math.max(p.rate, base) + 1, Math.max(longest, base));
        } else {
            p.rate = base;
        }
        p.dueS = nextDue(t1, p.rate);
        touch(p);
    }

    /**
     * The longest explicit step a patch may take (s, at hydrothermal speed 1): half of what would
     * make a cell give away in one step all that its faces can carry, S dx² / Σ T_face. Works out the
     * transmissivity of the faces on the way; both only when a cell's transmissivity changed.
     */
    private double stability(WaterPatch p) {
        int cells = p.cells, n = p.n;
        for (int c = 0; c < cells; c++) refresh(p, c);
        if (!p.transDirty) return p.stableS;
        float[] trans = p.trans, gx = p.gx, gz = p.gz;
        byte[] fix = p.fix;
        for (int c = 0; c < cells; c++) {
            double t = trans[c], other;
            gx[c] = c % n + 1 < n && (fix[c] == FREE || fix[c + 1] == FREE) && t > 0 && (other = trans[c + 1]) > 0 ? (float) (2 * t * other / (t + other)) : 0;
            gz[c] = c + n < cells && (fix[c] == FREE || fix[c + n] == FREE) && t > 0 && (other = trans[c + n]) > 0 ? (float) (2 * t * other / (t + other)) : 0;
        }
        double stable = Double.POSITIVE_INFINITY;
        for (int c = 0; c < cells; c++) {
            if (fix[c] != FREE) continue;
            double sum = gx[c] + gz[c] + (c % n > 0 ? gx[c - 1] : 0) + (c >= n ? gz[c - n] : 0);
            if (sum > 0) stable = Math.min(stable, STABILITY / (sum * p.inv[c]));
        }
        p.transDirty = false;
        return stable;
    }

    /**
     * Water crossing the face between two cells of a patch: {@code volume} (m³ per unit of volume
     * scale) is the face's transmissivity × the difference of the heads at the start of the step ×
     * the time, the face being as wide as the cells are apart.
     */
    private void flux(WaterPatch p, int a, int b, double volume) {
        if (volume == 0) return;
        byte fa = p.fix[a], fb = p.fix[b];
        if (fa == FREE) p.head[a] -= volume * p.inv[a];
        else book(p, fa, volume);
        if (fb == FREE) p.head[b] += volume * p.inv[b];
        else book(p, fb, -volume);
    }

    /** Water that a held cell gave to the free cells of its patch ({@code volume} in m³ per unit of volume scale; negative: took). */
    private void book(WaterPatch p, byte fix, double volume) {
        double kg = volume * WATER_DENSITY * p.domain.scale.volumeScale();
        if (fix == HELD) p.budget.fixedKg += kg;
        else p.budget.edgeKg += kg;
    }

    /** The edge of a patch without a neighbour: the ground beyond stays at its initial head. */
    private void beyond(WaterPatch p, int d, double time) {
        double cell = p.dxM * p.dxM;
        for (int i = 0; i < p.n; i++) {
            int c = edgeCell(p, d, i);
            if (p.fix[c] != FREE) continue;
            double t = p.trans[c], difference = p.far[d * p.n + i] - p.head[c];
            if (!(t > 0) || difference == 0) continue;
            double ca = p.yield[c] * cell, q = t * difference * time, most = 0.5 * Math.abs(difference) * ca;
            if (q > most) q = most;
            else if (q < -most) q = -most;
            p.head[c] += q / ca;
            book(p, FAR, q);
        }
    }

    /**
     * Exchanges water across the edge of {@code a} towards {@code d} with its neighbour {@code b} for
     * {@code span} seconds. Each side has its own cells, speed and scale: where the cells differ in
     * size, the finer side's cells are paired with the coarser cell they touch.
     */
    private void exchange(WaterPatch a, WaterPatch b, int d, double span) {
        double sa = a.domain.hydrothermalSpeed(), sb = b.domain.hydrothermalSpeed();
        if (!(sa > 0 && sb > 0)) return;
        int shift = Math.min(a.shift, b.shift), fine = 256 >> shift;
        double va = a.domain.scale.volumeScale(), vb = b.domain.scale.volumeScale();
        double width = Math.min(Math.min(a.dxM, b.dxM) * va, Math.min(a.dxM, b.dxM) * vb), apart = (a.dxM + b.dxM) / 2;
        double moved = 0, most = 0;
        for (int f = 0; f < fine; f++) {
            int ia = edgeCell(a, d, f << shift >> a.shift), ib = edgeCell(b, d ^ 1, f << shift >> b.shift);
            byte fa = a.fix[ia], fb = b.fix[ib];
            if (fa != FREE && fb != FREE) continue;
            double difference = a.head[ia] - b.head[ib];
            if (difference == 0) continue;
            refresh(b, ib);
            double ta = a.trans[ia] * sa, tb = b.trans[ib] * sb;
            if (!(ta > 0 && tb > 0)) continue;
            double q = 2 * ta * tb / (ta + tb) * difference / apart * width * span; // m³
            double ca = a.yield[ia] * a.areaM2, cb = b.yield[ib] * b.areaM2;
            double cap = 0.5 * Math.abs(difference) * (fa != FREE ? cb : fb != FREE ? ca : ca * cb / (ca + cb));
            if (q > cap) q = cap;
            else if (q < -cap) q = -cap;
            double kg = q * WATER_DENSITY;
            if (fa == FREE) {
                a.head[ia] -= q / ca;
                if (fb == FREE) a.budget.faceKg -= kg;
                else if (fb == HELD) a.budget.fixedKg -= kg;
                else a.budget.edgeKg -= kg;
            }
            if (fb == FREE) {
                b.head[ib] += q / cb;
                most = Math.max(most, Math.abs(q / cb));
                if (fa == FREE) b.budget.faceKg += kg;
                else if (fa == HELD) b.budget.fixedKg += kg;
                else b.budget.edgeKg += kg;
            }
            moved += Math.abs(q);
        }
        if (moved != 0) touch(b);
        if (most >= quietM) wake(b);
    }

    /** Runs the hydrothermal operator over the chunks of the patch that hold heat. Returns the step it asks for (s). */
    private double hydrothermal(WaterPatch p, double span) {
        steamed = false;
        hydroWork = 0;
        long cellsBefore = hydrothermal == null ? 0 : hydrothermal.cells;
        boolean heated = false;
        double limit = Double.POSITIVE_INFINITY;
        if (hydrothermal != null && heat.minSectionY() <= heat.maxSectionY()) {
            stepping = p;
            steppingDt = span;
            for (int cz = 0; cz < 16; cz++) {
                for (int cx = 0; cx < 16; cx++) {
                    int sx = (p.px << 4) + cx, sz = (p.pz << 4) + cz, bit = cz << 4 | cx;
                    boolean was = (p.hot[bit >> 6] & 1L << bit) != 0;
                    double asked = Double.NaN;
                    if (heat.holdsColumn(sx, sz)) {
                        heated = true;
                        asked = hydrothermal.chunk(sx, sz, span, this, this);
                    }
                    if (asked == asked) {
                        p.hot[bit >> 6] |= 1L << bit;
                        limit = Math.min(limit, asked);
                    } else if (was) {
                        p.hot[bit >> 6] &= ~(1L << bit);
                        clear(p, sx, sz);
                    }
                }
            }
            stepping = null;
            hydroWork = (int) Math.min(Integer.MAX_VALUE >> 1, (hydrothermal.cells - cellsBefore) >> 6);
        }
        p.heated = heated;
        return limit;
    }

    /** The heat under a chunk went quiet: its columns are no longer warmed and give off no steam. */
    private void clear(WaterPatch p, int sx, int sz) {
        int size = 1 << p.shift;
        for (int z = sz << 4; z < (sz << 4) + 16; z += size) {
            for (int x = sx << 4; x < (sx << 4) + 16; x += size) {
                int c = p.cell(x, z);
                p.steamFlux[c] = 0;
                p.boilingM[c] = 0;
                if (p.shallowC[c] != p.shallowC[c]) continue;
                p.shallowC[c] = Float.NaN;
                publish(p, c, Float.NaN);
                if (shallowListener != null) shallowListener.shallowChanged(x, z);
            }
        }
    }

    /** What the hydrothermal operator found in one column of cells. */
    @Override
    public void column(int x, int z, double steamKg, double condensedTopKg, double boilingM, double topC, double topWPerM2K, double areaM2) {
        WaterPatch p = stepping;
        if (p == null || p.key != key(x, z)) return;
        int c = p.cell(x, z);
        double perM2S = 1 / (areaM2 * steppingDt);
        p.steamFlux[c] = (float) (steamKg * perM2S);
        p.boilingM[c] = (float) boilingM;
        if (steamKg > 0) {
            take(p, c, steamKg, WaterBudget.Use.BOILING);
            steamed = true;
        }
        float shallow = Float.NaN;
        if (topC == topC && heat.covered(x, z)) {
            shallow = (float) topC; // under lava the ground gives nothing to the air
        } else if (topC == topC) {
            double transfer = surface.wet(x, z) ? HeatField.WATER_W_PER_M2K : HeatField.AIR_W_PER_M2K;
            double boil = WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(p.surfM[c]));
            shallow = (float) Shallow.temperatureC(topC, topWPerM2K, transfer, air.airC(x, z), (condensedTopKg + steamKg) * perM2S, boil);
        }
        boolean changed = Float.compare(shallow, p.shallowC[c]) != 0;
        if (changed) {
            p.shallowC[c] = shallow;
            publish(p, c, shallow);
        }
        if (shallowListener != null && (changed || steamKg > 0)) shallowListener.shallowChanged(x, z);
    }

    private void publish(WaterPatch p, int c, float shallowC) {
        if (view == null) return;
        int x0 = (p.px << 8) + ((c % p.n) << p.shift), z0 = (p.pz << 8) + ((c / p.n) << p.shift), size = Math.max(SurfaceModel.CELL, 1 << p.shift);
        for (int dz = 0; dz < size; dz += SurfaceModel.CELL) for (int dx = 0; dx < size; dx += SurfaceModel.CELL) view.shallowC(x0 + dx, z0 + dz, shallowC);
    }

    // ---- the due heap: by time, then by key ----

    private static boolean before(WaterPatch a, WaterPatch b) {
        return a.dueS < b.dueS || a.dueS == b.dueS && a.key < b.key;
    }

    private void push(WaterPatch p) {
        if (heapSize == heap.length) heap = Arrays.copyOf(heap, heapSize * 2);
        p.heapSlot = heapSize;
        heap[heapSize++] = p;
        up(p.heapSlot);
    }

    private void remove(WaterPatch p) {
        int slot = p.heapSlot;
        WaterPatch moved = heap[--heapSize];
        heap[heapSize] = null;
        p.heapSlot = -1;
        if (moved == p) return;
        heap[slot] = moved;
        moved.heapSlot = slot;
        sift(moved);
    }

    private void sift(WaterPatch p) {
        up(p.heapSlot);
        down(p.heapSlot);
    }

    private void up(int slot) {
        WaterPatch p = heap[slot];
        while (slot > 0) {
            int parent = (slot - 1) >> 1;
            if (!before(p, heap[parent])) break;
            heap[slot] = heap[parent];
            heap[slot].heapSlot = slot;
            slot = parent;
        }
        heap[slot] = p;
        p.heapSlot = slot;
    }

    private void down(int slot) {
        WaterPatch p = heap[slot];
        for (int child; (child = 2 * slot + 1) < heapSize; slot = child) {
            if (child + 1 < heapSize && before(heap[child + 1], heap[child])) child++;
            if (!before(heap[child], p)) break;
            heap[slot] = heap[child];
            heap[slot].heapSlot = slot;
        }
        heap[slot] = p;
        p.heapSlot = slot;
    }

    // ---- saving ----

    @Override
    public void beforeSave() {
        for (WaterPatch p : patches.values()) {
            if (!p.dirty) continue;
            p.dirty = false;
            layer.markDirty(p.key);
        }
    }

    /** Call after the store dropped idle regions from memory: their patches leave the engine until they are asked for again. */
    public void afterSave() {
        for (var it = patches.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            WaterPatch p = it.next().getValue();
            if (layer.ifLoaded(p.key) == p) continue;
            for (int d = 0; d < 4; d++) {
                if (p.link[d] != null) p.link[d].link[d ^ 1] = null;
                p.link[d] = null;
            }
            if (p.heapSlot >= 0) remove(p);
            it.remove();
            patchesChanged++;
        }
        lastKey = Long.MIN_VALUE;
    }

    boolean keep(WaterPatch p) {
        return p.allocated() && (p.heated || p.stale || p.stepS() <= KEEP_AWAKE_S);
    }

    @Override
    public EngineStats stats() {
        int active = 0, quiet = 0, assumed = 0;
        for (WaterPatch p : patches.values()) {
            if (p.stepS() <= KEEP_AWAKE_S) active += p.cells;
            else quiet += p.cells;
            for (int c = 0; c < p.cells; c++) if (p.fix[c] == FAR) assumed++;
        }
        return new EngineStats(0, 0, active, quiet, lagS, skippedS, 0, assumed);
    }

    public long steps() {
        return steps;
    }

    public long cellSteps() {
        return cellSteps;
    }

    /** The time the next patch is due, or +∞ when nothing is scheduled. */
    public double nextDueS() {
        return heapSize == 0 ? Double.POSITIVE_INFINITY : heap[0].dueS;
    }
}
