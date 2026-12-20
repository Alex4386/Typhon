package me.alex4386.typhon.core.geo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.gas.GasField;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.Hydrothermal;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.succession.SuccessionConstants;
import me.alex4386.typhon.core.water.Groundwater;
import me.alex4386.typhon.core.water.Shallow;
import me.alex4386.typhon.core.water.WaterBudget;
import me.alex4386.typhon.core.water.WaterPatch;
import me.alex4386.typhon.core.world.WorldReads;

import java.io.IOException;
import java.util.ArrayList;

/**
 * The geothermal features of a world: what the shallow ground of each warm, steaming or gassy
 * column of cells is ({@link #classify}), what of it stands in the world as blocks (pools, sulfur,
 * cinnabar), and what of it a player near it sees, hears and finds changed ({@link WorldEffect}s
 * and alterations).
 *
 * <p>Nothing is rolled and nothing is spaced by rule. A feature is named from the fields of its
 * cell; where in the cell its blocks go follows from the fields interpolated to block columns and
 * from the real floor; what it takes (water for a pool, heat with a spring's water, sulfur for a
 * block) leaves the fields of its own cell.
 *
 * <p>As every engine it never touches the world: floors come from the cached reads, blocks go
 * through the {@link BlockWriter} (class {@code FEATURE}, alterations in {@code ALTER}) and come
 * back as receipts, and a pool whose blocks something else changed is read again through the
 * {@link WorldService}. Used under the world lock.
 */
