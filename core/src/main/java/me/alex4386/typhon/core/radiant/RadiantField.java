package me.alex4386.typhon.core.radiant;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.JobHandle;
import me.alex4386.typhon.core.job.JobScheduler;
import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.TerrainView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Radiant heat in one world (P29, step R2): the source set, the receivers and what reaches them.
 *
 * <ul>
 *   <li><b>Sources</b>: a world job copies the molten lava cells, the ledger's hot columns and the
 *       erupting fountains in budgeted pieces, at most once per {@link #PASS_TICKS} ticks; a worker
 *       solves their surfaces and builds a {@link RadianceSources}, published by a volatile swap.
 *   <li><b>Receivers</b>: a host asks for the flux at a point from any thread ({@link #request}); each
 *       tick, if requests wait and no batch is in flight, a worker computes them against the current
 *       sources and section copies, in tasks of at most {@link #TASK_RAY_STEPS} ray steps. Each batch
 *       publishes a fresh map of its own keys ({@link #flux}).
 *   <li><b>Reach</b>: patches nearest first through the power grid, until the power not summed yet can
 *       give no more than {@link Radiance#Q_FLOOR} at the distance of the nearest one left.
 *   <li><b>Shielding</b>: one ray per top within {@link Radiance#NEAR_SIDES} patch sides, one per patch
 *       beyond, one per fountain segment; all or nothing. Through the section copies near the receiver
 *       ({@link RadiantSections}), the terrain's heights elsewhere, open where neither is known.
 * </ul>
 *
 * Nothing runs while {@link #gate} says no; then requests, results, sources and copies are dropped.
 * Reading changes no engine's state.
 */
public final class RadiantField {
    /** What the field reads of its world. Called on the world's thread, under its lock. */
    public interface World {
        /** The lava's clock (s): what the ledger dates deposits by. */
        double clockS();

        long tickCount();

        LavaWorld lava();

        /** The scale of the geometry at a column (a hot deposit's); null where there is none. */
        GeoScale scaleAt(int x, int z);

        /** The floor block of a cached open column, {@link HostWorld#UNKNOWN} where none is cached. Reads nothing. */
        int floorY(int x, int z);

        /** Every erupting vent with a fountain. */
        void vents(VentSink sink);

        /** The terrain's heights as of now, immutable; null for none. */
        TerrainView terrain();

        /** Air at a block: out[0] its temperature (°C), out[1] the relative humidity (0–1). */
        void air(int x, int y, int z, double[] out);

        /** Asks the world for a bulk read of a section ({@code WorldService.requestSection}). */
        void requestSection(long sectionKey);

        JobScheduler jobs();

        Executor workers();
    }

    /** An erupting vent with a fountain: the top face of its floor block, its conduit radius and fountain. */
    public interface VentSink {
        void vent(int x, int topY, int z, double radiusM, double fountainHeightM, double exitTemperatureK, double airC, GeoScale scale);
    }

    /**
     * Flux at a receiver (W/m²). {@code facesWPerM2}: the six axis faces +x, −x, +y, −y, +z, −z, each
     * facing out. {@code skinWPerM2}: the element on the hottest side, the larger of |Σ q ŝ| and the
     * hottest face (chosen receiver model). {@code probes}: nodes of the power grid visited.
     */
    public record Flux(double skinWPerM2, double[] facesWPerM2, int probes) {
        static final Flux NONE = new Flux(0, new double[6], 0);
    }

    /** Ticks between two source passes at the least: one real second. */
    public static final int PASS_TICKS = 20;
    /** Most ray steps one worker task takes before it hands the rest of its batch on. Chosen. */
    public static final int TASK_RAY_STEPS = 1 << 17;
    /** Sections wanted around a receiver: its chunk ± this, its section ± this. Chosen. */
    public static final int SECTION_REACH = 1;
    /** A ray starts this far (blocks) above the top it leaves. */
    static final double RAY_LIFT = 1e-3;
    private static final int[] NX = {1, -1, 0, 0, 0, 0}, NY = {0, 0, 1, -1, 0, 0}, NZ = {0, 0, 0, 0, 1, -1};
    private static final byte AIR = (byte) BlockKind.AIR.ordinal(), WATER = (byte) BlockKind.WATER.ordinal();

    /**
     * Whether either radiant switch is on ({@code effects.radiantHarm}, {@code effects.radiantIgnition}).
     * False here; {@code WorldRuntime} points it at {@code effects.radiantHarm} (R3; R4 adds the other).
     * Read on the world's thread.
     */
    public volatile BooleanSupplier gate = () -> false;
    public final RadiantSections sections;
    private final World world;
    private volatile RadianceSources sources = RadianceSources.EMPTY;
    private volatile Map<Long, Flux> results = Map.of();
    /** Requests since the last batch: key to the block (packed). Guarded by itself. */
    private final Long2LongOpenHashMap pending = new Long2LongOpenHashMap();
    private volatile boolean batchInFlight;
    /** Bumped whenever the field is switched off: a batch of an older generation publishes nothing. */
    private volatile int generation;
    private JobHandle<?> pass;
    private long lastPassTick = Long.MIN_VALUE / 2;
    private boolean on;
    /** Since construction: source passes published, batches published, ray steps and grid probes of the last batch. */
    public volatile long passes, batches, lastRaySteps, lastProbes;

    public RadiantField(World world) {
        this.world = world;
        this.sections = new RadiantSections(world::requestSection);
    }

    /** The source set as last published. */
    public RadianceSources sources() {
        return sources;
    }

    // ---- receivers ----

    /**
     * Asks for the flux at a point (blocks), for {@code key} (an entity's, a block face's). From any
     * thread. Requests in one block are computed once, at its centre; a key asked again before the
     * next batch keeps its last point.
     */
    public void request(long key, double x, double y, double z) {
        long block = pack((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        synchronized (pending) {
            pending.put(key, block);
        }
    }

    /** The flux the last batch computed for {@code key}, or null: a key not asked for in that batch has none. From any thread. */
    public Flux flux(long key) {
        return results.get(key);
    }

    /** Keys the last batch answered. */
    public int results() {
        return results.size();
    }

    // ---- the tick ----

    /** Once per world tick, before the world's jobs run. */
    public void tick() {
        if (pass != null && pass.isDone()) pass = null;
        if (!gate.getAsBoolean()) {
            if (on) off();
            synchronized (pending) {
                pending.clear();
            }
            return;
        }
        on = true;
        long tick = world.tickCount();
        boolean any = anySource();
        if (!any && !sources.isEmpty()) sources = RadianceSources.EMPTY;
        if (any && pass == null && tick - lastPassTick >= PASS_TICKS) {
            lastPassTick = tick;
            int gen = generation;
            pass = world.jobs().submit(new SourceCopy().named("radiant sources")
                    .then(c -> Jobs.offThread(world.workers(), () -> RadianceSources.build(c)))
                    .map(built -> {
                        publish(built, gen);
                        return null;
                    }));
        }
        if (!batchInFlight) startBatch();
    }

    /** Copies and builds the source set now, in one go: for tests and tools. */
    public void passNow() {
        SourceCopy copy = new SourceCopy();
        while (!copy.step(StepBudget.unlimited())) {
            // all of it
        }
        publish(RadianceSources.build(copy.result()), generation);
    }

    private void publish(RadianceSources built, int gen) {
        if (gen != generation) return;
        sources = built;
        passes++;
    }

    private boolean anySource() {
        LavaWorld lava = world.lava();
        if (lava.columns() > 0 || lava.deposits.hotColumns() > 0) return true;
        boolean[] vent = {false};
        world.vents((x, y, z, r, h, k, a, s) -> vent[0] = true);
        return vent[0];
    }

    /** Both switches went off: everything is dropped, so that switching on starts clean. */
    private void off() {
        on = false;
        generation++;
        if (pass != null) pass.cancel();
        pass = null;
        sources = RadianceSources.EMPTY;
        results = Map.of();
        sections.clear();
    }

    // ---- the source copy ----

    /** Copies the sources in budgeted pieces: the cells by a cursor over a copy of their keys, then the hot columns, then the vents. */
    private final class SourceCopy implements ResumableJob<RadianceSources.Copy> {
        private final RadianceSources.Copy copy = new RadianceSources.Copy();
        private final LavaField.MoltenRead cell = new LavaField.MoltenRead();
        private final DepositLedger.HotRead hot = new DepositLedger.HotRead();
        private List<LavaField> fields;
        private int phase, field, at;
        private long[] keys;
        private boolean done;

        @Override
        public boolean step(StepBudget budget) {
            LavaWorld lava = world.lava();
            while (!done) {
                switch (phase) {
                    case 0 -> {
                        fields = new ArrayList<>(lava.fields());
                        copy.clockS = world.clockS();
                        copy.diffusivity = lava.rock.groundConductivityWPerMK / lava.rock.groundHeatCapacityJPerM3K;
                        copy.surface = lava.rock;
                        phase = 1;
                    }
                    case 1 -> {
                        if (keys == null) {
                            if (field >= fields.size()) {
                                phase = 2;
                                keys = null;
                                break;
                            }
                            keys = fields.get(field).moltenKeys();
                            at = 0;
                            budget.work(1 + keys.length / 256);
                        } else if (at < keys.length) {
                            LavaField f = fields.get(field);
                            if (f.readMolten(keys[at++], cell) && !cell.wet)
                                copy.cells.add(new RadianceSources.Copy.Cell(cell.x, cell.z, cell.topY, cell.coreC, cell.crustM, cell.airC, f.scale,
                                        f.config));
                            budget.work(1);
                        } else {
                            keys = null;
                            field++;
                        }
                    }
                    case 2 -> {
                        if (keys == null) {
                            keys = lava.deposits.hotKeys();
                            at = 0;
                            budget.work(1 + keys.length / 256);
                        } else if (at < keys.length) {
                            if (lava.deposits.readHot(keys[at++], hot)) column(lava);
                            budget.work(1);
                        } else {
                            phase = 3;
                        }
                    }
                    default -> {
                        world.vents((x, y, z, r, h, k, a, s) -> copy.vents.add(new RadianceSources.Copy.Vent(x, y, z, r, h, k, a, s)));
                        budget.work(1);
                        done = true;
                    }
                }
                if (!done && budget.spent()) return false;
            }
            return true;
        }

        /** A hot column, unless molten lava covers it or something stands on its top now. */
        private void column(LavaWorld lava) {
            if (lava.moltenAt(hot.x, hot.z)) return;
            int floor = world.floorY(hot.x, hot.z);
            if (floor != HostWorld.UNKNOWN && floor > hot.topY) return;
            GeoScale scale = world.scaleAt(hot.x, hot.z);
            if (scale == null) return;
            copy.columns.add(new RadianceSources.Copy.Column(hot.x, hot.z, hot.topY, hot.frozenC, hot.slabM, hot.frozenAtS, hot.volumetricHeat,
                    lava.ambientC(hot.x, hot.z), scale));
        }

        @Override
        public RadianceSources.Copy result() {
            return copy;
        }
    }

    // ---- batches ----

    /** One block's receiver: its keys, the air at it. */
    private record Receiver(int x, int y, int z, double airC, double humidity, long[] keys) {}

    private void startBatch() {
        Long2LongOpenHashMap taken;
        synchronized (pending) {
            if (pending.isEmpty()) return;
            taken = new Long2LongOpenHashMap(pending);
            pending.clear();
        }
        // merged per block
        Long2ObjectOpenHashMap<LongArrayList> byBlock = new Long2ObjectOpenHashMap<>();
        for (var e : taken.long2LongEntrySet()) byBlock.computeIfAbsent(e.getLongValue(), b -> new LongArrayList()).add(e.getLongKey());
        RadianceSources src = sources;
        ArrayList<Receiver> receivers = new ArrayList<>();
        HashMap<Long, Flux> none = new HashMap<>();
        LongOpenHashSet wanted = new LongOpenHashSet();
        double[] air = new double[2];
        for (var e : byBlock.long2ObjectEntrySet()) {
            long block = e.getLongKey();
            int x = unpackX(block), y = unpackY(block), z = unpackZ(block);
            long[] keys = e.getValue().toLongArray();
            // a receiver no source can reach to the floor needs no rays, no sections and no air
            if (!src.reaches(x + 0.5, z + 0.5)) {
                for (long k : keys) none.put(k, Flux.NONE);
                continue;
            }
            world.air(x, y, z, air);
            receivers.add(new Receiver(x, y, z, air[0], air[1], keys));
            int sx = x >> Keys.SECTION_SHIFT, sy = y >> Keys.SECTION_SHIFT, sz = z >> Keys.SECTION_SHIFT;
            for (int dx = -SECTION_REACH; dx <= SECTION_REACH; dx++)
                for (int dz = -SECTION_REACH; dz <= SECTION_REACH; dz++)
                    for (int dy = -SECTION_REACH; dy <= SECTION_REACH; dy++) wanted.add(Keys.section(sx + dx, sy + dy, sz + dz));
        }
        sections.want(wanted);
        if (receivers.isEmpty()) {
            results = Collections.unmodifiableMap(none);
            batches++;
            return;
        }
        Batch batch = new Batch(src, sections.snapshot(), world.terrain(), receivers, none, generation);
        batchInFlight = true;
        try {
            world.workers().execute(batch);
        } catch (RuntimeException e) {
            batchInFlight = false;
            throw e;
        }
    }

    /** A batch of receivers on a worker: a task of at most {@link #TASK_RAY_STEPS} ray steps, which hands the rest on as a new task. */
    private final class Batch implements Runnable {
        private final Tracer tracer;
        private final List<Receiver> receivers;
        private final HashMap<Long, Flux> out;
        private final int gen;
        private int next;
        private long probes;

        Batch(RadianceSources src, Long2ObjectOpenHashMap<byte[]> copies, TerrainView terrain, List<Receiver> receivers, HashMap<Long, Flux> out,
                int gen) {
            this.tracer = new Tracer(src, copies, terrain, false);
            this.receivers = receivers;
            this.out = out;
            this.gen = gen;
        }

        @Override
        public void run() {
            try {
                long start = tracer.steps;
                while (next < receivers.size() && tracer.steps - start < TASK_RAY_STEPS) {
                    if (gen != generation) {
                        batchInFlight = false;
                        return;
                    }
                    Receiver r = receivers.get(next++);
                    Flux flux = tracer.flux(r.x, r.y, r.z, r.airC, r.humidity);
                    probes += flux.probes();
                    for (long k : r.keys) out.put(k, flux);
                }
                if (next < receivers.size()) {
                    world.workers().execute(this);
                    return;
                }
                if (gen == generation) {
                    results = Collections.unmodifiableMap(out);
                    lastRaySteps = tracer.steps;
                    lastProbes = probes;
                    batches++;
                }
                batchInFlight = false;
            } catch (RuntimeException | Error e) {
                batchInFlight = false;
                throw e;
            }
        }
    }

    // ---- what reaches a receiver ----

    /** Sums what reaches receivers from one source set, through one set of section copies and terrain heights. Not thread-safe: one per task chain. */
    static final class Tracer {
        final RadianceSources src;
        final Long2ObjectOpenHashMap<byte[]> copies;
        final TerrainView terrain;
        /** Sum every patch, without the reach's stop: for tests. */
        final boolean full;
        long steps;
        private final double[] faces = new double[6];
        private double most, px, py, pz, airC, humidity;
        private double[] heapD = new double[64];
        private int[] heapC = new int[64];
        private int heapN;
        private long lastSection = Long.MIN_VALUE;
        private byte[] lastCopy;

        Tracer(RadianceSources src, Long2ObjectOpenHashMap<byte[]> copies, TerrainView terrain, boolean full) {
            this.src = src;
            this.copies = copies;
            this.terrain = terrain;
            this.full = full;
        }

        /** The flux at the centre of block (x, y, z). */
        Flux flux(int x, int y, int z, double airC, double humidity) {
            if (src.isEmpty()) return Flux.NONE;
            // the receiver's own block does not shield, but water there takes everything
            if (kind(x, y, z) == WATER) return Flux.NONE;
            px = x + 0.5;
            py = y + 0.5;
            pz = z + 0.5;
            this.airC = airC;
            this.humidity = humidity;
            java.util.Arrays.fill(faces, 0);
            most = 0;
            heapN = 0;
            int probes = 0;
            for (int i = 0; i < src.power[2].length; i++) push(src.boxDistance(2, i, px, pz), 2, i);
            double rest = src.totalPower;
            while (heapN > 0) {
                double d = heapD[0];
                int code = heapC[0];
                pop();
                probes++;
                double dm = d * src.minBlockM;
                if (!full && rest / (Math.PI * dm * dm) < Radiance.Q_FLOOR) break;
                int level = code >>> 29, i = code & ((1 << 29) - 1);
                if (level > 0) {
                    for (int child : src.children[level][i]) push(src.boxDistance(level - 1, child, px, pz), level - 1, child);
                    continue;
                }
                patch(i);
                rest -= src.power[0][i];
            }
            double vx = faces[0] - faces[1], vy = faces[2] - faces[3], vz = faces[4] - faces[5];
            double skin = Math.sqrt(vx * vx + vy * vy + vz * vz);
            double[] out = new double[6];
            for (int f = 0; f < 6; f++) {
                out[f] = Math.min(faces[f], most);
                skin = Math.max(skin, faces[f]);
            }
            return new Flux(Math.min(skin, most), out, probes);
        }

        private void patch(int p) {
            GeoScale scale = src.scales[src.patchScale[p]];
            double bm = scale.metresPerBlock(), side = bm * (1 << RadianceSources.PATCH_SHIFT);
            double horizontal = src.boxDistance(0, p, px, pz), vertical = py - src.cy[p];
            boolean near = Radiance.near(Math.hypot(horizontal, vertical) * bm, side);
            int end = src.first[p] + src.count[p];
            if (near) {
                for (int j = src.first[p]; j < end; j++) {
                    if (src.type[j] == RadianceSources.SEGMENT) segment(j);
                    else top(j);
                }
                return;
            }
            // far: the tops of the patch as one source at its power-weighted centre, one ray from its highest top
            if (src.planarPower[p] > 0) {
                double dx = (px - src.cx[p]) * bm, dy = scale.elevationM(py) - scale.elevationM(src.cy[p]), dz = (pz - src.cz[p]) * bm;
                double tau = Radiance.transmissivity(Math.sqrt(dx * dx + dy * dy + dz * dz), airC, humidity);
                double[] f = new double[6];
                boolean any = false;
                for (int k = 0; k < 6; k++) any |= (f[k] = Radiance.farField(1, dx, dy, dz, 0, 1, 0, NX[k], NY[k], NZ[k])) > 0;
                if (any && open(src.cx[p], src.topY[p] + RAY_LIFT, src.cz[p])) {
                    for (int k = 0; k < 6; k++) faces[k] += f[k] * src.planarPower[p] * tau;
                    most = Math.max(most, src.maxE[p]);
                }
            }
            for (int j = src.first[p]; j < end; j++) if (src.type[j] == RadianceSources.SEGMENT) segment(j);
        }

        /** A top near the receiver: each face by its own view factor (B-3, B-4 by corners), one ray from just above the top. */
        private void top(int j) {
            GeoScale scale = src.scales[src.scale[j]];
            double bm = scale.metresPerBlock(), height = scale.elevationM(py) - scale.elevationM(src.ey[j]);
            if (!(height > 0)) return;
            double x0 = (src.ex[j] - 0.5 - px) * bm, x1 = x0 + bm, z0 = (src.ez[j] - 0.5 - pz) * bm, z1 = z0 + bm;
            double[] f = new double[6];
            boolean any = false;
            for (int k = 0; k < 6; k++) any |= (f[k] = Radiance.toTop(NX[k], NY[k], NZ[k], x0, x1, z0, z1, height)) > 0;
            if (!any || !open(src.ex[j], src.ey[j] + RAY_LIFT, src.ez[j])) return;
            double dx = (src.ex[j] - px) * bm, dz = (src.ez[j] - pz) * bm;
            double tau = Radiance.transmissivity(Math.sqrt(dx * dx + height * height + dz * dz), airC, humidity);
            for (int k = 0; k < 6; k++) faces[k] += src.e[j] * f[k] * tau;
            most = Math.max(most, src.e[j]);
        }

        /**
         * A fountain segment: an upright opaque cylinder of radius r and height Δh, seen in the far form with
         * its projected area 2 r Δh sin θ (θ from its axis). Near the fountain (d < 2 r) an estimate.
         */
        private void segment(int j) {
            GeoScale scale = src.scales[src.scale[j]];
            double bm = scale.metresPerBlock();
            double dx = (px - src.ex[j]) * bm, dy = scale.elevationM(py) - scale.elevationM(src.ey[j]), dz = (pz - src.ez[j]) * bm;
            double d2 = dx * dx + dy * dy + dz * dz, d = Math.sqrt(d2), across = Math.hypot(dx, dz);
            if (!(across > src.radiusM[j])) {
                // inside the clot column: every face sees it
                if (!open(src.ex[j], src.ey[j], src.ez[j])) return;
                for (int k = 0; k < 6; k++) faces[k] = Math.max(faces[k], src.e[j]);
                most = Math.max(most, src.e[j]);
                return;
            }
            double projected = 2 * src.radiusM[j] * src.heightM[j] * across / d;
            double[] f = new double[6];
            boolean any = false;
            for (int k = 0; k < 6; k++) {
                double cos = -(NX[k] * dx + NY[k] * dy + NZ[k] * dz) / d;
                any |= (f[k] = cos > 0 ? projected * cos / (Math.PI * d2) : 0) > 0;
            }
            if (!any || !open(src.ex[j], src.ey[j], src.ez[j])) return;
            double tau = Radiance.transmissivity(d, airC, humidity);
            for (int k = 0; k < 6; k++) faces[k] += src.e[j] * f[k] * tau;
            most = Math.max(most, src.e[j]);
        }

        /** Whether the straight path from (ax, ay, az) to the receiver crosses no opaque block, the receiver's own block left out. */
        boolean open(double ax, double ay, double az) {
            int x = (int) Math.floor(ax), y = (int) Math.floor(ay), z = (int) Math.floor(az);
            int tx = (int) Math.floor(px), ty = (int) Math.floor(py), tz = (int) Math.floor(pz);
            double dx = px - ax, dy = py - ay, dz = pz - az;
            int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
            double adx = Math.abs(dx), ady = Math.abs(dy), adz = Math.abs(dz);
            double tMaxX = adx > 0 ? (sx > 0 ? x + 1 - ax : ax - x) / adx : Double.POSITIVE_INFINITY;
            double tMaxY = ady > 0 ? (sy > 0 ? y + 1 - ay : ay - y) / ady : Double.POSITIVE_INFINITY;
            double tMaxZ = adz > 0 ? (sz > 0 ? z + 1 - az : az - z) / adz : Double.POSITIVE_INFINITY;
            double tdx = adx > 0 ? 1 / adx : Double.POSITIVE_INFINITY, tdy = ady > 0 ? 1 / ady : Double.POSITIVE_INFINITY,
                    tdz = adz > 0 ? 1 / adz : Double.POSITIVE_INFINITY;
            int limit = Math.abs(tx - x) + Math.abs(ty - y) + Math.abs(tz - z) + 1;
            for (int n = 0; n <= limit; n++) {
                if (x == tx && y == ty && z == tz) return true;
                steps++;
                if (opaque(x, y, z)) return false;
                if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                    if (tMaxX > 1) return true;
                    x += sx;
                    tMaxX += tdx;
                } else if (tMaxY <= tMaxZ) {
                    if (tMaxY > 1) return true;
                    y += sy;
                    tMaxY += tdy;
                } else {
                    if (tMaxZ > 1) return true;
                    z += sz;
                    tMaxZ += tdz;
                }
            }
            return true;
        }

        /** Kind of a block in the copies, or -1 where no copy holds it. */
        private int kind(int x, int y, int z) {
            long key = Keys.sectionOf(x, y, z);
            if (key != lastSection) {
                lastSection = key;
                lastCopy = copies.get(key);
            }
            return lastCopy == null ? -1 : lastCopy[Keys.local(x, y, z)];
        }

        /**
         * Opaque: every kind but AIR in a copied section (solid kinds, water, lava, crust and vegetation, which
         * holds planks and logs). Elsewhere the terrain's height; where that is not known, open (an upper bound).
         */
        private boolean opaque(int x, int y, int z) {
            int k = kind(x, y, z);
            if (k >= 0) return k != AIR;
            if (terrain == null) return false;
            double ground = terrain.heldY(x, z);
            return ground == ground && y + 0.5 < ground;
        }

        private void push(double d, int level, int i) {
            if (heapN == heapD.length) {
                heapD = java.util.Arrays.copyOf(heapD, heapN * 2);
                heapC = java.util.Arrays.copyOf(heapC, heapN * 2);
            }
            int at = heapN++;
            int code = level << 29 | i;
            while (at > 0) {
                int parent = (at - 1) >> 1;
                if (heapD[parent] <= d) break;
                heapD[at] = heapD[parent];
                heapC[at] = heapC[parent];
                at = parent;
            }
            heapD[at] = d;
            heapC[at] = code;
        }

        private void pop() {
            double d = heapD[--heapN];
            int code = heapC[heapN];
            int at = 0;
            while (true) {
                int child = 2 * at + 1;
                if (child >= heapN) break;
                if (child + 1 < heapN && heapD[child + 1] < heapD[child]) child++;
                if (heapD[child] >= d) break;
                heapD[at] = heapD[child];
                heapC[at] = heapC[child];
                at = child;
            }
            if (heapN > 0) {
                heapD[at] = d;
                heapC[at] = code;
            }
        }
    }

    // ---- packed block positions ----

    static long pack(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
    }

    static int unpackX(long p) {
        return (int) (p >> 38);
    }

    static int unpackZ(long p) {
        return (int) (p << 26 >> 38);
    }

    static int unpackY(long p) {
        return (int) (p << 52 >> 52);
    }
}
