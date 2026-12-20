package me.alex4386.typhon.core.water;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.GroundStructure;
import me.alex4386.typhon.core.physics.Aquifer;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.Hydrothermal;
import me.alex4386.typhon.core.heat.QuartzSolubility;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.stress.StressCells;

import java.util.Arrays;
import java.util.function.IntSupplier;

/**
 * The groundwater of one world: a water table per column of cells, flowing downhill (Dupuit, unconfined),
 *
 * <pre>S_y ∂h/∂t = ∇·(T ∇h) + R − boiled − springs − conduits</pre>
 *
 * with the transmissivity T the hydraulic conductivity summed over the saturated depth: the kind of
 * the surface block down to {@code water.weatheredDepth}, the generic crust below it, falling off
 * with depth as the crust's permeability does. Where the ground has a structure
 * ({@link GroundStructure}) it changes that: lava rock and conduit breccia replace the rock's own
 * conductivity over their depth, fractures projected from {@code stress.cells} add to it along their
 * planes (so a face along a fault's strike carries more than one across it), minerals seal it, and a
 * frozen dike across a face holds water back in series with the ground.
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

    /** Lava rock in the world, as the deposit ledger keeps it ({@code deposit.ground}). */
    @FunctionalInterface
    public interface Deposits {
        /**
         * @param out filled with the Y of the top block of the lava rock of a column and of the floor block under it
         * @return 1 where there is lava rock, 0 where there is none listed, −1 where it is not known yet
         */
        int lavaRock(int x, int z, int[] out);
    }

    /** What the gas left in the ground of a column: scrubbed sulfur (kg of S per m²) and the acid dose of its air (ppm·s). */
    public interface Gas {
        double sulfurKgPerM2(int x, int z);

        double acidDosePpmS(int x, int z);
    }

    /**
     * A sealed cap that boiling water under it threw out (Browne &amp; Lawless 2001).
     *
     * @param x,z the column of its focus; {@code y} the block of the ground there
     * @param focusDepthM depth of the top of the cell whose pressure lifted the cap, below the ground (m)
     * @param craterRadiusM radius of the crater at the ground (m)
     * @param rimM thickness of the debris apron from one to two crater radii (m)
     * @param overpressurePa the fluid's pressure over hydrostatic at the focus
     */
    public record Explosion(int x, int y, int z, double focusDepthM, double craterRadiusM, double rimM, double overpressurePa) {}

    public static final double WATER_DENSITY = Hydrothermal.WATER_DENSITY;
    static final double YEAR_S = 365.25 * 86400;
    /**
     * Dose of acid gas (ppm·s) that turns 1 − 1/e of the rock's feldspar to clay: {@code alteration =
     * 1 − exp(−dose / D)}. A calibration (flag): albite in acid (Palandri &amp; Kharaka 2004, acid
     * mechanism: log k = −10.16 mol/m²/s at 25 °C, E = 65.0 kJ/mol, n(H+) = 0.457; verify) at 100 °C,
     * the ground of a steaming field, and pH 2, the condensate of acid-sulfate ground, dissolves at
     * 1.6e-9 mol/m²/s; grains of 1 mm hold 1.7 mol of albite per m² of their surface (100 cm³/mol), so
     * they go in about 1e9 s (30 years). The dose that stands for those years is taken at 10 ppm of
     * acid gas in the air over the ground, the order of steaming ground: 1e10 ppm·s.
     */
    public static final double ALTERATION_DOSE_PPM_S = 1e10;
    /** Density of native sulfur (kg/m³): what scrubbed sulfur fills of the pores. */
    static final double SULFUR_DENSITY = 2070;
    /**
     * A column's conductivity is worked out again when the open share of its pores (1 − seal), or the
     * share of its rock not turned to clay, moved by this much of itself since: 1 %, far inside what a
     * conductivity is known to (a limit, flagged). A seal that closes or opens whole always counts.
     */
    static final double RESTRUCTURE_SHARE = 0.01;
    /**
     * Slope of the walls of a hydrothermal explosion crater: the angle of repose of the loose debris
     * that falls back, 35° (flag). So the crater's radius is its focus depth / tan 35°, 1.4 times it:
     * Browne &amp; Lawless (2001) give craters 5 m to 2 km across from foci down to about 450 m (verify).
     */
    public static final double CRATER_WALL_RAD = Math.toRadians(35);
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
    private Deposits deposits = (x, z, out) -> -1;
    private Gas gas;
    private java.util.function.Consumer<Explosion> explosions = e -> {};
    /** Since construction: hydrothermal explosions, and silica dropped in the ground (kg). */
    public long explosionCount;
    public double silicaDroppedKg;
    private StressCells stress;
    /** Columns of cells (by the block of their origin) whose failed cells changed: their fractures are projected again, in this order. */
    private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet broken = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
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
    private final GroundStructure structure = new GroundStructure(), other = new GroundStructure();
    private final double[] breaks = new double[GroundStructure.MAX_BREAKS], fractured = new double[3];
    private final int[] lavaRock = new int[2];
    private final LongArrayList bfs = new LongArrayList();
    private final LongOpenHashSet seen = new LongOpenHashSet();
    private WaterPatch stepping;
    private double steppingDt;
    private boolean steamed;
    private boolean anyStale;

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

    /** Where the lava rock of the world is read from. */
    public void deposits(Deposits deposits) {
        this.deposits = deposits;
    }

    /** The surface's infiltration capacity at a column (m/s), {@link SurfaceInfiltration}; NaN where none is known. */
    @FunctionalInterface
    public interface SurfaceCapacity {
        double mPerS(int x, int z);
    }

    private SurfaceCapacity surfaceCapacity = (x, z) -> Double.NaN;

    /**
     * Where the surface's infiltration capacity is read from (products P26b): recharge takes no more than it, as the
     * lahars' runoff takes the rain beyond it. Read when a cell's recharge is worked out, not followed as the surface ages
     * (flag).
     */
    public void surfaceCapacity(SurfaceCapacity capacity) {
        this.surfaceCapacity = capacity == null ? (x, z) -> Double.NaN : capacity;
    }

    /**
     * The failed cells fractures are projected from: a column is projected again whenever a cell of
     * it changes, at the next step.
     */
    public void stress(StressCells cells) {
        this.stress = cells;
        cells.listen((x, y, z) -> broken.add(Keys.column(x, z)));
    }

    public void air(Air air) {
        this.air = air;
    }

    /** What the gas left in the ground: its sulfur seals pores, its acid alters the rock ({@link #gasChanged}). */
    public void gas(Gas gas) {
        this.gas = gas;
    }

    /** Told of every hydrothermal explosion, as it happens: the crater's blocks and the event are the listener's. */
    public void explosions(java.util.function.Consumer<Explosion> explosions) {
        this.explosions = explosions;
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
        fractures(p);
    }

    /**
     * Queues every cell of a patch read or made while failed rock may lie under it for projection
     * again: fractures that broke while it was not in memory, or that a save left unprojected (the
     * queue of {@link #project} is not saved), reach its cells this way.
     */
    private void fractures(WaterPatch p) {
        if (stress == null || !stress.anyIn(p.x(0), p.z(0))) return;
        fracturing.addLast(p); // its cells are queued within the step budget: a patch has up to 65536
    }

    /** Patches whose cells wait to be queued for projection ({@link #fractures}), and the next cell of the first. */
    private final java.util.ArrayDeque<WaterPatch> fracturing = new java.util.ArrayDeque<>();
    private int fracturingAt;

    /** Queues the cells {@link #fractures} named for projection, a row of a patch at a time while the budget lasts. */
    private void queueFractures(StepBudget budget) {
        while (!fracturing.isEmpty() && !budget.spent()) {
            WaterPatch p = fracturing.peekFirst();
            int end = Math.min(p.cells, fracturingAt + p.n);
            for (int c = fracturingAt; c < end; c++) broken.add(Keys.column(p.x(c), p.z(c)));
            budget.work(end - fracturingAt);
            fracturingAt = end;
            if (fracturingAt == p.cells) {
                fracturing.pollFirst();
                fracturingAt = 0;
            }
        }
    }

    /** Makes the patch over a block column exist. Null where the world has no geometry there. */
    public WaterPatch claim(int x, int z) {
        long key = key(x, z);
        WaterPatch p = patch(key);
        if (p != null) return p;
        if (claiming != null && claiming.key == key) {
            // the patch the step derives within its budget is wanted now: it is finished here
            p = claiming;
            claiming = null;
        } else {
            p = unclaimed(key);
            if (p == null) return null;
        }
        derive(p, true, null); // up to its edges, which register derives with its neighbours linked
        return register(p);
    }

    /** A patch heat reached, derived within the step budget before it is claimed ({@link #register}); null when none. */
    private WaterPatch claiming;

    /** A new patch over a region, allocated and not yet derived or known to the field. Null where the world has no geometry. */
    private WaterPatch unclaimed(long key) {
        int cx = (Keys.regionX(key) << 8) + 128, cz = (Keys.regionZ(key) << 8) + 128;
        ScaleDomain domain = domainAt.at(cx, cz);
        if (domain == null) return null;
        readSettings();
        WaterPatch p = layer.region(key);
        p.allocate(domain);
        domains.retain(domain);
        p.derivePhase = p.deriveAt = 0;
        return p;
    }

    /** Makes a patch whose cells are derived (all but its edges and stability, which need its neighbours) part of the field. */
    private WaterPatch register(WaterPatch p) {
        link(p, true);
        derive(p, true, null);
        return registered(p);
    }

    /**
     * The patch being claimed goes on within the budget: its cells, then, linked into the field, its
     * edges and stability ({@link #register} in pieces). True when it is part of the field; it steps
     * from then on, never half derived.
     */
    private boolean claimOn(StepBudget budget) {
        WaterPatch p = claiming;
        if (p.derivePhase < 2) {
            // once linked its cells are seated: a derive started again (a change of the settings, or of the
            // ground near it) derives them as those of any patch, and seats none of them twice
            derive(p, patches.get(p.key) != p, budget);
            if (p.derivePhase < 2) return false;
        }
        if (patches.get(p.key) != p) {
            link(p, true);
            if (budget.spent()) return false;
        }
        if (!derive(p, true, budget)) return false;
        claiming = null;
        registered(p);
        return true;
    }

    /** Puts a patch into the field and links it with its neighbours (the first half of {@link #register}). */
    private void link(WaterPatch p, boolean fresh) {
        long key = p.key;
        patches.put(key, p);
        patchesChanged++;
        known.add(key);
        lastKey = Long.MIN_VALUE;
        p.lastStepS = clockS;
        Arrays.fill(p.faceS, clockS);
        link(p);
        for (int d = 0; d < 4; d++) if (p.link[d] != null) p.faceS[d] = p.link[d].faceS[d ^ 1] = Math.max(clockS, p.link[d].lastStepS);
    }

    /** A derived patch begins to step (the second half of {@link #register}). */
    private WaterPatch registered(WaterPatch p) {
        p.rate = baseRate(p);
        p.dueS = nextDue(clockS, p.rate);
        push(p);
        touch(p);
        fractures(p);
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
    void heatAt(long sectionKey) {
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
        for (WaterPatch p : patches.values()) {
            p.stale = anyStale = true;
            p.derivePhase = p.deriveAt = 0;
        }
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

    // ---- the column with a structure ----

    /** Conductivity of the rock's own at a depth below the surface (m/s, unscaled): the kind down to the weathered depth, the crust's curve below. */
    private double rockK(double kTop, double depthM) {
        return depthM < weatheredM ? kTop : Math.min(CRUST_K, RockTable.conductivityAtDepth(depthM));
    }

    /** The rock's own conductivity summed over depths (m²/s): as {@link #transmissivity}, between any two depths. */
    private double rockT(double kTop, double fromM, double toM, double baseM) {
        double weathered = Math.min(weatheredM, baseM);
        toM = Math.min(toM, baseM);
        fromM = Math.max(0, fromM);
        if (!(toM > fromM)) return 0;
        double sum = 0;
        if (fromM < weathered) sum += kTop * (Math.min(toM, weathered) - fromM);
        if (toM > weathered) sum += crustTransmissivity(Math.max(fromM, weathered), toM);
        return sum;
    }

    /** Resistance of the rock's own to flow straight up between two depths (s): ∫ dz / K. */
    private double rockR(double kTop, double fromM, double toM) {
        fromM = Math.max(0, fromM);
        if (!(toM > fromM)) return 0;
        double r = 0;
        if (fromM < weatheredM) r += (Math.min(toM, weatheredM) - fromM) / kTop;
        double lo = Math.max(fromM, weatheredM);
        if (toM > lo) {
            double to = Math.min(toM, CRUST_TURN_M);
            if (to > lo) r += (to - lo) / CRUST_K;
            double from = Math.max(lo, CRUST_TURN_M);
            if (toM > from) r += 1000 / (CRUST_AT_1KM * 4.2) * (Math.pow(toM / 1000, 4.2) - Math.pow(from / 1000, 4.2));
        }
        return r;
    }

    /**
     * Conductivity summed over depths (m²/s, unscaled) of a column with a structure, in a direction:
     * piece by piece between the depths where the structure changes.
     */
    private double structuredT(GroundStructure s, double kTop, double fromM, double toM, double baseM, int dir) {
        fromM = Math.max(0, fromM);
        toM = Math.min(toM, baseM);
        if (!(toM > fromM)) return 0;
        double surface = s.surfaceM, sum = 0, a = fromM;
        int n = s.breaks(surface - fromM, surface - toM, breaks);
        for (int i = 0; i <= n; i++) {
            double b = i < n ? surface - breaks[i] : toM, middle = surface - (b < Double.POSITIVE_INFINITY ? (a + b) / 2 : a + 1);
            double r = s.replaced(middle, dir), f = s.fracture(middle, dir), alt = s.alteredAt(middle);
            double piece = (r == r ? r * (b - a) : rockT(kTop, a, b, baseM)) + (f > 0 ? f * (b - a) : 0);
            // clay beside the rock along the layer, and the pores the minerals filled
            if (alt > 0 && b < Double.POSITIVE_INFINITY) piece = (1 - alt) * piece + alt * GroundStructure.CLAY_K * (b - a);
            sum += piece * (1 - s.sealAt(middle));
            a = b;
        }
        return sum;
    }

    /** Samples of the midpoint rule over a piece of the crust's curve with fractures beside it. */
    private static final int CURVE_SAMPLES = 16;

    /** Resistance (s) of a column with a structure to flow straight up from a depth to its surface. */
    private double structuredR(GroundStructure s, double kTop, double depthM) {
        double surface = s.surfaceM, sum = 0, a = 0;
        int n = s.breaks(surface, surface - depthM, breaks);
        for (int i = 0; i <= n; i++) {
            double b = i < n ? surface - breaks[i] : depthM, middle = surface - (a + b) / 2;
            double r = s.replaced(middle, GroundStructure.UP), f = s.fracture(middle, GroundStructure.UP), piece;
            if (r == r) piece = (b - a) / (r + f);
            else if (!(f > 0)) piece = rockR(kTop, a, b);
            else piece = fracturedR(kTop, f, a, b);
            // clay in series with the rock, and the pores the minerals filled
            double alt = s.alteredAt(middle), open = 1 - s.sealAt(middle);
            if (alt > 0) piece = (1 - alt) * piece + alt * (b - a) / GroundStructure.CLAY_K;
            if (!(open > 0)) return Double.POSITIVE_INFINITY;
            sum += piece / open;
            a = b;
        }
        return sum;
    }

    /** ∫ dz / (K_rock + K_fracture) between two depths: closed form where the rock's is constant, the midpoint rule in log depth on the curve. */
    private double fracturedR(double kTop, double f, double a, double b) {
        double sum = 0;
        double[] cuts = {a, Math.max(a, Math.min(b, weatheredM)), Math.max(a, Math.min(b, Math.max(weatheredM, CRUST_TURN_M))), b};
        for (int i = 0; i < 3; i++) {
            double u = cuts[i], v = cuts[i + 1];
            if (!(v > u)) continue;
            if (i < 2) {
                sum += (v - u) / ((i == 0 ? kTop : CRUST_K) + f);
                continue;
            }
            double lu = Math.log(u), step = (Math.log(v) - lu) / CURVE_SAMPLES;
            for (int k = 0; k < CURVE_SAMPLES; k++) {
                double lo = Math.exp(lu + k * step), hi = Math.exp(lu + (k + 1) * step);
                sum += (hi - lo) / (RockTable.conductivityAtDepth(Math.sqrt(lo * hi)) + f);
            }
        }
        return sum;
    }

    /** The structure of a cell into the scratch, or null if it has none that acts on its column. */
    private GroundStructure structured(WaterPatch p, int c, GroundStructure into) {
        return p.structured(c) ? p.structure(c, into) : null;
    }

    /** Transmissivity (m²/s, unscaled) of a cell's column from a depth down, in a direction. */
    private double cellT(WaterPatch p, int c, double depthM, int dir) {
        double base = baseDepth(p.domain.scale, p.surfM[c]);
        GroundStructure s = structured(p, c, other);
        return s == null ? transmissivity(p.kTop[c], p.tDeep[c], depthM, base) : structuredT(s, p.kTop[c], depthM, Double.POSITIVE_INFINITY, base, dir);
    }

    /** Conductivity (m/s, unscaled) of a cell's ground at an elevation, in a direction. */
    private double cellK(WaterPatch p, int c, double elevationM, int dir) {
        double depth = p.surfM[c] - elevationM, rock = rockK(p.kTop[c], depth);
        GroundStructure s = structured(p, c, other);
        return s == null ? rock : s.k(elevationM, dir, rock);
    }

    /**
     * Transmissivity (m²/s) of the face between cell a of {@code pa} and cell b of {@code pb}, b on the
     * positive side along {@code dir}, from the harmonic mean of their columns' (as the cells give it,
     * any speed or scale on it). A frozen dike the face crosses (stored on a) holds back the part of the
     * saturated column below its tip: in series with the ground, at the conductivity at the table or the
     * tip (flagged: one conductivity for the column below the tip). What lies above its tip passes.
     */
    private double faceT(WaterPatch pa, int a, WaterPatch pb, int b, int dir, double harmonic, double dxM) {
        float dam = dir == GroundStructure.X ? pa.damX[a] : pa.damZ[a];
        if (!(dam > 0) || !(harmonic > 0)) return harmonic;
        double top = dir == GroundStructure.X ? pa.damTopX[a] : pa.damTopZ[a];
        if (top != top) top = Double.POSITIVE_INFINITY;
        double ha = Math.min(pa.head[a], pa.surfM[a]), hb = Math.min(pb.head[b], pb.surfM[b]), table = Math.min(ha, hb);
        double over = 0;
        if (top < table) {
            // what passes over the tip, in the same measure as the harmonic mean given
            double ta = cellT(pa, a, pa.surfM[a] - ha, dir), tb = cellT(pb, b, pb.surfM[b] - hb, dir);
            double ua = ta - cellT(pa, a, pa.surfM[a] - top, dir), ub = tb - cellT(pb, b, pb.surfM[b] - top, dir);
            double full = ta > 0 && tb > 0 ? 2 * ta * tb / (ta + tb) : 0, up = ua > 0 && ub > 0 ? 2 * ua * ub / (ua + ub) : 0;
            over = full > 0 ? harmonic * up / full : 0;
        }
        double at = Math.min(top, table) - 1e-3, ka = cellK(pa, a, at, dir), kb = cellK(pb, b, at, dir);
        double k = ka > 0 && kb > 0 ? 2 * ka * kb / (ka + kb) : 0;
        return over + (harmonic - over) * GroundStructure.damFactor(dam, k, dxM);
    }

    /**
     * Recharge (m/s, unscaled): the biome's precipitation, as much of it as the ground takes in: no more than the ground's
     * conductivity, nor than the surface's infiltration capacity where one is known ({@link #surfaceCapacity}).
     */
    double recharge(int x, int z, double kTop) {
        double downfall = surface.downfall(x, z);
        double rain = (downfall == downfall ? downfall : UNKNOWN_DOWNFALL) * rainMPerS;
        double cap = surfaceCapacity.mPerS(x, z);
        double k = cap >= 0 ? Math.min(kTop, cap) : kTop;
        return rain > 0 ? rain * Math.min(1, k / rain) : 0;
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
        p.derivePhase = p.deriveAt = 0;
        while (!derive(p, fresh, null)) ;
    }

    /**
     * {@link #derive(WaterPatch, boolean)} within a budget (null: to the end): the cells a row at a time,
     * then the estimates past its edges, then its edges, bodies and stability. A cell is derived whole
     * when it is reached; the patch counts as derived (not {@code stale}) only when every phase is done.
     *
     * @return whether the derive is done
     */
    private boolean derive(WaterPatch p, boolean fresh, StepBudget budget) {
        GeoScale scale = p.domain.scale;
        if (p.derivePhase == 0) {
            int datum = scale.datumY();
            double patchM = 256 * scale.horizontalMetresPerBlock();
            for (int c = p.deriveAt; c < p.cells; c++) {
                // a cell at a time: a cell whose surface is estimated looks for the nearest observed one, which can cost tens of µs
                if (budget != null && c > p.deriveAt) {
                    budget.work(1);
                    if (budget.spent()) {
                        p.deriveAt = c;
                        return false;
                    }
                }
                int x = p.x(c), z = p.z(c);
                double surfaceM = scale.elevationM(surface.topY(x, z, datum) + 1), base = baseDepth(scale, surfaceM);
                double weathered = Math.min(weatheredM, base);
                int kind = p.topKind[c];
                double kTop = kind == WaterPatch.UNKNOWN_KIND ? CRUST_K : RockTable.hydraulicConductivity(kind);
                double yield = kind == WaterPatch.UNKNOWN_KIND || !(RockTable.porosity(kind) > 0) ? UNKNOWN_YIELD : RockTable.porosity(kind);
                p.surfM[c] = (float) surfaceM;
                p.kTop[c] = (float) kTop;
                p.tDeep[c] = (float) crustTransmissivity(weathered, base);
                lava(p, c, x, z, surfaceM, scale);
                p.recharge[c] = (float) recharge(x, z, infiltrationK(p, c));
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
                    // seated now, as its flag says: the derive may end in a later step, and a save between writes the flags,
                    // from which a load takes what holds the cell (the classification after may hold it again)
                    if (p.fix[c] == FAR) {
                        p.fix[c] = FREE;
                        p.budget.seatedKg += mass(p, c);
                    }
                } else if (assumed) {
                    p.head[c] = initialHead(surfaceM, p.recharge[c], kTop * weathered + p.tDeep[c], patchM);
                }
            }
            if (budget != null) budget.work(1);
            p.derivePhase = 1;
            p.deriveAt = 0;
            if (budget != null && budget.spent()) return false;
        }
        if (p.derivePhase == 1) {
            for (int e = p.deriveAt; e < 4 * p.n; e++) {
                if (budget != null && e > p.deriveAt && (e & 63) == 0) {
                    budget.work(64);
                    if (budget.spent()) {
                        p.deriveAt = e;
                        return false;
                    }
                }
                int d = e / p.n, i = e % p.n;
                int c = edgeCell(p, d, i), x = p.x(c) + DX[d] * (1 << p.shift), z = p.z(c) + DZ[d] * (1 << p.shift);
                p.far[d * p.n + i] = (float) estimate(p.domain, x, z);
            }
            p.derivePhase = 2;
            p.deriveAt = 0;
            if (budget != null) {
                budget.work(64);
                if (budget.spent()) return false;
            }
        }
        // the edges and the stability read the neighbours: a patch being claimed waits here until it is part of the field
        if (patches.get(p.key) != p) return false;
        // the rest a row of cells at a time where it goes cell by cell, each pass whole where it does not
        if (p.derivePhase == 2) {
            if (!rows(p, budget, this::edge)) return false;
            Arrays.fill(p.transHead, Float.NaN);
            p.transDirty = true;
            p.derivePhase = 3;
            if (budget != null && budget.spent()) return false;
        }
        if (p.derivePhase == 3) {
            classify(p);
            p.derivePhase = 4;
            if (budget != null) {
                budget.work(1 + (p.cells >> 4));
                if (budget.spent()) return false;
            }
        }
        if (p.derivePhase == 4) {
            if (!rows(p, budget, this::refresh)) return false;
            p.derivePhase = 5;
            if (budget != null && budget.spent()) return false;
        }
        p.stableS = stabilityRefreshed(p);
        if (budget != null) budget.work(1 + (p.cells >> 5));
        p.derivePhase = p.deriveAt = 0;
        p.stale = false;
        touch(p);
        return true;
    }

    /**
     * The lava rock of a cell from {@code deposit.ground}. The lava field forgets a flow once it is cold;
     * the cell keeps it while the ground is not below its top (digging takes off what is gone; ash on
     * it buries it).
     */
    private void lava(WaterPatch p, int c, int x, int z, double surfaceM, GeoScale scale) {
        int known = deposits.lavaRock(x, z, lavaRock);
        if (known > 0 && lavaRock[0] > lavaRock[1]) {
            p.lavaTop[c] = (float) scale.elevationM(lavaRock[0] + 1);
            p.lavaBase[c] = (float) scale.elevationM(lavaRock[1] + 1);
        } else if (p.lavaTop[c] > surfaceM) {
            p.lavaTop[c] = (float) surfaceM;
        }
        if (!(p.lavaTop[c] > p.lavaBase[c])) p.lavaTop[c] = p.lavaBase[c] = Float.NaN;
    }

    /**
     * Which cells hold the edge of their flow: a neighbour has no lava rock up to this one's base (none,
     * or a lower flow). The front's rubble runs through such a cell (flagged: at the size of a cell).
     */
    private interface CellPass {
        void cell(WaterPatch p, int c);
    }

    /**
     * A pass over the cells of a patch from {@code p.deriveAt}, a row at a time while the budget
     * lasts (null: to the end). True when the last row is done; {@code p.deriveAt} is then 0.
     */
    private static boolean rows(WaterPatch p, StepBudget budget, CellPass pass) {
        int n = p.n;
        for (int c = p.deriveAt; c < p.cells; ) {
            if (budget != null && c > p.deriveAt && budget.spent()) {
                p.deriveAt = c;
                return false;
            }
            int end = Math.min(p.cells, c + n);
            for (; c < end; c++) pass.cell(p, c);
            if (budget != null) budget.work(n);
        }
        p.deriveAt = 0;
        return true;
    }

    /** Whether a cell's lava rock ends at its side: a neighbour's lava rock is not over its base. */
    private void edge(WaterPatch p, int c) {
        int n = p.n;
        p.lavaEdge[c] = false;
        float base = p.lavaBase[c];
        if (base != base) return;
        int cx = c % n, cz = c / n;
        for (int d = 0; d < 4 && !p.lavaEdge[c]; d++) {
            int nx = cx + DX[d], nz = cz + DZ[d];
            double top;
            if (nx >= 0 && nx < n && nz >= 0 && nz < n) {
                top = p.lavaTop[nz * n + nx];
            } else {
                int bx = p.x(c) + DX[d] * (1 << p.shift), bz = p.z(c) + DZ[d] * (1 << p.shift);
                WaterPatch nb = p.link[d];
                if (nb != null && nb.allocated()) {
                    top = nb.lavaTop[nb.cell(bx, bz)];
                } else {
                    int known = deposits.lavaRock(bx, bz, lavaRock);
                    if (known < 0) continue;
                    top = known > 0 ? p.domain.scale.elevationM(lavaRock[0] + 1) : Double.NaN;
                }
            }
            p.lavaEdge[c] = !(top > base);
        }
    }

    /** What the ground takes in from the top (m/s, unscaled): the vertical conductivity just under its surface. */
    private double infiltrationK(WaterPatch p, int c) {
        GroundStructure s = structured(p, c, structure);
        return s == null ? p.kTop[c] : s.k(p.surfM[c] - 1e-3, GroundStructure.UP, p.kTop[c]);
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
        // a derive under way starts again: what changed may be in the rows it already did
        if (p.stale) p.derivePhase = p.deriveAt = 0;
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

    /**
     * Water the ground of a column can take before its table reaches the ground (kg): the drained pores
     * between the two. Infinite in a cell held at a water level, and where no patch holds the column
     * yet (nothing is known to bound it).
     */
    public double roomKg(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || !p.allocated()) return Double.POSITIVE_INFINITY;
        int c = p.cell(x, z);
        if (p.fix[c] != FREE) return Double.POSITIVE_INFINITY;
        return WATER_DENSITY * p.yield[c] * p.areaM2 * Math.max(0, p.surfM[c] - p.head[c]);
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

    /** Told of the key of each patch after it stepped: its heads changed. Called while the engine steps. Listeners add up. */
    public void onPatchStepped(java.util.function.LongConsumer listener) {
        this.patchListener = this.patchListener.andThen(listener);
    }

    /** The side of the groundwater's cells at a block column (blocks); 0 where no patch holds it. */
    public int cellBlocks(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || !p.allocated() ? 0 : 1 << p.shift;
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
        double top = p != null ? p.kTop[p.cell(x, z)] : CRUST_K, rock = rockK(top, depthM);
        GroundStructure s = p != null ? structured(p, p.cell(x, z), structure) : null;
        if (s != null) {
            // what flows into a hole: the mean of the two horizontal directions
            double elevation = s.surfaceM - depthM;
            rock = (s.k(elevation, GroundStructure.X, rock) + s.k(elevation, GroundStructure.Z, rock)) / 2;
        }
        return rock * domain.hydrothermalSpeed();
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
        GroundStructure s = p != null ? structured(p, p.cell(x, z), structure) : null;
        if (s != null) {
            double r = structuredR(s, top, depthM);
            return r > 0 && r < Double.POSITIVE_INFINITY ? depthM / r : 0;
        }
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
        int dir = d == 1 ? GroundStructure.X : GroundStructure.Z, lo = Math.min(a, b), hi = Math.max(a, b);
        double ta = dir == GroundStructure.X ? p.trans[a] : p.transZ[a], tb = dir == GroundStructure.X ? p.trans[b] : p.transZ[b];
        if (!(ta > 0 && tb > 0)) return 0;
        double face = faceT(p, lo, p, hi, dir, 2 * ta * tb / (ta + tb), p.dxM);
        return face * p.domain.hydrothermalSpeed() * (p.head[a] - p.head[b]) * p.domain.scale.volumeScale();
    }

    /** Most samples of the ground a conduit crosses (numerical, flagged): one a block row, graded longer with depth past that many rows. */
    public static final int CONDUIT_SAMPLES = 64;
    /** Most block rows of one sample whose conductivity is read for its mean (numerical, a cost): each stands for those under it. */
    static final int CONDUIT_ROWS_READ = 4;

    /**
     * The saturated ground a conduit crosses at a column, from {@code topM} (its vent) down to {@code bottomM}: its wetted
     * length, under the water table, in samples of whole block rows. Up to {@link #CONDUIT_SAMPLES} rows, one a row; past that
     * the k-th of n samples ends at (k / n)² of the rows, at least a row each, so that the rows near the table, where the water
     * meets a shallow magma, are each their own (as {@code ConduitPressure} grades its steps). Each holds its depth under the
     * vent, the mean conductivity of its rows (the water flows across them side by side into the conduit) and the table's head
     * over its middle ({@link Aquifer}). The conduit's own pressure decides what flows in. Null where nothing is wetted or the
     * column has no ground yet.
     */
    public Aquifer conduitAquifer(int x, int z, double topM, double bottomM) {
        ScaleDomain domain = domainOf(x, z);
        if (domain == null) return null;
        double head = headM(x, z), top = Math.min(topM, head), length = top - bottomM;
        if (!(length > 0)) return null;
        double block = domain.scale.metresPerBlock(), floor = floorM(domain, x, z);
        int rows = (int) Math.max(1, Math.ceil(length / block)), n = Math.min(rows, CONDUIT_SAMPLES);
        double[] depth = new double[n], len = new double[n], k = new double[n], over = new double[n];
        int from = 0;
        for (int i = 0; i < n; i++) {
            double share = (double) (i + 1) / n;
            int to = i == n - 1 ? rows : Math.max(from + 1, Math.min(rows - (n - 1 - i), (int) Math.round(rows * share * share)));
            double upper = top - from * block, lower = Math.max(bottomM, top - to * block), middle = 0.5 * (upper + lower);
            // the rows' mean, read at most CONDUIT_ROWS_READ of them evenly over a long sample (numerical: the cost)
            double sum = 0, weight = 0;
            int stride = Math.max(1, (to - from + CONDUIT_ROWS_READ - 1) / CONDUIT_ROWS_READ);
            for (int row = from; row < to; row += stride) {
                int end = Math.min(to, row + stride);
                double a = top - row * block, b = Math.max(bottomM, top - end * block);
                if (!(a > b)) continue;
                sum += conductivity(x, z, floor - (top - (row + 0.5) * block)) * (a - b);
                weight += a - b;
            }
            depth[i] = topM - middle;
            len[i] = upper - lower;
            k[i] = weight > 0 ? sum / weight : conductivity(x, z, floor - middle);
            over[i] = head - middle;
            from = to;
        }
        return new Aquifer(depth, len, k, over);
    }

    /**
     * Takes water out of the ground at a column: its head falls by what its storage gives. From a cell
     * held at a water level the water comes out of that level. Where the column's patch does not exist
     * yet, the step claims it within its budget, as a patch heat reached, and the water is taken then
     * ({@link #takeOwed}): deriving a patch whole here stalled the tick of the caller (a conduit's
     * aquifer inflow) by milliseconds.
     */
    public void withdrawKg(int x, int z, double kg, WaterBudget.Use use) {
        if (!(kg > 0)) return;
        long key = key(x, z);
        WaterPatch p = patch(key);
        if (p == null) {
            wanted.add(key);
            owed.computeIfAbsent(Keys.column(x, z), k -> new double[WaterBudget.Use.values().length])[use.ordinal()] += kg;
            return;
        }
        take(p, p.cell(x, z), kg, use);
        wake(p);
    }

    /** Water withdrawn at columns whose patch was still to be claimed, by column and use (kg). */
    private final Long2ObjectOpenHashMap<double[]> owed = new Long2ObjectOpenHashMap<>();

    /**
     * Takes the water owed where its patch is claimed now. Where the claim found no geometry the water
     * is dropped, as a withdrawal where no patch can be has always been: nothing holds it.
     */
    private void takeOwed(StepBudget budget) {
        if (owed.isEmpty()) return;
        for (var it = owed.long2ObjectEntrySet().fastIterator(); it.hasNext() && !budget.spent(); ) {
            var e = it.next();
            int x = Keys.columnX(e.getLongKey()), z = Keys.columnZ(e.getLongKey());
            long key = key(x, z);
            WaterPatch p = patch(key);
            if (p == null) {
                if (wanted.contains(key) || claiming != null && claiming.key == key) continue;
                it.remove();
                continue;
            }
            double[] kg = e.getValue();
            int c = p.cell(x, z);
            for (WaterBudget.Use use : WaterBudget.Use.values()) if (kg[use.ordinal()] > 0) take(p, c, kg[use.ordinal()], use);
            wake(p);
            it.remove();
            budget.work(1);
        }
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
        // regions are read and inflated on the store's writer; those read are taken up while the budget lasts
        layer.takeRead(toLoad, patches::containsKey, this::load, stepBudget);
        // the patches heat reached are claimed while the budget lasts, each derived whole; the rest wait for the next step
        // (a patch is derived a row at a time before it is claimed: nothing steps a half-built patch)
        while ((claiming != null || !wanted.isEmpty()) && !stepBudget.spent()) {
            if (claiming == null) {
                long key = wanted.iterator().nextLong();
                wanted.remove(key);
                stepBudget.work(1);
                WaterPatch p = patch(key);
                if (p != null) {
                    wake(p);
                    continue;
                }
                claiming = unclaimed(key);
                if (claiming == null) continue;
            }
            WaterPatch p = claiming;
            if (!claimOn(stepBudget)) break;
            wake(p);
        }
        takeOwed(stepBudget);
        queueFractures(stepBudget);
        while (!broken.isEmpty() && stress != null && !stepBudget.spent()) {
            long column = broken.firstLong();
            int x = Keys.columnX(column), z = Keys.columnZ(column);
            long key = key(x, z);
            if (patch(key) == null) {
                // the patch under it is claimed first, derived within the budget as those heat reached; the column waits
                if (claiming == null) {
                    claiming = unclaimed(key);
                    if (claiming == null) {
                        broken.removeFirstLong(); // no geometry there: nothing to project into
                        continue;
                    }
                } else if (claiming.key != key) {
                    break; // another claim goes on first
                }
                if (!claimOn(stepBudget)) break;
            }
            broken.removeFirstLong();
            project(x, z);
            stepBudget.work(StepBudget.SAMPLE);
        }
        if (anyStale) {
            // what was learned of the ground since the last step counts from now on, whenever the patch is due
            anyStale = false;
            for (WaterPatch p : patches.values()) {
                if (!p.stale) continue;
                // the patch whose step goes on is derived again when its step is done
                if (heads != null && heads.p == p || p == claiming) {
                    anyStale = true;
                    continue;
                }
                // a row at a time; a patch half derived goes on in the next step
                if (stepBudget.spent() || !derive(p, false, stepBudget)) {
                    anyStale = true;
                    continue;
                }
                wake(p);
            }
        }
        blasts(stepBudget);
        // a patch whose sub-steps of the heads did not fit goes on first, a sub-step at a time; no other patch steps meanwhile
        if (heads != null) {
            WaterPatch p = heads.p;
            if (!heads(stepBudget)) {
                lagS = clockS - p.dueS;
                return;
            }
            patchListener.accept(p.key);
            sift(p);
        }
        // a patch whose hydrothermal pass did not fit goes on first, chunk by chunk; no other patch steps meanwhile
        if (sweep != null) {
            WaterPatch p = sweep.p;
            if (!sweep(stepBudget)) {
                lagS = clockS - p.dueS;
                return;
            }
            patchListener.accept(p.key);
            sift(p);
        }
        while (heapSize > 0 && heap[0].dueS <= clockS && !stepBudget.spent()) {
            WaterPatch p = heap[0];
            double dt = p.stepS();
            stepBudget.work(1 + (p.cells >> 6));
            // a derive the budget cut off is finished before the patch steps (one not begun waits for the stale pass, as before)
            if (p.stale && !derive(p, false, stepBudget)) break;
            if (!step(p, Math.max(p.dueS, Math.floor(clockS / dt) * dt), stepBudget)) break;
            patchListener.accept(p.key);
            sift(p);
        }
        // a blast of this step goes on with what is left
        blasts(stepBudget);
        lagS = heapSize > 0 && heap[0].dueS < clockS ? clockS - heap[0].dueS : 0;
    }

    // ---- the structure of the ground ----

    /**
     * Projects the failed cells of a column ({@code stress.cells}) onto its water cell: each adds the
     * conductivity of one fracture by the cubic law along its plane ({@link GroundStructure#fractureK}),
     * its aperture its slip times the dilation and its opening while it gapes ({@link GroundStructure#apertureM}). The sum over the failed cells is spread
     * over the elevations from the lowest to the highest of them (flagged: the rock between failed
     * cells of one column counts as broken, at their mean), so the transmissivity along the column is
     * what the cells add. The stress cells are the heat grid's, the water cells too: one column each.
     */
    private void project(int x, int z) {
        WaterPatch p = claim(x, z);
        if (p == null) return;
        int c = p.cell(x, z), size = 1 << p.shift;
        GeoScale scale = p.domain.scale;
        double dx = p.dxM;
        double[] span = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0};
        fractured[0] = fractured[1] = fractured[2] = 0;
        stress.column(Math.floorDiv(x, size) * size, Math.floorDiv(z, size) * size, (bx, y, bz, cell) -> {
            double bottom = scale.elevationM(y), top = scale.elevationM(y + 1), dy = top - bottom;
            double aperture = GroundStructure.apertureM(cell.shearSlipM, cell.openingM, cell.open);
            if (!(aperture > 0)) return;
            GroundStructure.fractureK(aperture, cell.strikeRad(), cell.dipRad(), dx, dy, dy, fractured);
            span[2] += GroundStructure.fracturePoreM3(aperture, cell.strikeRad(), cell.dipRad(), dx, dy);
            span[0] = Math.min(span[0], bottom);
            span[1] = Math.max(span[1], top);
        });
        double height = span[1] - span[0];
        if (!(height > 0) && p.fracTop[c] != p.fracTop[c]) return; // nothing before, nothing now
        // new damage reopens sealed ground: the pores the fractures added in the seal's span are open
        double grown = (height > 0 ? span[2] : 0) - p.fracPore[c];
        if (grown != 0 && p.poreM3[c] == p.poreM3[c] && height > 0) {
            double overlap = Math.min(span[1], p.sealTop(c)) - Math.max(span[0], p.sealBottom(c));
            if (overlap > 0) p.poreM3[c] = (float) Math.max(0, p.poreM3[c] + grown * Math.min(1, overlap / height));
        }
        p.fracPore[c] = (float) (height > 0 ? span[2] : 0);
        if (grown != 0) reseal(p, c);
        if (height > 0) {
            p.fracTop[c] = (float) span[1];
            p.fracBottom[c] = (float) span[0];
            p.fracX[c] = (float) (fractured[0] / height);
            p.fracZ[c] = (float) (fractured[1] / height);
            p.fracUp[c] = (float) (fractured[2] / height);
        } else {
            p.fracTop[c] = p.fracBottom[c] = Float.NaN;
            p.fracX[c] = p.fracZ[c] = p.fracUp[c] = 0;
        }
        restructured(p, c);
    }

    /** The structure of a cell changed: its transmissivity, its faces and what it takes in are worked out again. */
    private void restructured(WaterPatch p, int c) {
        p.transHead[c] = Float.NaN;
        p.transDirty = true;
        p.stableS = 0; // looked at soon: its stable step is worked out again then
        readSettings();
        if (!p.stale) p.recharge[c] = (float) recharge(p.x(c), p.z(c), infiltrationK(p, c));
        touch(p);
        wake(p);
    }

    /**
     * A volcanic conduit, frozen or not, is breccia from its top to its bottom (elevations, m): every
     * water cell whose middle is within its radius of the vent, and the vent's own.
     */
    public void breccia(int x, int z, double radiusM, double topM, double bottomM) {
        if (!(topM > bottomM)) return;
        WaterPatch first = claim(x, z);
        if (first == null) return;
        int size = 1 << first.shift;
        double r = Math.max(0, radiusM) / first.domain.scale.horizontalMetresPerBlock();
        int lo = (int) Math.floor(r) + size;
        for (int bz = Math.floorDiv(z - lo, size) * size; bz <= z + lo; bz += size) {
            for (int bx = Math.floorDiv(x - lo, size) * size; bx <= x + lo; bx += size) {
                boolean own = bx <= x && x < bx + size && bz <= z && z < bz + size;
                if (!own && Math.hypot(bx + size / 2.0 - (x + 0.5), bz + size / 2.0 - (z + 0.5)) > r) continue;
                WaterPatch p = claim(bx, bz);
                if (p == null) continue;
                int c = p.cell(bx, bz);
                p.brecciaTop[c] = (float) (p.brecciaTop[c] == p.brecciaTop[c] ? Math.max(p.brecciaTop[c], topM) : topM);
                p.brecciaBottom[c] = (float) (p.brecciaBottom[c] == p.brecciaBottom[c] ? Math.min(p.brecciaBottom[c], bottomM) : bottomM);
                restructured(p, c);
            }
        }
    }

    /**
     * A frozen dike: massive rock of {@code resistanceS} (its thickness over its conductivity, s) along
     * its trace from (x0, z0) to (x1, z1) in blocks, up to its tip at {@code topM}. Every face between
     * two water cells whose middles lie on either side of the trace holds water back.
     */
    public void dam(double x0, double z0, double x1, double z1, double resistanceS, double topM) {
        if (!(resistanceS > 0)) return;
        WaterPatch first = claim((int) Math.floor(x0), (int) Math.floor(z0));
        if (first == null) return;
        int size = 1 << first.shift;
        int i0 = Math.floorDiv((int) Math.floor(Math.min(x0, x1)), size) - 1, i1 = Math.floorDiv((int) Math.floor(Math.max(x0, x1)), size) + 1;
        int j0 = Math.floorDiv((int) Math.floor(Math.min(z0, z1)), size) - 1, j1 = Math.floorDiv((int) Math.floor(Math.max(z0, z1)), size) + 1;
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                double cx = i * size + size / 2.0, cz = j * size + size / 2.0;
                if (crosses(cx, cz, cx + size, cz, x0, z0, x1, z1)) dam(i * size, j * size, GroundStructure.X, resistanceS, topM);
                if (crosses(cx, cz, cx, cz + size, x0, z0, x1, z1)) dam(i * size, j * size, GroundStructure.Z, resistanceS, topM);
            }
        }
    }

    /** Whether segment a–b crosses segment c–d (touching at an end of c–d counts, at an end of a–b not). */
    private static boolean crosses(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        double d1 = side(cx, cz, dx, dz, ax, az), d2 = side(cx, cz, dx, dz, bx, bz);
        double d3 = side(ax, az, bx, bz, cx, cz), d4 = side(ax, az, bx, bz, dx, dz);
        return d1 * d2 < 0 && d3 * d4 <= 0;
    }

    private static double side(double ax, double az, double bx, double bz, double px, double pz) {
        return (bx - ax) * (pz - az) - (bz - az) * (px - ax);
    }

    private void dam(int x, int z, int dir, double resistanceS, double topM) {
        WaterPatch p = claim(x, z);
        if (p == null) return;
        int c = p.cell(x, z);
        if (dir == GroundStructure.X) {
            p.damX[c] += (float) resistanceS;
            p.damTopX[c] = (float) (p.damTopX[c] == p.damTopX[c] ? Math.max(p.damTopX[c], topM) : topM);
        } else {
            p.damZ[c] += (float) resistanceS;
            p.damTopZ[c] = (float) (p.damTopZ[c] == p.damTopZ[c] ? Math.max(p.damTopZ[c], topM) : topM);
        }
        restructured(p, c);
    }

    /** The permeability structure of a column, for the hydrothermal operator; false where it has none. */
    @Override
    public boolean structure(int x, int z, GroundStructure out) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || !p.allocated()) return false;
        int c = p.cell(x, z);
        if (!p.structured(c) && !(p.damX[c] > 0) && !(p.damZ[c] > 0)) return false;
        p.structure(c, out);
        return true;
    }

    /** The structure of the column of cells at a block column, a copy; null where there is no patch. For inspection and tests. */
    public GroundStructure structureAt(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || !p.allocated()) return null;
        return p.structure(p.cell(x, z), new GroundStructure());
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
        double surfaceM = p.surfM[c], depth = surfaceM - Math.min(h, surfaceM), base = baseDepth(p.domain.scale, surfaceM);
        GroundStructure s = structured(p, c, structure);
        if (s == null) {
            p.trans[c] = p.transZ[c] = (float) transmissivity(p.kTop[c], p.tDeep[c], depth, base);
        } else {
            p.trans[c] = (float) structuredT(s, p.kTop[c], depth, Double.POSITIVE_INFINITY, base, GroundStructure.X);
            p.transZ[c] = (float) structuredT(s, p.kTop[c], depth, Double.POSITIVE_INFINITY, base, GroundStructure.Z);
        }
        p.transHead[c] = (float) h;
        p.transDirty = true;
    }

    /**
     * Steps a patch to {@code t1}: the heads at once (explicit sub-steps over its own arrays), then the
     * hydrothermal pass over its heated chunks within the budget ({@link #sweep}).
     *
     * @return whether the step is done; if not, {@link #sweep} goes on with it in the next calls
     */
    private boolean step(WaterPatch p, double t1, StepBudget budget) {
        if (p.stale) derive(p, false);
        // a structure that changed since the last look sets the base step this look is bounded by
        p.stableS = stability(p);
        double sigma = p.domain.hydrothermalSpeed();
        // A patch that lengthened its step because nothing moved is advanced by at most four base steps
        // of each longer one: in a steady state the rest changes nothing, and nothing is booked for it.
        double whole = t1 - p.lastStepS, most = STEPS_PER_LOOK * Math.scalb(1.0, baseRate(p)), span = Math.min(whole, most);
        // a patch at its base step that is looked at late loses the rest: said in the statistics
        if (whole > most && p.rate <= baseRate(p)) skippedS += whole - most;
        int cells = p.cells;
        if (before.length < cells) before = new double[cells];
        System.arraycopy(p.head, 0, before, 0, cells);
        Heads h = new Heads(p, t1, span, most, sigma);
        if (span > 0 && sigma > 0) {
            double stable = p.stableS = stability(p), time = span * sigma;
            // explicit steps no longer than the stability limit: every face moves what the heads at the
            // start of the step drive, so the steady state is that of the equation and no water is lost
            h.parts = stable < Double.POSITIVE_INFINITY ? Math.max(1, (int) Math.ceil(time / stable)) : 1;
            h.part = time / h.parts;
            if (old.length < cells) old = new double[cells];
        }
        heads = h;
        p.sweeping = true;
        return heads(budget);
    }

    /**
     * A patch step whose explicit sub-steps of the heads go on: they are taken a sub-step at a time
     * (one at least) while the budget lasts, and no other patch steps until they and the step's
     * hydrothermal pass are done ({@link #sweep}).
     */
    private static final class Heads {
        final WaterPatch p;
        final double t1, span, most, sigma;
        int k, parts;
        double part;

        Heads(WaterPatch p, double t1, double span, double most, double sigma) {
            this.p = p;
            this.t1 = t1;
            this.span = span;
            this.most = most;
            this.sigma = sigma;
        }
    }

    /** The patch step whose sub-steps of the heads have parts left, or null. */
    private Heads heads;

    /**
     * Runs the sub-steps of {@link #heads} on, then the faces, the springs and the hydrothermal pass.
     *
     * @return whether the step is done
     */
    private boolean heads(StepBudget budget) {
        Heads h = heads;
        WaterPatch p = h.p;
        int cells = p.cells, n = p.n;
        double[] head = p.head, old = this.old;
        float[] gx = p.gx, gz = p.gz, recharge = p.recharge, yield = p.yield;
        byte[] fix = p.fix;
        int first = h.k;
        for (; h.k < h.parts; h.k++) {
            // a sub-step at least, then while the budget lasts: a sub-step goes over every cell of the patch
            if (h.k > first && budget.spent()) return false;
            double part = h.part, rain = 0;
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
            // booked with its sub-step: a save between two sub-steps finds the heads and the books alike
            p.budget.rainKg += rain * WATER_DENSITY * p.areaM2;
            budget.work(1 + (cells >> 4));
        }
        heads = null;
        double t1 = h.t1, span = h.span, most = h.most, sigma = h.sigma;
        if (span > 0 && sigma > 0) {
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
        // the hydrothermal pass of the same span, chunk by chunk within the budget: the step is done when its last chunk is
        // the heads before the step, as they are: no patch steps (and fills them again) until this pass is done (performance, not physics)
        Sweep w = new Sweep(p, t1, span, before);
        // the heads are at t1 now: were the patch saved before its pass ends, it would not step them again
        p.lastStepS = t1;
        sweep = w;
        if (budget.spent()) return false;
        return sweep(budget);
    }

    /** A patch step whose hydrothermal pass goes on: its chunk cursor and what the pass found so far. */
    private static final class Sweep {
        final WaterPatch p;
        final double t1, span;
        final double[] before;
        int bit;
        double limit = Double.POSITIVE_INFINITY;
        boolean heated, steamed;

        Sweep(WaterPatch p, double t1, double span, double[] before) {
            this.p = p;
            this.t1 = t1;
            this.span = span;
            this.before = before;
        }
    }

    /** The patch step whose hydrothermal pass has chunks left, or null. */
    private Sweep sweep;

    /**
     * Runs the hydrothermal pass of {@link #sweep} on, a chunk at a time (one chunk at least), and
     * ends its step when the last chunk is done. Every chunk gets one pass over the whole span.
     *
     * @return whether the step is done
     */
    private boolean sweep(StepBudget budget) {
        Sweep w = sweep;
        WaterPatch p = w.p;
        if (w.span > 0 && hydrothermal != null && heat.minSectionY() <= heat.maxSectionY()) {
            stepping = p;
            steppingDt = w.span;
            steamed = w.steamed;
            int first = w.bit;
            try {
                for (; w.bit < 256; w.bit++) {
                    // the clock is read at every chunk: a chunk's work is not charged in proportion to its cost
                    if (w.bit > first && (budget.spent() || budget.remainingNanos() == 0)) return false;
                    int bit = w.bit, cz = bit >> 4, cx = bit & 15;
                    int sx = (p.px << 4) + cx, sz = (p.pz << 4) + cz;
                    boolean was = (p.hot[bit >> 6] & 1L << bit) != 0;
                    double asked = Double.NaN;
                    if (hydrothermal.resuming(sx, sz) || heat.holdsColumn(sx, sz)) {
                        w.heated = true;
                        long cellsBefore = hydrothermal.cells;
                        // a chunk goes column by column: one that does not fit goes on from its next column in the next call
                        boolean done = hydrothermal.chunk(sx, sz, w.span, this, this, budget);
                        budget.work(1 + (int) Math.min(Integer.MAX_VALUE >> 1, (hydrothermal.cells - cellsBefore) >> 6));
                        if (!done) return false;
                        asked = hydrothermal.lastLimit();
                    }
                    if (asked == asked) {
                        p.hot[bit >> 6] |= 1L << bit;
                        w.limit = Math.min(w.limit, asked);
                    } else if (was) {
                        p.hot[bit >> 6] &= ~(1L << bit);
                        clear(p, sx, sz);
                    }
                }
            } finally {
                w.steamed = steamed;
                stepping = null;
            }
        }
        sweep = null;
        p.sweeping = false;
        if (w.span > 0) p.heated = w.heated;
        finish(w);
        return true;
    }

    private void finish(Sweep w) {
        WaterPatch p = w.p;
        int cells = p.cells;
        double t1 = w.t1, span = w.span, limit = w.limit;
        steamed = w.steamed;
        double[] before = w.before;
        double moved = 0;
        for (int c = 0; c < cells; c++) moved = Math.max(moved, Math.abs(p.head[c] - before[c]));
        p.moved = moved;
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
        for (int c = 0; c < p.cells; c++) refresh(p, c);
        return stabilityRefreshed(p);
    }

    /** {@link #stability} once every cell's transmissivity has been brought up to date. */
    private double stabilityRefreshed(WaterPatch p) {
        int cells = p.cells, n = p.n;
        if (!p.transDirty) return p.stableS;
        float[] trans = p.trans, transZ = p.transZ, gx = p.gx, gz = p.gz;
        byte[] fix = p.fix;
        for (int c = 0; c < cells; c++) {
            double t = trans[c], other;
            gx[c] = c % n + 1 < n && (fix[c] == FREE || fix[c + 1] == FREE) && t > 0 && (other = trans[c + 1]) > 0 ? (float) (2 * t * other / (t + other)) : 0;
            if (gx[c] != 0 && p.damX[c] > 0) gx[c] = (float) faceT(p, c, p, c + 1, GroundStructure.X, gx[c], p.dxM);
            t = transZ[c];
            gz[c] = c + n < cells && (fix[c] == FREE || fix[c + n] == FREE) && t > 0 && (other = transZ[c + n]) > 0 ? (float) (2 * t * other / (t + other)) : 0;
            if (gz[c] != 0 && p.damZ[c] > 0) gz[c] = (float) faceT(p, c, p, c + n, GroundStructure.Z, gz[c], p.dxM);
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
            double t = d < 2 ? p.trans[c] : p.transZ[c], difference = p.far[d * p.n + i] - p.head[c];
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
            int dir = d < 2 ? GroundStructure.X : GroundStructure.Z;
            double ta = (d < 2 ? a.trans[ia] : a.transZ[ia]) * sa, tb = (d < 2 ? b.trans[ib] : b.transZ[ib]) * sb;
            if (!(ta > 0 && tb > 0)) continue;
            double harmonic = 2 * ta * tb / (ta + tb);
            // a frozen dike along the edge: on the cell on its negative side
            if ((d & 1) == 1 ? (dir == GroundStructure.X ? a.damX[ia] : a.damZ[ia]) > 0 : (dir == GroundStructure.X ? b.damX[ib] : b.damZ[ib]) > 0) {
                harmonic = (d & 1) == 1 ? faceT(a, ia, b, ib, dir, harmonic, apart) : faceT(b, ib, a, ia, dir, harmonic, apart);
            }
            double q = harmonic * difference / apart * width * span; // m³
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
    public void column(Hydrothermal.Report r) {
        int x = r.x, z = r.z;
        WaterPatch p = stepping;
        if (p == null || p.key != key(x, z)) return;
        int c = p.cell(x, z);
        double steamKg = r.steamKg, perM2S = 1 / (r.areaM2 * steppingDt);
        p.steamFlux[c] = (float) (steamKg * perM2S);
        p.boilingM[c] = (float) r.boilingM;
        if (steamKg > 0) {
            take(p, c, steamKg, WaterBudget.Use.BOILING);
            steamed = true;
        }
        float shallow = Float.NaN;
        double topC = r.topC;
        if (topC == topC && heat.covered(x, z)) {
            shallow = (float) topC; // under lava the ground gives nothing to the air
        } else if (topC == topC) {
            double transfer = surface.wet(x, z) ? HeatField.WATER_W_PER_M2K : HeatField.AIR_W_PER_M2K;
            double boil = WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(p.surfM[c]));
            shallow = (float) Shallow.temperatureC(topC, r.topWPerM2K, transfer, air.airC(x, z), (r.condensedTopKg + steamKg) * perM2S, boil);
        }
        boolean changed = Float.compare(shallow, p.shallowC[c]) != 0;
        if (changed) {
            p.shallowC[c] = shallow;
            publish(p, c, shallow);
        }
        if (shallowListener != null && (changed || steamKg > 0)) shallowListener.shallowChanged(x, z);
        // the minerals the fluid dropped, and the pores they fill
        if (r.silicaKg > 0) deposit(p, c, r.silicaKg, r.silicaMeanM, r.silicaVarM2);
        if (r.poreM3 == r.poreM3 && Float.compare((float) r.poreM3, p.poreM3[c]) != 0) {
            p.poreM3[c] = (float) r.poreM3;
            reseal(p, c);
        }
        if (r.blastMarginPa >= 0 && p.seal[c] >= 1) explode(p, c, r.blastFocusM, r.blastOverPa);
    }

    // ---- what the fluids leave: seal and alteration ----

    /**
     * Silica dropped in the ground of a column (kg), evenly between two elevations: booked on its
     * ledger, and the seal follows. For tests and hosts; the hydrothermal operator's drops come with
     * their own spread.
     */
    public void deposit(int x, int z, double silicaKg, double topM, double bottomM) {
        WaterPatch p = claim(x, z);
        if (p == null || !(topM >= bottomM)) return;
        double half = (topM - bottomM) / 2;
        deposit(p, p.cell(x, z), silicaKg, (topM + bottomM) / 2, half * half / 3);
    }

    /** Books dropped silica of a mean elevation and a variance of it (m²) on a column's ledger, and works out its seal. */
    private void deposit(WaterPatch p, int c, double kg, double meanM, double varM2) {
        if (!(kg > 0) || !(meanM == meanM)) return;
        double held = p.silicaKg[c], total = held + kg, top = p.sealTop(c), bottom = p.sealBottom(c);
        double before = p.sealMean[c], mean;
        if (held > 0 && before == before) {
            mean = (held * before + kg * meanM) / total;
            double d0 = before - mean, d1 = meanM - mean;
            p.sealVar[c] = (float) ((held * (p.sealVar[c] + d0 * d0) + kg * (varM2 + d1 * d1)) / total);
        } else {
            mean = meanM;
            p.sealVar[c] = (float) varM2;
        }
        p.sealMean[c] = (float) mean;
        p.silicaKg[c] = (float) total;
        silicaDroppedKg += kg;
        p.dirty = true;
        // a span that moved by a share of its height changes the column's conductivity where it lies
        double height = Math.max(p.sealTop(c) - p.sealBottom(c), 1e-3);
        boolean moved = !(Math.abs(p.sealTop(c) - top) <= RESTRUCTURE_SHARE * height && Math.abs(p.sealBottom(c) - bottom) <= RESTRUCTURE_SHARE * height);
        reseal(p, c, moved);
    }

    /**
     * The seal of a column from its ledger: the volume of its silica and of the gas's sulfur over the
     * pore volume of the span they lie in, at most 1. Nothing seals until the pores are measured.
     */
    private void reseal(WaterPatch p, int c) {
        reseal(p, c, false);
    }

    private void reseal(WaterPatch p, int c, boolean force) {
        double pores = p.poreM3[c], seal = p.seal[c];
        if (pores == pores) {
            double sulfur = gas == null ? 0 : gas.sulfurKgPerM2(p.x(c), p.z(c)) * p.areaM2 / SULFUR_DENSITY;
            double filled = p.silicaKg[c] / QuartzSolubility.QUARTZ_DENSITY + sulfur;
            seal = pores > 0 ? Math.min(1, filled / pores) : filled > 0 ? 1 : 0;
        }
        if (!force && !moved(p.seal[c], seal)) return;
        p.seal[c] = (float) seal;
        p.dirty = true;
        restructured(p, c);
    }

    /** Whether a share moved enough to work a column's conductivity out again ({@link #RESTRUCTURE_SHARE}). */
    private static boolean moved(double before, double now) {
        if (before == now) return false;
        if (now >= 1 || before >= 1 || before == 0 || now == 0) return true;
        return Math.abs(now - before) > RESTRUCTURE_SHARE * (1 - Math.max(before, now));
    }

    /**
     * The gas over a column changed: its sulfur fills pores, and its acid turns the rock to clay,
     * {@code alteration = 1 − exp(−dose / D)} ({@link #ALTERATION_DOSE_PPM_S}), from the surface down to
     * the water table, the vadose ground the acid condensate soaks (the deepest table it was seen at; flag).
     */
    public void gasChanged(int x, int z) {
        if (gas == null) return;
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || !p.allocated() || p.stale) return;
        int c = p.cell(x, z);
        if (p.sealMean[c] == p.sealMean[c] || gas.sulfurKgPerM2(x, z) > 0) reseal(p, c);
        double a = -Math.expm1(-gas.acidDosePpmS(x, z) / ALTERATION_DOSE_PPM_S);
        double table = Math.min(p.head[c], p.surfM[c]);
        boolean deeper = table == table && !(p.alterBottom[c] <= table);
        if (!(a > 0) || !(deeper || moved(p.alteration[c], a))) return;
        p.alteration[c] = (float) Math.min(1, a);
        if (deeper) p.alterBottom[c] = (float) table;
        p.dirty = true;
        restructured(p, c);
        if (alteredListener != null) alteredListener.accept(Keys.column(p.x(c), p.z(c)));
    }

    private java.util.function.LongConsumer alteredListener;

    /**
     * Told of a column whose alteration changed (by a block column in its middle, {@link #cellBlocks} wide): what the
     * stress test's strength and the flank search read. Listeners add up.
     */
    public void onAltered(java.util.function.LongConsumer listener) {
        this.alteredListener = alteredListener == null ? listener : alteredListener.andThen(listener);
    }

    /** How far acid turned the rock of a column to clay at an elevation (0..1): the per-column weakness. */
    public double alteration(int x, int z, double elevationM) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        if (p == null || !p.allocated()) return 0;
        int c = p.cell(x, z);
        return p.alteration[c] > 0 && elevationM >= p.alterBottom[c] ? p.alteration[c] : 0;
    }

    /** How far acid turned the ground of a column to clay (0..1), whatever the depth: what its surface blocks show. */
    public double alteration(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || !p.allocated() ? 0 : p.alteration[p.cell(x, z)];
    }

    /** Share of the pores of a column the minerals filled (0..1). */
    public double seal(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || !p.allocated() ? 0 : p.seal[p.cell(x, z)];
    }

    /** Silica the water dropped in the ground of a column (kg): the ledger behind its seal. */
    public double silicaKg(int x, int z) {
        WaterPatch p = patches.isEmpty() && known.isEmpty() ? null : patch(key(x, z));
        return p == null || !p.allocated() ? 0 : p.silicaKg[p.cell(x, z)];
    }

    /**
     * The cap goes: a crater whose walls stand at the angle of repose from the focus up
     * ({@link #CRATER_WALL_RAD}), its debris thrown out as an apron one radius wide around it, of the
     * crater's volume (a cone: π R² d / 3, over the ring from R to 2R: d / 9 thick; no bulking, flag).
     * The ground under the crater down to the focus is breccia, and what sealed it is gone with the cap.
     */
    private void explode(WaterPatch p, int c, double focusM, double overPa) {
        double surfaceM = p.surfM[c], depth = surfaceM - focusM;
        if (!(depth > 0)) return;
        double radius = depth / Math.tan(CRATER_WALL_RAD), rim = depth / 9;
        int x = p.x(c), z = p.z(c);
        GeoScale scale = p.domain.scale;
        Blast blast = new Blast(x, z, radius, radius / scale.horizontalMetresPerBlock(), 1 << p.shift, surfaceM, focusM);
        // the caps of the disc go at once where their patches are in memory (array writes only), so that
        // none of them fires again before the blast is worked; claiming the others and the breccia are worked
        // in step within the budget
        clearSeal(p, c);
        long lastKey = Long.MIN_VALUE;
        WaterPatch q = null;
        for (int bz = blast.bz; bz <= z + blast.reach; bz += blast.size) {
            for (int bx = Math.floorDiv(x - blast.reach, blast.size) * blast.size; bx <= x + blast.reach; bx += blast.size) {
                if (!blast.covers(bx, bz)) continue;
                long k = key(bx, bz);
                if (k != lastKey) {
                    lastKey = k;
                    q = patches.get(k);
                }
                if (q != null && q.allocated()) clearSeal(q, q.cell(bx, bz));
            }
        }
        blasts.add(blast);
        explosionCount++;
        explosions.accept(new Explosion(x, (int) Math.floor(scale.yAtElevation(surfaceM)) - 1, z, depth, radius, rim, overPa));
    }

    private static void clearSeal(WaterPatch q, int k) {
        q.silicaKg[k] = 0;
        q.sealMean[k] = q.poreM3[k] = Float.NaN;
        q.sealVar[k] = 0;
        q.seal[k] = 0;
        q.dirty = true;
    }

    /**
     * The ground a cap explosion breaks: every water cell of the crater disc loses what sealed it and
     * is breccia from the surface to the focus. Worked a cell at a time in {@link #step} within the
     * budget, row by row from where it stopped; the crater itself is dug by the geothermal engine.
     */
    private static final class Blast {
        final int x, z, size, reach;
        final double radiusM, radiusBlocks, surfaceM, focusM;
        int bx, bz;

        Blast(int x, int z, double radiusM, double radiusBlocks, int size, double surfaceM, double focusM) {
            this.x = x;
            this.z = z;
            this.radiusM = radiusM;
            this.radiusBlocks = radiusBlocks;
            this.size = size;
            this.surfaceM = surfaceM;
            this.focusM = focusM;
            this.reach = (int) Math.ceil(radiusBlocks) + size;
            this.bz = Math.floorDiv(z - reach, size) * size;
            this.bx = Math.floorDiv(x - reach, size) * size;
        }

        boolean done() {
            return bz > z + reach;
        }

        /** Whether the water cell at (bx, bz) is in the disc: its middle within the radius, or the vent's own. */
        boolean covers(int bx, int bz) {
            boolean own = bx <= x && x < bx + size && bz <= z && z < bz + size;
            if (own) return true;
            double dx = bx + size / 2.0 - (x + 0.5), dz = bz + size / 2.0 - (z + 0.5);
            if (radiusBlocks > 0) {
                // Math.hypot is slow and a disc has up to hundreds of thousands of cells: the square decides
                // where it is clear of the edge, and hypot as before where it is not
                double d2 = dx * dx + dz * dz, r2 = radiusBlocks * radiusBlocks;
                if (d2 < r2 * (1 - 1e-9)) return true;
                if (d2 > r2 * (1 + 1e-9)) return false;
            }
            return Math.hypot(dx, dz) <= radiusBlocks;
        }

        void next() {
            bx += size;
            if (bx > x + reach) {
                bx = Math.floorDiv(x - reach, size) * size;
                bz += size;
            }
        }
    }

    private final java.util.ArrayDeque<Blast> blasts = new java.util.ArrayDeque<>();

    /** Works the cap explosions' discs while the budget lasts. */
    private void blasts(StepBudget budget) {
        while (!blasts.isEmpty() && !budget.spent()) {
            Blast b = blasts.peek();
            if (b.done()) {
                blasts.poll();
                continue;
            }
            int bx = b.bx, bz = b.bz;
            b.next();
            if (!b.covers(bx, bz)) continue;
            int had = patches.size();
            WaterPatch q = claim(bx, bz);
            budget.work(patches.size() > had && q != null ? 1 + (q.cells >> 4) : 1);
            if (q == null) continue;
            int k = q.cell(bx, bz);
            clearSeal(q, k);
            // as breccia(): the conduit-like column from the surface to the focus
            q.brecciaTop[k] = (float) (q.brecciaTop[k] == q.brecciaTop[k] ? Math.max(q.brecciaTop[k], b.surfaceM) : b.surfaceM);
            q.brecciaBottom[k] = (float) (q.brecciaBottom[k] == q.brecciaBottom[k] ? Math.min(q.brecciaBottom[k], b.focusM) : b.focusM);
            restructured(q, k);
            budget.work(4);
        }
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
        return p.allocated() && (p.heated || p.stale || p.sweeping || p == claiming || p.stepS() <= KEEP_AWAKE_S);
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