public final class Geothermal implements Engine, Groundwater.ShallowListener, GasField.Listener, BlockWriter.Receipt {
    /** A pool is at most this many blocks deep: what the vanilla geyser states are read through. */
    public static final int MAX_POOL_DEPTH = 4;
    /** A hot spring is warmer than a body (°C); a geyser needs liquid in the shallow ground (saturation). */
    public static final double HOT_SPRING_C = 37, GEYSER_SATURATION = 0.6;
    /** Where cinnabar is deposited (°C, saturation). */
    public static final double CINNABAR_MIN_C = 80, CINNABAR_MAX_C = 160, CINNABAR_SATURATION = 0.5;
    /** A cell is watched from this far above its air (K), and looked at again when its shallow temperature moved by this much (K). */
    public static final double ACTIVE_K = 5, QUANTUM_K = 1;
    /** Density of native sulfur (kg/m³). */
    public static final double SULFUR_DENSITY = 2070;
    /** Every feature is looked at again after this long (s); steam is averaged over this long (s) and sampled at least this often (s). */
    public static final double REVIEW_S = 4096, STEAM_AVERAGE_S = 4096, SAMPLE_S = 512;
    /** Steam (kg) one puff stands for: presentation. */
    public static final double PUFF_KG = 1;
    /** Segments of a sulfur spike: vanilla does not grow a spike that stands on the ground, so the second is placed. */
    public static final int SPIKE_SEGMENTS = 2;
    /** How near (blocks, horizontally) a player has to be for a feature to puff and to alter its ground. */
    public static final int VIEW_BLOCKS = 64;
    /** The biome a potent sulfur pool makes where {@code world.biomeChanges} is on. */
    public static final String SULFUR_BIOME = "minecraft:sulfur_caves";
    /** Share of the heat a top cell holds above its air that a spring's water may carry off in one look. */
    static final double DISCHARGE_SHARE = 0.2;
    static final double WATER_HEAT_J_PER_KG_K = 4186;
    /** Steps a pool waits before its changed blocks are read, a refused feature before it tries again, and between two cues to a player. */
    static final int CHECK_STEPS = 100, RETRY_STEPS = 100, CUE_STEPS = 40;
    private static final int MAX_EFFECTS = 4096, SULFUR_PER_PASS = 4, SWEEP_COLUMNS = 8, WORK_UNITS = 4;
    private static final int MELT = 1, HOT = 2, BURN = 4, SOUR = 8, CLAY = 16;
    /**
     * A block of the ground is written as argillic rock where acid turned at least half of the column's
     * rock to clay: the block shows what most of it is (as a block is glass only where it all cooled
     * fast enough, a rule of the palette).
     */
    public static final double ARGILLIC_SHARE = 0.5;
    private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};
    private static final double WATER_DENSITY = Groundwater.WATER_DENSITY;

    private interface ColumnValue {
        double at(int x, int z);
    }

    private final SurfaceModel surface;
    private final Domains domains;
    private final HeatField.DomainAt domainAt;
    private final SettingsLayer settings;
    private final Groundwater water;
    private final GasField gas;
    private final HeatField heat;
    private final WorldReads reads;
    private final WorldService service;
    private final BlockWriter writes;
    private final FieldView view;
    private final LayerStore<GeoPatch> layer;
    private Groundwater.Air air = (x, z) -> SurfaceModel.STANDARD_AIR_C;

    private final Long2ObjectOpenHashMap<GeoPatch> patches = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet known = new LongOpenHashSet();
    private final LongArrayFIFOQueue toLoad = new LongArrayFIFOQueue();
    private long lastKey = Long.MIN_VALUE;
    private GeoPatch lastPatch;
    /** Every feature; those to look at now; those with blocks to write; those near a player. */
    private final ArrayList<Feature> all = new ArrayList<>(), touched = new ArrayList<>(), working = new ArrayList<>(), visible = new ArrayList<>();
    /** The first of {@link #touched} not yet evaluated: the list is worked off within the budget. */
    private int touchedHead;
    /** Features with a pool, by the chunk of their anchor. */
    private final Long2ObjectOpenHashMap<ArrayList<Feature>> pools = new Long2ObjectOpenHashMap<>();
    private final ColumnValue head, steam, sulfur;
    private final long[] skip = new long[4];

    private double clockS = Double.NaN, effectsS = Double.NaN, reviewOwed;
    private int reviewCursor;
    private long steps;
    private double displayM = 0.02, copperDose = 3.6e5, warmRockC = 60;
    private int cueRange = 12;
    private boolean evaporation = true, biomes;
    private int viewers;
    private int[] viewerX = new int[0], viewerY = new int[0], viewerZ = new int[0];

    // effects waiting for the host
    private int effects;
    private final byte[] effectKind = new byte[MAX_EFFECTS];
    private final int[] effectX = new int[MAX_EFFECTS], effectY = new int[MAX_EFFECTS], effectZ = new int[MAX_EFFECTS];
    private final float[] effectIntensity = new float[MAX_EFFECTS];
    /** Blocks whose biome is to become {@link #SULFUR_BIOME}, packed as x, y, z ints in a row. */
    private final LongArrayList biomeXZ = new LongArrayList();
    private final it.unimi.dsi.fastutil.ints.IntArrayList biomeY = new it.unimi.dsi.fastutil.ints.IntArrayList();

    /** Since the engine was made: blocks written by kind of thing, heat springs carried off (J), effects dropped because nobody took them. */
    public long sulfurBlocks, spikeBlocks, potentBlocks, waterBlocks, cinnabarBlocks, alterations, effectsDropped, evaluations;
    /** Beds of retired pools that a new pool at the same column dug through: they no longer stand. */
    public long bedsDug;
    public double dischargedJ;
    /** Water of draining pools that boiled off instead of seeping back (kg): it stays booked as taken by pools. */
    public double poolBoiledKg;
    /** Water of pool blocks that something else took away (a bucket, a block put in): gone from the pool and not given back (kg). */
    public double poolLostKg;
    private int awaiting;

    /**
     * @param reads the cached floors: read while reads are deferred, so nothing here touches the world
     * @param view where the held lava under a continuous geyser is published; may be null
     * @param store null keeps the features in memory
     */
    public Geothermal(SurfaceModel surface, Domains domains, HeatField.DomainAt domainAt, SettingsLayer settings, Groundwater water, GasField gas,
                      HeatField heat, WorldReads reads, WorldService service, BlockWriter writes, FieldView view, WorldStore store) {
        this.surface = surface;
        this.domains = domains;
        this.domainAt = domainAt;
        this.settings = settings;
        this.water = water;
        this.gas = gas;
        this.heat = heat;
        this.reads = reads;
        this.service = service;
        this.writes = writes;
        this.view = view;
        head = water::headM;
        steam = water::steamFluxKgPerM2S;
        sulfur = gas::sulfurKgPerM2;
        FeatureLayer features = new FeatureLayer(this, domains);
        if (store == null) {
            layer = LayerStore.inMemory(features);
        } else {
            layer = store.layer(features);
            // every region on disk is known and read when asked for; only those active at the last save are read now
            for (long key : layer.stored()) known.add(key);
            for (long key : layer.activeStored()) if (known.contains(key)) toLoad.enqueue(key);
        }
        water.listen(this);
        gas.listen(this);
    }

    /** The air temperature over a column: what the soil loses its heat to. */
    public void air(Groundwater.Air air) {
        this.air = air;
    }

    /** The deposit ledger the plants killed here are booked in, so their succession has a clock (P25); null: not booked. */
    public void deposits(me.alex4386.typhon.core.deposit.DepositLedger deposits) {
        this.deposits = deposits;
    }

    private me.alex4386.typhon.core.deposit.DepositLedger deposits;

    @Override
    public String id() {
        return "geo";
    }

    // ---- naming a cell ----

    /**
     * What the shallow ground of a column of cells is. A pure function of its fields.
     *
     * @param shallowC temperature of the shallow ground (°C); NaN where nothing warms it
     * @param airC the air over it (°C)
     * @param steam steam leaving the ground (kg/m²/s), averaged: boiling comes in pulses
     * @param condenses steam the soil above the boiling level condenses (kg/m²/s): k (boil_s − T_air) / R / L_v
     * @param tableBelowFloor whether the water table lies under the ground
     * @param springing whether the water table reaches the ground
     * @param standing whether water stands on the column already (a lake bed is no pool)
     * @param saturation liquid saturation of the shallow ground
     * @param boilSurfaceC boiling point at the ground (°C)
     * @param boilReservoirC boiling point one reservoir depth under the water table (°C)
     * @param resupply water the ground can bring under a unit gradient (kg/m²/s): ρ K
     * @param sulfurShown whether the sulfur left in the ground is as thick as {@code scale.sulfurDisplayThickness}, or a crust of it stands already
     */
    public static FeatureKind classify(double shallowC, double airC, double steam, double condenses, boolean tableBelowFloor, boolean springing,
                                       boolean standing, double saturation, double boilSurfaceC, double boilReservoirC, double resupply,
                                       boolean sulfurShown) {
        boolean warm = shallowC == shallowC;
        if (warm && !standing) {
            boolean liquid = saturation >= GEYSER_SATURATION;
            if (shallowC > boilReservoirC) {
                if (liquid && resupply >= steam) return FeatureKind.GEYSER_CONTINUOUS;
            } else if (shallowC >= boilSurfaceC) {
                if (liquid && resupply < steam) return FeatureKind.GEYSER_PERIODIC;
                if (liquid && springing) return FeatureKind.HOT_SPRING; // a boiling spring: fed faster than it boils off
            } else if (springing && shallowC >= HOT_SPRING_C) {
                return FeatureKind.HOT_SPRING;
            }
        }
        if (steam > condenses && tableBelowFloor) return FeatureKind.FUMAROLE;
        if (sulfurShown) return FeatureKind.SULFUR_DEPOSIT;
        if (warm && shallowC > 0 && shallowC > airC) return FeatureKind.WARM_GROUND;
        return FeatureKind.NONE;
    }

    /** Steam (kg/m²/s) that soil of a conductivity (W/m/K) condenses between a boiling level one reservoir depth down and the air. */
    public static double condenses(double conductivity, double boilSurfaceC, double airC, double reservoirDepthM) {
        return conductivity * Math.max(0, boilSurfaceC - airC) / reservoirDepthM / Hydrothermal.LATENT_J_PER_KG;
    }

    /** Mass of sulfur (kg) one block of crust stands for: the display thickness over the plan area of one block column. */
    public static double sulfurBlockKg(double displayThicknessM, double blockAreaM2) {
        return SULFUR_DENSITY * displayThicknessM * blockAreaM2;
    }

    // ---- patches ----

    private static long key(int x, int z) {
        return Keys.region(x >> Keys.REGION_SHIFT, 0, z >> Keys.REGION_SHIFT);
    }

    private GeoPatch patch(long key) {
        if (key == lastKey) return lastPatch;
        GeoPatch p = patches.get(key);
        if (p == null && !known.isEmpty() && known.contains(key)) p = load(key);
        else if (p != null) layer.touch(key); // read through this map: not idle to the store
        lastKey = key;
        lastPatch = p;
        return p;
    }

    private GeoPatch load(long key) {
        GeoPatch p = layer.region(key);
        if (!p.allocated()) {
            known.remove(key);
            return null;
        }
        patches.put(key, p);
        lastKey = Long.MIN_VALUE;
        for (int i = 0; i < p.list.size(); i++) {
            Feature f = p.list.get(i);
            f.slot = all.size();
            all.add(f);
            if (f.depth > 0) {
                index(f, true);
                f.check = true; // what the blocks are now is read before anything more is written
                if (f.under == Feature.UNDER_LAVA && view != null) view.hold(FieldView.HOLD_FEATURE, f.ax, f.underY(), f.az, true);
            }
            work(f);
        }
        return p;
    }

    private GeoPatch claim(int x, int z) {
        long key = key(x, z);
        GeoPatch p = patch(key);
        if (p != null) return p;
        ScaleDomain domain = domainAt.at((x >> 8 << 8) + 128, (z >> 8 << 8) + 128);
        if (domain == null) return null;
        p = layer.region(key);
        p.allocate(domain);
        domains.retain(domain);
        patches.put(key, p);
        known.add(key);
        lastKey = Long.MIN_VALUE;
        return p;
    }

    private Feature featureAt(int x, int z) {
        if (patches.isEmpty() && known.isEmpty()) return null;
        GeoPatch p = patch(key(x, z));
        return p == null ? null : p.at(x, z);
    }

    private void index(Feature f, boolean on) {
        long chunk = Keys.column(f.ax >> 4, f.az >> 4);
        ArrayList<Feature> list = pools.get(chunk);
        if (on) {
            if (list == null) pools.put(chunk, list = new ArrayList<>(2));
            if (!list.contains(f)) list.add(f);
        } else if (list != null) {
            list.remove(f);
            if (list.isEmpty()) pools.remove(chunk);
        }
    }

    private Feature poolAt(int x, int z) {
        if (pools.isEmpty()) return null;
        ArrayList<Feature> list = pools.get(Keys.column(x >> 4, z >> 4));
        if (list == null) return null;
        for (int i = 0; i < list.size(); i++) {
            Feature f = list.get(i);
            if (f.ax == x && f.az == z) return f;
        }
        return null;
    }

    private void touch(Feature f) {
        if (f.touched) return;
        f.touched = true;
        touched.add(f);
    }

    private void work(Feature f) {
        if (f.working) return;
        f.working = true;
        working.add(f);
    }

    private void drop(Feature f) {
        if (f.depth > 0) index(f, false);
        f.patch.drop(f);
        Feature last = all.remove(all.size() - 1);
        if (last != f) {
            all.set(f.slot, last);
            last.slot = f.slot;
        }
        f.slot = -1;
    }

    // ---- what the fields tell ----

    @Override
    public void shallowChanged(int x, int z) {
        Feature f = featureAt(x, z);
        double t = water.shallowC(x, z);
        if (f == null) {
            // a cell becomes one to watch when it steams or stands clearly above its air
            if (!(water.steamFluxKgPerM2S(x, z) > 0) && !(t > 0 && t >= air.airC(x, z) + ACTIVE_K)) return;
            GeoPatch p = claim(x, z);
            if (p == null) return;
            f = make(p, p.cell(x, z));
        } else if (Math.abs(t - f.evalC) < QUANTUM_K && (t == t) == (f.evalC == f.evalC) && !(clockS - f.seenS >= SAMPLE_S)) {
            return;
        }
        touch(f);
    }

    @Override
    public void gasChanged(int x, int z) {
        Feature f = featureAt(x, z);
        if (f == null) {
            GeoPatch p = claim(x, z);
            if (p == null) return;
            f = make(p, p.cell(x, z));
        }
        touch(f);
    }

    private Feature make(GeoPatch p, int cell) {
        Feature f = p.features[cell];
        if (f != null) return f;
        f = p.make(cell);
        f.slot = all.size();
        all.add(f);
        return f;
    }

    // ---- stepping ----

    @Override
    public void step(double clockS, StepBudget budget) {
        double dt = this.clockS == this.clockS ? clockS - this.clockS : 0;
        this.clockS = clockS;
        steps++;
        displayM = settings.get(Settings.SCALE_SULFUR_DISPLAY_THICKNESS);
        copperDose = settings.get(Settings.EFFECTS_COPPER_DOSE);
        warmRockC = settings.get(Settings.EFFECTS_WARM_ROCK);
        cueRange = (int) settings.get(Settings.EFFECTS_MAGMA_CUE_RANGE);
        evaporation = settings.enabled(Settings.EFFECTS_EVAPORATION);
        biomes = settings.enabled(Settings.WORLD_BIOME_CHANGES);
        // regions are read and inflated on the store's writer; those read are taken up while the budget lasts
        layer.takeRead(toLoad, patches::containsKey, this::load, budget);
        // every feature is looked at again once per review time, a few each step
        if (!all.isEmpty() && dt > 0) {
            reviewOwed = Math.min(all.size(), reviewOwed + all.size() * dt / REVIEW_S);
            for (; reviewOwed >= 1 && !budget.spent(); reviewOwed--) {
                if (reviewCursor >= all.size()) reviewCursor = 0;
                Feature f = all.get(reviewCursor++);
                if (clockS - f.seenS >= REVIEW_S / 2) touch(f);
            }
        }
        // touched features are evaluated while the budget lasts; the rest stay touched and wait for the next step. evaluate
        // integrates over the time since the feature was last seen, so a later evaluation covers the same interval
        while (touchedHead < touched.size() && !budget.spent()) {
            Feature f = touched.get(touchedHead);
            touched.set(touchedHead++, null);
            f.touched = false;
            if (f.slot >= 0) evaluate(f);
            budget.work(WORK_UNITS);
        }
        if (touchedHead == touched.size()) {
            touched.clear();
            touchedHead = 0;
        } else if (touchedHead > touched.size() / 2) {
            touched.subList(0, touchedHead).clear();
            touchedHead = 0;
        }
        awaiting = 0;
        int kept = 0;
        for (int i = 0; i < working.size(); i++) {
            Feature f = working.get(i);
            boolean more = f.slot >= 0 && (budget.spent() || express(f));
            if (more) {
                working.set(kept++, f);
            } else {
                f.working = false;
                if (f.slot >= 0 && idle(f)) drop(f);
            }
            budget.work(WORK_UNITS);
        }
        for (int i = working.size() - 1; i >= kept; i--) working.remove(i);
        if (viewers > 0) show(budget);
        if (!craters.isEmpty()) craters(budget);
        effectsS = clockS;
    }

    // ---- steam-blast craters ----

    /**
     * A crater being dug: its focus column, its radius (blocks) and depth (m), the cone already dug
     * there (its radius in blocks and depth; 0 for none), the columns of its square done, where to look
     * next, and the column part dug ({@code partI}, the next block {@code partNext} and the last
     * {@code partEnd}; -1 for none).
     */
    private static final class Crater {
        final int x, z, reach, side;
        final double radiusBlocks, depthM;
        double innerRadiusBlocks, innerDepthM;
        final java.util.BitSet done = new java.util.BitSet();
        int cursor, left, partI = -1, partNext, partEnd;
        /** What happens once every column is dug (the ejecta are thrown onto the crater's ground); null for nothing. Not saved. */
        Runnable dug;

        Crater(int x, int z, double radiusBlocks, double depthM) {
            this.x = x;
            this.z = z;
            this.radiusBlocks = radiusBlocks;
            this.depthM = depthM;
            this.reach = (int) Math.ceil(radiusBlocks);
            this.side = 2 * reach + 1;
            // row by row: the open columns of a row are one run about the middle (a square of millions of columns is
            // marked in word-sized pieces, not column by column)
            double outer = radiusBlocks;
            for (int row = 0; row < side; row++) {
                int dz = row - reach, start = row * side;
                int m = (int) Math.floor(Math.sqrt(Math.max(0, outer * outer - (double) dz * dz)));
                while (m + 1 <= reach && Math.hypot(m + 1, dz) <= outer) m++;
                while (m >= 0 && Math.hypot(m, dz) > outer) m--;
                if (m < 0) {
                    done.set(start, start + side);
                    continue;
                }
                done.set(start, start + reach - m);
                done.set(start + reach + m + 1, start + side);
                left += 2 * m + 1;
            }
        }
    }

    private final ArrayList<Crater> craters = new ArrayList<>();
    /** Since the engine was made: blocks a crater dug out, queued. */
    public long craterDug;

    /**
     * A hydrothermal explosion threw out its cap: its crater is dug, a cone from the ground down to the
     * focus depth at its middle (walls at the groundwater's {@link Groundwater#CRATER_WALL_RAD}). What
     * was in it is thrown out as ejecta by the bomb field (products plan P5), which lands it. A column
     * not read yet is asked for, and the crater waits for it. Within the feature class's share, over
     * steps.
     */
    public void crater(Groundwater.Explosion e) {
        crater(e, null);
    }

    /** {@link #crater}, then {@code dug} once every column of it is dug; false (and nothing done) where no domain holds the focus. */
    public boolean crater(Groundwater.Explosion e, Runnable dug) {
        return crater(e.x(), e.z(), e.craterRadiusM(), e.focusDepthM(), 0, 0, dug);
    }

    /**
     * A crater grows over one already dug at the same middle (products plan P14b): a cone of
     * {@code radiusM} and {@code depthM} at its middle, less the cone of {@code innerRadiusM} and
     * {@code innerDepthM} that is dug already. Each column is dug, from its ground, by the depth the
     * new cone passes the old one there (flag: ejecta that fell back into the old crater are taken for
     * its floor). Then {@code dug}; false (and nothing done) where no domain holds the middle.
     */
    public boolean crater(int x, int z, double radiusM, double depthM, double innerRadiusM, double innerDepthM, Runnable dug) {
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return false;
        double mpb = domain.scale.horizontalMetresPerBlock();
        Crater c = new Crater(x, z, radiusM / mpb, depthM);
        c.innerRadiusBlocks = Math.max(0, innerRadiusM) / mpb;
        c.innerDepthM = Math.max(0, innerDepthM);
        c.dug = dug;
        craters.add(c);
        return true;
    }

    /** Whether a crater whose middle is the column (x, z) is waiting for blocks. */
    public boolean digging(int x, int z) {
        for (Crater c : craters) if (c.x == x && c.z == z) return true;
        return false;
    }

    /** Craters waiting for blocks. */
    public int cratersPending() {
        return craters.size();
    }

    private void craters(StepBudget budget) {
        for (int k = 0; k < craters.size() && !budget.spent(); ) {
            Crater c = craters.get(k);
            // the feature share of this tick is spent: no crater gets more of it
            if (!dig(c, budget)) return;
            if (c.left == 0) {
                craters.remove(k);
                if (c.dug != null) c.dug.run();
            } else {
                k++;
            }
        }
    }

    /**
     * Writes what the feature share allows of one crater: first the column it is part way through,
     * then once round the columns still open. Columns not read yet are asked for and looked at again
     * on a later step. A step costs the open columns it probes, not the crater's square.
     *
     * @return false if the feature share ran out
     */
    private boolean dig(Crater c, StepBudget budget) {
        if (c.partI >= 0 && !column(c)) return false;
        int n = c.side * c.side, open = c.left;
        for (int seen = 0; seen < open && c.left > 0 && !budget.spent(); seen++) {
            int i = c.done.nextClearBit(c.cursor);
            if (i >= n) i = c.done.nextClearBit(0);
            c.cursor = i + 1 == n ? 0 : i + 1;
            budget.work(1);
            int x = c.x - c.reach + i % c.side, z = c.z - c.reach + i / c.side;
            double r = Math.hypot(x - c.x, z - c.z);
            ScaleDomain domain = domainAt.at(x, z);
            if (domain == null) {
                c.done.set(i);
                c.left--;
                continue;
            }
            GeoScale scale = domain.scale;
            int top = reads.floorY(x, z, surface.topY(x, z, scale.datumY()));
            if (top == HostWorld.UNKNOWN) continue; // asked for
            double ground = scale.elevationM(top + 1);
            c.partI = i;
            // dug from the ground down to the cone's floor, less what the cone already dug there took
            double inner = c.innerRadiusBlocks > 0 && r < c.innerRadiusBlocks ? c.innerDepthM * (1 - r / c.innerRadiusBlocks) : 0;
            double floorM = ground - Math.max(0, c.depthM * (1 - r / c.radiusBlocks) - inner);
            c.partNext = top;
            c.partEnd = (int) Math.ceil(scale.yAtElevation(floorM) - 0.5);
            if (!column(c)) return false;
        }
        return true;
    }

    /**
     * Writes the rest of the column the crater is part way through, as far as the feature share
     * allows: a column deeper than the share is split over steps.
     *
     * @return false if the share ran out before the column was done
     */
    private boolean column(Crater c) {
        int i = c.partI;
        int x = c.x - c.reach + i % c.side, z = c.z - c.reach + i / c.side;
        int blocks = Math.max(0, c.partNext - c.partEnd + 1);
        int now = Math.min(blocks, writes.allowance(BlockWriter.FEATURE));
        for (int k = 0; k < now; k++, c.partNext--) {
            writes.place(BlockWriter.FEATURE, x, c.partNext, z, BlockKind.AIR, BlockWriter.MODE_NATURAL);
            craterDug++;
        }
        if (now < blocks) {
            writes.unmet(BlockWriter.FEATURE, blocks - now);
            return false;
        }
        c.done.set(i);
        c.left--;
        c.partI = -1;
        return true;
    }

    /**
     * The craters still being written, for {@code world.json}: the explosion has already changed the
     * saved ground water (its seal is gone), so its crater is kept too, or it would never be dug. A
     * crater keeps its open columns as runs of the square's indices, and its part-written column.
     */
    public JsonArray cratersToJson() {
        JsonArray array = new JsonArray();
        for (Crater c : craters) {
            JsonObject o = new JsonObject();
            o.addProperty("x", c.x);
            o.addProperty("z", c.z);
            o.addProperty("radiusBlocks", c.radiusBlocks);
            o.addProperty("depthM", c.depthM);
            o.addProperty("innerRadiusBlocks", c.innerRadiusBlocks);
            o.addProperty("innerDepthM", c.innerDepthM);
            o.addProperty("cursor", c.cursor);
            JsonArray open = new JsonArray();
            int n = c.side * c.side;
            for (int from = 0; ; ) {
                int start = c.done.nextClearBit(from);
                if (start >= n) break;
                int end = c.done.nextSetBit(start);
                if (end < 0 || end > n) end = n;
                open.add(start);
                open.add(end);
                from = end;
            }
            o.add("open", open);
            JsonArray part = new JsonArray();
            if (c.partI >= 0) {
                part.add(c.partI);
                part.add(c.partNext);
                part.add(c.partEnd);
            }
            o.add("part", part);
            array.add(o);
        }
        return array;
    }

    /** Takes back the craters {@link #cratersToJson} wrote. */
    public void loadCraters(JsonArray array) throws IOException {
        craters.clear();
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a crater is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "crater", "x", "z", "radiusBlocks", "depthM", "innerRadiusBlocks", "innerDepthM", "cursor", "open", "part");
            Crater c = new Crater(Json.int32(o, "x"), Json.int32(o, "z"), Json.number(o, "radiusBlocks"), Json.number(o, "depthM"));
            c.innerRadiusBlocks = Json.number(o, "innerRadiusBlocks");
            c.innerDepthM = Json.number(o, "innerDepthM");
            if (!(c.innerRadiusBlocks >= 0 && c.innerDepthM >= 0)) throw new IOException("a crater's inner cone is below zero");
            int n = c.side * c.side;
            c.done.set(0, n);
            c.left = 0;
            JsonArray open = Json.array(o, "open");
            if ((open.size() & 1) != 0) throw new IOException("a crater's open runs are not pairs");
            for (int k = 0; k < open.size(); k += 2) {
                int start = open.get(k).getAsInt(), end = open.get(k + 1).getAsInt();
                if (start < 0 || end > n || start >= end) throw new IOException("a crater's open run is outside its square");
                c.done.clear(start, end);
                c.left += end - start;
            }
            c.cursor = Json.int32(o, "cursor");
            if (c.cursor < 0 || c.cursor >= n) throw new IOException("a crater's cursor is outside its square");
            JsonArray part = Json.array(o, "part");
            if (part.size() == 3) {
                c.partI = part.get(0).getAsInt();
                c.partNext = part.get(1).getAsInt();
                c.partEnd = part.get(2).getAsInt();
                if (c.partI < 0 || c.partI >= n || c.done.get(c.partI)) throw new IOException("a crater's part-written column is not open");
            } else if (part.size() != 0) {
                throw new IOException("a crater's part-written column is not three numbers");
            }
            if (c.left > 0) craters.add(c);
        }
    }

    /** Whether nothing is left to keep a feature for. */
    private boolean idle(Feature f) {
        if (f.kind != FeatureKind.NONE || f.drawn() || f.inFlight() || f.touched) return false;
        int x = f.x(), z = f.z();
        // a dose that has not been shown yet waits for somebody to come near
        return !(gas.acidDosePpmS(x, z) >= (f.acidStage + 1) * copperDose) && view(x, z) == 0;
    }

    private int view(int x, int z) {
        return view == null ? 0 : view.gasLevel(x, 0, z);
    }

    private static double interpolate(ColumnValue value, int x, int z, int shift) {
        if (shift == 0) return value.at(x, z);
        int size = 1 << shift, half = size >> 1;
        double fx = (x + 0.5) / size - 0.5, fz = (z + 0.5) / size - 0.5;
        int x0 = (int) Math.floor(fx), z0 = (int) Math.floor(fz);
        double wx = fx - x0, wz = fz - z0, sum = 0;
        for (int k = 0; k < 4; k++) {
            double w = ((k & 1) == 0 ? 1 - wx : wx) * ((k & 2) == 0 ? 1 - wz : wz);
            if (w != 0) sum += w * value.at(((x0 + (k & 1)) << shift) + half, ((z0 + (k >> 1)) << shift) + half);
        }
        return sum;
    }

    private int floor(GeoPatch p, int x, int z) {
        return reads.floorY(x, z, surface.topY(x, z, p.domain.scale.datumY()));
    }

    private void evaluate(Feature f) {
        GeoPatch p = f.patch;
        int x = f.x(), z = f.z();
        GeoScale scale = p.domain.scale;
        evaluations++;
        double t = water.shallowC(x, z), flux = water.steamFluxKgPerM2S(x, z), dt = clockS - f.seenS;
        if (f.seenS != f.seenS) f.steamAvg = (float) flux;
        else if (dt > 0) f.steamAvg += (float) ((flux - f.steamAvg) * -Math.expm1(-dt / STEAM_AVERAGE_S));
        if (flux == 0 && f.steamAvg < 1e-12f) f.steamAvg = 0;
        int top = surface.topY(x, z, scale.datumY());
        double elevation = scale.elevationM(top + 1), headM = water.headM(x, z), tableDepth = Math.max(0, elevation - headM);
        double reservoir = water.reservoirDepthM(), airC = air.airC(x, z);
        double boilSurface = WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(elevation));
        double boilReservoir = WaterSaturation.boilingPointC(reservoir, Math.min(headM, elevation));
        double springKg = water.springKgPerM2S(x, z);
        FeatureKind kind = classify(t, airC, f.steamAvg, condenses(RockTable.conductivity(BlockKind.ROCK), boilSurface, airC, reservoir),
                tableDepth > 0, headM >= elevation || springKg > 0, surface.wet(x, z), Shallow.saturation(reservoir, tableDepth), boilSurface,
                boilReservoir, WATER_DENSITY * water.conductivity(x, z, reservoir),
                f.crust != null || displayM > 0 && gas.sulfurKgPerM2(x, z) / SULFUR_DENSITY >= displayM);
        // the water that seeps out carries its heat whatever the column is named: a name that took the heat would undo itself
        if (springKg > 0 && dt > 0 && t == t) discharge(p, x, top, z, springKg * p.areaM2 * dt, t, airC);
        if (f.assumed) kind = f.kind;
        if (kind != f.kind) {
            f.kind = kind;
            if (f.depth == 0) f.anchored = false; // a vent and a pool are not placed by the same rule
        }
        f.evalC = (float) t;
        f.seenS = clockS;
        // the ground is gone over again only when what it is owed has changed
        f.alterWant = (EffectRules.melts(t) ? MELT : 0) | (EffectRules.woodBurns(t) ? BURN : t > EffectRules.PLANT_C ? HOT : 0)
                | (EffectRules.plantsTolerate(t, gas.ppm(GasSpecies.SO2, x, top + 1, z)) ? 0 : SOUR)
                | (water.alteration(x, z) >= ARGILLIC_SHARE ? CLAY : 0);
        boolean fresh = (f.alterWant & ~f.alterDone) != 0;
        f.alterDone &= f.alterWant;
        if (fresh && f.altered) {
            f.sweep = 0;
            f.altered = false;
        }
        f.refused = null;
        f.cinnabarRefused = 0;
        p.dirty = true;
        work(f);
    }

    /** The water of a spring leaves at the temperature of the shallow ground: that heat leaves the top cell with it. */
    private void discharge(GeoPatch p, int x, int top, int z, double kg, double shallowC, double airC) {
        if (heat == null || !(shallowC > airC)) return;
        BlockKind rock = heat.material(x, top, z);
        if (rock == null || RockTable.isVoid(rock)) return;
        double held = (heat.enthalpyJPerM3(rock, heat.temperatureC(x, top, z)) - heat.enthalpyJPerM3(rock, airC)) * p.domain.grid.volumeM3(top);
        double joules = Math.min(kg * WATER_HEAT_J_PER_KG_K * (shallowC - airC), DISCHARGE_SHARE * held);
        if (!(joules > 0)) return;
        heat.addJ(x, top, z, -joules);
        dischargedJ += joules;
    }

    // ---- blocks ----

    private boolean allow() {
        if (writes.allowance(BlockWriter.FEATURE) > 0) return true;
        writes.unmet(BlockWriter.FEATURE, 1);
        return false;
    }

    /** Writes what a feature is owed, within the tick's allowance. Whether it has more to do. */
    private boolean express(Feature f) {
        if (steps - f.refusedStep < RETRY_STEPS) {
            awaiting++;
            return true;
        }
        boolean more = false;
        if (f.depth > 0 || f.kind.pool()) more = pool(f);
        if (displayM > 0) more |= crust(f);
        return more || f.inFlight();
    }

    private double blockKg(GeoPatch p, int y) {
        return WATER_DENSITY * p.domain.grid.blockVolumeM3(y);
    }

    private boolean pool(Feature f) {
        GeoPatch p = f.patch;
        boolean want = f.kind.pool();
        if (f.depth == 0) {
            if (!anchorPool(f)) {
                f.refusedStep = steps;
                awaiting++;
                return true;
            }
            index(f, true);
            p.dirty = true;
        }
        if (f.check && f.checkWait == 0 && steps - f.checkStep >= CHECK_STEPS) {
            f.check = false;
            f.checkStep = steps;
            long top = Keys.sectionOf(f.ax, f.ay, f.az), bottom = Keys.sectionOf(f.ax, f.underY(), f.az);
            service.requestSection(top, 1);
            f.checkWait = 1;
            if (bottom != top) {
                service.requestSection(bottom, 1);
                f.checkWait = 2;
            }
        }
        if (f.check || f.checkWait > 0) return true;
        // a pool holds no more water than its blocks
        double holds = 0;
        for (int level = 0, have = f.water | f.waterPending; level < f.depth; level++) if ((have & 1 << level) != 0) holds += blockKg(p, f.ay - level);
        if (f.storedWaterKg > holds) f.storedWaterKg = holds;
        if (view != null) view.hold(FieldView.HOLD_FEATURE, f.ax, f.underY(), f.az, f.under == Feature.UNDER_LAVA || f.underPending && f.kind == FeatureKind.GEYSER_CONTINUOUS);
        if (!reads.cached(f.ax, f.az)) {
            reads.request(f.ax, f.az, f.ay); // read by the next tick; a write that is refused meanwhile waits by itself
        } else if (reads.state(f.ax, f.az) != HostWorld.STATE_OPEN) {
            // nobody may write there now
            f.refusedStep = steps;
            awaiting++;
            return true;
        }
        return want ? fill(f) : drain(f);
    }

    private boolean fill(Feature f) {
        GeoPatch p = f.patch;
        f.drainS = Double.NaN;
        for (int level = f.depth - 1; level >= 0; level--) {
            int bit = 1 << level;
            if (((f.water | f.waterPending) & bit) != 0) continue;
            if (!allow()) return true;
            int y = f.ay - level;
            // the water of a pool comes out of the ground under it
            water.withdrawKg(f.ax, f.az, blockKg(p, y), WaterBudget.Use.POOL);
            writes.place(BlockWriter.FEATURE, f.ax, y, f.az, BlockKind.WATER, BlockWriter.MODE_POOL);
            f.waterPending |= bit;
        }
        boolean full = f.water == (1 << f.depth) - 1;
        int x = f.x(), z = f.z();
        if (full && !f.potent && !f.bedPending && displayM > 0 && affordable(f) >= 1) {
            if (!allow()) return true;
            writes.place(BlockWriter.FEATURE, f.ax, f.bedY(), f.az, BlockKind.POTENT_SULFUR, BlockWriter.MODE_NATURAL);
            f.bedPending = true;
            f.pendingSulfur++;
        }
        int desired = f.kind == FeatureKind.GEYSER_PERIODIC ? Feature.UNDER_CRUST : f.kind == FeatureKind.GEYSER_CONTINUOUS ? Feature.UNDER_LAVA : Feature.UNDER_NONE;
        if (f.potent && f.under != desired && !f.underPending && !under(f, desired)) return true;
        if (full && f.evalC >= CINNABAR_MIN_C && f.evalC <= CINNABAR_MAX_C && (f.cinnabar | f.cinnabarPending | f.cinnabarRefused) != 15
                && (f.potent || f.crust != null || gas.sulfurKgPerM2(x, z) > 0)
                && Shallow.saturation(water.reservoirDepthM(), water.tableDepthM(x, z)) >= CINNABAR_SATURATION) {
            for (int i = 0; i < 4; i++) {
                int bit = 1 << i;
                if (((f.cinnabar | f.cinnabarPending | f.cinnabarRefused) & bit) != 0) continue;
                if (crusted(f.ax + DX[i], f.az + DZ[i])) {
                    // sulfur came first: the rim there stays sulfur
                    f.cinnabarRefused |= bit;
                    continue;
                }
                if (!allow()) return true;
                writes.place(BlockWriter.FEATURE, f.ax + DX[i], f.ay, f.az + DZ[i], BlockKind.CINNABAR, BlockWriter.MODE_NATURAL);
                f.cinnabarPending |= bit;
            }
        }
        return false;
    }

    /**
     * Queues the block under the bed. False when the tick's allowance is used up. Only the feature's own
     * lava or crust is ever replaced by rock (a plug nobody drew is not written): it freezes to the rock
     * of the local silica, that of the heat field's cell there (a magma's law, or the rock), else of the
     * cell under it, else the crust's.
     */
    private boolean under(Feature f, int desired) {
        if (!allow()) return false;
        int y = f.underY();
        BlockKind kind = desired == Feature.UNDER_LAVA ? BlockKind.LAVA : desired == Feature.UNDER_CRUST ? BlockKind.MOLTEN_CRUST : plugRock(f.ax, y, f.az);
        writes.place(BlockWriter.FEATURE, f.ax, y, f.az, kind, f.under == Feature.UNDER_NONE ? BlockWriter.MODE_NATURAL : BlockWriter.MODE_OWN);
        if (desired == Feature.UNDER_LAVA && view != null) view.hold(FieldView.HOLD_FEATURE, f.ax, y, f.az, true);
        f.underPending = true;
        return true;
    }

    private BlockKind plugRock(int x, int y, int z) {
        BlockKind there = heat.material(x, y, z);
        if (there == null || RockTable.isVoid(there)) there = heat.material(x, y - 1, z);
        if (there == null || RockTable.isVoid(there)) there = BlockKind.ROCK;
        return LavaRheology.rock(heat.silicaWt(there.ordinal()), false, 0, 0);
    }

    /**
     * A pool that is no longer fed loses its water: it seeps back into the ground where the water
     * table lies under it (unit gradient, and no more than the drained pores between the table and
     * the ground hold), and it leaves with the steam where the ground under it boils. Its blocks go
     * as its water does.
     */
    private boolean drain(Feature f) {
        GeoPatch p = f.patch;
        if (f.drainS != f.drainS) f.drainS = clockS;
        double dt = clockS - f.drainS;
        f.drainS = clockS;
        if (f.storedWaterKg > 0 && dt > 0) {
            // no more than the ground has room for: what would lift the table past the ground comes back out as a spring
            double seep = water.tableDepthM(f.ax, f.az) > 0
                    ? Math.min(Math.min(f.storedWaterKg, WATER_DENSITY * water.conductivity(f.ax, f.az, 0) * p.blockAreaM2 * dt), water.roomKg(f.ax, f.az)) : 0;
            if (seep > 0) {
                f.storedWaterKg -= seep;
                water.returnKg(f.ax, f.az, seep);
            }
            // what boils off was booked as the pool's when it was taken, and stays that
            double boiled = Math.min(f.storedWaterKg, water.steamFluxKgPerM2S(f.ax, f.az) * p.blockAreaM2 * dt);
            f.storedWaterKg -= boiled;
            poolBoiledKg += boiled;
            p.dirty = true;
        }
        int target = (int) Math.ceil(f.storedWaterKg / blockKg(p, f.ay) - 1e-9);
        for (int level = 0; level < f.depth && Integer.bitCount(f.water & ~f.waterPending) > target; level++) {
            int bit = 1 << level;
            if ((f.water & bit) == 0 || (f.waterPending & bit) != 0) continue;
            if (!allow()) return true;
            writes.place(BlockWriter.FEATURE, f.ax, f.ay - level, f.az, BlockKind.AIR, BlockWriter.MODE_DRY);
            f.waterPending |= bit;
        }
        if (f.water != 0 || f.waterPending != 0 || f.storedWaterKg > 0) return true;
        if (f.under != Feature.UNDER_NONE) {
            if (!f.underPending) under(f, Feature.UNDER_NONE);
            return true;
        }
        if (f.inFlight()) return true;
        // retired: the pit, the sulfur and the cinnabar stay as they are
        if (view != null) view.hold(FieldView.HOLD_FEATURE, f.ax, f.underY(), f.az, false);
        index(f, false);
        f.depth = 0;
        f.potent = false;
        f.cinnabar = 0;
        f.anchored = false;
        f.drainS = Double.NaN;
        p.dirty = true;
        return false;
    }

    /**
     * The block column of a pool: of the columns of the cell whose four neighbours stand no lower
     * (water would run off anywhere else), the one where the interpolated head stands highest over
     * the real floor; exact ties go to the first in coordinate order. False while a floor is not
     * read yet, or where the cell has no such column.
     */
    private boolean anchorPool(Feature f) {
        GeoPatch p = f.patch;
        GeoScale scale = p.domain.scale;
        if (floor(p, f.x(), f.z()) == HostWorld.UNKNOWN) return false;
        int x0 = p.x0(f.cell), z0 = p.z0(f.cell), bestX = 0, bestZ = 0, bestY = HostWorld.UNKNOWN;
        double best = Double.NEGATIVE_INFINITY, bestHead = 0;
        boolean unknown = false;
        for (int dz = 0; dz < p.side; dz++) {
            for (int dx = 0; dx < p.side; dx++) {
                int x = x0 + dx, z = z0 + dz, y = floor(p, x, z);
                if (y == HostWorld.UNKNOWN) {
                    unknown = true;
                    continue;
                }
                if (reads.water(x, z) > 0) continue;
                if (Feature.get(f.spike, p.column(x, z))) continue; // a spike stands on the floor the water would take
                boolean contained = true;
                for (int d = 0; d < 4; d++) {
                    int ny = floor(p, x + DX[d], z + DZ[d]);
                    if (ny == HostWorld.UNKNOWN) unknown = true;
                    else if (ny < y) contained = false;
                }
                if (!contained) continue;
                double headM = interpolate(head, x, z, p.shift), excess = headM - scale.elevationM(y + 1);
                if (excess > best) {
                    best = excess;
                    bestHead = headM;
                    bestX = x;
                    bestZ = z;
                    bestY = y;
                }
            }
        }
        if (unknown || bestY == HostWorld.UNKNOWN) return false;
        f.ax = bestX;
        f.ay = bestY;
        f.az = bestZ;
        f.anchored = true;
        f.depth = (int) Math.clamp(Math.ceil(scale.yAtElevation(bestHead) - (bestY + 1)), 1, MAX_POOL_DEPTH);
        // the floor is the bed of a pool that retired here: this pool's water goes where it lies
        f.dugBedY = reads.surfaceKind(bestX, bestZ) == BlockKind.POTENT_SULFUR ? bestY : HostWorld.UNKNOWN;
        f.water = f.waterPending = 0;
        f.under = Feature.UNDER_NONE;
        f.potent = false;
        f.cinnabar = 0;
        return true;
    }

    /** The block column a fumarole vents at: where the interpolated steam times the conductivity of the surface block is largest. */
    private boolean anchorVent(Feature f) {
        GeoPatch p = f.patch;
        int x0 = p.x0(f.cell), z0 = p.z0(f.cell), bestX = 0, bestZ = 0, bestY = HostWorld.UNKNOWN;
        double best = Double.NEGATIVE_INFINITY;
        for (int dz = 0; dz < p.side; dz++) {
            for (int dx = 0; dx < p.side; dx++) {
                int x = x0 + dx, z = z0 + dz, y = floor(p, x, z);
                if (y == HostWorld.UNKNOWN) return false;
                BlockKind kind = reads.surfaceKind(x, z);
                double score = interpolate(steam, x, z, p.shift) * (kind == null ? 0 : RockTable.hydraulicConductivity(kind));
                if (score > best) {
                    best = score;
                    bestX = x;
                    bestZ = z;
                    bestY = y;
                }
            }
        }
        if (bestY == HostWorld.UNKNOWN) return false;
        f.ax = bestX;
        f.ay = bestY;
        f.az = bestZ;
        f.anchored = true;
        p.dirty = true;
        return true;
    }

    /** Blocks of sulfur the cell's ground holds the mass for, less those under way. */
    private int affordable(Feature f) {
        GeoPatch p = f.patch;
        double held = gas.sulfurKgPerM2(f.x(), f.z()) * p.areaM2;
        return (int) Math.min(1 << 20, Math.floor(held / sulfurBlockKg(displayM, p.blockAreaM2) + 1e-9)) - f.pendingSulfur;
    }

    /** Whether a block column is a pool's water or a block of its cinnabar rim, written or under way: a crust does not cover it. */
    private boolean poolBlock(int x, int z) {
        if (pools.isEmpty()) return false;
        if (poolAt(x, z) != null) return true;
        for (int i = 0; i < 4; i++) {
            Feature f = poolAt(x - DX[i], z - DZ[i]);
            if (f != null && ((f.cinnabar | f.cinnabarPending) & 1 << i) != 0) return true;
        }
        return false;
    }

    private static boolean mineral(BlockKind kind) {
        return kind == BlockKind.SULFUR || kind == BlockKind.POTENT_SULFUR || kind == BlockKind.CINNABAR;
    }

    private boolean crusted(int x, int z) {
        Feature f = featureAt(x, z);
        return f != null && Feature.get(f.crust, f.patch.column(x, z));
    }

    /**
     * The sulfur of a cell as blocks: once the deposit is as thick as the display thickness, one
     * block column after another becomes sulfur, richest first by the interpolated deposit, each for
     * the mass of its own area at that thickness; then spikes on columns whose four neighbours are sulfur.
     */
    private boolean crust(Feature f) {
        GeoPatch p = f.patch;
        int x = f.x(), z = f.z();
        if (f.crust == null && !(gas.sulfurKgPerM2(x, z) / SULFUR_DENSITY >= displayM)) return false;
        int afford = Math.min(affordable(f), SULFUR_PER_PASS);
        if (afford <= 0) return false;
        int x0 = p.x0(f.cell), z0 = p.z0(f.cell);
        boolean waits = false, retry = false;
        java.util.Arrays.fill(skip, 0);
        for (; afford > 0; afford--) {
            int best = -1, segment = 0;
            double bestScore = Double.NEGATIVE_INFINITY;
            // the crust first: a spike only where no ground is left to cover
            for (int pass = 0; pass < 2 && best < 0; pass++) {
                for (int i = 0; i < p.columns; i++) {
                    if (Feature.get(f.pending, i) || Feature.get(f.refused, i) || Feature.get(skip, i)) continue;
                    int bx = x0 + i % p.side, bz = z0 + i / p.side;
                    boolean has = Feature.get(f.crust, i);
                    int seg = 0;
                    if (pass == 0) {
                        if (has || poolBlock(bx, bz)) continue;
                    } else {
                        if (!has) continue;
                        seg = !Feature.get(f.spike, i) ? 1 : SPIKE_SEGMENTS > 1 && !Feature.get(f.spike2, i) ? 2 : 0;
                        if (seg == 0 || !(crusted(bx - 1, bz) && crusted(bx + 1, bz) && crusted(bx, bz - 1) && crusted(bx, bz + 1))) continue;
                    }
                    double score = interpolate(sulfur, bx, bz, p.shift);
                    if (score > bestScore) {
                        bestScore = score;
                        best = i;
                        segment = seg;
                    }
                }
            }
            if (best < 0) break;
            int bx = x0 + best % p.side, bz = z0 + best / p.side, y = floor(p, bx, bz);
            if (y == HostWorld.UNKNOWN) {
                if (reads.cached(bx, bz)) {
                    // not open: the column waits for the next review, the others go on
                    Feature.set(f.refused = f.bits(f.refused), best, true);
                    waits = true;
                } else {
                    // asked for: read by the next tick
                    Feature.set(skip, best, true);
                    retry = true;
                }
                afford++;
                continue;
            }
            if (segment == 0 && mineral(reads.surfaceKind(bx, bz))) {
                // the bed of a pool that was, or a rim: a mineral already, not covered twice
                Feature.set(f.refused = f.bits(f.refused), best, true);
                afford++;
                continue;
            }
            if (!allow()) return true;
            if (segment == 0) writes.place(BlockWriter.FEATURE, bx, y, bz, BlockKind.SULFUR, BlockWriter.MODE_NATURAL);
            else writes.place(BlockWriter.FEATURE, bx, y + segment, bz, BlockKind.SULFUR_SPIKE, BlockWriter.MODE_SPIKE);
            Feature.set(f.pending = f.bits(f.pending), best, true);
            f.pendingSulfur++;
        }
        if (waits) awaiting++;
        return retry;
    }

    private void takeSulfur(GeoPatch p, int x, int z) {
        p.sulfurTakenKg += gas.takeSulfurKg(x, z, sulfurBlockKg(displayM, p.blockAreaM2));
        p.dirty = true;
    }

    /** A queued block was written, or refused. */
    @Override
    public void written(int x, int y, int z, int kindOrdinal, byte mode, boolean done) {
        if (mode == BlockWriter.MODE_ALTER) return;
        BlockKind kind = BlockKind.of(kindOrdinal);
        if (done) reads.invalidate(x, z);
        switch (kind) {
            case SULFUR, SULFUR_SPIKE -> {
                Feature f = featureAt(x, z);
                if (f == null) return;
                GeoPatch p = f.patch;
                int i = p.column(x, z);
                if (f.pending != null) Feature.set(f.pending, i, false);
                f.pendingSulfur = Math.max(0, f.pendingSulfur - 1);
                if (!done) {
                    Feature.set(f.refused = f.bits(f.refused), i, true);
                } else if (kind == BlockKind.SULFUR) {
                    Feature.set(f.crust = f.bits(f.crust), i, true);
                    sulfurBlocks++;
                    takeSulfur(p, x, z);
                } else {
                    if (!Feature.get(f.spike, i)) Feature.set(f.spike = f.bits(f.spike), i, true);
                    else Feature.set(f.spike2 = f.bits(f.spike2), i, true);
                    spikeBlocks++;
                    takeSulfur(p, x, z);
                }
                p.dirty = true;
                work(f);
            }
            case CINNABAR -> {
                for (int i = 0; i < 4; i++) {
                    Feature f = poolAt(x - DX[i], z - DZ[i]);
                    if (f == null || f.ay != y || (f.cinnabarPending & 1 << i) == 0) continue;
                    f.cinnabarPending &= ~(1 << i);
                    if (done) {
                        f.cinnabar |= 1 << i;
                        cinnabarBlocks++;
                    } else {
                        f.cinnabarRefused |= 1 << i;
                    }
                    f.patch.dirty = true;
                    return;
                }
            }
            default -> {
                Feature f = poolAt(x, z);
                if (f == null) return;
                GeoPatch p = f.patch;
                p.dirty = true;
                work(f);
                int level = f.ay - y;
                if (kind == BlockKind.WATER || kind == BlockKind.AIR) {
                    if (level < 0 || level >= f.depth) return;
                    int bit = 1 << level;
                    f.waterPending &= ~bit;
                    if (kind == BlockKind.AIR) {
                        f.water &= ~bit;
                    } else if (done) {
                        f.water |= bit;
                        f.storedWaterKg += blockKg(p, y);
                        waterBlocks++;
                        if (y == f.dugBedY) {
                            bedsDug++;
                            f.dugBedY = HostWorld.UNKNOWN;
                        }
                        if (level == 0 && Feature.get(f.crust, p.column(x, z))) {
                            // the water took the crust's block: its sulfur lies under the pool, in the ground again.
                            // A block holds what was taken for it, at most a block's mass, and never more than its
                            // patch's blocks took (one written short of a block, or at another display thickness).
                            Feature.set(f.crust, p.column(x, z), false);
                            if (Feature.count(f.crust) == 0) f.crust = null;
                            sulfurBlocks--;
                            double kg = Math.min(sulfurBlockKg(displayM, p.blockAreaM2), p.sulfurTakenKg);
                            p.sulfurTakenKg = Math.max(0, p.sulfurTakenKg - gas.returnSulfurKg(x, z, kg));
                        }
                    } else {
                        // not dug: the ground keeps its water
                        water.returnKg(x, z, blockKg(p, y));
                        f.refusedStep = steps;
                    }
                } else if (kind == BlockKind.POTENT_SULFUR) {
                    if (y != f.bedY()) return;
                    f.bedPending = false;
                    f.pendingSulfur = Math.max(0, f.pendingSulfur - 1);
                    if (done) {
                        f.potent = true;
                        potentBlocks++;
                        takeSulfur(p, x, z);
                        if (biomes) {
                            biomeXZ.add(Keys.column(x, z));
                            biomeY.add(y);
                        }
                    } else {
                        f.refusedStep = steps;
                    }
                } else if (y == f.underY()) {
                    f.underPending = false;
                    if (done) f.under = kind == BlockKind.LAVA ? Feature.UNDER_LAVA : kind == BlockKind.MOLTEN_CRUST ? Feature.UNDER_CRUST : Feature.UNDER_NONE;
                    else if (mode == BlockWriter.MODE_OWN) f.under = Feature.UNDER_NONE; // it is no longer what was put there
                    else f.refusedStep = steps;
                    if (view != null) view.hold(FieldView.HOLD_FEATURE, x, y, z, f.under == Feature.UNDER_LAVA);
                }
            }
        }
    }

    // ---- what a player near a feature gets ----

    /** Where players are (blocks): features near one puff and alter their ground. The arrays are copied. */
    public void viewers(int n, int[] xs, int[] ys, int[] zs) {
        if (viewerX.length < n) {
            viewerX = new int[n];
            viewerY = new int[n];
            viewerZ = new int[n];
        }
        System.arraycopy(xs, 0, viewerX, 0, n);
        System.arraycopy(ys, 0, viewerY, 0, n);
        System.arraycopy(zs, 0, viewerZ, 0, n);
        viewers = n;
        for (int i = 0; i < visible.size(); i++) visible.get(i).visible = false;
        visible.clear();
        if (patches.isEmpty()) return;
        for (int v = 0; v < n; v++) {
            int vx = xs[v], vz = zs[v];
            for (int rz = vz - VIEW_BLOCKS >> 8; rz <= vz + VIEW_BLOCKS >> 8; rz++) {
                for (int rx = vx - VIEW_BLOCKS >> 8; rx <= vx + VIEW_BLOCKS >> 8; rx++) {
                    GeoPatch p = patches.get(Keys.region(rx, 0, rz));
                    if (p == null) continue;
                    for (int i = 0; i < p.list.size(); i++) {
                        Feature f = p.list.get(i);
                        if (f.visible || Math.abs(f.x() - vx) > VIEW_BLOCKS || Math.abs(f.z() - vz) > VIEW_BLOCKS) continue;
                        f.visible = true;
                        visible.add(f);
                    }
                }
            }
        }
    }

    private void emit(WorldEffect kind, int x, int y, int z, double intensity) {
        if (effects == MAX_EFFECTS) {
            effectsDropped++;
            return;
        }
        effectKind[effects] = (byte) kind.ordinal();
        effectX[effects] = x;
        effectY[effects] = y;
        effectZ[effects] = z;
        effectIntensity[effects++] = (float) intensity;
    }

    /** Hands the effects made since the last call to a host, in the order they were made. */
    public void drainEffects(WorldEffect.Sink sink) {
        WorldEffect[] kinds = WorldEffect.values();
        for (int i = 0; i < effects; i++) sink.effect(kinds[effectKind[i]], effectX[i], effectY[i], effectZ[i], effectIntensity[i]);
        effects = 0;
    }

    public int pendingEffects() {
        return effects;
    }

    /** Biome changes of one chunk, made by a thread that owns it. */
    public void serve(HostWorld world, int chunkX, int chunkZ) {
        if (biomeXZ.isEmpty()) return;
        int kept = 0;
        for (int i = 0; i < biomeXZ.size(); i++) {
            long column = biomeXZ.getLong(i);
            int x = Keys.columnX(column), z = Keys.columnZ(column), y = biomeY.getInt(i);
            if (x >> 4 == chunkX && z >> 4 == chunkZ) {
                if (world.loaded(chunkX, y >> 4, chunkZ)) world.setBiome(x, y, z, SULFUR_BIOME);
            } else {
                biomeXZ.set(kept, column);
                biomeY.set(kept++, y);
            }
        }
        biomeXZ.size(kept);
        biomeY.size(kept);
    }

    /** {@link #serve} for every chunk: for hosts where one thread owns the whole world. */
    public void serveAll(HostWorld world) {
        for (int i = 0; i < biomeXZ.size(); i++) {
            long column = biomeXZ.getLong(i);
            int x = Keys.columnX(column), z = Keys.columnZ(column), y = biomeY.getInt(i);
            if (world.loaded(x >> 4, y >> 4, z >> 4)) world.setBiome(x, y, z, SULFUR_BIOME);
        }
        biomeXZ.clear();
        biomeY.clear();
    }

    public void pendingChunks(java.util.function.LongConsumer chunkKeys) {
        for (int i = 0; i < biomeXZ.size(); i++) {
            long column = biomeXZ.getLong(i);
            chunkKeys.accept(Keys.column(Keys.columnX(column) >> 4, Keys.columnZ(column) >> 4));
        }
    }

    private void show(StepBudget budget) {
        double dt = effectsS == effectsS ? clockS - effectsS : 0;
        for (int i = 0; i < visible.size() && !budget.spent(); i++) {
            Feature f = visible.get(i);
            if (f.slot < 0) continue;
            GeoPatch p = f.patch;
            int x = f.x(), z = f.z();
            double flux = water.steamFluxKgPerM2S(x, z);
            int top = surface.topY(x, z, p.domain.scale.datumY());
            boolean boiling = f.evalC == f.evalC && EffectRules.boils(f.evalC, p.domain.scale.elevationM(top + 1));
            if (flux > 0 && dt > 0) {
                double kg = flux * p.areaM2 * dt;
                f.puffKg += (float) kg;
                if (boiling && evaporation) f.evapKg = (float) Math.min(f.evapKg + kg, MAX_POOL_DEPTH * blockKg(p, top + 1));
                if (f.puffKg >= PUFF_KG) {
                    f.puffKg = (float) Math.min(f.puffKg - PUFF_KG, PUFF_KG);
                    if (f.kind == FeatureKind.FUMAROLE && !f.anchored) anchorVent(f);
                    if (f.anchored) emit(f.kind == FeatureKind.FUMAROLE ? WorldEffect.FUMAROLE : WorldEffect.STEAM, f.ax, f.ay + 1, f.az, flux);
                    else emit(WorldEffect.STEAM, x, top + 1, z, flux);
                }
                p.dirty = true;
            }
            int stages = EffectRules.copperStages(f.acidStage * copperDose, gas.acidDosePpmS(x, z), copperDose);
            if (stages > 0) {
                // copper has three stages to go through: more than that is not shown twice
                for (int s = Math.min(stages, 3); s > 0; s--) emit(WorldEffect.COPPER, p.x0(f.cell), top, p.z0(f.cell), p.side);
                f.acidStage += stages;
                p.dirty = true;
            }
            // steam enough to boil a block away: the ground is gone over again for standing water
            if (f.sweep < 0 && boiling && evaporation && f.evapKg >= blockKg(p, top + 1)) f.sweep = 0;
            if (f.sweep >= 0 && !sweep(f, top, boiling)) break;
            budget.work(WORK_UNITS);
        }
        if (steps % CUE_STEPS == 0) cues();
    }

    /**
     * The ground of a feature as a player finds it: snow and ice melted, plants dead where the soil
     * is too hot or the air too sour, wood burnt, standing water boiled off. A few block columns per
     * step, once per review; boiling goes on for as long as water stands there. False when the
     * tick's alterations are used up.
     */
    private boolean sweep(Feature f, int top, boolean boiling) {
        GeoPatch p = f.patch;
        double waterKg = blockKg(p, top + 1);
        if (f.altered && !(boiling && evaporation && f.evapKg >= waterKg)) return true;
        int x0 = p.x0(f.cell), z0 = p.z0(f.cell);
        int want = f.alterWant;
        boolean melts = (want & MELT) != 0, burns = (want & BURN) != 0, hot = (want & HOT) != 0, sour = !burns && !hot && (want & SOUR) != 0;
        boolean clay = (want & CLAY) != 0;
        if (f.sweep == 0 && !f.altered) f.alterDone = want;
        for (int n = SWEEP_COLUMNS; n > 0 && f.sweep < p.columns; n--, f.sweep++) {
            if (writes.allowance(BlockWriter.ALTER) < 5) {
                writes.unmet(BlockWriter.ALTER, 5);
                return false;
            }
            int x = x0 + f.sweep % p.side, z = z0 + f.sweep / p.side, y = floor(p, x, z);
            if (y == HostWorld.UNKNOWN) return true; // asked for: the sweep goes on when the column is read
            if (!f.altered) {
                if (melts) {
                    BlockKind kind = reads.surfaceKind(x, z);
                    if (kind == BlockKind.SNOW || kind == BlockKind.ICE) alter(x, y, z, Alteration.MELT_SNOW);
                    alter(x, y + 1, z, Alteration.MELT_SNOW);
                }
                if (burns) {
                    alter(x, y + 1, z, Alteration.BURN_TREE);
                    disturbed(p, x, y, z, SuccessionConstants.ALL);
                } else if (hot) {
                    alter(x, y, z, Alteration.SCORCH);
                    alter(x, y + 1, z, Alteration.KILL_TREE);
                    disturbed(p, x, y, z, SuccessionConstants.ALL);
                } else if (sour) {
                    alter(x, y + 1, z, Alteration.KILL_PLANT);
                    // small plants go, trees stay
                    disturbed(p, x, y, z, SuccessionConstants.ALL & ~SuccessionConstants.bit(SuccessionConstants.TREE));
                }
                // the bleached ground: the block a player stands on, where most of the rock is clay
                if (clay) alter(x, y, z, Alteration.ARGILLIZE);
            }
            int standing = reads.water(x, z);
            if (standing > 0 && boiling && evaporation && !(f.depth > 0 && x == f.ax && z == f.az)) {
                f.sawWater = true;
                // a sea is not boiled away block by block
                boolean sea = (water.flags(x, z) & WaterPatch.FIXED_SURFACE) != 0 && standing >= 2;
                if (!sea && f.evapKg >= waterKg) {
                    alter(x, y + standing, z, Alteration.EVAPORATE);
                    f.evapKg -= (float) waterKg;
                }
            }
        }
        if (f.sweep >= p.columns) {
            f.altered = true;
            f.sweep = f.sawWater && boiling && evaporation ? 0 : -1;
            // steam that found no water to boil went to the air: it is not saved up for a puddle made later
            if (!f.sawWater) f.evapKg = 0;
            f.sawWater = false;
        }
        return true;
    }

    /**
     * The plants of a column were killed: booked in the deposit ledger, where its region is in memory (one being read is
     * asked for, and the next sweep of the feature books it).
     */
    private void disturbed(GeoPatch p, int x, int floor, int z, int killed) {
        if (deposits == null || !deposits.ready(x, floor, z)) return;
        deposits.disturbed(x, z, floor, killed, clockS, p.domain.scale.metresPerBlock());
    }

    private void alter(int x, int y, int z, Alteration op) {
        writes.alter(BlockWriter.ALTER, x, y, z, op.ordinal());
        alterations++;
    }

    /** What a player notices of the rock around them: that it is warm, that it hisses, that magma is near. */
    private void cues() {
        for (int v = 0; v < viewers; v++) {
            int x = viewerX[v], y = viewerY[v], z = viewerZ[v];
            ScaleDomain domain = domainAt.at(x, z);
            if (domain == null) continue;
            if (heat != null) {
                double t = heat.interpolatedC(x, y, z);
                if (t >= warmRockC) emit(EffectRules.boils(t, domain.scale.elevationM(y)) ? WorldEffect.HISS : WorldEffect.WARM_ROCK, x, y, z, t);
            }
            if (view != null && cueRange > 0) {
                double d = Math.min(near(FieldView.HOLD_EXPRESS, x, y, z), near(FieldView.HOLD_LAVA, x, y, z));
                if (d <= cueRange) emit(WorldEffect.RUMBLE, x, y, z, 1 - d / cueRange);
            }
        }
    }

    private double near(int holdLayer, int x, int y, int z) {
        double d = view.nearestHeld(holdLayer, x, y, z, cueRange);
        return d < 0 ? Double.POSITIVE_INFINITY : d;
    }

    // ---- observations ----

    @Override
    public void blockChanged(int x, int y, int z) {
        if (pools.isEmpty()) return;
        Feature f = poolAt(x, z);
        if (f == null || y > f.ay || y < f.underY()) return;
        // the engine's own writes are told by their receipts
        int level = f.ay - y;
        if (level < f.depth ? (f.waterPending & 1 << level) != 0 : y == f.bedY() ? f.bedPending : f.underPending) return;
        f.check = true;
        work(f);
    }

    /** The blocks win: what of a pool is not there any more is not the pool's any more. */
    @Override
    public void sectionObserved(long sectionKey, byte[] kinds) {
        if (pools.isEmpty()) return;
        ArrayList<Feature> list = pools.get(Keys.column(Keys.sectionX(sectionKey), Keys.sectionZ(sectionKey)));
        if (list == null) return;
        int sy = Keys.sectionY(sectionKey);
        for (int i = 0; i < list.size(); i++) {
            Feature f = list.get(i);
            if (f.ay >> 4 < sy || f.underY() >> 4 > sy) continue;
            GeoPatch p = f.patch;
            for (int level = 0; level < f.depth; level++) {
                int y = f.ay - level, bit = 1 << level;
                if (y >> 4 != sy || (f.water & bit) == 0 || (f.waterPending & bit) != 0) continue;
                if (kinds[Keys.local(f.ax, y, f.az)] == BlockKind.WATER.ordinal()) continue;
                f.water &= ~bit;
                double lost = Math.min(f.storedWaterKg, blockKg(p, y));
                f.storedWaterKg -= lost;
                poolLostKg += lost;
                p.dirty = true;
            }
            if (f.potent && f.bedY() >> 4 == sy && kinds[Keys.local(f.ax, f.bedY(), f.az)] != BlockKind.POTENT_SULFUR.ordinal()) {
                f.potent = false;
                p.dirty = true;
            }
            if (f.under != Feature.UNDER_NONE && !f.underPending && f.underY() >> 4 == sy) {
                int there = kinds[Keys.local(f.ax, f.underY(), f.az)];
                if (there != (f.under == Feature.UNDER_LAVA ? BlockKind.LAVA : BlockKind.MOLTEN_CRUST).ordinal()) {
                    f.under = Feature.UNDER_NONE;
                    if (view != null) view.hold(FieldView.HOLD_FEATURE, f.ax, f.underY(), f.az, false);
                    p.dirty = true;
                }
            }
            if (f.checkWait > 0) f.checkWait--;
            work(f);
        }
    }

    @Override
    public void sectionUnloaded(long sectionKey) {}

    // ---- reading ----

    /** Names a watched cell without asking its fields, until it is next looked at: for tests of what each kind is drawn as. */
    Feature assume(int x, int z, FeatureKind kind) {
        GeoPatch p = claim(x, z);
        Feature f = make(p, p.cell(x, z));
        f.kind = kind;
        f.assumed = true;
        f.seenS = clockS;
        work(f);
        return f;
    }

    /** The feature of the column of cells holding a block column, or null. */
    public Feature feature(int x, int z) {
        return featureAt(x, z);
    }

    /** What the ground of a block column is named; {@link FeatureKind#NONE} where nothing is watched. */
    public FeatureKind kindAt(int x, int z) {
        Feature f = featureAt(x, z);
        return f == null ? FeatureKind.NONE : f.kind;
    }

    /** Whether the block is the lava a continuous geyser stands on: held, and nobody's magma. */
    public boolean holds(int x, int y, int z) {
        Feature f = poolAt(x, z);
        return f != null && y == f.underY() && (f.under == Feature.UNDER_LAVA || f.underPending && f.kind == FeatureKind.GEYSER_CONTINUOUS);
    }

    /** Whether a block column holds such lava at any height. */
    public boolean holdsColumn(int x, int z) {
        Feature f = poolAt(x, z);
        return f != null && (f.under != Feature.UNDER_NONE || f.underPending);
    }

    public int features() {
        return all.size();
    }

    public int count(FeatureKind kind) {
        int n = 0;
        for (int i = 0; i < all.size(); i++) if (all.get(i).kind == kind) n++;
        return n;
    }

    /** The features in memory of the regions within {@code range} blocks of x, z (the caller tests each feature's own distance). */
    public void near(double x, double z, double range, java.util.function.Consumer<Feature> each) {
        int r0x = (int) Math.floor(x - range) >> Keys.REGION_SHIFT, r1x = (int) Math.floor(x + range) >> Keys.REGION_SHIFT;
        int r0z = (int) Math.floor(z - range) >> Keys.REGION_SHIFT, r1z = (int) Math.floor(z + range) >> Keys.REGION_SHIFT;
        for (int rz = r0z; rz <= r1z; rz++) {
            for (int rx = r0x; rx <= r1x; rx++) {
                GeoPatch p = patches.get(Keys.region(rx, 0, rz));
                if (p != null) for (Feature f : p.list) each.accept(f);
            }
        }
    }

    public Iterable<Feature> all() {
        return java.util.Collections.unmodifiableList(all);
    }

    /** Sulfur taken out of the ground for blocks (kg of S), in the patches in memory. */
    public double sulfurTakenKg() {
        double sum = 0;
        for (GeoPatch p : patches.values()) sum += p.sulfurTakenKg;
        return sum;
    }

    /** Water the pools hold (kg). */
    public double poolWaterKg() {
        double sum = 0;
        for (int i = 0; i < all.size(); i++) sum += all.get(i).storedWaterKg;
        return sum;
    }

    /** Every feature with what stands of it, in an order that does not depend on how they were found: what two runs are compared by. */
    public String signature() {
        long[] keys = patches.keySet().toLongArray();
        java.util.Arrays.sort(keys);
        StringBuilder out = new StringBuilder();
        for (long key : keys) {
            GeoPatch p = patches.get(key);
            for (int c = 0; c < p.cells; c++) {
                Feature f = p.features[c];
                if (f == null) continue;
                out.append(p.px).append(',').append(p.pz).append(':').append(c).append(' ').append(f.kind);
                if (f.anchored) out.append(" @").append(f.ax).append(',').append(f.ay).append(',').append(f.az);
                if (f.depth > 0) out.append(" pool ").append(f.depth).append('/').append(f.water).append(f.potent ? " potent" : "").append(" under ").append(f.under)
                        .append(" cinnabar ").append(f.cinnabar);
                if (f.crust != null) out.append(" crust ").append(java.util.Arrays.toString(f.crust));
                if (f.spike != null) out.append(" spikes ").append(java.util.Arrays.toString(f.spike)).append(java.util.Arrays.toString(f.spike2));
                out.append('\n');
            }
        }
        return out.toString();
    }

    public int patchCount() {
        return patches.size();
    }

    // ---- saving ----

    boolean keep(GeoPatch p) {
        return !p.list.isEmpty();
    }

    @Override
    public void beforeSave() {
        for (var it = patches.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            GeoPatch p = it.next().getValue();
            if (p.list.isEmpty() && p.sulfurTakenKg == 0) {
                // nothing left of it: the region file goes with it
                layer.markDirty(p.key);
                known.remove(p.key);
                domains.release(p.domain);
                p.domain = null;
                it.remove();
                lastKey = Long.MIN_VALUE;
            } else if (p.dirty) {
                p.dirty = false;
                layer.markDirty(p.key);
            }
        }
    }

    /** Call after the store dropped idle regions from memory: their patches leave the engine until they are asked for again. */
    public void afterSave() {
        for (var it = patches.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            GeoPatch p = it.next().getValue();
            if (layer.ifLoaded(p.key) != p) it.remove();
        }
        lastKey = Long.MIN_VALUE;
    }

    @Override
    public EngineStats stats() {
        return new EngineStats(0, 0, all.size(), 0, 0, 0, sulfurBlocks + spikeBlocks + potentBlocks + waterBlocks + cinnabarBlocks, awaiting);
    }
}
