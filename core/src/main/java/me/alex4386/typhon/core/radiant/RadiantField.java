package me.alex4386.typhon.core.radiant;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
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
 * Radiant heat in one world (P29, steps R2, R4 and R5): the source set, the receivers, what reaches
 * them, and the blocks it sets alight. R5 measures what the work costs (the public {@code last…},
 * {@code worst…} fields).
 *
 * <ul>
 *   <li><b>Sources</b>: a world job copies the molten lava cells, the ledger's hot columns and the
 *       erupting fountains in budgeted pieces, at most once per {@link #PASS_TICKS} ticks; a worker
 *       solves their surfaces and builds a {@link RadianceSources}, published by a volatile swap.
 *   <li><b>Receivers</b>: a host asks for the flux at a point from any thread ({@link #request}); each
 *       tick, if requests wait and no batch is in flight, a world job merges them, samples the air and
 *       collects their sections in budgeted pieces, and a worker then computes them against the current
 *       sources and section copies, in tasks of at most {@link #TASK_RAY_STEPS} ray steps. Each batch
 *       publishes a fresh map of its own keys ({@link #flux}).
 *   <li><b>Reach</b>: patches nearest first through the power grid, until the power not summed yet can
 *       give no more than {@link Radiance#Q_FLOOR} at the distance of the nearest one left.
 *   <li><b>Shielding</b>: one ray per top within {@link Radiance#NEAR_SIDES} patch sides, one per patch
 *       beyond, one per fountain segment; all or nothing. Through the section copies near the receiver
 *       ({@link RadiantSections}), the terrain's heights elsewhere, open where neither is known.
 *   <li><b>Ignition</b> (R4, while {@link #ignitionGate} says yes): at most once per {@link #PASS_TICKS}
 *       ticks a world job scans the section copies in boxes around the patches whose largest E reaches
 *       {@link RadiantIgnition#WOOD_PILOTED_KW}, grown by √(P / (π · 13.4 kW/m²)); the boxes' sections,
 *       in rings around each box's middle, inside the world's height and at most
 *       {@link RadiantSections#CAP} of them, are wanted by the store. Candidates are blocks of kind VEGETATION, CHARRED_WOOD, BUILT or OTHER
 *       with a face open to AIR. A worker computes the flux on each open face; the world thread then
 *       steps the {@link #ignition} book with the hottest face of each, and the host drains its events.
 * </ul>
 *
 * Nothing runs while {@link #gate} says no; then requests, results, sources and copies are dropped.
 * Turning {@link #ignitionGate} off drops the ignition progress, its queue and its wanted sections.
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

        /** The lowest block Y of the world, and one past its highest ({@link HostWorld#minY}, {@link HostWorld#maxY}). */
        int minY();

        int maxY();

        /** Asks the world for a bulk read of a section ({@code WorldService.requestSection}). */
        void requestSection(long sectionKey);

        JobScheduler jobs();

        Executor workers();
    }

    /**
     * The erupting vents with a fountain. A pipe's: the top face of its floor block, its conduit radius
     * and fountain. A fissure's, one curtain per segment ({@link RadianceSources.Copy.Curtain}).
     */
    public interface VentSink {
        void vent(int x, int topY, int z, double radiusM, double fountainHeightM, double exitTemperatureK, double airC, GeoScale scale);

        void curtain(RadianceSources.Copy.Curtain curtain);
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
     * False here; {@code WorldRuntime} points it at the two settings. Read on the world's thread.
     */
    public volatile BooleanSupplier gate = () -> false;
    /** Whether {@code effects.radiantIgnition} is on. False here; {@code WorldRuntime} points it at the setting. World thread. */
    public volatile BooleanSupplier ignitionGate = () -> false;
    public final RadiantSections sections;
    /** Ignition progress per candidate block and the events for the host. World thread. */
    public final RadiantIgnition.Book ignition = new RadiantIgnition.Book(RadiantIgnition.QUEUE_CAP);
    private final World world;
    private volatile RadianceSources sources = RadianceSources.EMPTY;
    private volatile Map<Long, Flux> results = Map.of();
    /** Requests since the last batch: key to the block (packed). Guarded by itself. */
    private final Long2LongOpenHashMap pending = new Long2LongOpenHashMap();
    private volatile boolean batchInFlight;
    /** Bumped whenever the field is switched off: a batch of an older generation publishes nothing. */
    private volatile int generation;
    /**
     * Held while a batch checks its generation and publishes, and while {@link #off} bumps the generation
     * and drops the results: a batch cannot publish after the switch went off.
     */
    private final Object publishing = new Object();
    private JobHandle<?> pass;
    /** The world-thread part of the batch in flight: merging, air and wanted sections, in budgeted pieces. */
    private JobHandle<?> prepare;
    private long lastPassTick = Long.MIN_VALUE / 2;
    private boolean on;
    /** Since construction: source passes published, batches published, ray steps and grid probes of the last batch. */
    public volatile long passes, batches, lastRaySteps, lastProbes;
    // ---- ignition (R4) ----
    private boolean igniting;
    /** Bumped whenever ignition is switched off: a scan or computation of an older generation is dropped. */
    private volatile int ignitionGeneration;
    private JobHandle<?> scan;
    /** The booking of a finished computation into {@link #ignition}, in budgeted pieces on the world's thread. */
    private JobHandle<?> booking;
    private volatile boolean computeInFlight;
    /** A finished computation, for the world thread to book. */
    private volatile Candidates computed;
    private long lastIgnitionTick = Long.MIN_VALUE / 2;
    /** Since construction: candidate scans started, sections and candidate faces scanned, candidates of the last scan. */
    public volatile long scans, sectionsScanned, facesComputed, lastCandidates;
    /** The last candidate computation booked: what {@link #candidateFlux} reads. World thread. */
    private Candidates booked;
    // ---- costs (R5), measured as the work runs; read by tests and tools ----
    /**
     * Of the last source copy finished: the molten cells and hot columns it copied, the world thread's
     * time in its steps (ns), and the ticks from its first step to its last. Of the last build: its time
     * on the worker (ns).
     */
    public volatile long lastCopyElements, lastCopyNanos, lastCopyTicks, lastBuildNanos;
    /** Of the last candidate scan finished: the world thread's time in its steps (ns) and the ticks it spanned. */
    public volatile long lastScanNanos, lastScanTicks;
    /**
     * Since construction: the longest single worker task (a piece of a batch or of a candidate
     * computation, capped by {@link #TASK_RAY_STEPS}) and the longest batch from its start to its
     * publication (ns). Of the last batch published: that time. Measures only: a race may lose a sample.
     */
    public volatile long worstTaskNanos, worstBatchNanos, lastBatchNanos;
    /** Since construction: the longest {@link #tick} on the world's thread (ns). */
    public volatile long worstTickNanos;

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
        long began = System.nanoTime();
        try {
            step();
        } finally {
            long took = System.nanoTime() - began;
            if (took > worstTickNanos) worstTickNanos = took;
        }
    }

    private void step() {
        if (pass != null && pass.isDone()) pass = null;
        if (scan != null && scan.isDone()) scan = null;
        if (prepare != null && prepare.isDone()) {
            // a preparation that failed or was cancelled hands nothing on: the next batch may start
            if (!prepare.succeeded()) batchInFlight = false;
            prepare = null;
        }
        if (!gate.getAsBoolean()) {
            if (on) off();
            synchronized (pending) {
                pending.clear();
            }
            return;
        }
        on = true;
        ignitionTick();
        long tick = world.tickCount();
        boolean any = anySource();
        if (!any && !sources.isEmpty()) sources = RadianceSources.EMPTY;
        if (any && pass == null && tick - lastPassTick >= PASS_TICKS) {
            lastPassTick = tick;
            int gen = generation;
            // the last pass's copy, once its build is done; a pass cut off before its build keeps its copy busy, and a new one is made
            RadianceSources.Copy buffer = copyBuffer;
            if (buffer.busy) copyBuffer = buffer = new RadianceSources.Copy();
            buffer.clear();
            buffer.busy = true;
            pass = world.jobs().submit(new SourceCopy(buffer, passKeys).named("radiant sources")
                    .then(c -> Jobs.offThread(world.workers(), () -> {
                        try {
                            long began = System.nanoTime();
                            RadianceSources built = RadianceSources.build(c);
                            lastBuildNanos = System.nanoTime() - began;
                            return built;
                        } finally {
                            c.busy = false;
                        }
                    }))
                    .map(built -> {
                        publish(built, gen);
                        return null;
                    }));
        }
        if (!batchInFlight) startBatch();
    }

    /** Copies and builds the source set now, in one go: for tests and tools. */
    public void passNow() {
        SourceCopy copy = new SourceCopy(new RadianceSources.Copy(), new it.unimi.dsi.fastutil.longs.LongArrayList());
        while (!copy.step(StepBudget.unlimited())) {
            // all of it
        }
        publish(RadianceSources.build(copy.result()), generation);
    }

    /**
     * The source pass's copy and its key list, used again pass after pass: a pass made a record per hot cell and column and
     * copied their keys into new arrays (performance, not physics). One pass runs at a time.
     */
    private RadianceSources.Copy copyBuffer = new RadianceSources.Copy();
    private final it.unimi.dsi.fastutil.longs.LongArrayList passKeys = new it.unimi.dsi.fastutil.longs.LongArrayList();

    private void publish(RadianceSources built, int gen) {
        if (gen != generation) return;
        sources = built;
        passes++;
    }

    private boolean anySource() {
        LavaWorld lava = world.lava();
        if (lava.columns() > 0 || lava.deposits.hotColumns() > 0) return true;
        boolean[] vent = {false};
        world.vents(new VentSink() {
            @Override
            public void vent(int x, int topY, int z, double radiusM, double fountainHeightM, double exitTemperatureK, double airC, GeoScale scale) {
                vent[0] = true;
            }

            @Override
            public void curtain(RadianceSources.Copy.Curtain curtain) {
                vent[0] = true;
            }
        });
        return vent[0];
    }

    /** Both switches went off: everything is dropped, so that switching on starts clean. */
    private void off() {
        on = false;
        synchronized (publishing) {
            generation++;
            results = Map.of();
        }
        if (pass != null) pass.cancel();
        pass = null;
        if (prepare != null && !prepare.isDone()) {
            // not handed to a worker yet: nothing else will say the batch is over
            prepare.cancel();
            batchInFlight = false;
        }
        prepare = null;
        sources = RadianceSources.EMPTY;
        ignitionOff();
        sections.clear();
    }

    // ---- ignition (R4) ----

    /** The ignition switch went off: progress, queue, wanted sections and work in flight are dropped. */
    private void ignitionOff() {
        igniting = false;
        ignitionGeneration++;
        if (scan != null) scan.cancel();
        scan = null;
        if (booking != null) booking.cancel();
        booking = null;
        computed = null;
        booked = null;
        lastIgnitionTick = Long.MIN_VALUE / 2;
        ignition.clear();
        sections.wantCandidates(new LongOpenHashSet());
    }

    /** The world thread's part of ignition: books a finished computation, and starts the next scan when due. */
    private void ignitionTick() {
        if (!ignitionGate.getAsBoolean()) {
            if (igniting) ignitionOff();
            return;
        }
        igniting = true;
        if (booking != null && booking.isDone()) booking = null;
        Candidates done = computed;
        if (done != null && booking == null) {
            computed = null;
            if (done.gen == ignitionGeneration) {
                // booked in budgeted pieces: a pass may hold many candidates
                booking = world.jobs().submit(ignition.begin(done.clockS, done.n, done.blocks, done.fluxW, done.faces).map(v -> {
                    if (done.gen == ignitionGeneration) booked = done;
                    return null;
                }));
            }
        }
        if (scan != null || booking != null || computeInFlight || computed != null) return;
        long tick = world.tickCount();
        if (tick - lastIgnitionTick < PASS_TICKS) return;
        RadianceSources src = sources;
        List<int[]> boxes = candidateBoxes(src);
        if (boxes.isEmpty()) {
            // nothing can light anything: what was tracked goes, the next pass steps nothing, and no section is wanted for it
            ignition.idle();
            sections.wantCandidates(new LongOpenHashSet());
            return;
        }
        lastIgnitionTick = tick;
        scans++;
        int gen = ignitionGeneration;
        scan = world.jobs().submit(new Scan(src, boxes, gen).named("radiant candidates").map(c -> {
            if (c != null) startCompute(c); // null: switched off before its copies were taken
            return null;
        }));
    }

    /**
     * The boxes (blocks, inclusive: x0, y0, z0, x1, y1, z1) in which a block may get
     * {@link RadiantIgnition#WOOD_PILOTED_KW}: around each patch whose largest E reaches it, grown by
     * √(P / (π · 13.4 kW/m²)) in its own metres per block. Vertically from the lowest top in the patch
     * (nothing under a top sees it) to the highest plus the reach; a fountain's segments from their
     * bottom less the reach. Empty where every surface is under 13.4 kW/m² (a planar receiver gets at
     * most the largest E it sees).
     */
    public static List<int[]> candidateBoxes(RadianceSources src) {
        ArrayList<int[]> boxes = new ArrayList<>();
        double critical = RadiantIgnition.WOOD_PILOTED_KW * 1000;
        for (int p = 0; p < src.patches(); p++) {
            if (!(src.maxE[p] >= critical)) continue;
            GeoScale scale = src.scales[src.patchScale[p]];
            double reach = Math.sqrt(src.power[0][p] / (Math.PI * critical)) / scale.metresPerBlock();
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (int j = src.first[p]; j < src.first[p] + src.count[p]; j++) {
                if (RadianceSources.fountain(src.type[j])) {
                    double half = src.heightM[j] / src.scales[src.scale[j]].metresPerBlock() / 2;
                    low = Math.min(low, src.ey[j] - half - reach);
                    high = Math.max(high, src.ey[j] + half);
                } else {
                    low = Math.min(low, src.ey[j]);
                    high = Math.max(high, src.ey[j]);
                }
            }
            boxes.add(new int[] {(int) Math.floor(src.x0[0][p] - reach), (int) Math.floor(low), (int) Math.floor(src.z0[0][p] - reach),
                    (int) Math.ceil(src.x1[0][p] + reach) - 1, (int) Math.floor(high + reach), (int) Math.ceil(src.z1[0][p] + reach) - 1});
        }
        return boxes;
    }

    /** The flux (W/m²) on a candidate's hottest open face, and that face (+x, −x, +y, −y, +z, −z as 0–5). */
    public record CandidateFlux(double fluxW, int face) {}

    /**
     * The flux on the hottest open face of block (x, y, z) as the last booked candidate computation found
     * it; null where the block was no candidate. World thread. For tests and tools: a linear search.
     */
    public CandidateFlux candidateFlux(int x, int y, int z) {
        Candidates c = booked;
        if (c == null) return null;
        long block = pack(x, y, z);
        for (int i = 0; i < c.n; i++) if (c.blocks[i] == block) return new CandidateFlux(c.fluxW[i], c.faces[i]);
        return null;
    }

    /** Candidate blocks of one scan and, once computed, the flux on the hottest open face of each. */
    static final class Candidates {
        final int gen;
        final double clockS;
        final RadianceSources src;
        final Long2ObjectOpenHashMap<byte[]> copies;
        final TerrainView terrain;
        /** Air (°C, relative humidity) per box, sampled at its middle when the scan began. */
        final double[] airC, humidity;
        int n;
        long[] blocks = new long[0];
        /** Open faces of each candidate, a bit per face (+x, −x, +y, −y, +z, −z), and the box it was found in. */
        byte[] open = new byte[0];
        int[] box = new int[0];
        double[] fluxW;
        byte[] faces;

        Candidates(int gen, double clockS, RadianceSources src, Long2ObjectOpenHashMap<byte[]> copies, TerrainView terrain, int boxes) {
            this.gen = gen;
            this.clockS = clockS;
            this.src = src;
            this.copies = copies;
            this.terrain = terrain;
            this.airC = new double[boxes];
            this.humidity = new double[boxes];
        }
    }

    private static final byte VEGETATION = (byte) BlockKind.VEGETATION.ordinal(), CHARRED_WOOD = (byte) BlockKind.CHARRED_WOOD.ordinal(),
            BUILT = (byte) BlockKind.BUILT.ordinal(), OTHER = (byte) BlockKind.OTHER.ordinal();

    /** What may catch fire: the kinds every burnable block is read as. */
    static boolean candidateKind(byte kind) {
        return kind == VEGETATION || kind == CHARRED_WOOD || kind == BUILT || kind == OTHER;
    }

    /**
     * Scans the section copies of the candidate boxes, a section at a time, on the world's thread: blocks
     * of a candidate kind inside a box with a face open to AIR. A section not copied yet has no candidates.
     */
    private final class Scan implements ResumableJob<Candidates> {
        private final List<int[]> boxes;
        private final RadianceSources src;
        private final int gen;
        private final double clockS;
        private Candidates out;
        private long[] keys;
        /** Every section of the boxes, and per section key the boxes that overlap it. */
        private final LongOpenHashSet wanted = new LongOpenHashSet();
        private final Long2ObjectOpenHashMap<IntArrayList> overlapping = new Long2ObjectOpenHashMap<>();
        private final LongOpenHashSet seen = new LongOpenHashSet();
        private final LongArrayList blocks = new LongArrayList();
        private final ByteArrayList open = new ByteArrayList();
        private final IntArrayList boxOf = new IntArrayList();
        private final double[] air = new double[2];
        /** The box being collected and its ring of sections, then the box whose air is sampled, then the section being scanned. */
        private int box, ring, airBox, at;
        private long nanos, firstTick = Long.MIN_VALUE;

        /** Takes only what it is given: its sections, air and copies are collected in its steps. */
        Scan(RadianceSources src, List<int[]> boxes, int gen) {
            this.boxes = boxes;
            this.src = src;
            this.gen = gen;
            this.clockS = world.clockS();
        }

        @Override
        public boolean step(StepBudget budget) {
            if (gen != ignitionGeneration) return true;
            long began = System.nanoTime();
            if (firstTick == Long.MIN_VALUE) firstTick = world.tickCount();
            boolean finished = collect(budget) && scan(budget);
            nanos += System.nanoTime() - began;
            if (finished) {
                lastScanNanos = nanos;
                lastScanTicks = world.tickCount() - firstTick;
            }
            return finished;
        }

        /**
         * The boxes' sections, each box in rings of sections around its middle, a ring at a time, inside
         * the world's height; then the store's wanted set and copies, then the air a box at a time. At
         * most {@link RadiantSections#CAP} sections are wanted for candidates (what the store can hold):
         * the rest of a box, farthest from its middle, and the boxes after it are not scanned this pass.
         */
        private boolean collect(StepBudget budget) {
            int lowS = world.minY() >> Keys.SECTION_SHIFT, highS = (world.maxY() - 1) >> Keys.SECTION_SHIFT;
            while (box < boxes.size() && wanted.size() < RadiantSections.CAP) {
                int b = box;
                int[] bx = boxes.get(b);
                int x0 = bx[0] >> Keys.SECTION_SHIFT, x1 = bx[3] >> Keys.SECTION_SHIFT, z0 = bx[2] >> Keys.SECTION_SHIFT,
                        z1 = bx[5] >> Keys.SECTION_SHIFT;
                int y0 = Math.max(lowS, bx[1] >> Keys.SECTION_SHIFT), y1 = Math.min(highS, bx[4] >> Keys.SECTION_SHIFT);
                int cx = (x0 + x1) >> 1, cz = (z0 + z1) >> 1;
                int last = Math.max(Math.max(cx - x0, x1 - cx), Math.max(cz - z0, z1 - cz));
                int r = ring++, n = 0;
                for (int dx = -r; dx <= r && wanted.size() < RadiantSections.CAP; dx++) {
                    // the ring's perimeter: its two whole rows, and the two ends of the rows between
                    int step = dx == -r || dx == r ? 1 : 2 * r;
                    for (int dz = -r; dz <= r; dz += Math.max(1, step)) {
                        int sx = cx + dx, sz = cz + dz;
                        if (sx < x0 || sx > x1 || sz < z0 || sz > z1) continue;
                        for (int sy = y0; sy <= y1; sy++) {
                            long key = Keys.section(sx, sy, sz);
                            wanted.add(key);
                            overlapping.computeIfAbsent(key, k -> new IntArrayList()).add(b);
                            n++;
                        }
                    }
                }
                if (r >= last) {
                    box++;
                    ring = 0;
                }
                budget.work(1 + n / 16);
                if (budget.spent()) return false;
            }
            if (out == null) {
                sections.wantCandidates(wanted);
                out = new Candidates(gen, clockS, src, sections.snapshot(), world.terrain(), boxes.size());
                keys = out.copies.isEmpty() ? new long[0] : wanted.toLongArray();
                budget.work(1 + wanted.size() / 16);
                if (budget.spent()) return false;
            }
            while (airBox < boxes.size()) {
                int[] bx = boxes.get(airBox);
                world.air((bx[0] + bx[3]) >> 1, (bx[1] + bx[4]) >> 1, (bx[2] + bx[5]) >> 1, air);
                out.airC[airBox] = air[0];
                out.humidity[airBox++] = air[1];
                budget.work(1);
                if (budget.spent()) return false;
            }
            return true;
        }

        private boolean scan(StepBudget budget) {
            while (at < keys.length) {
                long key = keys[at++];
                byte[] copy = out.copies.get(key);
                if (copy == null) continue;
                sectionsScanned++;
                IntArrayList over = overlapping.get(key);
                int bx = Keys.sectionX(key) << Keys.SECTION_SHIFT, by = Keys.sectionY(key) << Keys.SECTION_SHIFT,
                        bz = Keys.sectionZ(key) << Keys.SECTION_SHIFT;
                int found = 0;
                for (int l = 0; l < 4096; l++) {
                    if (!candidateKind(copy[l])) continue;
                    int x = bx + Keys.localX(l), y = by + Keys.localY(l), z = bz + Keys.localZ(l);
                    int inBox = -1;
                    for (int i = 0; i < over.size() && inBox < 0; i++) {
                        int[] box = boxes.get(over.getInt(i));
                        if (x >= box[0] && x <= box[3] && y >= box[1] && y <= box[4] && z >= box[2] && z <= box[5]) inBox = over.getInt(i);
                    }
                    if (inBox < 0) continue;
                    int mask = 0;
                    for (int f = 0; f < 6; f++) if (kindIn(out.copies, x + NX[f], y + NY[f], z + NZ[f]) == AIR) mask |= 1 << f;
                    if (mask == 0 || !seen.add(pack(x, y, z))) continue;
                    blocks.add(pack(x, y, z));
                    open.add((byte) mask);
                    boxOf.add(inBox);
                    found++;
                }
                budget.work(4 + found);
                if (budget.spent()) break;
            }
            if (at < keys.length) return false;
            out.n = blocks.size();
            out.blocks = blocks.toLongArray();
            out.open = open.toByteArray();
            out.box = boxOf.toIntArray();
            return true;
        }

        @Override
        public Candidates result() {
            return out;
        }
    }

    /** Kind of a block in a set of copies, or -1 where none holds it. */
    private static int kindIn(Long2ObjectOpenHashMap<byte[]> copies, int x, int y, int z) {
        byte[] copy = copies.get(Keys.sectionOf(x, y, z));
        return copy == null ? -1 : copy[Keys.local(x, y, z)];
    }

    /** Hands a scan's candidates to a worker; on the world's thread. */
    private void startCompute(Candidates c) {
        if (c.gen != ignitionGeneration) return;
        lastCandidates = c.n;
        c.fluxW = new double[c.n];
        c.faces = new byte[c.n];
        if (c.n == 0) {
            computed = c;
            return;
        }
        computeInFlight = true;
        try {
            world.workers().execute(new Compute(c));
        } catch (RuntimeException e) {
            computeInFlight = false;
            throw e;
        }
    }

    /** The flux on each open face of the candidates, on a worker, in tasks of at most {@link #TASK_RAY_STEPS} ray steps. */
    private final class Compute implements Runnable {
        private final Candidates c;
        private final Tracer tracer;
        private int next;

        Compute(Candidates c) {
            this.c = c;
            this.tracer = new Tracer(c.src, c.copies, c.terrain, false);
        }

        @Override
        public void run() {
            long began = System.nanoTime();
            try {
                long start = tracer.steps;
                while (next < c.n && tracer.steps - start < TASK_RAY_STEPS) {
                    if (c.gen != ignitionGeneration) {
                        computeInFlight = false;
                        return;
                    }
                    int i = next++;
                    long b = c.blocks[i];
                    int x = unpackX(b), y = unpackY(b), z = unpackZ(b);
                    double best = 0;
                    int face = -1;
                    for (int f = 0; f < 6; f++) {
                        if ((c.open[i] & (1 << f)) == 0) continue;
                        double q = tracer.face(x, y, z, f, c.airC[c.box[i]], c.humidity[c.box[i]]);
                        facesComputed++;
                        if (face < 0 || q > best) {
                            best = q;
                            face = f;
                        }
                    }
                    c.fluxW[i] = best;
                    c.faces[i] = (byte) face;
                }
                task(began);
                if (next < c.n) {
                    world.workers().execute(this);
                    return;
                }
                if (c.gen == ignitionGeneration) computed = c;
                computeInFlight = false;
            } catch (RuntimeException | Error e) {
                computeInFlight = false;
                throw e;
            }
        }
    }

    /** Keeps the longest worker task (measure only). */
    private void task(long startNanos) {
        long took = System.nanoTime() - startNanos;
        if (took > worstTaskNanos) worstTaskNanos = took;
    }

    // ---- the source copy ----

    /** Copies the sources in budgeted pieces: the cells by a cursor over a copy of their keys, then the hot columns, then the vents. */
    private final class SourceCopy implements ResumableJob<RadianceSources.Copy> {
        private final RadianceSources.Copy copy;
        private final LavaField.MoltenRead cell = new LavaField.MoltenRead();
        private final DepositLedger.HotRead hot = new DepositLedger.HotRead();
        private List<LavaField> fields;
        private int phase, field, at;
        private it.unimi.dsi.fastutil.longs.LongArrayList keys;
        private final it.unimi.dsi.fastutil.longs.LongArrayList keyList;
        private boolean done;
        private long nanos, firstTick = Long.MIN_VALUE;

        /**
         * @param copy emptied: what the pass fills
         * @param keyList where the keys of the cells and columns are copied, emptied by each phase
         */
        SourceCopy(RadianceSources.Copy copy, it.unimi.dsi.fastutil.longs.LongArrayList keyList) {
            this.copy = copy;
            this.keyList = keyList;
        }

        @Override
        public boolean step(StepBudget budget) {
            long began = System.nanoTime();
            if (firstTick == Long.MIN_VALUE) firstTick = world.tickCount();
            try {
                return copy(budget);
            } finally {
                nanos += System.nanoTime() - began;
                if (done) {
                    lastCopyElements = copy.cells.size() + copy.columns.size();
                    lastCopyNanos = nanos;
                    lastCopyTicks = world.tickCount() - firstTick;
                }
            }
        }

        private boolean copy(StepBudget budget) {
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
                            keys = keyList;
                            fields.get(field).moltenKeys(keys);
                            at = 0;
                            budget.work(1 + keys.size() / 256);
                        } else if (at < keys.size()) {
                            LavaField f = fields.get(field);
                            if (f.readMolten(keys.getLong(at++), cell) && !cell.wet)
                                copy.cells.add(cell.x, cell.z, cell.topY, cell.coreC, cell.crustM, cell.airC, f.scale, f.config);
                            budget.work(1);
                        } else {
                            keys = null;
                            field++;
                        }
                    }
                    case 2 -> {
                        if (keys == null) {
                            keys = keyList;
                            lava.deposits.hotKeys(keys);
                            at = 0;
                            budget.work(1 + keys.size() / 256);
                        } else if (at < keys.size()) {
                            if (lava.deposits.readHot(keys.getLong(at++), hot)) column(lava);
                            budget.work(1);
                        } else {
                            phase = 3;
                        }
                    }
                    default -> {
                        world.vents(new VentSink() {
                            @Override
                            public void vent(int x, int y, int z, double r, double h, double k, double a, GeoScale s) {
                                copy.vents.add(new RadianceSources.Copy.Vent(x, y, z, r, h, k, a, s));
                            }

                            @Override
                            public void curtain(RadianceSources.Copy.Curtain curtain) {
                                copy.curtains.add(curtain);
                            }
                        });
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
            copy.columns.add(hot.x, hot.z, hot.topY, hot.frozenC, hot.slabM, hot.frozenAtS, hot.volumetricHeat, lava.ambientC(hot.x, hot.z), scale);
        }

        @Override
        public RadianceSources.Copy result() {
            return copy;
        }
    }

    // ---- batches ----

    /** One block's receiver: its keys, the air at it. */
    private record Receiver(int x, int y, int z, double airC, double humidity, long[] keys) {}

    /**
     * Takes the requests waiting and starts a batch: a world job merges them per block, leaves out the
     * receivers no source reaches, samples the air at the others and collects their sections, a piece at
     * a time; then the store is told what is wanted and a worker gets the batch.
     */
    private void startBatch() {
        Long2LongOpenHashMap taken;
        synchronized (pending) {
            if (pending.isEmpty()) return;
            taken = new Long2LongOpenHashMap(pending);
            pending.clear();
        }
        batchInFlight = true;
        prepare = world.jobs().submit(new Prepare(taken, sources, generation).named("radiant batch"));
    }

    /** The world-thread part of a batch, in budgeted pieces (see {@link #startBatch}). */
    private final class Prepare implements ResumableJob<Void> {
        private final Long2LongOpenHashMap taken;
        private final RadianceSources src;
        private final int gen;
        private final ArrayList<Receiver> receivers = new ArrayList<>();
        private final HashMap<Long, Flux> none = new HashMap<>();
        private final LongOpenHashSet wanted = new LongOpenHashSet();
        private final double[] air = new double[2];
        private Long2ObjectOpenHashMap<LongArrayList> byBlock;
        private it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<LongArrayList>> at;

        Prepare(Long2LongOpenHashMap taken, RadianceSources src, int gen) {
            this.taken = taken;
            this.src = src;
            this.gen = gen;
        }

        @Override
        public boolean step(StepBudget budget) {
            if (gen != generation) return true;
            if (byBlock == null) {
                // merged per block
                byBlock = new Long2ObjectOpenHashMap<>();
                for (var e : taken.long2LongEntrySet()) byBlock.computeIfAbsent(e.getLongValue(), b -> new LongArrayList()).add(e.getLongKey());
                at = byBlock.long2ObjectEntrySet().fastIterator();
                budget.work(1 + taken.size() / 64);
                if (budget.spent()) return false;
            }
            while (at.hasNext()) {
                var e = at.next();
                long block = e.getLongKey();
                int x = unpackX(block), y = unpackY(block), z = unpackZ(block);
                long[] keys = e.getValue().toLongArray();
                // a receiver no source can reach to the floor needs no rays, no sections and no air
                if (!src.reaches(x + 0.5, z + 0.5)) {
                    for (long k : keys) none.put(k, Flux.NONE);
                    budget.work(1);
                } else {
                    world.air(x, y, z, air);
                    receivers.add(new Receiver(x, y, z, air[0], air[1], keys));
                    int sx = x >> Keys.SECTION_SHIFT, sy = y >> Keys.SECTION_SHIFT, sz = z >> Keys.SECTION_SHIFT;
                    for (int dx = -SECTION_REACH; dx <= SECTION_REACH; dx++)
                        for (int dz = -SECTION_REACH; dz <= SECTION_REACH; dz++)
                            for (int dy = -SECTION_REACH; dy <= SECTION_REACH; dy++) wanted.add(Keys.section(sx + dx, sy + dy, sz + dz));
                    budget.work(4);
                }
                if (budget.spent()) return false;
            }
            sections.want(wanted);
            if (receivers.isEmpty()) {
                results = Collections.unmodifiableMap(none);
                batches++;
                batchInFlight = false;
                return true;
            }
            Batch batch = new Batch(src, sections.snapshot(), world.terrain(), receivers, none, gen);
            try {
                world.workers().execute(batch);
            } catch (RuntimeException e) {
                batchInFlight = false;
                throw e;
            }
            return true;
        }

        @Override
        public Void result() {
            return null;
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
        private final long began = System.nanoTime();

        Batch(RadianceSources src, Long2ObjectOpenHashMap<byte[]> copies, TerrainView terrain, List<Receiver> receivers, HashMap<Long, Flux> out,
                int gen) {
            this.tracer = new Tracer(src, copies, terrain, false);
            this.receivers = receivers;
            this.out = out;
            this.gen = gen;
        }

        @Override
        public void run() {
            long taskBegan = System.nanoTime();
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
                task(taskBegan);
                if (next < receivers.size()) {
                    world.workers().execute(this);
                    return;
                }
                boolean published;
                synchronized (publishing) {
                    published = gen == generation;
                    if (published) results = Collections.unmodifiableMap(out);
                }
                if (published) {
                    lastRaySteps = tracer.steps;
                    lastProbes = probes;
                    lastBatchNanos = System.nanoTime() - began;
                    if (lastBatchNanos > worstBatchNanos) worstBatchNanos = lastBatchNanos;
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
            return at(x + 0.5, y + 0.5, z + 0.5, airC, humidity);
        }

        /**
         * The flux (W/m²) on face {@code f} (+x, −x, +y, −y, +z, −z) of block (x, y, z): the element at the
         * face's centre, a hair out into the block in front of it, which is its receiver's block.
         */
        double face(int x, int y, int z, int f, double airC, double humidity) {
            double out = 0.5 + RAY_LIFT;
            Flux flux = at(x + 0.5 + NX[f] * out, y + 0.5 + NY[f] * out, z + 0.5 + NZ[f] * out, airC, humidity);
            return flux.facesWPerM2()[f];
        }

        /** The flux at a point (blocks). */
        Flux at(double x, double y, double z, double airC, double humidity) {
            if (src.isEmpty()) return Flux.NONE;
            // the receiver's own block does not shield, but water there takes everything
            if (kind((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)) == WATER) return Flux.NONE;
            px = x;
            py = y;
            pz = z;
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
                    else if (src.type[j] == RadianceSources.CURTAIN) curtain(j);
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
            for (int j = src.first[p]; j < end; j++) {
                if (src.type[j] == RadianceSources.SEGMENT) segment(j);
                else if (src.type[j] == RadianceSources.CURTAIN) curtain(j);
            }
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
         * its projected area 2 r Δh sin θ (θ from its axis). Near the fountain (d < 2 r) an estimate. The top
         * segment's open upper end is a disc of radius r, taken as the square of the same area (B-3, B-4).
         * A receiver inside the cylinder's radius sees no side wall; inside the segment's height as well, it
         * is in the clot column.
         */
        private void segment(int j) {
            GeoScale scale = src.scales[src.scale[j]];
            double bm = scale.metresPerBlock(), r = src.radiusM[j], half = src.heightM[j] / 2;
            double dx = (px - src.ex[j]) * bm, dy = scale.elevationM(py) - scale.elevationM(src.ey[j]), dz = (pz - src.ez[j]) * bm;
            double d2 = dx * dx + dy * dy + dz * dz, d = Math.sqrt(d2), across = Math.hypot(dx, dz);
            boolean beside = across > r;
            if (!beside && !(Math.abs(dy) > half)) {
                // inside the clot column: every face sees it
                if (!open(src.ex[j], src.ey[j], src.ez[j])) return;
                for (int k = 0; k < 6; k++) faces[k] = Math.max(faces[k], src.e[j]);
                most = Math.max(most, src.e[j]);
                return;
            }
            double[] f = new double[6];
            boolean any = false;
            if (beside) {
                double projected = 2 * r * src.heightM[j] * across / d;
                for (int k = 0; k < 6; k++) {
                    double cos = -(NX[k] * dx + NY[k] * dy + NZ[k] * dz) / d;
                    any |= (f[k] = cos > 0 ? projected * cos / (Math.PI * d2) : 0) > 0;
                }
                if (any && open(src.ex[j], src.ey[j], src.ez[j])) {
                    double tau = Radiance.transmissivity(d, airC, humidity);
                    for (int k = 0; k < 6; k++) faces[k] += src.e[j] * f[k] * tau;
                    most = Math.max(most, src.e[j]);
                }
            }
            double above = dy - half;
            if (!src.cap[j] || !(above > 0)) return;
            double side = r * Math.sqrt(Math.PI), x0 = -dx - side / 2, z0 = -dz - side / 2;
            any = false;
            for (int k = 0; k < 6; k++) any |= (f[k] = Radiance.toTop(NX[k], NY[k], NZ[k], x0, x0 + side, z0, z0 + side, above)) > 0;
            double capY = src.ey[j] + half / bm;
            if (!any || !open(src.ex[j], capY + RAY_LIFT, src.ez[j])) return;
            double tau = Radiance.transmissivity(Math.sqrt(across * across + above * above), airC, humidity);
            for (int k = 0; k < 6; k++) faces[k] += src.e[j] * f[k] * tau;
            most = Math.max(most, src.e[j]);
        }

        /** Corners of a face and the clipping scratch of {@link Radiance#polygon}. */
        private final double[] corners = new double[12], clip = new double[15];

        /**
         * A curtain element (P10d): a thin upright box, {@code 2 halfLength} along the strike, {@code 2 halfThickness}
         * across, Δh high, opaque. A receiver sees at most one long face, one end (an open one: an inner end
         * touches the next segment) and the top element's upper face. Near (within {@link Radiance#NEAR_SIDES}
         * of the element's largest side) each axis face of the receiver takes each face's exact view factor
         * ({@link Radiance#polygon}); beyond, the far form of each face. Inside the box every face sees it.
         * One ray from its centre, as a pipe's segment.
         */
        private void curtain(int j) {
            GeoScale scale = src.scales[src.scale[j]];
            double bm = scale.metresPerBlock(), cos = src.strikeX[j], sin = src.strikeZ[j];
            double hl = src.halfLengthM[j], hw = src.radiusM[j], half = src.heightM[j] / 2;
            double dx = (px - src.ex[j]) * bm, dy = scale.elevationM(py) - scale.elevationM(src.ey[j]), dz = (pz - src.ez[j]) * bm;
            // the receiver in the box's frame: u along the strike, v across it
            double u = dx * cos + dz * sin, v = -dx * sin + dz * cos;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (Math.abs(u) <= hl && Math.abs(v) <= hw && Math.abs(dy) <= half) {
                if (!open(src.ex[j], src.ey[j], src.ez[j])) return;
                for (int k = 0; k < 6; k++) faces[k] = Math.max(faces[k], src.e[j]);
                most = Math.max(most, src.e[j]);
                return;
            }
            double[] f = new double[6];
            boolean any = false;
            boolean near = Radiance.near(d, Math.max(2 * hl, src.heightM[j]));
            byte ends = src.ends[j];
            // the long face toward the receiver, the end toward it if open, the top if it is the top one and the receiver above
            boolean side = Math.abs(v) > hw;
            boolean end = u > hl ? (ends & RadianceSources.Copy.Curtain.OPEN_END) != 0 : u < -hl && (ends & RadianceSources.Copy.Curtain.OPEN_START) != 0;
            boolean top = src.cap[j] && dy > half;
            double sv = Math.signum(v), su = Math.signum(u);
            for (int k = 0; k < 6; k++) {
                double sum = 0;
                if (side) sum += curtainFace(near, k, dx, dy, dz, cos, sin, -sin * sv, cos * sv, hw, hl, hw, half, 0);
                if (end) sum += curtainFace(near, k, dx, dy, dz, cos, sin, cos * su, sin * su, hl, hl, hw, half, 1);
                if (top) sum += curtainFace(near, k, dx, dy, dz, cos, sin, 0, 0, half, hl, hw, half, 2);
                any |= (f[k] = sum) > 0;
            }
            if (!any || !open(src.ex[j], src.ey[j], src.ez[j])) return;
            double tau = Radiance.transmissivity(d, airC, humidity);
            for (int k = 0; k < 6; k++) faces[k] += src.e[j] * f[k] * tau;
            most = Math.max(most, src.e[j]);
        }

        /**
         * One face of a curtain element seen from the receiver's axis face {@code k}: the view factor. The
         * box's centre is at −(dx, dy, dz) from the receiver; the face lies {@code offset} out from it along
         * its outward normal (nx, 0, nz), or up for {@code kind} 2. {@code kind}: 0 a long face (spans the
         * length and the height), 1 an end (the thickness and the height), 2 the top (the length and the thickness).
         */
        private double curtainFace(boolean near, int k, double dx, double dy, double dz, double cos, double sin, double nx, double nz, double offset,
                double hl, double hw, double half, int kind) {
            // the face's centre relative to the receiver, and its two half-spans
            double cx = -dx, cy = -dy, cz = -dz, sy = 1;
            double ax, ay, az, bx, by, bz;
            if (kind == 2) {
                cy += offset;
                ax = cos * hl;
                ay = 0;
                az = sin * hl;
                bx = -sin * hw;
                by = 0;
                bz = cos * hw;
                nx = 0;
                nz = 0;
            } else {
                cx += nx * offset;
                cz += nz * offset;
                double span = kind == 0 ? hl : hw;
                // along the face: the strike for a long face, across it for an end
                ax = kind == 0 ? cos * span : -sin * span;
                ay = 0;
                az = kind == 0 ? sin * span : cos * span;
                bx = 0;
                by = half;
                bz = 0;
                sy = 0;
            }
            if (!near) {
                double area = 4 * Math.sqrt((ax * ax + az * az) * (bx * bx + by * by + bz * bz));
                return Radiance.farField(area, -cx, -cy, -cz, nx, sy == 0 ? 0 : 1, nz, NX[k], NY[k], NZ[k]);
            }
            double[] c = corners;
            c[0] = cx - ax - bx;
            c[1] = cy - ay - by;
            c[2] = cz - az - bz;
            c[3] = cx + ax - bx;
            c[4] = cy + ay - by;
            c[5] = cz + az - bz;
            c[6] = cx + ax + bx;
            c[7] = cy + ay + by;
            c[8] = cz + az + bz;
            c[9] = cx - ax + bx;
            c[10] = cy - ay + by;
            c[11] = cz - az + bz;
            return Radiance.polygon(c, 4, NX[k], NY[k], NZ[k], clip);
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
