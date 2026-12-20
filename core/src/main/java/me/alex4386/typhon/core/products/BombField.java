package me.alex4386.typhon.core.products;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.FountainShield;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.BombListener;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The bombs' mass tier (products plan P3): the ballistic clasts of every erupting vent land where drag
 * and wind put them, and build cones, spatter and splashes through the deposit ledger. No dice.
 *
 * <p>Three launches, each with its own sizes (decision D19: jet, Strombolian; steam-blast clasts fall
 * back from a wet column as the column's fall-back):
 * <ul>
 * <li>{@link #JET}: the fountain, the clasts too big for the jet ({@link VentOutput#fountainKgPerS}: {@link
 * VentOutput#carriedSizeM} and up, log-normal from the conduit), launched by gas drag from the fragmentation level
 * ({@link Launcher#gasDragLaunch});
 * <li>{@link #FALL}: what the column could not lift ({@link VentOutput#columnFallKgPerS}), the coarsest
 * {@code fallShare} of the column's sizes, launched the same way at the column's exit speed;
 * <li>{@link #BURST}: clots of bursting gas slugs at the burst speed ({@link VentOutput#burstSpeedMPerS}).
 * </ul>
 * Every clast thrown comes here ({@link VentOutput#bombKgPerS}), hot or cold: the vent's lava is only what it
 * effuses, and the fountain's hot clots reach the lava where they land (products P10).
 *
 * <p>The landing pattern of a launch is a quadrature: {@link #SIZES} sizes at the mass-quantile midpoints,
 * {@link #POLAR} cells of launch angle uniform in solid angle within {@code bombs.spreadAngle} of the vertical,
 * {@link #AZIMUTHS} cells of azimuth. Each trajectory at a cell's corner is flown ({@link Launcher#fly}) over
 * the ground as the terrain has it; a cell's mass is spread over the quadrilateral its corners land on, so
 * the pattern is smooth between the nodes. It is worked out again only when the launch, the air or the vent
 * moved by a quantum ({@link #BUCKET}), in budgeted pieces of the bombs phase; until the first is ready the
 * mass waits as airborne.
 *
 * <p>What a clast is when it lands: its crust grows as δ = 2√(κt) in flight (conduction, Bi ≫ 1); the core
 * inside is molten. A fountain's clots shield each other: one whose path stays deeper in the cloud than its obscuring
 * depth ({@link FountainShield}, Wilson &amp; Head 1981) does not cool in flight. A molten core is ductile when the Deborah number (η/G∞)(v/d) of the impact is below
 * {@link #DEBORAH} (Dingwell &amp; Webb 1989, Maxwell relaxation; flagged). Ductile cores coalesce into lava
 * ({@code LavaField.add}) where the hot clasts of all the vent's columns pile up faster than one clast's size before
 * it freezes through (Head &amp; Wilson 1989; Wilson, Parfitt &amp; Head 1995); else they weld as spatter. That share
 * follows from the launch's rate ({@link Pile}) and goes to the lava as it is thrown, at the vent's columns: the
 * passes book only the rest. Cold clasts are loose and roll down to the angle of repose
 * ({@code bombs.reposeAngle}; Wood 1980). Hot deposits in air oxidise red ({@link #OXIDISE_C}).
 *
 * <p>Clots that fall back into liquid (owner decision 4 of 2026-12-19): the vent's own columns while magma stands at its
 * opening, or lava of its field standing molten. Hot molten ones merge with it whatever the pile-up; cooled ones float
 * where lighter than the melt, else sink and merge once heated through ({@link Sunk}). Once the fountain stops, the pond
 * over the vent drains back in ({@link #drainBack}).
 *
 * <p>Under standing water (products P15b) the floor throws nothing into the air: its clots, and the submarine fountain's
 * solids ({@link VentOutput#submarineFountainSolidsKgPerS}), are laid on the floor around the vent ({@link Sea}). Only the
 * column's fall-back flies, from the water's surface at the speed it passes it, wet.
 *
 * <p>Clasts that land in water, and the submarine fountain's, go to the {@link Rafts} where they float at the gas they keep at
 * their temperature (products P15c); the rest is booked on the floor.
 *
 * <p>Mass books: erupted bombs = deposited (on land and under water) + splashed into lava + airborne
 * (waiting for a pattern, a pass or the floor); {@link #launchedKg} and the rest. Fissures: one launcher per segment
 * (D26), each a line source along its columns: the pattern is laid at every column of the segment with
 * its share of the flow.
 *
 * <p>Used on the world's thread only.
 */
public final class BombField implements BombListener, ProductsEngine.Phase {
    /** The world a bomb field books into. */
    public interface World {
        /** Top of the ground at a column (blocks: floor Y + 1); NaN where nothing is known. */
        double surfaceY(int x, int z);

        /** Standing water over the floor of a column (blocks), 0 for none. */
        double waterBlocks(int x, int z);

        /** Adds lava to the vent's lava field at a column; false where the vent has no field (the clots weld instead). */
        boolean splash(long uid, String vent, int x, int z, double volumeM3, Magma magma);

        /** The world's clock (s). */
        double clockS();

        /**
         * Whether what is known of the ground at a column is on disk and not read yet: its read is then started off the
         * world's thread, and {@link #surfaceY} would wait for the disk. False by default: a world in memory.
         */
        default boolean onDisk(int x, int z) {
            return false;
        }

        /** Molten lava of the vent's field standing in a column (m), crust not counted; 0 for none. */
        default double pondM(long uid, String vent, int x, int z) {
            return 0;
        }

        /**
         * Takes the molten lava of the vent's field standing in a column back into the vent (m³ taken, 0 for none): a pond that
         * drains back into its vent as the vent stops.
         */
        default double drain(long uid, String vent, int x, int z) {
            return 0;
        }
    }

    /** Where drawn bombs go (products plan P4, the display tier): the world's displays and the mod's launch records. */
    public interface Display {
        /** Whether anyone could see a drawn bomb now: no work for nobody. */
        boolean wanted();

        /** The server tick now. */
        long tick();

        /** Most bombs drawn per vent and tick. */
        int perTick();

        /** Physical seconds one display tick stands for, at a vent whose world clock runs {@code secondsPerTick}. */
        double secondsPerTick(double secondsPerTick);

        void launch(BombLaunch launch);
    }

    /**
     * The launches. The first {@link #STEADY} are fed by an erupting vent's steps; {@link #BLAST} is the
     * one-off ejecta of a hydrothermal explosion ({@link #blast}).
     */
    public static final int JET = 0, FALL = 1, BURST = 2, BLAST = 3, STEADY = 3, LAUNCHES = 4;
    /**
     * Steps of the R3 low-discrepancy sequence (Roberts 2018: powers of 1/φ₃, φ₃ the plastic number's
     * three-dimensional kin, 1.2207…): the launch angle, azimuth and fissure column of the n-th drawn bomb.
     * Deterministic and evenly spread: no dice.
     */
    static final double R1 = 0.8191725133961645, R2 = 0.6710436067037893, R3 = 0.5497004779019703;
    /** Quadrature: sizes, launch-angle cells, azimuth cells (estimates: the plan's about 3000 trajectories, here 1008). */
    public static final int SIZES = 6, POLAR = 6, AZIMUTHS = 8;
    /** Most sub-samples of a quadrature cell along a side (a cell is spread over about one per column it crosses). */
    static final int MAX_SUB = 32;
    /** Infinite-frequency shear modulus of silicate melts (Pa), about 10¹⁰ (Dingwell &amp; Webb 1989; flagged verify). */
    public static final double G_INFINITY = 1e10;
    /** Deborah number above which a melt breaks instead of flowing (flagged verify: Webb &amp; Dingwell 1990 put failure near 10⁻²). */
    public static final double DEBORAH = 1e-2;
    /** Centreline-velocity decay constant of a round turbulent jet, U_c/U_0 = B D/x (Pope 2000; flagged): the reduced-drag reach of a jet. */
    public static final double JET_CORE = 5.8;
    /** Temperature above which iron in a clast oxidises red in air as it lies (flagged estimate). */
    public static final double OXIDISE_C = 600;
    /** Quantum of a launch input (log): a pattern is worked out again when one moves by about 2 % (estimate, as the column's 1 %). */
    public static final double BUCKET = 0.02;
    /** Share of the bombs phase the event tier may take first (estimate, like the phase shares of D11; what it leaves rolls on). */
    static final double HIT_SHARE = 0.25;
    /** Relative rest of a pass taken as the shares' rounding (numerical, not physics). */
    static final double ROUNDING = 1e-9;
    /** Most cells a loose deposit rolls over before it stays (bounds the work; flag). */
    static final int MAX_HOPS = 32;
    /**
     * Clots sinking at a column join the clots of the same launch sunk there before them where they merge within this share of
     * their own reheating time of each other, all at the later time (numerical, not physics: it bounds a column's sunk records to about its
     * inverse over one reheating time, and none merges before it is heated through).
     */
    static final double SUNK_JOIN = 0.02;
    /**
     * Most cells a loose deposit of an eruption of a sprint rolls over (bounds the work; flag): an edifice's cone is
     * hundreds of cells wide, and a deposit stopped short of its rest would stand far steeper than its angle of repose.
     */
    static final int AGED_MAX_HOPS = 1024;

    private final DepositLedger ledger;
    private final World world;

    /**
     * Books since this was made (kg): launched, deposited (all, and the part under water), splashed into lava (or into the magma
     * at a liquid opening, {@link #drainedBackKg}). Clasts handed to
     * the rafts count as deposited under water, and apart ({@link #raftedKg}).
     */
    public double launchedKg, depositedKg, underwaterKg, splashedKg, raftedKg;
    /** Of {@link #splashedKg}, the molten clots that fell back into a liquid opening and drained into the column (kg). */
    public double drainedBackKg;
    /** The pumice rafts (products P15c), or null. */
    private Rafts rafts;

    /** Sets the rafts: clasts landing in water that float go there. */
    public void rafts(Rafts rafts) {
        this.rafts = rafts;
    }

    /**
     * Hands clasts of a vent landing in water at a column to the rafts: their bulk density the clasts' ({@code clast.density}),
     * their glass the dry melt of their silica (kg taken, all or nothing).
     */
    private double raft(Vent v, int x, int z, double sizeM, double kg, double tempC, double silica, StepBudget budget) {
        if (rafts == null || !(kg > 0) || !(v.bulkDensity > 0)) return 0;
        double glass = me.alex4386.typhon.core.physics.Magma.anhydrousDensity(silica == silica ? silica : v.magma != null ? v.magma.silicaWt() : 50);
        double taken = rafts.offer(v.uid, v.name, x + 0.5, z + 0.5, sizeM, kg, v.clastDensity, glass, tempC, silica, v.metresPerBlock, budget);
        if (taken > 0) {
            depositedKg += taken;
            underwaterKg += taken;
            raftedKg += taken;
            forgetHeights();
        }
        return taken;
    }
    /** Of the deposited, the ductile clots that welded where they landed (spatter), kg. */
    public double weldedKg;
    /** Patterns worked out, pile-up tables worked out, trajectories flown, passes finished and columns booked since this was made. */
    public long patterns, tables, trajectories, passes, columnsBooked;
    /** The most memory one pattern held (bytes, about), for the benchmark: a plan in work holds as much again. */
    public long largestPatternBytes;
    /** Wall time spent working out patterns and booking (ns), for the benchmark; never read by the simulation. */
    public long planNanos, bookNanos;

    private final Map<String, Vent> vents = new LinkedHashMap<>();
    private Display display;
    /** Bombs drawn since this was made, and the display tier's wall time (ns, for the benchmark). */
    public long drawn, drawNanos;

    /** Sets where drawn bombs go; null: none are drawn. */
    public void display(Display display) {
        this.display = display;
    }

    public BombField(DepositLedger ledger, World world) {
        this.ledger = ledger;
        this.world = world;
    }

    // ---- what a launch is ----

    /**
     * A launch, quantised: equal keys give the same pattern. A fountain ({@link #JET}) also carries the obscuring depth of
     * its cloud ({@link #shieldDepthM}); infinite for the other launches and for a cloud too thin to hide anything, so that
     * a fountain's rate moves its pattern only where its shield does.
     *
     * <p>{@code water}: launched from the water's surface over a submerged vent (products P15b) at {@code gasVent}, the
     * speed it passes the surface at, and landing on the water's surface (it sinks from there). {@code soakS}: the time its
     * clasts crossed the water before (s), as a chilled skin. {@code liquid}: magma stands at the vent's opening (it throws a
     * fountain or effuses lava), so what falls back onto the vent's own columns falls into liquid (products, step fall-back).
     */
    record Key(int launch, int x, int topY, int z, double metresPerBlock, double median, double sigma, double min, double max,
               double density, double drag, double length, double gasStart, double gasVent, double startPa, double ventPa,
               double rt, double reducedDragM, double spreadRad, double kappa, double viscosity, double temperatureC, double heatTransfer,
               double heatCapacity, Column.Air air, double shieldM, boolean water, double soakS, boolean liquid) {}

    private static double q(double v) {
        if (v == Double.POSITIVE_INFINITY) return v;
        if (!(v > 0)) return 0;
        return Math.exp(Math.rint(Math.log(v) / BUCKET) * BUCKET);
    }

    /**
     * A vent's landing pattern of one launch: offsets from the vent's block and their shares. The arrays are
     * the plan's own, in pages: a finished plan hands them over instead of copying them.
     */
    static final class Pattern {
        final Key key;
        /** Entries in use. */
        final int n;
        /** Offsets (dx, dz) packed; the share of the launch's mass, the share of that landing as ductile melt, the
         *  pile-up rate (m/s) at which that melt coalesces, and the mean landing temperature (°C). */
        final Longs offsets;
        final Doubles share, molten, need, temperatureC;
        /** Entry of an offset, -1 for none: where the event tier looks a target's column up. */
        final Index index;
        /**
         * Per entry and size ({@code e * SIZES + s}): the share of the launch's mass landing there in that size,
         * and those clasts' mean impact speed (m/s), sine of their impact angle from the vertical and surface
         * temperature (°C). The event tier's hits.
         */
        final Doubles hitShare, hitSpeed, hitSin, hitSurfaceC;
        /** Farthest landing from the vent (m). */
        final double reachM;
        /** The quadrature's sizes (m) and their launch speeds (m/s; 0: the gas cannot lift them out). */
        final double[] sizes, speeds;

        Pattern(Key key, int n, Longs offsets, Doubles share, Doubles molten, Doubles need, Doubles temperatureC, Index index,
                Doubles hitShare, Doubles hitSpeed, Doubles hitSin, Doubles hitSurfaceC, double reachM, double[] sizes, double[] speeds) {
            this.key = key;
            this.n = n;
            this.sizes = sizes;
            this.speeds = speeds;
            this.offsets = offsets;
            this.share = share;
            this.molten = molten;
            this.need = need;
            this.temperatureC = temperatureC;
            this.index = index;
            this.hitShare = hitShare;
            this.hitSpeed = hitSpeed;
            this.hitSin = hitSin;
            this.hitSurfaceC = hitSurfaceC;
            this.reachM = reachM;
        }

        /** Memory the pattern holds (bytes, about): its arrays as allocated and its index. */
        long bytes() {
            return share.bytes() + molten.bytes() + need.bytes() + temperatureC.bytes() + hitShare.bytes() + hitSpeed.bytes() + hitSin.bytes()
                    + hitSurfaceC.bytes() + offsets.bytes() + index.bytes();
        }

        /** Entry of the column at (dx, dz) from the source, or -1. */
        int entry(int dx, int dz) {
            return index.get(pack(dx, dz));
        }

        /** Per size, the share of the launch's mass landing anywhere in that size: {@link #hitShare} summed over the entries; made once. */
        private double[] sizeShares;

        /** {@link #sizeShares}, summed on the first call (the work: the entries looked at, 0 after). */
        double[] sizeShares(StepBudget budget) {
            if (sizeShares != null) return sizeShares;
            double[] sum = new double[SIZES];
            for (int e = 0; e < n; e++) for (int s = 0; s < SIZES; s++) sum[s] += hitShare.get(e * SIZES + s);
            budget.work(n);
            return sizeShares = sum;
        }
    }

    /** A pattern being worked out, a piece at a time. */
    private static final class Plan {
        final Key key;
        final double[] sizes = new double[SIZES], speeds = new double[SIZES];
        /** The fountain's cloud: its maximum range D (m) and obscuring depth Λ (m; infinite: nothing shields). */
        double rangeM, shieldM = Double.POSITIVE_INFINITY;
        final int n;
        final double[] lx, lz, molten, need, temp, speed, sin, surface;
        int cursor;
        double reach;
        final Index index;
        final Longs offsets = new Longs();
        final Doubles share = new Doubles(), moltenW = new Doubles(), needW = new Doubles(), tempW = new Doubles();
        /** Per entry and size ({@code e * SIZES + s}). */
        final Doubles hitW = new Doubles(), speedW = new Doubles(), sinW = new Doubles(), surfaceW = new Doubles();
        int count;
        /** The entries' shares summed as they were spread, and the entries made into the pattern's means so far ({@link #finishSome}). */
        double shareSum;
        int finished;
        /**
         * The ground the plan's flights land on, a column's top (blocks) as first read: a plan is worked over many ticks, and
         * its flights all see one ground. A falling clast asks for a column at every step, and the flights of one plan cross
         * the same columns; a read of the world's ground costs about 1.5 µs where no terrain tile holds the column.
         */
        final Long2DoubleOpenHashMap ground = new Long2DoubleOpenHashMap();
        /** The cell being spread and its next sub-sample: a cell has up to {@link #MAX_SUB}² of them, more than a step holds. */
        int sub;
        /** What {@link #work} asks on every call, made once a plan rather than once a step. */
        final double[] airAt = new double[5];
        final Launcher.Flight flight = new Launcher.Flight();
        final Launcher.Air air;
        Launcher.Ground groundFn;
        /** A flight met ground whose read is not done: it is flown again once the read is in. */
        boolean awaitsGround;

        /** @param expectedEntries the entries of the pattern this plan replaces (0: none), what its index is made for */
        Plan(Key key, int expectedEntries) {
            this.key = key;
            index = new Index(expectedEntries);
            air = key.air::at;
            n = SIZES * (POLAR + 1) * AZIMUTHS;
            lx = new double[n];
            lz = new double[n];
            molten = new double[n];
            need = new double[n];
            temp = new double[n];
            speed = new double[n];
            sin = new double[n];
            surface = new double[n];
        }
    }

    /**
     * Entries per page of a pattern's arrays. A pattern grows to tens of thousands of entries (a steam blast's, about 47 000), each
     * with {@link #SIZES} more per size; doubling flat arrays copied megabytes in one go, several milliseconds in one step. A page
     * is added instead, and nothing is copied (performance, not physics).
     */
    static final int PAGE_SHIFT = 12, PAGE = 1 << PAGE_SHIFT;

    /** A growing array of doubles in pages of {@link #PAGE}: growing adds pages and copies no values. */
    static final class Doubles {
        double[][] pages = new double[0][];

        double get(int i) {
            return pages[i >>> PAGE_SHIFT][i & PAGE - 1];
        }

        void set(int i, double v) {
            pages[i >>> PAGE_SHIFT][i & PAGE - 1] = v;
        }

        void add(int i, double v) {
            pages[i >>> PAGE_SHIFT][i & PAGE - 1] += v;
        }

        /** Makes room for indices below {@code size}. */
        void ensure(int size) {
            while ((long) pages.length << PAGE_SHIFT < size) {
                pages = Arrays.copyOf(pages, pages.length + 1);
                pages[pages.length - 1] = new double[PAGE];
            }
        }

        long bytes() {
            return 8L * pages.length * PAGE;
        }
    }

    /** {@link Doubles} of longs. */
    static final class Longs {
        long[][] pages = new long[0][];

        long get(int i) {
            return pages[i >>> PAGE_SHIFT][i & PAGE - 1];
        }

        void set(int i, long v) {
            pages[i >>> PAGE_SHIFT][i & PAGE - 1] = v;
        }

        void ensure(int size) {
            while ((long) pages.length << PAGE_SHIFT < size) {
                pages = Arrays.copyOf(pages, pages.length + 1);
                pages[pages.length - 1] = new long[PAGE];
            }
        }

        long bytes() {
            return 8L * pages.length * PAGE;
        }
    }

    /**
     * Entry of a packed offset, -1 for none, in {@link #SHARDS} hash maps by the key's hash: a map grows by rehashing all it
     * holds, so one map of a large pattern stalled a step as it grew; a shard holds a 64th of it (performance, not physics).
     */
    static final class Index {
        static final int SHARDS = 64;
        /** Made when a key first falls in them: a plan's index was 64 maps made at once (performance, not physics). */
        final Long2IntOpenHashMap[] shards = new Long2IntOpenHashMap[SHARDS];
        /**
         * Keys a shard is made to hold without growing: a 64th of the keys expected, those of the index this one replaces.
         * Grown from a few slots, a large index made all its tables over again as it doubled (performance, not physics).
         */
        private final int perShard;

        /** @param expected the keys the index is expected to hold (0: not known) */
        Index(int expected) {
            perShard = expected / SHARDS;
        }

        private static int shard(long key) {
            return (int) (it.unimi.dsi.fastutil.HashCommon.mix(key) >>> 58);
        }

        int get(long key) {
            Long2IntOpenHashMap m = shards[shard(key)];
            return m == null ? -1 : m.get(key);
        }

        void put(long key, int entry) {
            int i = shard(key);
            Long2IntOpenHashMap m = shards[i];
            if (m == null) {
                shards[i] = m = perShard > 0 ? new Long2IntOpenHashMap(perShard) : new Long2IntOpenHashMap();
                m.defaultReturnValue(-1);
            }
            m.put(key, entry);
        }

        int size() {
            int n = 0;
            for (Long2IntOpenHashMap m : shards) if (m != null) n += m.size();
            return n;
        }

        /** About: a long key and an int value per slot, at the maps' load factor. */
        long bytes() {
            return 12L * size() * 4 / 3;
        }
    }

    /**
     * A pass over a pattern: the mass that landed over {@code seconds}, booked a column at a time. With a {@code table}
     * (every launch but a steam blast's) it walks the table's target columns, the pattern summed over the sources, and
     * books each once; without, the pattern at each source in turn. Where a {@link Pile} is given as {@code pile}, the clots
     * that coalesced at its rate bin went to the lava already: the pass books the rest, each column's share scaled by
     * 1 / {@code keep} (the share of the launch that did not flow), so that it books all of its mass.
     */
    private static final class Pass {
        final Pattern pattern;
        final double kg, seconds;
        final int[] srcX, srcZ;
        final double[] srcShare;
        final Magma magma;
        /** The pile-up table whose target columns the pass walks, or null; {@code pile}, where the clots flowed, is the same. */
        final Pile table;
        final Pile pile;
        final long rateBin;
        final double keep;
        /** Of its mass, the share thrown wet (from under water: never oxidised red), and of that the share landing as tuff. */
        double wet, tuff;
        int cursor;
        double bookedKg;

        Pass(Pattern pattern, double kg, double seconds, int[] srcX, int[] srcZ, double[] srcShare, Magma magma, Pile table, Pile pile,
             long rateBin, double keep) {
            this.pattern = pattern;
            this.table = table;
            this.kg = kg;
            this.seconds = seconds;
            this.srcX = srcX;
            this.srcZ = srcZ;
            this.srcShare = srcShare;
            this.magma = magma;
            this.pile = pile;
            this.rateBin = rateBin;
            this.keep = keep;
        }

        int length() {
            return table != null ? table.columns : srcX.length * pattern.n;
        }
    }

    /**
     * Where a launch's ductile clots pile up faster than they freeze through, and so coalesce into clastogenic lava
     * (products P10; Head &amp; Wilson 1989 as Wilson, Parfitt &amp; Head 1995 sum it up: hot clots landing near the vent
     * coalesce into rootless flows). The pile-up rate at a column is that of all the clots landing there: a pattern laid at
     * every source column of the vent, summed (a fissure's columns land on each other's ground). It scales with the
     * launch's rate R, so each landing (entry, source) coalesces from a threshold rate R* = need / (pile-up per kg/s) up.
     * The share of the launch that coalesces at R is then the sum of the landings' molten mass shares with R* ≤ R, kept as
     * a cumulative table over log bins of R* ({@link #BUCKET} wide): the split is worked out once for the pattern and the
     * sources, and read for any rate. Each launch piles up alone (flag: a fountain's and its column's fall-back land on
     * the same ground).
     *
     * <p>The table also holds the pattern summed over the sources by target column, for the passes: a column's cold share
     * and its molten share by threshold bin, each with its mass-weighted temperature. A pass then books each column once,
     * not once for every source that lands there (a fissure's 61 columns land on each other's ground; products P10).
     *
     * <p>Where magma stands at the vent's opening ({@link Key#liquid}) the vent's own columns are liquid: the molten clots
     * landing there merge with it whatever the pile-up (threshold bin {@link Long#MIN_VALUE}; owner decision 4 of 2026-12-19).
     */
    static final class Pile {
        final Pattern pattern;
        final int[] srcX, srcZ;
        final double[] srcShare;
        /** Pile-up rate (m/s) of a kg/s landing on one column: 1 / (bulk density × column area). */
        final double perKg;
        /** The target columns: index of a column's key, and per column its key. */
        final Index index;
        final Longs keys = new Longs();
        /** Columns in the table. */
        int columns;
        /**
         * Per column, summed over the landings there: the pile-up rate of the ductile clots (m/s per kg/s the launch throws),
         * the share of the launch landing cold (not ductile) and that times its temperature (°C), and the molten share that
         * never coalesces (its threshold out of reach) and that times its temperature.
         */
        final Doubles rate = new Doubles(), cold = new Doubles(), coldT = new Doubles(), weld = new Doubles(), weldT = new Doubles();
        /** Per column, the cold share times its clasts' mean size (m): what a cooled clot sinking into liquid takes to reheat. */
        final Doubles coldD = new Doubles();
        /** The columns that are liquid: the vent's own, where magma stands at its opening. */
        final java.util.BitSet liquid = new java.util.BitSet();
        /**
         * The molten share of the launch landing on the liquid columns, which drains back into the column (Greenland, Okamura &amp;
         * Stokes 1988): in all, and per such column its key and its share. Worked out with the table.
         */
        double openShare;
        long[] openKeys = new long[0];
        double[] openShares = new double[0];
        /** Building: the molten share landing on each liquid column, by the column's index. */
        private Long2DoubleOpenHashMap opening = new Long2DoubleOpenHashMap();
        /** Building: the vent's columns, where they are liquid (else null); and each entry's mean clast size (m). */
        private it.unimi.dsi.fastutil.longs.LongOpenHashSet ventColumns;
        private double[] entrySize;
        /**
         * Per column, its molten landings that may coalesce, merged by threshold bin and sorted, at {@code start[c]} up to
         * {@code end[c]}: the bin, and the molten share (and that times its temperature) of that bin and all above it.
         */
        int[] start, end;
        long[] bin;
        double[] above, aboveT;
        /** Building: the next free place of each column's bins. */
        private int[] fill;
        /** Building: the bounds of the pattern's offsets, and the box of columns its landings reach ({@link #grid()}). */
        private int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        private int[] grid;
        private int gridX, gridZ, gridH;
        /** Building: the pattern's entries landing molten, and the molten landings: their column, entry, share and threshold bin. */
        private int moltenEntries, molten;
        private int[] landingColumn, landingEntry;
        private double[] landingShare;
        private long[] landingBin;
        /** Building: the molten mass share per rate bin; then the bins in order and the share coalescing up to each. */
        private Long2DoubleOpenHashMap weights = new Long2DoubleOpenHashMap();
        long[] bins;
        double[] cumulative;
        private int phase;
        private long cursor;

        /** @param expectedColumns the columns of the table this one replaces (0: none), what its index is made for */
        Pile(Pattern pattern, int[] srcX, int[] srcZ, double[] srcShare, double perKg, int expectedColumns) {
            this.pattern = pattern;
            index = new Index(expectedColumns);
            this.srcX = srcX;
            this.srcZ = srcZ;
            this.srcShare = srcShare;
            this.perKg = perKg;
            if (pattern.key.liquid) {
                ventColumns = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(srcX.length);
                for (int i = 0; i < srcX.length; i++) ventColumns.add(me.alex4386.typhon.core.platform.Keys.column(srcX[i], srcZ[i]));
            }
        }

        /** The cold clasts' mean size at column {@code c} (m); 0 where none land cold. */
        double coldSizeM(int c) {
            double share = cold.get(c);
            return share > 0 ? coldD.get(c) / share : 0;
        }

        boolean ready() {
            return bins != null;
        }

        /** Log bin of a rate (kg/s); rates are compared by their bins only, so the table and the passes agree exactly. */
        static long bin(double kgPerS) {
            return (long) Math.floor(Math.log(kgPerS) / BUCKET);
        }

        /** The share of the launch's mass that coalesces into lava at a launch rate (kg/s). */
        double share(double kgPerS) {
            if (!(kgPerS > 0) || bins.length == 0) return 0;
            int i = Arrays.binarySearch(bins, bin(kgPerS));
            if (i < 0) i = -i - 2; // the last bin at or below
            return i < 0 ? 0 : Math.min(1, cumulative[i]);
        }

        /** The threshold rate bin of a landing of molten share at a column of pile-up rate {@code r}; Long.MAX_VALUE where it never coalesces. */
        static long threshold(double r, double need) {
            if (!(r > 0) || !(need < Double.POSITIVE_INFINITY)) return Long.MAX_VALUE;
            double star = need / r;
            return star > 0 ? bin(star) : Long.MIN_VALUE;
        }

        /** The column's key. */
        long key(int c) {
            return keys.get(c);
        }

        /**
         * The molten share landing at column {@code c} that does not coalesce at a pass's rate bin (all of it where
         * {@code flows} is false), and that times its temperature: into {@code out[0]} and {@code out[1]}.
         */
        void welded(int c, boolean flows, long rateBin, double[] out) {
            double m = weld.get(c), mt = weldT.get(c);
            int lo = start[c], hi = end[c];
            if (flows) {
                // the first bin above the pass's: those landings' thresholds are out of its reach
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if (bin[mid] <= rateBin) lo = mid + 1;
                    else hi = mid;
                }
            }
            if (lo < end[c]) {
                m += above[lo];
                mt += aboveT[lo];
            }
            out[0] = m;
            out[1] = mt;
        }

        /** Works the table out within the budget; true when done. */
        boolean build(StepBudget budget) {
            int n = pattern.n, sources = srcX.length;
            // 0: the pattern's bounds; 1: the landings summed by column; 2: the molten landings' bins counted; 3: the bins
            // placed; 4: each column's bins merged
            while (phase < 5) {
                long length = phase == 0 ? n : phase == 1 ? (long) sources * n : phase == 4 ? columns : molten;
                while (cursor < length) {
                    long i = cursor++;
                    if (phase == 0) {
                        bounds((int) i);
                        if ((cursor & 15) == 0) budget.work(1);
                    } else if (phase == 1) {
                        // an entry at each source in turn: the entry's values are read once for its sources
                        sum((int) (i % sources), (int) (i / sources));
                        // an array read on a grid; a hash lookup of a large map is about a quarter of a microsecond
                        if ((cursor & (grid == null ? 3 : 7)) == 0) budget.work(1);
                    } else if (phase == 4) {
                        merge((int) i);
                        budget.work(1 + (end[(int) i] - start[(int) i]) / 4);
                    } else {
                        bin((int) i);
                        if ((cursor & 7) == 0) budget.work(1);
                    }
                    if (budget.spent()) return false;
                }
                if (phase == 0) {
                    grid();
                    entrySize = new double[n];
                    for (int e = 0; e < n; e++) {
                        double w = 0, wd = 0;
                        for (int sz = 0; sz < SIZES; sz++) {
                            double h = pattern.hitShare.get(e * SIZES + sz);
                            w += h;
                            wd += h * pattern.sizes[sz];
                        }
                        entrySize[e] = w > 0 ? wd / w : 0;
                    }
                    long most = (long) sources * moltenEntries;
                    landingColumn = new int[(int) most];
                    landingEntry = new int[(int) most];
                    landingShare = new double[(int) most];
                    landingBin = new long[(int) most];
                    budget.work(1 + (int) ((most + (long) n * SIZES / 4) / 256));
                } else if (phase == 1) {
                    start = new int[columns + 1];
                    end = new int[columns];
                    grid = null;
                    entrySize = null;
                    ventColumns = null;
                } else if (phase == 2) {
                    for (int c = 0; c < columns; c++) start[c + 1] += start[c];
                    fill = Arrays.copyOf(start, columns);
                    bin = new long[start[columns]];
                    above = new double[start[columns]];
                    aboveT = new double[start[columns]];
                    budget.work(1 + columns / 16);
                } else if (phase == 3) {
                    fill = null;
                    landingColumn = landingEntry = null;
                    landingShare = null;
                    landingBin = null;
                }
                phase++;
                cursor = 0;
            }
            openKeys = new long[opening.size()];
            openShares = new double[opening.size()];
            int o = 0;
            for (var e : opening.long2DoubleEntrySet()) {
                openKeys[o] = keys.get((int) e.getLongKey());
                openShare += openShares[o++] = e.getDoubleValue();
            }
            opening = null;
            bins = weights.keySet().toLongArray();
            Arrays.sort(bins);
            cumulative = new double[bins.length];
            double sum = 0;
            for (int i = 0; i < bins.length; i++) cumulative[i] = sum += weights.get(bins[i]);
            budget.work(1 + bins.length / 4);
            weights = null;
            return true;
        }

        /** Phase 0: an entry's offset in the pattern's bounds, and whether it lands molten. */
        private void bounds(int e) {
            long offset = pattern.offsets.get(e);
            int dx = unpackX(offset), dz = unpackZ(offset);
            minX = Math.min(minX, dx);
            maxX = Math.max(maxX, dx);
            minZ = Math.min(minZ, dz);
            maxZ = Math.max(maxZ, dz);
            if (pattern.share.get(e) > 0 && pattern.molten.get(e) > 0) moltenEntries++;
        }

        /**
         * Where the box the landings can reach holds no more columns than twice the landings, a column is found by its place in
         * the box ({@link #grid}); else by its key's hash ({@link #index}). The fissure's 61 columns over a 3900-entry pattern
         * land on about 8400 columns: an array read instead of a hash lookup for each of 239,000 landings (performance).
         */
        private void grid() {
            if (pattern.n == 0 || srcX.length == 0) return;
            int sx0 = Integer.MAX_VALUE, sx1 = Integer.MIN_VALUE, sz0 = Integer.MAX_VALUE, sz1 = Integer.MIN_VALUE;
            for (int i = 0; i < srcX.length; i++) {
                sx0 = Math.min(sx0, srcX[i]);
                sx1 = Math.max(sx1, srcX[i]);
                sz0 = Math.min(sz0, srcZ[i]);
                sz1 = Math.max(sz1, srcZ[i]);
            }
            long w = (long) sx1 + maxX - sx0 - minX + 1, h = (long) sz1 + maxZ - sz0 - minZ + 1;
            if (w * h > 2L * srcX.length * pattern.n) return;
            gridX = sx0 + minX;
            gridZ = sz0 + minZ;
            gridH = (int) h;
            grid = new int[(int) (w * h)];
            Arrays.fill(grid, -1);
        }

        /** The table's column at (x, z), made where there is none yet. */
        private int column(int x, int z) {
            int c, cell = 0;
            long key = me.alex4386.typhon.core.platform.Keys.column(x, z);
            if (grid != null) {
                cell = (x - gridX) * gridH + (z - gridZ);
                c = grid[cell];
            } else c = index.get(key);
            if (c >= 0) return c;
            c = columns++;
            if (grid != null) grid[cell] = c;
            else index.put(key, c);
            keys.ensure(columns);
            keys.set(c, key);
            rate.ensure(columns);
            cold.ensure(columns);
            coldT.ensure(columns);
            weld.ensure(columns);
            weldT.ensure(columns);
            coldD.ensure(columns);
            if (ventColumns != null && ventColumns.contains(key)) liquid.set(c);
            return c;
        }

        /** Phase 1: a landing (source, entry) summed into its column; a molten one is kept for its bin. */
        private void sum(int src, int e) {
            double s = srcShare[src] * pattern.share.get(e);
            if (!(s > 0)) return;
            double m = pattern.molten.get(e), w = s * m, t = pattern.temperatureC.get(e), coldShare = s * (1 - m);
            long offset = pattern.offsets.get(e);
            int c = column(srcX[src] + unpackX(offset), srcZ[src] + unpackZ(offset));
            cold.add(c, coldShare);
            coldT.add(c, coldShare * t);
            coldD.add(c, coldShare * entrySize[e]);
            if (w > 0) {
                if (liquid.get(c)) opening.addTo(c, w);
                rate.add(c, w * perKg);
                landingColumn[molten] = c;
                landingEntry[molten] = e;
                landingShare[molten] = w;
                molten++;
            }
        }

        /** Phases 2 and 3: a molten landing's threshold bin, counted for its column; then placed among the column's bins. */
        private void bin(int j) {
            int c = landingColumn[j], e = landingEntry[j];
            double w = landingShare[j];
            if (phase == 2) {
                // a molten clot falling into the liquid at the vent's opening merges with it, however few pile up there
                long b = liquid.get(c) ? Long.MIN_VALUE : threshold(rate.get(c), pattern.need.get(e));
                landingBin[j] = b;
                if (b == Long.MAX_VALUE) {
                    weld.add(c, w);
                    weldT.add(c, w * pattern.temperatureC.get(e));
                } else {
                    weights.addTo(b, w);
                    start[c + 1]++;
                }
                return;
            }
            long b = landingBin[j];
            if (b == Long.MAX_VALUE) return;
            int k = fill[c]++;
            bin[k] = b;
            above[k] = w;
            aboveT[k] = w * pattern.temperatureC.get(e);
        }

        /** Sorts a column's bins, merges equal ones and makes each bin's share that of it and all above it. */
        private void merge(int c) {
            int lo = start[c], hi = start[c + 1];
            for (int i = lo + 1; i < hi; i++) {
                long b = bin[i];
                double a = above[i], at = aboveT[i];
                int j = i - 1;
                for (; j >= lo && bin[j] > b; j--) {
                    bin[j + 1] = bin[j];
                    above[j + 1] = above[j];
                    aboveT[j + 1] = aboveT[j];
                }
                bin[j + 1] = b;
                above[j + 1] = a;
                aboveT[j + 1] = at;
            }
            int out = lo;
            for (int i = lo; i < hi; i++) {
                if (out > lo && bin[out - 1] == bin[i]) {
                    above[out - 1] += above[i];
                    aboveT[out - 1] += aboveT[i];
                } else {
                    bin[out] = bin[i];
                    above[out] = above[i];
                    aboveT[out] = aboveT[i];
                    out++;
                }
            }
            end[c] = out;
            for (int i = out - 2; i >= lo; i--) {
                above[i] += above[i + 1];
                aboveT[i] += aboveT[i + 1];
            }
        }

        /** Whether the vent's sources moved from this table's: other columns, or a share by more than {@link #BUCKET}. */
        boolean movedFrom(int[] x, int[] z, double[] share, double perKg) {
            if (x.length != srcX.length || Math.abs(Math.log(perKg / this.perKg)) > BUCKET) return true;
            for (int i = 0; i < x.length; i++) {
                if (x[i] != srcX[i] || z[i] != srcZ[i] || Math.abs(Math.log(share[i] / srcShare[i])) > BUCKET) return true;
            }
            return false;
        }
    }

    /** The beds a submerged vent lays on the floor ({@link Vent#sea}): the submarine fountain's, and the floor's clots. */
    static final int SEA_FOUNTAIN = 0, SEA_CLOTS = 1;

    /**
     * Mass a submerged vent lays on the floor around it (products P15b), waiting for its pass: sums by mass of the disc's
     * radius, the temperature and the share the water fragmented, so that a pass lays the mean of what waited.
     */
    static final class Sea {
        double kg, radiusKgM, tempKgC, fragKg, silicaKg, silicaWeightKg, sizeKgM;
        SeaPass pass;

        void add(double kg, double radiusM, double tempC, double frag, double silica) {
            add(kg, radiusM, tempC, frag, silica, 0);
        }

        /** {@link #add}, of clasts of the median size {@code sizeM} (m; 0 where none is known). */
        void add(double kg, double radiusM, double tempC, double frag, double silica, double sizeM) {
            if (!(kg > 0)) return;
            this.kg += kg;
            if (sizeM > 0) sizeKgM += kg * sizeM;
            radiusKgM += kg * Math.max(0, radiusM);
            tempKgC += kg * tempC;
            fragKg += kg * frag;
            if (silica == silica) {
                silicaKg += kg * silica;
                silicaWeightKg += kg;
            }
        }

        void clear() {
            kg = radiusKgM = tempKgC = fragKg = silicaKg = silicaWeightKg = sizeKgM = 0;
        }
    }

    /**
     * A pass laying a {@link Sea}'s mass on the floor over a disc around each of the vent's sources, a column at a time. The
     * bed thins linearly from the vent to the disc's edge, a cone (flag: Head &amp; Wilson 2003 predict cones whose rims lie
     * within a few metres of the vent and an apron out to the run-out, and give no profile).
     *
     * <p>The disc is walked over its bounding square and nothing of it is stored: a first walk, within the budget, sums the
     * cone's weights; the second lays the shares. Its work grows as the run-out's square, so both are spread over steps.
     */
    static final class SeaPass {
        final double kg, radiusM, tempC, frag, silica;
        /** The clasts' median size (m), for the rafts; 0 where none is known. */
        double sizeM;
        final BlockKind kind;
        final int[] srcX, srcZ;
        final double[] srcShare;
        /** The disc's edge (blocks from the vent's column's middle), its reach and the side of its bounding square (blocks). */
        final double edge;
        final int reach, side;
        /** Of the bounding square, the columns summed so far, and the sum of their weights. */
        long summed;
        double sum;
        /** Over the sources and the bounding square, the columns laid so far. */
        long cursor;
        double bookedKg;

        SeaPass(double kg, double radiusM, double metresPerBlock, double tempC, double frag, double silica, BlockKind kind, int[] srcX, int[] srcZ,
                double[] srcShare) {
            this.kg = kg;
            this.radiusM = radiusM;
            this.frag = frag;
            this.tempC = tempC;
            this.silica = silica;
            this.kind = kind;
            this.srcX = srcX;
            this.srcZ = srcZ;
            this.srcShare = srcShare;
            // the disc's columns: those whose middle lies within the radius and half a block (the vent's own column always)
            edge = Math.max(0, radiusM) / metresPerBlock + 0.5;
            reach = (int) Math.ceil(edge);
            side = 2 * reach + 1;
        }

        long cells() {
            return (long) side * side;
        }

        long length() {
            return srcX.length * cells();
        }

        int dx(long e) {
            return (int) (e / side) - reach;
        }

        int dz(long e) {
            return (int) (e % side) - reach;
        }

        /** The cone's weight at a column of the bounding square; 0 outside the disc. */
        double weight(long e) {
            double w = 1 - Math.hypot(dx(e), dz(e)) / edge;
            return w > 0 ? w : 0;
        }
    }

    private static final class Vent {
        final long uid;
        final String name;
        int x, topY, z;
        /** A steam blast's crater still being written (its focus column), or null: the blast's blocks wait for it. */
        Long crater;
        Magma magma;
        double metresPerBlock, areaM2, bulkDensity, reposeTan;
        /** Its clasts' bulk density (kg/m³). */
        double clastDensity;
        int[] srcX = new int[0], srcZ = new int[0];
        double[] srcShare = new double[0];
        final Key[] want = new Key[LAUNCHES];
        final Plan[] plan = new Plan[LAUNCHES];
        final Pattern[] pattern = new Pattern[LAUNCHES];
        final Pass[] pass = new Pass[LAUNCHES];
        final double[] waitingKg = new double[LAUNCHES], waitingS = new double[LAUNCHES], lastKgPerS = new double[LAUNCHES];
        /**
         * Of the waiting mass, what was thrown before a pile-up table was ready and is not split yet (kg), and what of the
         * same span went to the lava when thrown (kg, not in {@link #waitingKg}); per launch.
         */
        final double[] unsplitKg = new double[LAUNCHES], waitingLavaKg = new double[LAUNCHES];
        /** The pile-up table of each launch's pattern at the vent's sources, and one being worked out. */
        final Pile[] pile = new Pile[LAUNCHES], piling = new Pile[LAUNCHES];
        /** Mass thrown and not yet handed to the event tier (kg), per launch. */
        final double[] hitKg = new double[LAUNCHES];
        /** Per launch, of the mass thrown since its last pass was made: all, what was thrown wet, and what of that is tuff (kg). */
        final double[] spanKg = new double[LAUNCHES], spanWetKg = new double[LAUNCHES], spanTuffKg = new double[LAUNCHES];
        /** Under standing water: what the submarine fountain and the floor's clots lay on the floor around the vent ({@link Sea}). */
        final Sea[] sea = {new Sea(), new Sea()};
        /** What its deposits are: null for magmatic clasts (scoria, spatter, red scoria), else that kind (a blast's lithics). */
        BlockKind kind;
        /**
         * A blast's crater radius (m) within which what falls back lands as the crater's loose fill ({@link ExplosionCrater#FILL});
         * 0 for none.
         */
        double fillRadiusM;
        /** Hit areas at the apparent scale (D6, {@code bombs.apparentHitArea}). */
        boolean apparent = true;
        /** k of the punishing layer's bomb tilt (products P27b): {@code punishing.bombs.playerOdds} where {@code punishing.enabled}, else 0. */
        double odds;
        boolean fed;
        /** The vent of an eruption of a sprint (P8): not drawn, hits nothing, splashes nothing; booked at {@link #bookC}, of {@link #silicaWt}. */
        boolean aged;
        double bookC, silicaWt = Double.NaN, coalescedKg;
        // the display tier: the vent's clock and clast heat, bombs owed to the display per launch and size, bombs drawn
        double secondsPerTick, heatTransfer, heatCapacity;
        final double[][] owed = new double[LAUNCHES][SIZES];
        long drawn;
        long lastShowTick = Long.MIN_VALUE;
        /**
         * Magma stands at the vent's opening: at its last step it threw a fountain or effused lava ({@link Key#liquid}). While
         * it does, or lava it fed stands over its columns, it {@code drains}: once it stops, the lava over it runs back in.
         * It {@code pours} while it is {@code liquid}, and while its conduit erupts lava through a free surface it has not frozen
         * over ({@code MagmaSystem#freeSurface}), in a waning flow's crusting tail too: its opening no longer kept molten, its
         * lava still coming out.
         */
        boolean liquid, drains, pours;
        /** The world's clock at the vent's last step, and that step's length (s): a vent not stepped for two of them stopped. */
        double fedClockS = Double.NaN, fedDtS;
        /**
         * Cooled dense clots that sank into liquid at the vent, waiting to be reheated through before they merge ({@link Sunk}):
         * by the time they merge, the latest of each launch at each column, their mass, and the next record's number.
         */
        final TreeSet<Sunk> sunk = new TreeSet<>(Sunk.ORDER);
        final Long2ObjectOpenHashMap<Sunk[]> sunkAt = new Long2ObjectOpenHashMap<>();
        double sunkKg;
        long sunkSeq;
        /** Molten clots falling back into its opening at its last step, by column (kg/s): what drains into its column. */
        final Long2DoubleOpenHashMap opening = new Long2DoubleOpenHashMap();

        Vent(long uid, String name) {
            this.uid = uid;
            this.name = name;
        }

        /** Deposits still rolling down to their rest, or waiting for their deposit region: booked before anything else of the vent. */
        final ArrayDeque<Roll> rolls = new ArrayDeque<>();

        boolean idle() {
            if (!rolls.isEmpty() || !sunk.isEmpty() || drains) return false;
            for (Sea s : sea) if (s.kg > 0 || s.pass != null) return false;
            for (int l = 0; l < LAUNCHES; l++) if (waitingKg[l] > 0 || pass[l] != null || plan[l] != null || hitKg[l] > 0) return false;
            return true;
        }
    }

    // ---- the plumbing's step ----

    @Override
    public void step(long uid, ConduitState c, VentOutput out, double dtS, GeoScale scale, SettingsLayer settings) {
        if (!(dtS > 0)) return;
        String id = uid + "/" + c.vent;
        Vent v = vents.get(id);
        if (v == null) vents.put(id, v = new Vent(uid, c.vent));
        v.fed = true;
        double burst = Math.max(0, out.burstKgPerS);
        double fall = Math.max(0, out.columnFallKgPerS);
        double jet = Math.max(0, out.fountainKgPerS);
        double[] kg = {jet, fall, burst};
        double total = jet + fall + burst;
        double fissureM = c.fissureLengthM();
        v.x = c.ventX;
        v.topY = c.ventY + 1;
        v.z = c.ventZ;
        if (c.magma() != null) v.magma = c.magma();
        v.fedClockS = world.clockS();
        v.fedDtS = dtS;
        // Under standing water (products P15b) the floor's fountain and bursts throw their clots into the water, which stops them
        // within metres (Head & Wilson 2003: most clasts fall within a few metres of the vent): they are laid on the floor within
        // the vent's radius, at the magma's temperature, as scoria. The submarine fountain's solids are laid there too, out to its
        // run-out, at the mixed jet's temperature. The column's fall-back leaves from the water's surface.
        double water = Math.max(0, world.waterBlocks(c.ventX, c.ventZ));
        boolean sea = water > 0;
        // magma stands at the opening where the vent throws a fountain, or effuses more than its open surface needs not to crust
        // over (VentSurface, as the conduit ends a waning flow): what falls back onto its columns falls into liquid (owner
        // decision 4 of 2026-12-19). A vent that only bursts (Strombolian) or blasts keeps a floor of debris
        boolean open = keepsOpen(c, out);
        v.liquid = !sea && (jet > 0 || open);
        v.pours = jet > 0 || out.lavaKgPerS > 0 && (open || c.system.erupting && c.system.freeSurface);
        // a fountain's pond drains back into its vent once the fountain stops (Swanson et al. 1979)
        if (!sea && jet > 0) v.drains = true;
        int surfaceTop = v.topY;
        double soak = 0, tuff = 0;
        if (sea) {
            double floorTop = world.surfaceY(c.ventX, c.ventZ);
            surfaceTop = (int) Math.round((floorTop == floorTop ? floorTop : v.topY) + water);
            double silica = v.magma != null ? v.magma.silicaWt() : Double.NaN;
            double magmaC = (out.exitTemperatureK > 0 ? out.exitTemperatureK : v.magma != null ? v.magma.temperatureK() : 1400) - 273.15;
            double clots = jet + burst, fountain = out.submarineFountainSolidsKgPerS();
            v.sea[SEA_CLOTS].add(clots * dtS, c.radiusM, magmaC, 0, silica);
            // the share of the fountain the water fragmented (the wet share of what left the vent for the column) is glass the
            // water shattered: hyaloclastite by LavaRheology.rock; the rest of its clasts are scoria
            double up = Math.max(0, out.columnKgPerS) + Math.max(0, out.submarineFountainKgPerS);
            double frag = up > 0 ? Math.clamp(out.wetKgPerS / up, 0, 1) : 0;
            double mixedC = out.submarineTemperatureK > 0 ? out.submarineTemperatureK - 273.15 : magmaC;
            v.sea[SEA_FOUNTAIN].add(fountain * dtS, Math.max(out.submarineRunoutM, c.radiusM), mixedC, frag, silica, Math.max(0, out.grainMedianM));
            kg[JET] = kg[BURST] = 0;
            total = fall + clots + fountain;
            // what passed the surface crossed the water rising from u to u_s, slowed by g: (u − u_s) / g (Head & Wilson 2003, eq. 19
            // on; their 2u/g is the whole fountain's). The fall's clasts cross it as the column's mixed share does, by mass (flag).
            double depthM = scale.blocksToMetres(water);
            if (out.submarineMixedKgPerS > 0 && !(out.submarineFountainKgPerS > 0) && out.columnKgPerS > 0 && out.submarineRiseM > depthM) {
                double u = Math.sqrt(2 * Magma.GRAVITY * out.submarineRiseM), us = Math.sqrt(Math.max(0, u * u - 2 * Magma.GRAVITY * depthM));
                soak = (u - us) / Magma.GRAVITY * Math.clamp(out.submarineMixedKgPerS / out.columnKgPerS, 0, 1);
            }
            // the wet slurry's fragments land as tuff, as P14 lands a steam blast's: the fall takes them in the column's share
            // (flag: the fall is the column's coarsest, and the water's fragments are taken as sized as the rest)
            tuff = out.columnKgPerS > 0 ? Math.clamp(out.wetSurfacedKgPerS / out.columnKgPerS, 0, 1) : 0;
        }
        v.metresPerBlock = scale.metresPerBlock();
        v.areaM2 = scale.columnAreaM2();
        double clast = settings.get(Settings.CLAST_DENSITY);
        v.clastDensity = clast;
        v.bulkDensity = clast * settings.get(Settings.BOMBS_PACKING);
        v.reposeTan = Math.tan(Math.toRadians(settings.get(Settings.BOMBS_REPOSE_ANGLE)));
        v.secondsPerTick = settings.get(Settings.SCALE_TIME);
        v.heatTransfer = settings.get(Settings.CLAST_HEAT_TRANSFER);
        v.heatCapacity = settings.get(Settings.CLAST_HEAT_CAPACITY);
        v.apparent = settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA);
        v.odds = playerOdds(settings);
        // a fissure's segments throw what their own slots throw (flag: one share a segment for all three launches)
        List<ConduitState.Source> sources = c.sources(v.metresPerBlock, out.slotThrownShare);
        if (sources.isEmpty()) sources = List.of(new ConduitState.Source(c.ventX, c.ventZ, 1));
        if (sources.size() != v.srcX.length) {
            v.srcX = new int[sources.size()];
            v.srcZ = new int[sources.size()];
            v.srcShare = new double[sources.size()];
        }
        for (int i = 0; i < sources.size(); i++) {
            v.srcX[i] = sources.get(i).x();
            v.srcZ[i] = sources.get(i).z();
            v.srcShare[i] = sources.get(i).share();
        }
        v.opening.clear();
        for (int l = 0; l < STEADY; l++) {
            v.lastKgPerS[l] = kg[l];
            if (!(kg[l] > 0) && v.waitingKg[l] <= 0) {
                v.waitingS[l] = 0; // the pile-up rate of the next pass counts from when this launch throws again
                continue;
            }
            v.waitingS[l] += dtS;
            if (!(kg[l] > 0)) continue;
            Key key = key(l, c.ventX, sea ? surfaceTop : c.ventY + 1, c.ventZ, c.radiusM, fissureM, c.air(), out,
                    out.column != null ? out.column.sourceRadiusM() : Double.NaN, out.column != null ? out.column.fallShare() : Double.NaN, v, settings,
                    sea, soak);
            if (key != null) v.want[l] = key;
            // the clots that pile up faster than they freeze through flow from where they land as one: they go to the lava
            // now, at the vent's columns (flag: not at the ring they land on, and not a flight later). The rest is booked by
            // the passes, by the newest pile-up table worked out. Until the launch has one the mass waits unsplit; its pass splits it.
            // Of them, the molten clots falling back into the liquid opening drain into the column (Greenland, Okamura & Stokes
            // 1988; Wilson, Parfitt & Head 1995 at Kilauea 1974 and Pu'u 'O'o): not poured, but mixed into the top of the column
            // and thrown again, a step later (Conduit). Flags: the opening is the vent's source columns; the lag of one step.
            double thrown = kg[l] * dtS, lava = 0, drained = 0;
            Pile pile = v.pile[l];
            if (pile != null && pile.pattern.key.metresPerBlock == v.metresPerBlock && v.magma != null) {
                lava = thrown * pile.share(kg[l]);
                drained = Math.min(lava, thrown * pile.openShare);
                if (lava - drained > 0 && !splash(v, pile, lava - drained, v.magma)) lava = drained = 0;
                if (drained > 0) {
                    drainedBackKg += drained;
                    for (int o = 0; o < pile.openKeys.length; o++) v.opening.addTo(pile.openKeys[o], kg[l] * pile.openShares[o]);
                }
            }
            if (lava > 0) {
                splashedKg += lava;
                v.waitingLavaKg[l] += lava;
            } else v.unsplitKg[l] += thrown;
            v.waitingKg[l] += thrown - lava;
            v.hitKg[l] += thrown;
            v.spanKg[l] += thrown;
            if (sea) {
                v.spanWetKg[l] += thrown;
                v.spanTuffKg[l] += thrown * tuff;
            }
        }
        launchedKg += total * dtS;
    }

    @Override
    public me.alex4386.typhon.core.plumbing.PlumbingWorld.StandingLava drainback(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null || !v.liquid || v.opening.isEmpty()) return null;
        Long2DoubleOpenHashMap opening = v.opening;
        return (x, z) -> opening.get(me.alex4386.typhon.core.platform.Keys.column(x, z));
    }

    /**
     * Whether a vent's effusion keeps its opening molten: it brings more heat than the opening, open to the air, loses
     * ({@link me.alex4386.typhon.core.physics.VentSurface#freezingFluxM3PerS}: the free surface that ends a waning conduit's flow).
     */
    private static boolean keepsOpen(ConduitState c, VentOutput out) {
        Magma m = c.magma();
        if (m == null || !(out.lavaKgPerS > 0)) return false;
        double area = 0;
        if (c.segments().isEmpty()) area = Math.PI * c.radiusM * c.radiusM;
        else for (me.alex4386.typhon.core.plumbing.Segment s : c.segments()) area += s.lengthM * s.widthM;
        me.alex4386.typhon.core.physics.VentEnvironment open = new me.alex4386.typhon.core.physics.VentEnvironment(0, 0,
                c.air() != null ? c.air() : Column.Air.STANDARD);
        double loss = me.alex4386.typhon.core.physics.VentSurface.lossWPerM2(m, open, c.system.config);
        double heat = me.alex4386.typhon.core.physics.VentSurface.heatAboveSolidusJPerKg(m, open);
        if (!(heat > 0)) return false;
        return out.lavaKgPerS * heat > area * loss;
    }

    /** Pours molten clots (kg) on the vent's lava field at a table's source columns, by their shares; false where it has none. */
    private boolean splash(Vent v, Pile pile, double kg, Magma magma) {
        double m3 = kg / magma.density();
        for (int i = 0; i < pile.srcX.length; i++) {
            // one vent, one field: the first answer holds for all its columns
            if (!world.splash(v.uid, v.name, pile.srcX[i], pile.srcZ[i], m3 * pile.srcShare[i], magma) && i == 0) return false;
        }
        return true;
    }

    /**
     * The bombs of an eruption that ran inside a sprint (products plan P8): {@code out}'s launches over {@code dtS}
     * land by the same patterns as a live vent's, but nothing is drawn or hit, nothing splashes into a lava field, and
     * the deposits are booked at {@code bookC} (they cooled long ago); their kind is still what their landing made them.
     */
    public void aged(long uid, String vent, int x, int topY, int z, double silicaWt, double bookC, VentOutput out, double radiusM,
                     double sourceRadiusM, double fallShare, Column.Air air, double dtS, GeoScale scale, SettingsLayer settings) {
        if (!(dtS > 0)) return;
        String id = uid + "/" + vent;
        Vent v = vents.get(id);
        if (v == null) vents.put(id, v = new Vent(uid, vent));
        v.fed = true;
        v.aged = true;
        v.bookC = bookC;
        v.silicaWt = silicaWt;
        v.magma = null;
        double burst = Math.max(0, out.burstKgPerS);
        double fall = Math.max(0, out.columnFallKgPerS);
        double jet = Math.max(0, out.fountainKgPerS);
        double[] kg = {jet, fall, burst};
        v.x = x;
        v.topY = topY;
        v.z = z;
        v.metresPerBlock = scale.metresPerBlock();
        v.areaM2 = scale.columnAreaM2();
        v.clastDensity = settings.get(Settings.CLAST_DENSITY);
        v.bulkDensity = v.clastDensity * settings.get(Settings.BOMBS_PACKING);
        v.reposeTan = Math.tan(Math.toRadians(settings.get(Settings.BOMBS_REPOSE_ANGLE)));
        v.secondsPerTick = settings.get(Settings.SCALE_TIME);
        v.heatTransfer = settings.get(Settings.CLAST_HEAT_TRANSFER);
        v.heatCapacity = settings.get(Settings.CLAST_HEAT_CAPACITY);
        v.srcX = new int[] {x};
        v.srcZ = new int[] {z};
        v.srcShare = new double[] {1};
        v.liquid = jet > 0 || out.lavaKgPerS > 0;
        Key[] keys = new Key[STEADY];
        int flying = -1;
        for (int l = 0; l < STEADY; l++) {
            v.lastKgPerS[l] = 0; // nothing is drawn
            if (!(kg[l] > 0)) continue;
            keys[l] = key(l, x, topY, z, radiusM, 0, air, out, sourceRadiusM, fallShare, v, settings);
            if (keys[l] != null && (flying < 0 || kg[l] > kg[flying])) flying = l;
        }
        double thrown = 0, dropped = 0;
        for (int l = 0; l < STEADY; l++) {
            if (!(kg[l] > 0)) continue;
            // a launch that cannot fly (no column to fall back from) goes with the launch that carries most (flag)
            int to = keys[l] != null ? l : flying;
            if (to < 0) {
                dropped += kg[l] * dtS;
                continue;
            }
            v.want[to] = keys[to];
            v.waitingS[to] = Math.max(v.waitingS[to], dtS);
            v.waitingKg[to] += kg[l] * dtS;
            v.unsplitKg[to] += kg[l] * dtS; // its pass splits it: what coalesces goes to the edifice's lava ({@link #takeCoalesced})
            thrown += kg[l] * dtS;
        }
        if (dropped > 0) {
            // nothing can fly: the clasts fall back into the vent and pile there (flag); booked in the bombs phase, within its budget
            v.rolls.addLast(new Roll(x, z, dropped, dropped / (v.bulkDensity * v.areaM2), bookC, silicaWt, world.clockS(), true));
            thrown += dropped;
        }
        launchedKg += thrown;
        agedKg += thrown;
    }

    /** Bombs of sprints handed over (kg). */
    public double agedKg;

    /** Takes the clots of a vent of sprints that coalesced into lava since last asked (kg): the edifice lays them as lava. */
    public double takeCoalesced(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null) return 0;
        double kg = v.coalescedKg;
        v.coalescedKg = 0;
        return kg;
    }

    /** Whether a vent has nothing waiting, in flight or being worked out: the next eruption of a sprint may go. */
    public boolean idle(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        return v == null || v.idle() && v.coalescedKg == 0;
    }

    /** The quantised launch of one kind out of a vent's output; null where it cannot fly. */
    private static Key key(int launch, int ventX, int topY, int ventZ, double radiusM, double fissureM, Column.Air ventAir, VentOutput out,
                           double sourceRadiusM, double fallShare, Vent v, SettingsLayer settings) {
        return key(launch, ventX, topY, ventZ, radiusM, fissureM, ventAir, out, sourceRadiusM, fallShare, v, settings, false, 0);
    }

    /**
     * {@link #key} of a launch from the water's surface where {@code water}: {@code topY} is the block over the surface and
     * the clasts crossed the water for {@code soakS} first.
     */
    private static Key key(int launch, int ventX, int topY, int ventZ, double radiusM, double fissureM, Column.Air ventAir, VentOutput out,
                           double sourceRadiusM, double fallShare, Vent v, SettingsLayer settings, boolean water, double soakS) {
        Column.Air air = ventAir != null ? ventAir : Column.Air.STANDARD;
        double ventPa = air.pressurePa();
        double tempK = out.exitTemperatureK > 0 ? out.exitTemperatureK : v.magma != null ? v.magma.temperatureK() : 1400;
        double rt = Magma.WATER_GAS_CONSTANT * tempK;
        // what drags a clast up is the gas with the fine fragments it carries: a dusty gas n⁻¹ times as dense as the gas alone
        // (the pseudo-gas of Wilson 1980 and Woods 1995; flag: all fragments counted as carried); taken as the gas's R T × n
        double dusty = rt * Math.clamp(out.exitGasFraction, 1e-3, 1);
        double r = Math.max(radiusM, 0.01);
        double median, sigma, min = 0, max = Double.POSITIVE_INFINITY, length = 0, gasStart = 0, gasVent, startPa = ventPa, rd;
        double porosity = Math.clamp(out.porosity, 0, 0.99);
        double rJet = sourceRadiusM > 0 ? sourceRadiusM : r;
        switch (launch) {
            case JET, FALL -> {
                // the gas drags the clasts up from the fragmentation level; at least over the vent's own width (flag)
                length = Math.max(out.fragmentationDepthM, 2 * r);
                gasStart = out.ascentSpeedMPerS / (1 - porosity);
                startPa = ventPa + (1 - porosity) * out.magmaDensityKgPerM3 * Magma.GRAVITY * out.fragmentationDepthM;
                rd = JET_CORE * 2 * rJet;
                sigma = out.grainSigmaPhi;
                if (launch == JET) {
                    median = out.grainMedianM;
                    min = out.carriedSizeM;
                    gasVent = out.jetSpeedMPerS;
                } else {
                    if (!(fallShare == fallShare)) return null;
                    median = out.columnGrainMedianM;
                    max = out.carriedSizeM > 0 ? out.carriedSizeM : Double.POSITIVE_INFINITY;
                    min = coarsest(median, sigma, max, fallShare);
                    gasVent = out.columnSpeedMPerS;
                }
            }
            default -> {
                median = settings.get(Settings.CLAST_FLUID_MEDIAN);
                sigma = settings.get(Settings.CLAST_SIGMA_PHI);
                gasVent = out.burstSpeedMPerS;
                // the slug's gas, expanded to the air's pressure, as a hemisphere over the vent: the clots fly in it
                double slug = settings.get(Settings.CONDUIT_SLUG_LENGTH) * r;
                double slugPa = ventPa + out.magmaDensityKgPerM3 * Magma.GRAVITY * slug;
                double gasM3 = Math.PI * r * r * slug * slugPa / ventPa;
                rd = Math.cbrt(3 * gasM3 / (2 * Math.PI));
            }
        }
        if (!(median > 0) || !(sigma > 0) || !(gasVent > 0)) return null;
        double spread = Math.toRadians(settings.get(Settings.BOMBS_SPREAD_ANGLE));
        double shield = launch == JET ? shieldDepthM(out.fountainKgPerS, fissureM, q(median), Math.rint(sigma * 100) / 100, q(min), q(max),
                q(settings.get(Settings.CLAST_DENSITY)), q(gasVent)) : Double.POSITIVE_INFINITY;
        return new Key(launch, ventX, topY, ventZ, v.metresPerBlock, q(median), Math.rint(sigma * 100) / 100, q(min), q(max),
                q(settings.get(Settings.CLAST_DENSITY)), q(settings.get(Settings.CLAST_DRAG)), q(length), q(gasStart), q(gasVent), q(startPa),
                q(ventPa), q(launch == BURST ? rt : dusty), q(rd), spread, q(settings.get(Settings.CONDUIT_THERMAL_DIFFUSIVITY)), q(out.exitViscosityPaS),
                Math.rint(tempK - 273.15), q(settings.get(Settings.CLAST_HEAT_TRANSFER)), q(settings.get(Settings.CLAST_HEAT_CAPACITY)), air,
                q(shield), water, q(soakS), v.liquid);
    }

    /**
     * Obscuring depth of a fountain's cloud (m; Wilson &amp; Head 1981, {@link FountainShield}): its clots' mean size the mass
     * median of the sizes thrown (the midpoint quantile of the log-normal between {@code min} and {@code max}), its range
     * that of the jet's speed. Every depth of the cloud is shielded by its share ({@link FountainShield#exposedShare}).
     * Infinite where even the deepest point, half the range down, sees the outside within one {@link #BUCKET} (e^{−F D/2Λ}
     * rounds to 1 at the inputs' quantum): the pattern then does not move with the rate (numerical, not physics).
     */
    static double shieldDepthM(double kgPerS, double fissureM, double median, double sigma, double min, double max, double density,
                               double gasVent) {
        double fa = min > 0 ? cdf(Math.log(min / median) / Math.log(2) / sigma) : 0;
        double fb = max == Double.POSITIVE_INFINITY ? 1 : cdf(Math.log(max / median) / Math.log(2) / sigma);
        double f = 0.5 * (fa + fb);
        double d = f <= 0 || f >= 1 ? median : median * Math.pow(2, sigma * inverseCdf(f));
        double range = FountainShield.rangeM(gasVent);
        double lambda = FountainShield.obscuringDepthM(kgPerS, fissureM, d, density, range);
        return FountainShield.LAYERS * range / 2 / lambda > BUCKET ? lambda : Double.POSITIVE_INFINITY;
    }

    /** The size above which the coarsest {@code share} of a log-normal truncated at {@code max} lies. */
    static double coarsest(double median, double sigma, double max, double share) {
        double top = max == Double.POSITIVE_INFINITY ? 1 : cdf(Math.log(max / median) / Math.log(2) / sigma);
        double p = top * (1 - Math.clamp(share, 0, 1));
        if (p <= 0) return 0;
        return median * Math.pow(2, sigma * inverseCdf(p));
    }

    // ---- the products engine's bombs phase ----

    @Override
    public void step(double clockS, StepBudget budget) {
        // the event tier first, in a part of its own: planning and booking would leave it nothing under load
        long h0 = System.nanoTime();
        StepBudget part = budget.part(HIT_SHARE);
        hits(part);
        budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
        hitNanos += System.nanoTime() - h0;
        for (Iterator<Vent> it = vents.values().iterator(); it.hasNext(); ) {
            Vent v = it.next();
            drainBack(v, budget);
            reheat(v, clockS, budget);
            // the display tier first: its work is bounded by display.bombsPerTick, and booking that waits is booked next tick
            long t2 = System.nanoTime();
            show(v, budget);
            drawNanos += System.nanoTime() - t2;
            planAndBook(v, clockS, budget);
            // a sprint's clots that coalesced wait in the vent until the edifice takes them for its lava ({@link #takeCoalesced})
            if (!v.fed && v.idle() && v.coalescedKg == 0) it.remove();
            v.fed = false;
            budget.work(1);
        }
    }

    /**
     * What the other phases of the products engine left of its slice: more patterns worked out and more booked, the vents
     * in turn. The display and event tiers had their turn this tick in {@link #step}.
     */
    @Override
    public void more(double clockS, StepBudget budget) {
        for (Vent v : vents.values()) {
            if (budget.spent()) return;
            planAndBook(v, clockS, budget);
            budget.work(1);
        }
    }

    private void planAndBook(Vent v, double clockS, StepBudget budget) {
        for (int i = 0; i < v.sea.length; i++) if (!budget.spent()) bookSea(v, i, clockS, budget);
        for (int l = 0; l < LAUNCHES; l++) {
            if (budget.spent()) continue;
            // the three stages share what is left, each that has work an equal part: where a launch's inputs move faster than a
            // pattern takes, a new plan began as each ended, and its pile-up table and passes never ran. The plan goes last: its
            // least piece is a whole flight (a fissure's, about 0.3 ms), more than its part, and before the others it took theirs
            boolean books = v.pass[l] != null || v.waitingKg[l] > 0 && (l == BLAST ? v.pattern[l] != null : v.pile[l] != null);
            boolean piles = l != BLAST && (v.piling[l] != null || v.pattern[l] != null && (v.pile[l] == null || v.pile[l].pattern != v.pattern[l]));
            // whether anything flies, as the stages found it: the booking first takes what waits
            boolean flies = v.waitingKg[l] > 0 || v.pass[l] != null;
            long t0 = System.nanoTime();
            if (books) {
                StepBudget part = budget.part(1.0 / (2 + (piles ? 1 : 0)));
                book(v, l, clockS, part);
                budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
            }
            long t1 = System.nanoTime();
            bookNanos += t1 - t0;
            if (l != BLAST && !budget.spent()) {
                StepBudget part = budget.part(0.5);
                pile(v, l, flies, part);
                budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
            }
            if (!budget.spent()) {
                StepBudget part = budget.part(1);
                plan(v, l, flies, part);
                budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
            }
            planNanos += System.nanoTime() - t1;
        }
    }

    /**
     * Works on the pile-up table of a launch's pattern at the vent's sources: made again when the pattern or the sources
     * moved, and only while the launch throws. A steam blast's lithics never coalesce: it has none.
     */
    private void pile(Vent v, int l, boolean flies, StepBudget budget) {
        Pattern pt = v.pattern[l];
        if (pt == null) return;
        Pile b = v.piling[l];
        if (b == null) {
            Pile have = v.pile[l];
            double perKg = 1 / (v.bulkDensity * v.areaM2);
            boolean moved = have == null || have.pattern != pt || have.movedFrom(v.srcX, v.srcZ, v.srcShare, perKg);
            if (!moved || !flies && have != null) return;
            b = v.piling[l] = new Pile(pt, v.srcX.clone(), v.srcZ.clone(), v.srcShare.clone(), perKg, have == null ? 0 : have.columns);
        }
        if (b.build(budget)) {
            v.pile[l] = b;
            v.piling[l] = null;
            tables++;
        }
    }

    /** Works on the pattern a launch wants. A plan in flight finishes before a newer one starts, so a pattern always comes. */
    private void plan(Vent v, int l, boolean flies, StepBudget budget) {
        Plan p = v.plan[l];
        if (p == null) {
            Key want = v.want[l];
            if (want == null || (v.pattern[l] != null && v.pattern[l].key.equals(want))) return;
            if (!flies && v.pattern[l] != null) return; // nothing flies now: worked out when it does
            v.plan[l] = p = start(want, v.pattern[l] == null ? 0 : v.pattern[l].n);
        }
        if (work(p, budget) && finishSome(p, budget)) {
            v.pattern[l] = pattern(p);
            v.plan[l] = null;
            patterns++;
            largestPatternBytes = Math.max(largestPatternBytes, v.pattern[l].bytes());
            if (l == BLAST) blastReachM = Math.max(blastReachM, v.pattern[l].reachM);
        }
    }

    private static Plan start(Key k, int expectedEntries) {
        Plan p = new Plan(k, expectedEntries);
        double fa = k.min > 0 ? cdf(Math.log(k.min / k.median) / Math.log(2) / k.sigma) : 0;
        double fb = k.max == Double.POSITIVE_INFINITY ? 1 : cdf(Math.log(k.max / k.median) / Math.log(2) / k.sigma);
        for (int i = 0; i < SIZES; i++) {
            double f = fb - fa > 1e-12 ? fa + (i + 0.5) / SIZES * (fb - fa) : fa;
            double d = f <= 0 ? k.min : f >= 1 ? k.max : k.median * Math.pow(2, k.sigma * inverseCdf(f));
            if (!(d > 0) || Double.isInfinite(d)) d = k.median;
            p.sizes[i] = d;
            p.speeds[i] = k.launch == BURST || k.water ? k.gasVent
                    : k.launch == BLAST ? Launcher.gasDragLaunch(d, k.density, k.drag, k.length, k.gasStart, k.gasVent, k.startPa, k.ventPa, k.rt, 0)
                    : Launcher.gasDragLaunch(d, k.density, k.drag, k.length, k.gasStart, k.gasVent, k.startPa, k.ventPa, k.rt);
        }
        if (k.shieldM < Double.POSITIVE_INFINITY) {
            p.rangeM = FountainShield.rangeM(k.gasVent);
            p.shieldM = k.shieldM;
        }
        return p;
    }

    /** Flies the plan's trajectories, then spreads its cells; true when done. */
    private boolean work(Plan p, StepBudget budget) {
        Key k = p.key;
        double[] a = p.airAt;
        k.air.at(0, a);
        double airC = a[0] - 273.15;
        Launcher.Air air = p.air;
        if (p.groundFn == null) p.groundFn = groundOf(p);
        Launcher.Ground ground = p.groundFn;
        Launcher.Flight f = p.flight;
        int cellsTotal = SIZES * POLAR * AZIMUTHS;
        while (p.cursor < p.n + cellsTotal) {
            if (p.cursor < p.n) {
                int t = p.cursor, j = t % AZIMUTHS, i = t / AZIMUTHS % (POLAR + 1), s = t / AZIMUTHS / (POLAR + 1);
                double cos = 1 - (double) i / POLAR * (1 - Math.cos(k.spreadRad));
                double polar = Math.acos(Math.clamp(cos, -1, 1)), azimuth = 2 * Math.PI * j / AZIMUTHS;
                double d = p.sizes[s], speed = p.speeds[s];
                if (speed > 0) {
                    Launcher.fly(d, k.density, k.drag, speed, polar, azimuth, air, k.reducedDragM, ground, f);
                    budget.work(f.steps / 2); // an RK4 step, four derivatives with their air lookups, is about half a microsecond
                    if (p.awaitsGround) {
                        // the ground it crossed is being read off the world's thread: the flight is thrown away and flown
                        // again in a later step, never read on the world's thread
                        p.awaitsGround = false;
                        return false;
                    }
                    p.lx[t] = f.xM;
                    p.lz[t] = f.zM;
                    p.reach = Math.max(p.reach, Math.hypot(f.xM, f.zM));
                    // a clot deep in the fountain's cloud sees mostly hot clots: it cools only for the share of its flight it
                    // sees the outside (Wilson & Head 1981, eqs. 59-60). The outer shell cools nearly as a clot alone. Flag: the
                    // exposed share taken as time at the clot's own surface loss
                    double coolS = f.timeS * FountainShield.exposedShare(speed, Math.PI / 2 - polar, p.rangeM, p.shieldM);
                    budget.work(1);
                    landing(p, t, d, coolS, f.speedMPerS, k, airC);
                    p.speed[t] = f.speedMPerS;
                    p.sin[t] = f.speedMPerS > 0 ? Math.sqrt(Math.max(0, 1 - f.vyMPerS * f.vyMPerS / (f.speedMPerS * f.speedMPerS))) : 0;
                    p.surface[t] = surfaceC(k, coolS + k.soakS, airC);
                } else {
                    // the gas could not lift it out: it falls back into the vent. Where magma stands at the opening it falls
                    // into liquid at the magma's temperature, never having flown, and merges with it whatever the pile-up
                    // (need 0; owner decision 4 of 2026-12-19: Kilauea Iki 1959, Mauna Ulu 1969, Pu'u 'O'o, as Marsh et al.
                    // 2024 and Swanson et al. 1979 tell it). Else (a column's fall-back over a vent that only blasts, a steam
                    // blast's lithics) it stays solid fragments, piled hot and loose in the crater (flag: not re-erupted)
                    boolean merges = k.liquid && k.launch != BLAST;
                    p.lx[t] = p.lz[t] = 0;
                    p.molten[t] = merges ? 1 : 0;
                    p.need[t] = merges ? 0 : Double.POSITIVE_INFINITY;
                    p.temp[t] = k.temperatureC;
                    p.speed[t] = p.sin[t] = 0;
                    p.surface[t] = k.temperatureC;
                }
                trajectories++;
                budget.work(1);
            } else {
                // a sub-sample of a cell is a bilinear blend and a hash lookup: about a quarter of a microsecond (counted in cell)
                if (!cell(p, p.cursor - p.n, budget)) return false;
            }
            p.cursor++;
            if (budget.spent()) return p.cursor >= p.n + cellsTotal;
        }
        return true;
    }

    /**
     * What a clast is when it lands: its ductile molten share, the pile-up rate that keeps it molten, its mean temperature.
     * {@code timeS} is the time it cooled in flight: its flight, or none inside a fountain's shielded core.
     */
    private static void landing(Plan p, int t, double d, double timeS, double speed, Key k, double airC) {
        double core = coreShare(k, d, timeS);
        double deborah = k.viscosity / G_INFINITY * speed / d;
        p.molten[t] = deborah < DEBORAH ? core : 0;
        double left = freezeS(k, d) - timeS - k.soakS;
        p.need[t] = d / Math.max(left, 1e-6);
        // the crust's mean is taken halfway between the core and the air (flag: a linear profile)
        p.temp[t] = airC + (k.temperatureC - airC) * (core + (1 - core) / 2);
    }

    /**
     * The share of a clast of {@code d} (m) inside its crust after {@code timeS} of flight ({@link #crustM}). A clast that
     * crossed the water first left it with a chilled skin of 2√(κ t_w), its surface held at the water's (Head &amp; Wilson
     * 2003, section 2.5: about 3 mm in 3-10 s); the skins of the water and of the flight add as diffusion lengths (flag).
     */
    static double coreShare(Key k, double d, double timeS) {
        double crust = crustM(k, timeS);
        if (k.soakS > 0 && k.kappa > 0) crust = Math.sqrt(crust * crust + 4 * k.kappa * k.soakS);
        return d > 2 * crust ? Math.pow(1 - 2 * crust / d, 3) : 0;
    }

    /** erf(1): the share of the excess temperature left at the crust's edge, 2√(κt) deep where the surface is held at the air's. */
    private static final double CRUST_EDGE = DepositLedger.erf(1);

    /**
     * The excess temperature left (share of the start's) ξ = x / 2√(κt) under the surface of a
     * semi-infinite solid losing heat at h, β = h√(κt)/k (Carslaw &amp; Jaeger 1959, §2.7):
     * erf ξ + e^{2βξ + β²} erfc(ξ + β), written as erf ξ + e^{−ξ²} [e^{(ξ+β)²} erfc(ξ + β)] to stay finite.
     */
    static double excess(double xi, double beta) {
        return DepositLedger.erf(xi) + Math.exp(-xi * xi) * BombFlight.surface(xi + beta);
    }

    /** β = h√(κt)/k of a clast after {@code timeS}; infinite where no surface loss is set (the surface at the air's). */
    private static double beta(Key k, double timeS) {
        double conductivity = k.kappa * k.density * k.heatCapacity;
        if (!(conductivity > 0) || !(k.heatTransfer > 0)) return Double.POSITIVE_INFINITY;
        return k.heatTransfer * Math.sqrt(k.kappa * timeS) / conductivity;
    }

    /**
     * Crust of a clast after {@code timeS} of flight (m): the depth where the same surface-loss solution
     * as its glow ({@link #surfaceC}) has lost the share 1 − erf(1) of the excess. Where the surface is
     * held at the air's (h infinite) that is 2√(κt), the conduction limit; a finite h gives a thinner crust
     * while the surface is still hot, none while the surface itself has lost less.
     */
    static double crustM(Key k, double timeS) {
        if (!(timeS > 0) || !(k.kappa > 0)) return 0;
        double root = Math.sqrt(k.kappa * timeS), b = beta(k, timeS);
        if (b == Double.POSITIVE_INFINITY) return 2 * root;
        if (excess(0, b) >= CRUST_EDGE) return 0;
        double lo = 0, hi = 1; // the finite-h profile lies above erf ξ, so the edge is within ξ = 1
        for (int i = 0; i < FREEZE_BISECTIONS; i++) {
            double mid = 0.5 * (lo + hi);
            if (excess(mid, b) < CRUST_EDGE) lo = mid;
            else hi = mid;
        }
        return 2 * root * 0.5 * (lo + hi);
    }

    /** Time for the crust ({@link #crustM}) to reach a clast's middle (s): d² / 16κ where the surface is held at the air's. */
    static double freezeS(Key k, double d) {
        if (!(k.kappa > 0) || !(d > 0)) return Double.POSITIVE_INFINITY;
        double limit = d * d / (16 * k.kappa);
        if (beta(k, limit) == Double.POSITIVE_INFINITY) return limit;
        double lo = limit, hi = limit;
        // the crust is never ahead of the conduction limit: from there, out until the middle has lost its share
        for (int i = 0; i < 64 && excess(d / (4 * Math.sqrt(k.kappa * hi)), beta(k, hi)) >= CRUST_EDGE; i++) {
            lo = hi;
            hi *= 2;
        }
        for (int i = 0; i < FREEZE_BISECTIONS; i++) {
            double mid = Math.sqrt(lo * hi);
            if (excess(d / (4 * Math.sqrt(k.kappa * mid)), beta(k, mid)) >= CRUST_EDGE) lo = mid;
            else hi = mid;
        }
        return Math.sqrt(lo * hi);
    }

    /** Bisection steps of the crust's depth and freezing time: 2⁻³⁰ of the bracket (numerical). */
    static final int FREEZE_BISECTIONS = 30;

    /** Surface temperature of a clast after {@code timeS} of flight (°C): a semi-infinite solid losing heat at h (Carslaw &amp; Jaeger 1959, §2.7). */
    static double surfaceC(Key k, double timeS, double airC) {
        double conductivity = k.kappa * k.density * k.heatCapacity;
        if (!(conductivity > 0) || !(k.heatTransfer > 0) || !(timeS > 0)) return k.temperatureC;
        double beta = k.heatTransfer * Math.sqrt(k.kappa * timeS) / conductivity;
        return airC + (k.temperatureC - airC) * BombFlight.surface(beta);
    }

    /**
     * Spreads one quadrature cell's mass over the quadrilateral its four corner trajectories landed on, from the plan's next
     * sub-sample on, within the budget; true when the cell is done.
     */
    private boolean cell(Plan p, int c, StepBudget budget) {
        int j = c % AZIMUTHS, i = c / AZIMUTHS % POLAR, s = c / AZIMUTHS / POLAR;
        int j1 = (j + 1) % AZIMUTHS;
        int c00 = idx(s, i, j), c10 = idx(s, i + 1, j), c01 = idx(s, i, j1), c11 = idx(s, i + 1, j1);
        double mpb = p.key.metresPerBlock;
        double edge = Math.max(Math.max(Math.hypot(p.lx[c00] - p.lx[c10], p.lz[c00] - p.lz[c10]),
                        Math.hypot(p.lx[c01] - p.lx[c11], p.lz[c01] - p.lz[c11])),
                Math.max(Math.hypot(p.lx[c00] - p.lx[c01], p.lz[c00] - p.lz[c01]), Math.hypot(p.lx[c10] - p.lx[c11], p.lz[c10] - p.lz[c11])));
        int m = Math.clamp((int) Math.ceil(edge / mpb) + 1, 1, MAX_SUB);
        double w = 1.0 / SIZES / POLAR / AZIMUTHS / (m * m);
        for (int q = p.sub; q < m * m; ) {
            int a = q / m, b = q % m;
            double u = (a + 0.5) / m, vv = (b + 0.5) / m;
            double w00 = (1 - u) * (1 - vv), w10 = u * (1 - vv), w01 = (1 - u) * vv, w11 = u * vv;
            double x = w00 * p.lx[c00] + w10 * p.lx[c10] + w01 * p.lx[c01] + w11 * p.lx[c11];
            double z = w00 * p.lz[c00] + w10 * p.lz[c10] + w01 * p.lz[c01] + w11 * p.lz[c11];
            double molten = w00 * p.molten[c00] + w10 * p.molten[c10] + w01 * p.molten[c01] + w11 * p.molten[c11];
            double need = w00 * p.need[c00] + w10 * p.need[c10] + w01 * p.need[c01] + w11 * p.need[c11];
            double temp = w00 * p.temp[c00] + w10 * p.temp[c10] + w01 * p.temp[c01] + w11 * p.temp[c11];
            double speed = w00 * p.speed[c00] + w10 * p.speed[c10] + w01 * p.speed[c01] + w11 * p.speed[c11];
            double sin = w00 * p.sin[c00] + w10 * p.sin[c10] + w01 * p.sin[c01] + w11 * p.sin[c11];
            double surface = w00 * p.surface[c00] + w10 * p.surface[c10] + w01 * p.surface[c01] + w11 * p.surface[c11];
            int dx = (int) Math.floor(x / mpb + 0.5), dz = (int) Math.floor(z / mpb + 0.5);
            long key = pack(dx, dz);
            int e = p.index.get(key);
            if (e < 0) {
                e = p.count++;
                p.offsets.ensure(e + 1);
                p.share.ensure(e + 1);
                p.moltenW.ensure(e + 1);
                p.needW.ensure(e + 1);
                p.tempW.ensure(e + 1);
                p.hitW.ensure((e + 1) * SIZES);
                p.speedW.ensure((e + 1) * SIZES);
                p.sinW.ensure((e + 1) * SIZES);
                p.surfaceW.ensure((e + 1) * SIZES);
                p.offsets.set(e, key);
                p.index.put(key, e);
            }
            p.shareSum += w;
            p.share.add(e, w);
            p.moltenW.add(e, w * molten);
            p.needW.add(e, w * molten * need);
            p.tempW.add(e, w * temp);
            int h = e * SIZES + s;
            p.hitW.add(h, w);
            p.speedW.add(h, w * speed);
            p.sinW.add(h, w * sin);
            p.surfaceW.add(h, w * surface);
            q++;
            // four sub-samples: about a microsecond
            if ((q & 3) == 0 && q < m * m) {
                budget.work(1);
                if (budget.spent()) {
                    p.sub = q;
                    return false;
                }
            }
        }
        p.sub = 0;
        budget.work(1);
        return true;
    }

    private static int idx(int s, int i, int j) {
        return (s * (POLAR + 1) + i) * AZIMUTHS + j;
    }

    /**
     * Turns the plan's sums into the pattern's means, in place, within the budget: true when every entry is done. Its arrays
     * become the pattern's (no copy, no allocation).
     */
    private static boolean finishSome(Plan p, StepBudget budget) {
        double sum = p.shareSum;
        for (; p.finished < p.count; p.finished++) {
            if (budget.spent()) return false;
            int e = p.finished;
            double w = p.share.get(e);
            // the shares are made to sum to one exactly enough for the books: the cells' weights already do
            p.share.set(e, w / sum);
            double molten = p.moltenW.get(e);
            p.needW.set(e, molten > 0 ? p.needW.get(e) / molten : Double.POSITIVE_INFINITY);
            p.moltenW.set(e, w > 0 ? molten / w : 0);
            p.tempW.set(e, w > 0 ? p.tempW.get(e) / w : 0);
            for (int s = 0; s < SIZES; s++) {
                int h = e * SIZES + s;
                double hw = p.hitW.get(h);
                p.hitW.set(h, hw / sum);
                p.speedW.set(h, hw > 0 ? p.speedW.get(h) / hw : 0);
                p.sinW.set(h, hw > 0 ? p.sinW.get(h) / hw : 0);
                p.surfaceW.set(h, hw > 0 ? p.surfaceW.get(h) / hw : 0);
            }
            // an entry and its sizes: about a microsecond
            budget.work(1);
        }
        return true;
    }

    /** The pattern of a finished plan ({@link #finishSome}). */
    private static Pattern pattern(Plan p) {
        return new Pattern(p.key, p.count, p.offsets, p.share, p.moltenW, p.needW, p.tempW, p.index, p.hitW, p.speedW, p.sinW, p.surfaceW, p.reach,
                p.sizes, p.speeds);
    }

    /** The ground around a plan's launch, as the terrain had it when the plan first asked, in metres over the vent's top. */
    private Launcher.Ground groundOf(Plan p) {
        Key k = p.key;
        double mpb = k.metresPerBlock;
        return (xM, zM) -> {
            int x = k.x + (int) Math.floor(xM / mpb + 0.5), z = k.z + (int) Math.floor(zM / mpb + 0.5);
            long column = me.alex4386.typhon.core.platform.Keys.column(x, z);
            double y;
            if (p.ground.containsKey(column)) y = p.ground.get(column);
            else if (p.awaitsGround || world.onDisk(x, z)) {
                // not read yet: the flight ends here and is flown again (work)
                p.awaitsGround = true;
                return 0;
            } else p.ground.put(column, y = landY(k, x, z));
            return y == y ? (y - k.topY) * mpb : 0;
        };
    }

    /**
     * Where a launch's clasts stop flying over a column (blocks): the ground, or for a launch from the water's surface the
     * water standing on it. A clast sinks through water at its terminal speed, about 0.1-3 m/s (Head &amp; Wilson 2003), far
     * below its flight's: it lands under where it fell in (flag: no drift as it sinks).
     */
    private double landY(Key k, int x, int z) {
        double y = world.surfaceY(x, z);
        return k.water && y == y ? y + Math.max(0, world.waterBlocks(x, z)) : y;
    }

    // ---- the display tier ----

    /**
     * Draws a few of the bombs a vent throws (products plan P4). Each launch and size owes the display
     * its clasts as they are thrown, n = ṁ / (S m_s) a second for the S sizes of equal mass share and
     * clast mass m_s; past {@code display.bombsPerTick} all are thinned alike, so the drawn ones stay a
     * fair sample by number. A bomb is drawn where it owes one; its direction and fissure column are the
     * next point of the R3 sequence over the launch cone, as the mass tier spreads its mass.
     */
    private void show(Vent v, StepBudget budget) {
        if (display == null) return;
        long tick = display.tick();
        long elapsed = v.lastShowTick == Long.MIN_VALUE ? 1 : tick - v.lastShowTick;
        v.lastShowTick = tick;
        int cap = display.perTick();
        if (cap <= 0 || !display.wanted()) {
            for (double[] o : v.owed) Arrays.fill(o, 0);
            return;
        }
        if (elapsed > 0) {
            double total = 0;
            for (int l = 0; l < LAUNCHES; l++) {
                Pattern p = v.pattern[l];
                if (p == null || !(v.lastKgPerS[l] > 0)) continue;
                for (int s = 0; s < SIZES; s++) total += clasts(v, p, l, s);
            }
            double f = total > 0 ? Math.min(1, cap / total) : 0;
            for (int l = 0; l < LAUNCHES; l++) {
                Pattern p = v.pattern[l];
                for (int s = 0; s < SIZES; s++) {
                    double add = p == null || !(v.lastKgPerS[l] > 0) ? 0 : clasts(v, p, l, s) * f * elapsed;
                    // what the budget or a late tick left owing is not saved up past one tick's worth
                    v.owed[l][s] = Math.min(v.owed[l][s] + add, cap);
                }
            }
        }
        for (int l = 0; l < LAUNCHES; l++) {
            Pattern p = v.pattern[l];
            if (p == null) continue;
            for (int s = 0; s < SIZES; s++) {
                while (v.owed[l][s] >= 1 && !budget.spent()) {
                    v.owed[l][s] -= 1;
                    draw(v, p, s, tick, budget);
                }
            }
        }
    }

    /** Clasts of a size a launch throws per tick: its mass rate's share over the clast's mass. */
    private static double clasts(Vent v, Pattern p, int l, int s) {
        double d = p.sizes[s];
        if (!(p.speeds[s] > 0) || !(d > 0)) return 0;
        double mass = p.key.density * Math.PI / 6 * d * d * d;
        return v.lastKgPerS[l] / SIZES / mass * v.secondsPerTick;
    }

    /** Flies and hands on one drawn bomb of size {@code s}. */
    private void draw(Vent v, Pattern p, int s, long tick, StepBudget budget) {
        Key k = p.key;
        long n = v.drawn++;
        double u1 = frac(0.5 + n * R1), u2 = frac(0.5 + n * R2), u3 = frac(0.5 + n * R3);
        double cos = 1 - u1 * (1 - Math.cos(k.spreadRad));
        double polar = Math.acos(Math.clamp(cos, -1, 1)), azimuth = 2 * Math.PI * u2;
        int src = 0;
        for (double acc = 0; src < v.srcShare.length - 1; src++) {
            acc += v.srcShare[src];
            if (u3 < acc) break;
        }
        int sx = v.srcX.length > 0 ? v.srcX[src] : k.x, sz = v.srcZ.length > 0 ? v.srcZ[src] : k.z;
        double mpb = k.metresPerBlock;
        Launcher.Ground ground = (xM, zM) -> {
            double y = landY(k, sx + (int) Math.floor(xM / mpb + 0.5), sz + (int) Math.floor(zM / mpb + 0.5));
            return y == y ? (y - k.topY) * mpb : 0;
        };
        double secondsPerTick = display.secondsPerTick(v.secondsPerTick);
        Launcher.Flight f = new Launcher.Flight();
        double d = p.sizes[s];
        float[] path = BombFlight.path(d, k.density, k.drag, p.speeds[s], polar, azimuth, k.air::at, k.reducedDragM, ground, secondsPerTick, f);
        budget.work(path == null ? 1 : path.length / 3);
        if (path == null) return;
        double[] a = new double[5];
        k.air.at(0, a);
        double conductivity = k.kappa * k.density * v.heatCapacity;
        double glow = BombFlight.coolingSeconds(k.temperatureC, BombFlight.DRAPER_C, a[0] - 273.15, v.heatTransfer, conductivity, k.kappa);
        double silica = v.magma != null ? v.magma.silicaWt() : 50;
        display.launch(new BombLaunch(v.uid, v.name, sx, k.topY, sz, mpb, d, k.density, k.drag, p.speeds[s], polar, azimuth, k.reducedDragM,
                k.temperatureC, glow, f.yM, secondsPerTick, k.air, path, silica, tick));
        drawn++;
    }

    private static double frac(double x) {
        return x - Math.floor(x);
    }

    // ---- booking ----

    /** A target column's welded molten share and that times its temperature ({@link Pile#welded}), reused by the passes. */
    private final double[] welded = new double[2];

    /** Books what a launch has landed: a pass over its pattern at a time, within the budget. */
    private void book(Vent v, int l, double clockS, StepBudget budget) {
        forgetHeights();
        if (!rolls(v, budget)) return;
        Pass pass = v.pass[l];
        if (pass == null) {
            Pile pile = l == BLAST ? null : v.pile[l];
            // the pile-up table comes first ({@link #pile}); one of another scale lays nothing
            if (l != BLAST && (pile == null || pile.pattern.key.metresPerBlock != v.metresPerBlock)) return;
            // by the newest pattern that has its pile-up table: where the launch's inputs move faster than a table takes to
            // work out, the newest pattern never had one, and nothing was booked (flag: a pattern a few quanta old)
            Pattern pattern = pile != null ? pile.pattern : v.pattern[l];
            if (pattern == null || !(v.waitingKg[l] > 0)) return;
            double seconds = Math.max(v.waitingS[l], 1e-9), kg = v.waitingKg[l];
            // the launch's mean rate over the span: what was split when thrown and what waits unsplit, split now at that rate
            double rate = (kg + v.waitingLavaKg[l]) / seconds;
            double coalesce = pile != null ? pile.share(rate) : 0, keep = 1 - coalesce;
            double lump = v.unsplitKg[l] * coalesce;
            if (lump > 0) {
                if (v.aged) v.coalescedKg += lump; // the clots of an eruption of a sprint join its lava, which the edifice lays
                else if (v.magma == null || !splash(v, pile, lump, v.magma)) lump = 0;
            }
            if (lump > 0) splashedKg += lump;
            // where the field had no lava to take the unsplit clots, they weld where they land (as do all where none flows)
            boolean flows = pile != null && coalesce > 0 && keep > ROUNDING && (lump > 0 || !(v.unsplitKg[l] > 0));
            if (pile != null) pass = v.pass[l] = new Pass(pattern, kg - lump, seconds, pile.srcX, pile.srcZ, pile.srcShare, v.magma, pile,
                    flows ? pile : null, flows ? Pile.bin(rate) : 0, flows ? keep : 1);
            else pass = v.pass[l] = new Pass(pattern, kg, seconds, v.srcX.clone(), v.srcZ.clone(), v.srcShare.clone(), v.magma, null, null, 0, 1);
            if (v.spanKg[l] > 0) {
                pass.wet = Math.clamp(v.spanWetKg[l] / v.spanKg[l], 0, 1);
                pass.tuff = Math.clamp(v.spanTuffKg[l] / v.spanKg[l], 0, pass.wet);
            }
            v.spanKg[l] = v.spanWetKg[l] = v.spanTuffKg[l] = 0;
            v.waitingKg[l] = 0;
            v.waitingS[l] = 0;
            v.unsplitKg[l] = 0;
            v.waitingLavaKg[l] = 0;
        }
        Pattern pt = pass.pattern;
        int entries = pt.n, length = pass.length();
        double silica = pass.magma != null ? pass.magma.silicaWt() : v.silicaWt == v.silicaWt ? v.silicaWt : 50;
        Pile table = pass.table;
        while (pass.cursor < length) {
            int x, z;
            double cold, coldC, molten, moltenC;
            if (table != null) {
                // a target column once, with all the sources' landings there
                int c = pass.cursor;
                long key = table.key(c);
                x = me.alex4386.typhon.core.platform.Keys.columnX(key);
                z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
                // the clots that coalesced here at the pass's rate went to the lava when thrown or when the pass was made
                table.welded(c, pass.pile != null, pass.rateBin, welded);
                double scale = pass.kg / pass.keep, coldShare = table.cold.get(c);
                cold = scale * coldShare;
                coldC = coldShare > 0 ? table.coldT.get(c) / coldShare : 0;
                molten = scale * welded[0];
                moltenC = welded[0] > 0 ? welded[1] / welded[0] : 0;
            } else {
                int src = pass.cursor / entries, e = pass.cursor % entries;
                long offset = pt.offsets.get(e);
                x = pass.srcX[src] + unpackX(offset);
                z = pass.srcZ[src] + unpackZ(offset);
                double kg = pass.kg * pass.srcShare[src] * pt.share.get(e), share = pt.molten.get(e);
                molten = kg * share;
                cold = kg - molten;
                coldC = moltenC = pt.temperatureC.get(e);
            }
            pass.cursor++;
            double kg = cold + molten;
            if (kg > 0) {
                // a column of liquid: the vent's own where magma stands at its opening, or lava the vent fed standing there
                boolean liquid = table != null && (table.liquid.get(pass.cursor - 1)
                        || !v.aged && world.pondM(v.uid, v.name, x, z) > 0);
                if (liquid && molten > 0 && merge(v, x, z, molten, pass.magma)) molten = 0;
                if (liquid && cold > 0 && sink(v, pass, x, z, cold, table.coldSizeM(pass.cursor - 1), coldC, silica, clockS)) cold = 0;
                // too few piled up here to keep up with their freezing: they weld as spatter.
                if (molten > 0) weldedKg += molten;
                if (molten > 0 && cold > 0 && !v.aged && !readEveryHop && v.rolls.isEmpty() && dry(v, pass, x, z)) {
                    depositPair(v, x, z, molten, moltenC, cold, coldC, silica, clockS, budget);
                } else {
                    // spatter of a sprint's eruption stands no steeper than loose clasts: over the years a pile above its
                    // angle of repose slumps (flag: no strength of welded spatter is modelled)
                    if (molten > 0) deposit(v, pass, x, z, molten, moltenC, silica, clockS, v.aged, budget);
                    if (cold > 0) deposit(v, pass, x, z, cold, coldC, silica, clockS, true, budget);
                }
                pass.bookedKg += kg;
                columnsBooked++;
            }
            budget.work(1);
            if (budget.spent() || !v.rolls.isEmpty()) break;
        }
        if (pass.cursor >= length) {
            // what the shares' rounding left goes with the next pass: nothing is lost. A rest within rounding of the pass's mass is
            // booked with it (the deposit it would add is below a float's precision), or passes of a vanishing rest would follow forever
            double rest = pass.kg - pass.bookedKg;
            if (Math.abs(rest) <= ROUNDING * pass.kg) {
                depositedKg += rest;
                rest = 0;
            }
            v.waitingKg[l] += rest;
            v.pass[l] = null;
            passes++;
        }
    }

    /**
     * Hot molten clots landing in liquid merge with it, with no pile-up needed (owner decision 4 of 2026-12-19): poured at
     * the column; a sprint's eruption's join its lava. False where the vent has no field to take them (they weld instead).
     */
    private boolean merge(Vent v, int x, int z, double kg, Magma magma) {
        if (v.aged) {
            v.coalescedKg += kg;
            splashedKg += kg;
            return true;
        }
        if (magma == null || !world.splash(v.uid, v.name, x, z, kg / magma.density(), magma)) return false;
        splashedKg += kg;
        return true;
    }

    /**
     * Cooled clots landing in liquid (owner decision 4 of 2026-12-19): vesicular ones, lighter than the lava, float on it as
     * rafts and islands (Kilauea Iki 1959) and are laid where they fell (false; flag: they do not drift on the pond, and lie
     * where it drains away from under them). Dense ones sink and merge once heat has crossed them: the conduction time
     * d² / 4κ of their mean size, which gives Marsh et al. 2024's 0.4 min for 1 cm, 42 min for 10 cm and 69 h for 1 m at
     * κ = 1e-6 m²/s. A sprint's eruption's merge at once (long ago).
     */
    private boolean sink(Vent v, Pass pass, int x, int z, double kg, double sizeM, double tempC, double silica, double clockS) {
        // the liquid is degassed lava: the melt's density without its water (flag: no bubbles, no crystals)
        if (!(v.clastDensity >= Magma.anhydrousDensity(silica))) return false;
        Magma magma = pass.magma != null ? pass.magma : v.magma;
        if (v.aged) {
            v.coalescedKg += kg;
            splashedKg += kg;
            return true;
        }
        if (magma == null) return false;
        double kappa = pass.pattern.key.kappa;
        double dueS = clockS + (kappa > 0 && sizeM > 0 ? sizeM * sizeM / (4 * kappa) : 0);
        addSunk(v, pass.pattern.key.launch(), x, z, kg, dueS, tempC, silica, magma, SUNK_JOIN * (dueS - clockS));
        return true;
    }

    /**
     * Books clots of a launch sunk at a column, merging at {@code dueS}: joined to the latest of that launch sunk there where
     * that merges within {@code joinS} of it ({@link #SUNK_JOIN}), the two then merging at the later time, at their mean
     * temperature and silica by mass, as the newer clots' magma (flag).
     */
    private static void addSunk(Vent v, int launch, int x, int z, double kg, double dueS, double tempC, double silica, Magma magma,
                                double joinS) {
        long col = me.alex4386.typhon.core.platform.Keys.column(x, z);
        Sunk[] at = v.sunkAt.get(col);
        if (at == null) v.sunkAt.put(col, at = new Sunk[LAUNCHES]);
        Sunk last = at[launch];
        v.sunkKg += kg;
        if (last != null && Math.abs(dueS - last.dueS) <= joinS) {
            v.sunk.remove(last);
            double total = last.kg + kg;
            if (total > 0) {
                last.tempC = (last.tempC * last.kg + tempC * kg) / total;
                last.silica = (last.silica * last.kg + silica * kg) / total;
            }
            last.kg = total;
            last.dueS = Math.max(last.dueS, dueS);
            if (magma != null) last.magma = magma;
            v.sunk.add(last);
            return;
        }
        Sunk s = new Sunk(launch, x, z, kg, dueS, tempC, silica, magma, v.sunkSeq++);
        v.sunk.add(s);
        if (last == null || dueS >= last.dueS) at[launch] = s;
    }

    /** Cooled dense clots that sank into liquid at a column, merging at {@code dueS}; {@code seq} orders those due together. */
    static final class Sunk {
        static final java.util.Comparator<Sunk> ORDER = (a, b) -> a.dueS != b.dueS ? Double.compare(a.dueS, b.dueS) : Long.compare(a.seq, b.seq);
        final int launch, x, z;
        final long seq;
        double kg, dueS, tempC, silica;
        Magma magma;

        Sunk(int launch, int x, int z, double kg, double dueS, double tempC, double silica, Magma magma, long seq) {
            this.launch = launch;
            this.x = x;
            this.z = z;
            this.kg = kg;
            this.dueS = dueS;
            this.tempC = tempC;
            this.silica = silica;
            this.magma = magma;
            this.seq = seq;
        }
    }

    /** Mass of the sunk clots still being reheated (kg). */
    private static double sunkKg(Vent v) {
        return v.sunk.isEmpty() ? 0 : v.sunkKg;
    }

    /**
     * Merges the sunk clots heated through by now, the earliest first, while the budget lasts: poured at their column. Where
     * the vent's field takes none (it has none) they stay where they sank, a loose deposit. Those not yet due are not read.
     */
    private void reheat(Vent v, double clockS, StepBudget budget) {
        if (v.sunk.isEmpty() || v.sunk.first().dueS > clockS) return;
        forgetHeights();
        while (!v.sunk.isEmpty() && !budget.spent()) {
            Sunk s = v.sunk.first();
            if (s.dueS > clockS) break;
            v.sunk.pollFirst();
            long col = me.alex4386.typhon.core.platform.Keys.column(s.x, s.z);
            Sunk[] at = v.sunkAt.get(col);
            if (at != null && at[s.launch] == s) {
                at[s.launch] = null;
                boolean none = true;
                for (Sunk o : at) none &= o == null;
                if (none) v.sunkAt.remove(col);
            }
            v.sunkKg -= s.kg;
            if (s.magma != null && world.splash(v.uid, v.name, s.x, s.z, s.kg / s.magma.density(), s.magma)) splashedKg += s.kg;
            else deposit(v, s.x, s.z, s.kg, s.tempC, s.silica, s.dueS, true, budget);
            budget.work(1);
        }
        if (v.sunk.isEmpty()) v.sunkKg = 0;
    }

    /**
     * A pond drains back into its vent as the vent stops (owner decision 4 of 2026-12-19; Swanson et al. 1979: Mauna Ulu's
     * pools "drained back as the fountains stopped"; Marsh et al. 2024: Kilauea Iki's lake drained back after each episode).
     * Once the vent no longer {@link Vent#pours} (throws a fountain, keeps its opening molten, or effuses in its crusting tail,
     * which keeps its own lava), or was not stepped for two of its steps, the molten lava standing
     * on its columns runs back in, each step all of it there; the field's own flow brings the rest of the pond to it (flag:
     * the conduit takes all that reaches its opening, and the lava it takes back is not handed to the plumbing's magma).
     */
    private void drainBack(Vent v, StepBudget budget) {
        if (!v.drains || v.aged) return;
        double clockS = world.clockS();
        boolean stopped = !v.pours || !(clockS <= v.fedClockS + 2 * v.fedDtS);
        double standing = 0;
        for (int i = 0; i < v.srcX.length; i++) {
            double m = world.pondM(v.uid, v.name, v.srcX[i], v.srcZ[i]);
            if (m > 0 && stopped) drainedM3 += world.drain(v.uid, v.name, v.srcX[i], v.srcZ[i]);
            standing += m;
        }
        budget.work(1 + v.srcX.length / 8);
        // nothing stands on its columns: nothing to drain until a step finds magma at its opening again
        if (!(standing > 0)) v.drains = false;
    }

    /** Lava drained back into the vents (m³), since this was made. */
    public double drainedM3;

    /** Whether a pass's landing at a column books whole as the vent's deposits land: no rafts take it and it is dry. */
    private boolean dry(Vent v, Pass pass, int x, int z) {
        return !(pass.wet > 0) && !(rafts != null && v.kind == null && world.waterBlocks(x, z) > 0);
    }

    /**
     * A column's welded molten share and its loose cold share, booked together (owner decision 10 of 2026-12-19): the
     * molten share stays where it lands, then the cold share rolls from there, as {@link #deposit} books them one after
     * the other. The column's surface and region are read once for both. For a live eruption's dry landing with nothing
     * waiting to roll.
     */
    private void depositPair(Vent v, int x, int z, double molten, double moltenC, double cold, double coldC, double silica, double clockS,
                             StepBudget budget) {
        double y = world.surfaceY(x, z), kgPerM = v.bulkDensity * v.areaM2;
        if (!ledger.ready(x, floor(v, y), z)) {
            // its region is being read: both wait, in the order they would have been booked
            v.rolls.addLast(new Roll(x, z, molten, molten / kgPerM, moltenC, silica, clockS, false, null));
            v.rolls.addLast(new Roll(x, z, cold, cold / kgPerM, coldC, silica, clockS, true, null));
            return;
        }
        put(v, x, z, y, molten / kgPerM, moltenC, silica, clockS, molten, null);
        deposit(v, x, z, cold, coldC, silica, clockS, true, null, budget);
    }

    /**
     * Books a pass's landing at a column by its kinds: its tuff share as tuff, the rest of its wet share as scoria (wet clasts
     * do not oxidise red), the dry rest as the vent's deposits land. A dry pass books it whole, as before.
     */
    private void deposit(Vent v, Pass pass, int x, int z, double kg, double tempC, double silica, double clockS, boolean loose, StepBudget budget) {
        // clasts landing in water that float at the gas they keep at their landing temperature go to the rafts (products P15c);
        // the wet slurry's tuff does not
        if (rafts != null && v.kind == null && world.waterBlocks(x, z) > 0) {
            double tuffKg = kg * pass.tuff;
            if (raft(v, x, z, pass.pattern.key.median(), kg - tuffKg, tempC, silica, budget) > 0) {
                if (tuffKg > 0) deposit(v, x, z, tuffKg, tempC, silica, clockS, loose, BlockKind.TUFF, budget);
                return;
            }
        }
        if (!(pass.wet > 0)) {
            deposit(v, x, z, kg, tempC, silica, clockS, loose, budget);
            return;
        }
        double tuff = kg * pass.tuff, wet = kg * (pass.wet - pass.tuff), dry = kg - tuff - wet;
        if (tuff > 0) deposit(v, x, z, tuff, tempC, silica, clockS, loose, BlockKind.TUFF, budget);
        if (wet > 0) deposit(v, x, z, wet, tempC, silica, clockS, loose, BlockKind.SCORIA, budget);
        if (dry > 0) deposit(v, x, z, dry, tempC, silica, clockS, loose, budget);
    }

    /**
     * Lays what a submerged vent's bed {@code i} waited with on the floor (products P15b): a pass over its disc at a time,
     * within the budget, each column's share rolling to its rest as a loose deposit. The fountain's kind is the quenched
     * rock's ({@link me.alex4386.typhon.core.lava.LavaRheology#rock}: hyaloclastite where the water shattered most of it),
     * else scoria; the floor's clots are scoria.
     */
    private void bookSea(Vent v, int i, double clockS, StepBudget budget) {
        forgetHeights();
        if (!rolls(v, budget)) return;
        Sea s = v.sea[i];
        SeaPass pass = s.pass;
        if (pass == null) {
            if (!(s.kg > 0)) return;
            double silica = s.silicaWeightKg > 0 ? s.silicaKg / s.silicaWeightKg : v.magma != null ? v.magma.silicaWt() : 50;
            double frag = s.fragKg / s.kg;
            BlockKind kind = i == SEA_FOUNTAIN && me.alex4386.typhon.core.lava.LavaRheology.rock(silica, true, frag, 0) == BlockKind.HYALOCLASTITE
                    ? BlockKind.HYALOCLASTITE : BlockKind.SCORIA;
            pass = s.pass = new SeaPass(s.kg, s.radiusKgM / s.kg, v.metresPerBlock, s.tempKgC / s.kg, frag, silica, kind, v.srcX.clone(), v.srcZ.clone(),
                    v.srcShare.clone());
            pass.sizeM = s.sizeKgM / s.kg;
            s.clear();
        }
        long n = pass.cells();
        while (pass.summed < n) {
            pass.sum += pass.weight(pass.summed++);
            budget.work(1);
            if (budget.spent()) return;
        }
        while (pass.cursor < pass.length()) {
            int src = (int) (pass.cursor / n);
            long e = pass.cursor % n;
            double kg = pass.kg * pass.srcShare[src] * (pass.weight(e) / pass.sum);
            pass.cursor++;
            if (kg > 0) {
                int x = pass.srcX[src] + pass.dx(e), z = pass.srcZ[src] + pass.dz(e);
                // the fountain's clasts that float at the mixed jet's temperature come up as a raft (products P15c)
                double rafted = i == SEA_FOUNTAIN && pass.sizeM > 0 ? raft(v, x, z, pass.sizeM, kg, pass.tempC, pass.silica, budget) : 0;
                if (!(rafted > 0)) deposit(v, x, z, kg, pass.tempC, pass.silica, clockS, true, pass.kind, budget);
                pass.bookedKg += kg;
                columnsBooked++;
            }
            budget.work(1);
            if (budget.spent() || !v.rolls.isEmpty()) break;
        }
        if (pass.cursor >= pass.length()) {
            // the shares' rounding: a rest within it is booked with the pass, a larger one waits for the next (nothing is lost)
            double rest = pass.kg - pass.bookedKg;
            if (Math.abs(rest) <= ROUNDING * pass.kg) depositedKg += rest;
            else s.add(rest, pass.radiusM, pass.tempC, pass.frag, pass.silica, pass.sizeM);
            s.pass = null;
            passes++;
        }
    }

    /** A deposit on its way to rest: where it is, what is left of it, and how many cells it has rolled over. */
    static final class Roll {
        int x, z, hop;
        double kg, th;
        double tempC, silica, clockS;
        boolean loose;
        /** What it lands as; null: as the vent's deposits do ({@link #put}). */
        BlockKind kind;

        Roll() {}

        Roll(int x, int z, double kg, double th, double tempC, double silica, double clockS, boolean loose) {
            this(x, z, kg, th, tempC, silica, clockS, loose, null);
        }

        Roll(int x, int z, double kg, double th, double tempC, double silica, double clockS, boolean loose, BlockKind kind) {
            this.x = x;
            this.z = z;
            this.kg = kg;
            this.th = th;
            this.tempC = tempC;
            this.silica = silica;
            this.clockS = clockS;
            this.loose = loose;
            this.kind = kind;
        }

        Roll set(int x, int z, double kg, double th, double tempC, double silica, double clockS, boolean loose, BlockKind kind) {
            this.x = x;
            this.z = z;
            this.hop = 0;
            this.kg = kg;
            this.th = th;
            this.tempC = tempC;
            this.silica = silica;
            this.clockS = clockS;
            this.loose = loose;
            this.kind = kind;
            return this;
        }

        Roll copy() {
            Roll r = new Roll(x, z, kg, th, tempC, silica, clockS, loose, kind);
            r.hop = hop;
            return r;
        }
    }

    /** The deposit being rolled now, reused: one that has to wait goes into the vent's queue as a copy. */
    private final Roll rolling = new Roll();

    /** Rolls a vent's waiting deposits on within the budget; true once none is left. */
    private boolean rolls(Vent v, StepBudget budget) {
        while (!v.rolls.isEmpty()) {
            if (!roll(v, v.rolls.peekFirst(), budget)) return false;
            v.rolls.pollFirst();
        }
        return true;
    }

    /** Mass of the deposits rolling or waiting for their region (kg). */
    private double rollingKg(Vent v) {
        double kg = 0;
        for (Roll r : v.rolls) kg += r.kg;
        return kg;
    }

    /**
     * Books a deposit of {@code kg} at a column; a loose one rolls down where it would stand steeper than its angle of repose.
     * One that cannot finish now (its region is being read, or an eruption of a sprint's long roll runs out of budget) waits
     * with the vent and goes on from where it stopped.
     */
    private void deposit(Vent v, int x, int z, double kg, double tempC, double silica, double clockS, boolean loose, StepBudget budget) {
        deposit(v, x, z, kg, tempC, silica, clockS, loose, null, budget);
    }

    /** {@link #deposit} landing as {@code kind} (null: as the vent's deposits do). */
    private void deposit(Vent v, int x, int z, double kg, double tempC, double silica, double clockS, boolean loose, BlockKind kind,
                         StepBudget budget) {
        double th = kg / (v.bulkDensity * v.areaM2);
        if (!v.rolls.isEmpty()) {
            v.rolls.addLast(new Roll(x, z, kg, th, tempC, silica, clockS, loose, kind));
            return;
        }
        Roll r = rolling.set(x, z, kg, th, tempC, silica, clockS, loose, kind);
        if (!roll(v, r, budget)) v.rolls.addLast(r.copy());
    }

    /**
     * Rolls a deposit on to its rest and books it; false while it waits (its column's deposit region is being read off the
     * thread, or, for an eruption of a sprint, the budget ran out). A neighbour whose region is not in memory is unknown
     * ground, and its read is asked for.
     */
    private boolean roll(Vent v, Roll r, StepBudget budget) {
        double mpb = v.metresPerBlock;
        int hops = v.aged ? AGED_MAX_HOPS : MAX_HOPS;
        for (; r.loose && r.hop < hops; r.hop++) {
            if (v.aged && r.hop > 0 && budget.spent()) return false;
            double y = world.surfaceY(r.x, r.z);
            if (!ledger.ready(r.x, floor(v, y), r.z)) return false;
            double here = height(r.x, r.z, y, mpb);
            if (here != here) break;
            int bx = 0, bz = 0;
            double best = 0, bestRun = 0, bestH = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    double h = height(r.x + dx, r.z + dz, Double.NaN, mpb);
                    if (h != h) continue;
                    double run = (dx != 0 && dz != 0 ? Math.sqrt(2) : 1) * mpb;
                    double slope = (here + r.th - h) / run;
                    if (slope > best) {
                        best = slope;
                        bx = dx;
                        bz = dz;
                        bestRun = run;
                        bestH = h;
                    }
                }
            }
            // one unit a hop (flag): the tick guard measured about 6 µs a hop with its booking, more than a unit; a time budget
            // reads the clock by itself, and an aged roll stops between hops when it is spent
            budget.work(1);
            if (best <= v.reposeTan) break;
            // what can stay here at the angle of repose stays; the rest rolls on
            double keep = Math.clamp(bestH + v.reposeTan * bestRun - here, 0, r.th);
            if (keep > 0) put(v, r.x, r.z, y, keep, r.tempC, r.silica, r.clockS, r.kg * keep / r.th, r.kind);
            r.kg -= r.kg * keep / r.th;
            r.th -= keep;
            r.x += bx;
            r.z += bz;
        }
        double y = world.surfaceY(r.x, r.z);
        if (!ledger.ready(r.x, floor(v, y), r.z)) return false;
        put(v, r.x, r.z, y, r.th, r.tempC, r.silica, r.clockS, r.kg, r.kind);
        return true;
    }

    /** The block a deposit books on, below a column's surface {@code y}; unknown ground is taken at the vent's level (flag). */
    private static int floor(Vent v, double y) {
        return y == y ? (int) Math.floor(y) - 1 : v.topY - 1;
    }

    /**
     * Books a deposit on a column whose surface is {@code y} (read by the caller, whose region check it went with), as
     * {@code as}, else as the vent's kind, else as scoria, red where it lies hot in air.
     */
    private void put(Vent v, int x, int z, double y, double th, double tempC, double silica, double clockS, double kg, BlockKind as) {
        if (!(th > 0)) return;
        int floor = floor(v, y);
        boolean wet = world.waterBlocks(x, z) > 0;
        // a blast's clasts that fall back into its crater are the crater's loose fill
        if (as == null && v.fillRadiusM > 0 && Math.hypot(x - v.x, z - v.z) * v.metresPerBlock < v.fillRadiusM) as = ExplosionCrater.FILL;
        BlockKind kind = as != null ? as : v.kind != null ? v.kind : !wet && tempC >= OXIDISE_C ? BlockKind.RED_SCORIA : BlockKind.SCORIA;
        ledger.book(x, z, floor, th, v.metresPerBlock, kind, DepositGround.Source.BALLISTIC, silica, v.aged ? v.bookC : tempC, clockS, wet);
        forgetHeight(x, z);
        if (v.crater != null) {
            LongArrayList held = craterHolds.get(v.crater.longValue());
            if (held != null) {
                ledger.hold(x, z, Double.POSITIVE_INFINITY);
                held.add(me.alex4386.typhon.core.platform.Keys.column(x, z));
            }
        }
        depositedKg += kg;
        if (wet) underwaterKg += kg;
    }

    // ---- heights read while booking ----

    /** Columns' heights ({@link #heightM}) by 16 × 16 tiles, each valid while its stamp is {@link #heightStamp}. */
    private static final class Heights {
        final double[] m = new double[256];
        final int[] stamp = new int[256];
    }

    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Heights> heights = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private long heightsKey = Long.MIN_VALUE;
    private Heights heightsTile;
    private int heightStamp = 1;
    /** Most tiles kept between calls (memory: about 3 kB each); past that they are dropped and made again. */
    static final int HEIGHT_TILES = 4096;
    /** For tests: read every column's height again on every hop, and book a column's shares one by one, as before the cache. */
    private boolean readEveryHop;

    /**
     * For tests: whether to read every neighbour's height again on every hop and book a column's molten and cold shares one by one
     * (the order the results must equal), instead of reading each column once per booking call.
     */
    public void readEveryHop(boolean on) {
        readEveryHop = on;
    }

    /**
     * A column's height ({@link #heightM}), read once per booking call (owner decision 10 of 2026-12-19): nothing changes a
     * column's height during one but this field's own bookings, which forget the column they book ({@link #forgetHeight}). Each
     * call that books starts afresh ({@link #forgetHeights}): between calls the world's blocks, the terrain and the deposit
     * regions read in may change.
     *
     * @param y the column's surface where the caller read it, NaN to read it here
     */
    private double height(int x, int z, double y, double mpb) {
        if (readEveryHop) return heightM(x, z, y == y ? y : world.surfaceY(x, z), mpb);
        long key = me.alex4386.typhon.core.platform.Keys.column(x >> 4, z >> 4);
        Heights t = key == heightsKey ? heightsTile : null;
        if (t == null) {
            t = heights.get(key);
            if (t == null) heights.put(key, t = new Heights());
            heightsKey = key;
            heightsTile = t;
        }
        int i = (x & 15) | (z & 15) << 4;
        if (t.stamp[i] == heightStamp) return t.m[i];
        double h = heightM(x, z, y == y ? y : world.surfaceY(x, z), mpb);
        t.m[i] = h;
        t.stamp[i] = heightStamp;
        return h;
    }

    /** A booking changed a column: its height is read again when next asked. */
    private void forgetHeight(int x, int z) {
        long key = me.alex4386.typhon.core.platform.Keys.column(x >> 4, z >> 4);
        Heights t = key == heightsKey ? heightsTile : heights.get(key);
        if (t != null) t.stamp[(x & 15) | (z & 15) << 4] = 0;
    }

    /** Every height is read again: a new call that books, or a change this field cannot place. */
    private void forgetHeights() {
        if (++heightStamp == 0 || heights.size() > HEIGHT_TILES) {
            heights.clear();
            heightsKey = Long.MIN_VALUE;
            heightsTile = null;
            heightStamp = 1;
        }
    }

    /** Height of a column's top (m): the ground, the blocks the ledger owes there and what no block shows yet. */
    private double heightM(int x, int z, double y, double mpb) {
        if (y != y) return Double.NaN;
        int floor = (int) Math.floor(y) - 1;
        if (!ledger.ready(x, floor, z)) return Double.NaN; // its region is being read: unknown ground for now
        DepositGround.Column g = ledger.stored(x, floor, z);
        double extra = g != null && g.topY == floor ? g.owed * mpb + g.residualM / g.blockM * mpb : 0;
        return y * mpb + extra;
    }

    // ---- the event tier (P5) ----

    /** Owed hits of one target: per launch and size, and the owed breaks and ignitions of a roof. */
    private static final class Owed {
        final double[] hits = new double[LAUNCHES * SIZES];
        double breaks, ignitions;
        long seen;
        /** All hits ever owed (whole or not), for tests. */
        double total;
    }

    /** One vent's mass handed to a hit pass: per launch, with the pattern it landed by and the vent's sources. */
    private record Thrown(double[] kg, Pattern[] pattern, int[] srcX, int[] srcZ, double[] srcShare, double metresPerBlock, double areaM2,
                          boolean apparent, int x, int z, double odds) {}

    /** A pass of the event tier over every target, for the mass thrown since the last one; a target at a time, within the budget. */
    private static final class HitPass {
        final List<Thrown> thrown;
        final BombTargets.View targets;
        /**
         * Per thrown vent, per launch and size: E[w] = 1 + k·P_S of the punishing layer's tilt (products P27b), or null where
         * nothing is tilted (the layer off, k = 0, or no eligible player in the open).
         */
        final double[][] mean;
        int cursor;

        HitPass(List<Thrown> thrown, BombTargets.View targets) {
            this.thrown = thrown;
            this.targets = targets;
            this.mean = new double[thrown.size()][];
        }
    }

    private BombTargets targets;
    private final BombTargets.View view = new BombTargets.View();
    private HitPass hitPass;
    public long hitPasses;
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Owed> roofOwed = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final Map<java.util.UUID, Owed> playerOwed = new java.util.HashMap<>();
    private final java.util.ArrayDeque<BombHit> fired = new java.util.ArrayDeque<>();
    /** Books of the event tier since this was made: hits owed (whole or not), hits fired, roofs broken, fires lit, player hits. */
    public double hitsOwedTotal;
    public long hitsFired, roofsBroken, firesLit, playerHits;
    /** What the punishing layer's tilt added to the hits owed (products P27b): owed minus the natural rate, every target; 0 while it is off. */
    public double hitsTiltedExtra;
    /** Wall time of the event tier (ns), for the benchmark. */
    public long hitNanos;

    /** Sets what the event tier aims at; null: nothing is hit but the ground. */
    public void targets(BombTargets targets) {
        this.targets = targets;
    }

    /**
     * The event tier (products plan P5): every target owes the clasts that land on it, λ = n·A for the
     * clasts n per m² of its column and its hit area A ({@code bombs.apparentHitArea}, D6), per launch and
     * size. A whole hit fires when owed reaches 1: no draw. A roof then owes its breaks (the fragility of
     * its cladding at the hit's energy, cushioned by the deposit on it) and its fires; a player their
     * damage and fire. Hits do not change the mass tier: what hits a roof is booked as deposit all the same.
     */
    private void hits(StepBudget budget) {
        if (hitPass == null && !startHitPass(budget)) return;
        HitPass pass = hitPass;
        BombTargets.View t = pass.targets;
        int total = t.roofs + t.players;
        // a target at least each step, so the tier moves on however tight the budget
        do {
            if (pass.cursor >= total) break;
            int i = pass.cursor++;
            int work = i < t.roofs ? roof(pass, i) : player(pass, i - t.roofs);
            budget.work(1 + work);
        } while (!budget.spent());
        if (pass.cursor >= total) hitPass = null;
    }

    /** Hits the host may apply in one tick ({@code world.blockWrites}); a pass waits while more than that are queued. */
    private int hitCap = Integer.MAX_VALUE;
    /** Roof changes the owed roofs were last pruned at. */
    private long prunedAt = -1;
    private int[] boxes = new int[16];

    /**
     * Takes the mass thrown since the last pass where its pattern is known; false if there is nothing to
     * aim. Nothing is copied unless some vent threw: then only the roofs in the chunks its patterns reach.
     */
    private boolean startHitPass(StepBudget budget) {
        if (targets == null) {
            for (Vent v : vents.values()) Arrays.fill(v.hitKg, 0);
            return false;
        }
        // the host has not taken the hits already fired: what is thrown meanwhile stays owed, nothing is lost
        if (fired.size() >= hitCap) return false;
        boolean aim = targets.any();
        List<Thrown> thrown = null;
        int nBoxes = 0;
        for (Vent v : vents.values()) {
            double[] kg = null;
            Pattern[] patterns = null;
            double reachM = 0;
            for (int l = 0; l < LAUNCHES; l++) {
                if (!(v.hitKg[l] > 0)) continue;
                if (!aim) {
                    v.hitKg[l] = 0; // nothing to hit but the ground
                    continue;
                }
                if (v.pattern[l] == null) continue; // waits for its pattern, as its mass does
                if (kg == null) {
                    kg = new double[LAUNCHES];
                    patterns = new Pattern[LAUNCHES];
                }
                kg[l] = v.hitKg[l];
                patterns[l] = v.pattern[l];
                reachM = Math.max(reachM, v.pattern[l].reachM);
                v.hitKg[l] = 0;
            }
            if (kg == null) continue;
            if (thrown == null) thrown = new ArrayList<>();
            thrown.add(new Thrown(kg, patterns, v.srcX.clone(), v.srcZ.clone(), v.srcShare.clone(), v.metresPerBlock, v.areaM2, v.apparent, v.x,
                    v.z, v.odds));
            // the chunks the patterns reach from the vent's sources
            int reach = (int) Math.ceil(reachM / v.metresPerBlock) + 2;
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int i = 0; i < v.srcX.length; i++) {
                x0 = Math.min(x0, v.srcX[i]);
                z0 = Math.min(z0, v.srcZ[i]);
                x1 = Math.max(x1, v.srcX[i]);
                z1 = Math.max(z1, v.srcZ[i]);
            }
            if (4 * nBoxes + 4 > boxes.length) boxes = Arrays.copyOf(boxes, 2 * boxes.length);
            boxes[4 * nBoxes] = (x0 - reach) >> 4;
            boxes[4 * nBoxes + 1] = (z0 - reach) >> 4;
            boxes[4 * nBoxes + 2] = (x1 + reach) >> 4;
            boxes[4 * nBoxes + 3] = (z1 + reach) >> 4;
            nBoxes++;
        }
        if (thrown == null) return false;
        // taken only between passes: no pass holds the view's arrays while they are filled again
        targets.copy(view, boxes, nBoxes);
        budget.work(view.work);
        long version = targets.version();
        if (version != prunedAt) {
            pruneRoofs(budget);
            prunedAt = version;
        }
        prunePlayers(view);
        hitPass = new HitPass(thrown, view);
        tilt(hitPass, budget);
        hitPasses++;
        return true;
    }

    /** k of the bomb tilt a vent's settings give: {@code punishing.bombs.playerOdds} where {@code punishing.enabled} is on, else 0. */
    private static double playerOdds(SettingsLayer settings) {
        if (!settings.enabled(Settings.PUNISHING_ENABLED)) return 0;
        double k = settings.get(Settings.PUNISHING_BOMBS_PLAYER_ODDS);
        return k > 0 ? k : 0;
    }

    /**
     * The punishing layer's bomb tilt (products P27b, gameplay, not physics): the exact rate form of rejection sampling with
     * w = 1 + k·T, T = 1 for a clast that lands on an eligible player in the open. Each clast is kept with probability w / (1 + k),
     * the launch repeated until one is kept: a clast lands where it would with probability p·w / E[w]. In the event tier, which owes
     * expected hits, an eligible player in the open owes λ·(1 + k) / E[w] and every other target λ / E[w], where
     * E[w] = 1 + k·P_S and P_S is the share of the pass's clasts that land on eligible players in the open (their natural λ summed
     * over the clasts thrown), per vent, launch and size. A player the pattern does not reach owes 0 at any k; the mass tier,
     * the deposits and the launches never change. Swept over the players first, once per pass.
     */
    private void tilt(HitPass pass, StepBudget budget) {
        BombTargets.View t = pass.targets;
        for (int j = 0; j < pass.thrown.size(); j++) {
            Thrown th = pass.thrown.get(j);
            if (!(th.odds() > 0)) continue;
            double[] onPlayers = null;
            for (int i = 0; i < t.players; i++) {
                if (!t.eligible[i] || t.sheltered[i]) continue;
                if (onPlayers == null) onPlayers = new double[LAUNCHES * SIZES];
                budget.work(1 + natural(th, (int) Math.floor(t.px[i]), (int) Math.floor(t.pz[i]), onPlayers));
            }
            if (onPlayers == null) continue;
            double sources = 0;
            for (double share : th.srcShare()) sources += share;
            double[] mean = new double[LAUNCHES * SIZES];
            Arrays.fill(mean, 1);
            for (int l = 0; l < LAUNCHES; l++) {
                Pattern pt = th.pattern()[l];
                if (pt == null) continue;
                double[] shares = pt.sizeShares(budget);
                for (int s = 0; s < SIZES; s++) {
                    int k = l * SIZES + s;
                    double clasts = th.kg()[l] * sources * shares[s] / BombImpact.mass(pt.sizes[s], pt.key.density);
                    double ps = clasts > 0 ? Math.min(1, onPlayers[k] / clasts) : 0;
                    mean[k] = 1 + th.odds() * ps;
                }
            }
            pass.mean[j] = mean;
        }
    }

    /** Adds the natural hits a player in the open at a column owes one vent's throw, per launch and size, to {@code into}; returns the work. */
    private static int natural(Thrown th, int x, int z, double[] into) {
        int work = 0;
        for (int l = 0; l < LAUNCHES; l++) {
            Pattern pt = th.pattern()[l];
            if (pt == null) continue;
            double reachBlocks = pt.reachM / th.metresPerBlock() + 2;
            work += th.srcX().length;
            for (int src = 0; src < th.srcX().length; src++) {
                int dx = x - th.srcX()[src], dz = z - th.srcZ()[src];
                if (Math.abs(dx) > reachBlocks || Math.abs(dz) > reachBlocks) continue;
                int e = pt.entry(dx, dz);
                if (e < 0) continue;
                work += SIZES;
                double kg = th.kg()[l] * th.srcShare()[src];
                for (int s = 0; s < SIZES; s++) {
                    int h = e * SIZES + s;
                    double share = pt.hitShare.get(h);
                    if (!(share > 0) || !(pt.speeds[s] > 0)) continue;
                    double clasts = kg * share / BombImpact.mass(pt.sizes[s], pt.key.density);
                    into[l * SIZES + s] += clasts * BombImpact.playerAreaM2(pt.hitSin.get(h), th.apparent(), th.metresPerBlock()) / th.areaM2();
                }
            }
        }
        return work;
    }

    /** Forgets what roofs that are gone owed. */
    private void pruneRoofs(StepBudget budget) {
        if (roofOwed.isEmpty()) return;
        budget.work(roofOwed.size());
        roofOwed.keySet().removeIf(k -> !targets.hasRoof(me.alex4386.typhon.core.platform.Keys.columnX(k),
                me.alex4386.typhon.core.platform.Keys.columnZ(k)));
    }

    private void prunePlayers(BombTargets.View t) {
        if (playerOwed.isEmpty()) return;
        java.util.Set<java.util.UUID> keep = new java.util.HashSet<>(Arrays.asList(t.ids).subList(0, t.players));
        playerOwed.keySet().removeIf(id -> !keep.contains(id));
    }

    /** The clasts of one pass that land on a column, owed to a target there; calls {@code fire} for each launch and size with whole hits. */
    private interface Fire {
        void fire(int whole, double diameterM, double energyJ, double surfaceC);
    }

    /**
     * Owes a target the clasts of a pass that land on its column; returns the work: sources looked at and entries found.
     *
     * @param leans an eligible player in the open: where the pass is tilted ({@link #tilt}), owed (1 + k) / E[w] of the natural rate;
     *              any other target 1 / E[w]
     */
    private int owe(HitPass pass, int x, int z, Owed owed, boolean roof, boolean leans, Fire fire) {
        int work = 0;
        for (int j = 0; j < pass.thrown.size(); j++) {
            Thrown th = pass.thrown.get(j);
            double[] mean = pass.mean[j];
            for (int l = 0; l < LAUNCHES; l++) {
                Pattern pt = th.pattern[l];
                if (pt == null) continue;
                double reachBlocks = pt.reachM / th.metresPerBlock + 2;
                work += th.srcX.length;
                for (int src = 0; src < th.srcX.length; src++) {
                    int dx = x - th.srcX[src], dz = z - th.srcZ[src];
                    if (Math.abs(dx) > reachBlocks || Math.abs(dz) > reachBlocks) continue;
                    int e = pt.entry(dx, dz);
                    if (e < 0) continue;
                    work += SIZES;
                    double kg = th.kg[l] * th.srcShare[src];
                    for (int s = 0; s < SIZES; s++) {
                        int h = e * SIZES + s;
                        double share = pt.hitShare.get(h);
                        if (!(share > 0) || !(pt.speeds[s] > 0)) continue;
                        double d = pt.sizes[s];
                        double clasts = kg * share / BombImpact.mass(d, pt.key.density);
                        double area = roof ? BombImpact.roofAreaM2(th.apparent, th.metresPerBlock)
                                : BombImpact.playerAreaM2(pt.hitSin.get(h), th.apparent, th.metresPerBlock);
                        double lambda = clasts * area / th.areaM2;
                        int k = l * SIZES + s;
                        if (mean != null) {
                            double tilted = lambda * ((leans ? 1 + th.odds : 1) / mean[k]);
                            hitsTiltedExtra += tilted - lambda;
                            lambda = tilted;
                        }
                        owed.hits[k] += lambda;
                        owed.total += lambda;
                        hitsOwedTotal += lambda;
                        if (owed.hits[k] >= 1) {
                            double whole = Math.floor(owed.hits[k]);
                            owed.hits[k] -= whole;
                            int n = (int) Math.min(Integer.MAX_VALUE, whole);
                            hitsFired += n;
                            fire.fire(n, d, BombImpact.energyJ(d, pt.key.density, pt.hitSpeed.get(h)), pt.hitSurfaceC.get(h));
                        }
                    }
                }
            }
        }
        return work;
    }

    /** Owes a roof its hits; returns the work done (pattern lookups). */
    private int roof(HitPass pass, int i) {
        BombTargets.View t = pass.targets;
        int x = t.rx[i], y = t.ry[i], z = t.rz[i];
        long key = me.alex4386.typhon.core.platform.Keys.column(x, z);
        Owed owed = roofOwed.get(key);
        boolean fresh = owed == null;
        if (fresh) owed = new Owed();
        BombImpact.Cladding cladding = BombImpact.Cladding.of(t.cladding[i]);
        boolean burns = t.burns[i];
        double[] event = new double[2]; // hits, hardest energy
        Owed o = owed;
        double cushion = cushionM(x, y, z);
        int work = owe(pass, x, z, owed, true, false, (whole, d, energy, surface) -> {
            event[0] += whole;
            event[1] = Math.max(event[1], energy);
            o.breaks += whole * BombImpact.breakShare(energy, cladding, cushion);
            if (burns && surface >= BombImpact.ignitionC(d)) o.ignitions += whole;
        });
        boolean any = false;
        for (double h : owed.hits) if (h > 0) any = true;
        if (fresh && (any || owed.breaks > 0 || owed.ignitions > 0)) roofOwed.put(key, owed);
        if (event[0] <= 0) return work;
        boolean breaks = owed.breaks >= 1, ignites = owed.ignitions >= 1;
        if (breaks) {
            owed.breaks -= 1;
            roofsBroken++;
        }
        if (ignites) {
            owed.ignitions -= Math.floor(owed.ignitions);
            firesLit++;
        }
        fired.add(new BombHit(null, x, y, z, (int) Math.min(Integer.MAX_VALUE, event[0]), event[1], breaks, ignites, 0));
        return work;
    }

    /** Deposit lying on a roof the ledger knows of (m): what no block shows yet, and blocks owed but not written. */
    private double cushionM(int x, int y, int z) {
        DepositGround.Column g = ledger.stored(x, y, z);
        if (g == null || g.topY != y || !(g.blockM > 0)) return 0;
        return g.owed * g.blockM + g.residualM;
    }

    /** Owes a player their hits; returns the work done (pattern lookups). */
    private int player(HitPass pass, int i) {
        BombTargets.View t = pass.targets;
        if (t.sheltered[i]) return 0; // the roof over them takes the hits
        java.util.UUID id = t.ids[i];
        int x = (int) Math.floor(t.px[i]), z = (int) Math.floor(t.pz[i]);
        Owed owed = playerOwed.computeIfAbsent(id, k -> new Owed());
        double[] event = new double[3]; // hits, hardest energy, damage
        boolean[] burn = {false};
        int work = owe(pass, x, z, owed, false, t.eligible[i], (whole, d, energy, surface) -> {
            event[0] += whole;
            event[1] = Math.max(event[1], energy);
            event[2] += whole * BombImpact.damageHp(energy);
            if (surface >= BombImpact.ignitionC(d)) burn[0] = true;
        });
        if (event[0] <= 0) return work;
        playerHits++;
        fired.add(new BombHit(id, x, (int) Math.floor(t.py[i]), z, (int) Math.min(Integer.MAX_VALUE, event[0]), event[1], false, burn[0], event[2]));
        return work;
    }

    /** Hands the hits fired since the last drain to the host, oldest first. Under the world lock, after the tick. */
    public void drainHits(BombHit.Sink sink) {
        drainHits(sink, Integer.MAX_VALUE);
    }

    /**
     * Hands at most {@code most} of the hits fired to the host, oldest first; the rest wait for the next
     * call, and no new pass starts while {@code most} or more wait. Nothing is dropped.
     */
    public void drainHits(BombHit.Sink sink, int most) {
        hitCap = Math.max(1, most);
        for (int n = 0; n < most; n++) {
            BombHit h = fired.poll();
            if (h == null) break;
            sink.hit(h);
        }
    }

    /** Hits waiting for the host. */
    public int hitsWaiting() {
        return fired.size();
    }

    /** Hits a roof column owes and has not fired (whole or not), summed over launches and sizes; for tests. */
    public double owedHits(int x, int z) {
        Owed o = roofOwed.get(me.alex4386.typhon.core.platform.Keys.column(x, z));
        double sum = 0;
        if (o != null) for (double h : o.hits) sum += h;
        return sum;
    }

    /** All hits a player was ever owed (whole or not; forgotten once they leave), 0 for none; for tests. */
    double playerOwedTotal(java.util.UUID id) {
        Owed o = playerOwed.get(id);
        return o == null ? 0 : o.total;
    }

    /** All hits a roof column was ever owed while it was kept (whole or not), 0 for none; for tests. */
    double roofOwedTotal(int x, int z) {
        Owed o = roofOwed.get(me.alex4386.typhon.core.platform.Keys.column(x, z));
        return o == null ? 0 : o.total;
    }

    /** All hits owed and not fired, every target; for tests. */
    public double owedHitsLeft() {
        double sum = 0;
        for (Owed o : roofOwed.values()) for (double h : o.hits) sum += h;
        for (Owed o : playerOwed.values()) for (double h : o.hits) sum += h;
        return sum;
    }

    /** Whether the event tier has a pass in work. */
    public boolean aiming() {
        return hitPass != null;
    }

    // ---- steam-blast ejecta (P5) ----

    /** Density of the rock a hydrothermal explosion digs out and of its lithic clasts (kg/m³): altered lava and breccia, an estimate (flag). */
    public static final double LITHIC_DENSITY = 2500;
    /** Steam: gas constant (J/kg/K) and heat-capacity ratio (ideal, dry; flag: a flashing two-phase mixture expands less hard). */
    public static final double STEAM_R = 461.5, STEAM_GAMMA = 1.33, AIR_R = 287.05, AIR_GAMMA = 1.4;
    /** Ejecta thrown by hydrothermal explosions since this was made (kg), and the farthest any landed (m). */
    public double blastKg, blastReachM;
    private long blasts;

    /**
     * A hydrothermal explosion throws out its cap (products plan P5; replaces the apron {@code Geothermal}
     * wrote). The crater's cone, π R² d / 3 of intact rock at {@link #LITHIC_DENSITY}, leaves as cold
     * lithic clasts with all its mass; they land loose at the bulk density of a bomb deposit, so the
     * deposit takes 1 / {@code bombs.packing} of the cap's room (the ejecta bulk up), where the launcher
     * puts them, as argillic breccia (Browne &amp; Lawless 2001), through the ledger and within the bombs'
     * budget.
     *
     * <p>Launch: the steam at the focus, at the hydrostatic pressure plus its overpressure and boiling
     * there, bursts into the air as in a shock tube ({@link Launcher#shockTubeSpeed}); the gas behind the
     * shock, at that speed over the crater's depth (flag: no profile), drags the clasts up from rest out
     * of the crater ({@link Launcher#gasDragLaunch}). Sizes: the clast
     * settings' log-normal about the bomb size (flag: no measured size distribution read). Reduced drag
     * near the vent: within the crater's radius, where the steam leaves (flag).
     *
     * @param topY the block over the ground at the focus column
     * @param hydrostaticPa the water's pressure at the focus over the air's (Pa)
     */
    public void blast(int x, int topY, int z, double focusDepthM, double craterRadiusM, double overpressurePa, double hydrostaticPa, Column.Air air,
                      GeoScale scale, SettingsLayer settings) {
        if (!(focusDepthM > 0) || !(craterRadiusM > 0)) return;
        double kg = Math.PI * craterRadiusM * craterRadiusM * focusDepthM / 3 * LITHIC_DENSITY; // the cap's mass, all of it
        double[] a = new double[5];
        air.at(0, a);
        double drivenPa = a[1] + Math.max(0, hydrostaticPa) + Math.max(0, overpressurePa);
        double steamK = me.alex4386.typhon.core.field.WaterSaturation.saturationTemperatureC(drivenPa) + 273.15;
        blast(x, topY, z, focusDepthM, craterRadiusM, kg, drivenPa, steamK, BlockKind.ARGILLIC, air, scale, settings);
    }

    /**
     * {@link #blast} with its mass and steam given: {@code kg} of the crater's rock leave as cold lithic
     * clasts, driven by steam at {@code steamPa} (absolute) and {@code steamK}, and land as {@code kind}.
     *
     * @param depthM the crater's depth at its middle (m): the gas drags the clasts up over it
     */
    public void blast(int x, int topY, int z, double depthM, double craterRadiusM, double kg, double steamPa, double steamK, BlockKind kind,
                      Column.Air air, GeoScale scale, SettingsLayer settings) {
        blast(x, topY, z, depthM, craterRadiusM, kg, steamPa, steamK, kind, 0, air, scale, settings);
    }

    /**
     * {@link #blast} whose clasts that fall back within {@code fillRadiusM} of its middle land as the crater's loose fill
     * ({@link ExplosionCrater#FILL}), the rest as {@code kind}. A phreatomagmatic explosion's (products plan P14b) is the room its
     * crater grew by, or the room it emptied under the crater's floor (products maar-fill), driven by the water's equilibrium
     * with the magma ({@code MagmaWater}): tuff on the ring, the diatreme's unconsolidated fill in the crater (Valentine et al.
     * 2017).
     */
    public void blast(int x, int topY, int z, double depthM, double craterRadiusM, double kg, double steamPa, double steamK, BlockKind kind,
                      double fillRadiusM, Column.Air air, GeoScale scale, SettingsLayer settings) {
        if (!(depthM > 0) || !(craterRadiusM > 0) || !(kg > 0)) return;
        double packing = settings.get(Settings.BOMBS_PACKING);
        double[] a = new double[5];
        air.at(0, a);
        double airPa = a[1], airK = a[0];
        double drivenPa = steamPa;
        double focusDepthM = depthM;
        double u = Launcher.shockTubeSpeed(drivenPa, STEAM_GAMMA, Math.sqrt(STEAM_GAMMA * STEAM_R * steamK), airPa, AIR_GAMMA,
                Math.sqrt(AIR_GAMMA * AIR_R * airK));
        double spread = Math.toRadians(settings.get(Settings.BOMBS_SPREAD_ANGLE));
        Key key = new Key(BLAST, x, topY, z, scale.metresPerBlock(), q(settings.get(Settings.CLAST_BOMB_SIZE)),
                Math.rint(settings.get(Settings.CLAST_SIGMA_PHI) * 100) / 100, 0, Double.POSITIVE_INFINITY, q(LITHIC_DENSITY),
                q(settings.get(Settings.CLAST_DRAG)), q(focusDepthM), q(u), q(u), q(drivenPa), q(airPa), q(STEAM_R * steamK), q(craterRadiusM), spread,
                q(settings.get(Settings.CONDUIT_THERMAL_DIFFUSIVITY)), Double.POSITIVE_INFINITY, Math.rint(steamK - 273.15),
                q(settings.get(Settings.CLAST_HEAT_TRANSFER)), q(settings.get(Settings.CLAST_HEAT_CAPACITY)), air, Double.POSITIVE_INFINITY, false, 0, false);
        Vent v = new Vent(0, "blast");
        vents.put("blast/" + blasts++, v);
        v.crater = me.alex4386.typhon.core.platform.Keys.column(x, z);
        craterHolds.computeIfAbsent(v.crater.longValue(), k -> new LongArrayList());
        v.x = x;
        v.topY = topY;
        v.z = z;
        v.metresPerBlock = scale.metresPerBlock();
        v.areaM2 = scale.columnAreaM2();
        v.clastDensity = LITHIC_DENSITY;
        v.bulkDensity = LITHIC_DENSITY * packing;
        v.reposeTan = Math.tan(Math.toRadians(settings.get(Settings.BOMBS_REPOSE_ANGLE)));
        v.secondsPerTick = settings.get(Settings.SCALE_TIME);
        v.heatTransfer = settings.get(Settings.CLAST_HEAT_TRANSFER);
        v.heatCapacity = settings.get(Settings.CLAST_HEAT_CAPACITY);
        v.apparent = settings.enabled(Settings.BOMBS_APPARENT_HIT_AREA);
        v.odds = playerOdds(settings);
        v.kind = kind;
        v.fillRadiusM = Math.max(0, fillRadiusM);
        v.srcX = new int[] {x};
        v.srcZ = new int[] {z};
        v.srcShare = new double[] {1};
        v.want[BLAST] = key;
        v.waitingKg[BLAST] = kg;
        v.waitingS[BLAST] = 1;
        v.hitKg[BLAST] = kg;
        launchedKg += kg;
        blastKg += kg;
    }

    /** The columns a steam blast booked while its crater is still being written, by the crater's focus column. */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<LongArrayList> craterHolds = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /**
     * The crater of the blast at (x, z) is written: the blocks its ejecta owe may be written now. The
     * deposit was booked when it landed; only the writes waited, so that the dig took the ground, not the
     * ejecta, for the crater's top. A block booked on ground the crater then dug moves to the new floor
     * when its write is refused ({@link DepositLedger}).
     */
    public void craterDug(int x, int z) {
        long key = me.alex4386.typhon.core.platform.Keys.column(x, z);
        LongArrayList held = craterHolds.remove(key);
        if (held != null) for (int i = 0; i < held.size(); i++) ledger.unhold(held.getLong(i));
        for (Vent v : vents.values()) if (v.crater != null && v.crater == key) v.crater = null;
    }

    // ---- saved with the world ----

    /**
     * The mass still to land, as saved in {@code world.json}: per vent that is not idle, what each launch waits with
     * (a pass under way gives back what it has not booked), its launch's key and air, the beds a submerged vent waits to
     * lay, and the deposits rolling to their rest. Patterns, pile-up tables and plans are worked out again from the keys.
     * Flagged: a pass cut by a save lands its rest by its whole pattern again, not only on the columns it had left; the
     * bombs owed to the display and the event tier are not saved (they carry no mass).
     */
    public JsonArray toJson() {
        JsonArray out = new JsonArray();
        for (Map.Entry<String, Vent> e : vents.entrySet()) {
            Vent v = e.getValue();
            if (v.idle() && v.coalescedKg == 0) continue;
            JsonObject o = new JsonObject();
            o.addProperty("id", e.getKey());
            o.addProperty("uid", Long.toHexString(v.uid)); // a random 64-bit long: a JSON number loses its low bits
            o.addProperty("name", v.name);
            o.addProperty("x", v.x);
            o.addProperty("topY", v.topY);
            o.addProperty("z", v.z);
            o.add("kind", v.kind == null ? JsonNull.INSTANCE : new JsonPrimitive(v.kind.name()));
            o.add("magma", v.magma == null ? JsonNull.INSTANCE : me.alex4386.typhon.core.plumbing.Plumbing.magma(v.magma));
            JsonArray numbers = new JsonArray();
            for (double d : new double[] {v.metresPerBlock, v.areaM2, v.bulkDensity, v.reposeTan, v.clastDensity, v.secondsPerTick, v.heatTransfer,
                    v.heatCapacity, v.bookC, v.silicaWt, v.coalescedKg, v.liquid ? 1 : 0, v.drains ? 1 : 0, v.fedClockS, v.fedDtS,
                    v.pours ? 1 : 0, v.fillRadiusM})
                numbers.add(number(d));
            o.add("numbers", numbers);
            o.addProperty("apparent", v.apparent);
            o.addProperty("aged", v.aged);
            JsonArray sources = new JsonArray();
            for (int i = 0; i < v.srcX.length; i++) {
                JsonArray src = new JsonArray();
                src.add(v.srcX[i]);
                src.add(v.srcZ[i]);
                src.add(number(v.srcShare[i]));
                sources.add(src);
            }
            o.add("sources", sources);
            List<Column.Air> airs = new ArrayList<>();
            JsonArray launches = new JsonArray();
            for (int l = 0; l < LAUNCHES; l++) {
                double waiting = v.waitingKg[l], seconds = v.waitingS[l], lava = v.waitingLavaKg[l];
                double span = v.spanKg[l], wet = v.spanWetKg[l], tuff = v.spanTuffKg[l];
                Pass pass = v.pass[l];
                if (pass != null && pass.kg > 0) {
                    // the rest of a pass waits again: its share of the pass's span and of what went to the lava with it
                    double rest = Math.max(0, pass.kg - pass.bookedKg), share = rest / pass.kg;
                    waiting += rest;
                    seconds += pass.seconds * share;
                    if (pass.pile != null && pass.keep > 0) lava += rest * (1 / pass.keep - 1);
                    span += rest;
                    wet += rest * pass.wet;
                    tuff += rest * pass.tuff;
                }
                JsonArray row = new JsonArray();
                for (double d : new double[] {waiting, seconds, v.unsplitKg[l], lava, span, wet, tuff, v.lastKgPerS[l]}) row.add(number(d));
                row.add(v.want[l] == null ? JsonNull.INSTANCE : key(v.want[l], airs));
                launches.add(row);
            }
            o.add("launches", launches);
            JsonArray air = new JsonArray();
            for (Column.Air a : airs) {
                JsonArray n = new JsonArray();
                for (double d : a.numbers()) n.add(number(d));
                air.add(n);
            }
            o.add("airs", air);
            JsonArray seas = new JsonArray();
            for (Sea sea : v.sea) {
                Sea copy = new Sea();
                copy.kg = sea.kg;
                copy.radiusKgM = sea.radiusKgM;
                copy.tempKgC = sea.tempKgC;
                copy.fragKg = sea.fragKg;
                copy.silicaKg = sea.silicaKg;
                copy.silicaWeightKg = sea.silicaWeightKg;
                copy.sizeKgM = sea.sizeKgM;
                SeaPass sp = sea.pass;
                if (sp != null) copy.add(Math.max(0, sp.kg - sp.bookedKg), sp.radiusM, sp.tempC, sp.frag, sp.silica, sp.sizeM);
                JsonArray row = new JsonArray();
                for (double d : new double[] {copy.kg, copy.radiusKgM, copy.tempKgC, copy.fragKg, copy.silicaKg, copy.silicaWeightKg, copy.sizeKgM})
                    row.add(number(d));
                seas.add(row);
            }
            o.add("seas", seas);
            JsonArray rolls = new JsonArray();
            for (Roll r : v.rolls) {
                JsonArray row = new JsonArray();
                row.add(r.x);
                row.add(r.z);
                row.add(r.hop);
                for (double d : new double[] {r.kg, r.th, r.tempC, r.silica, r.clockS}) row.add(number(d));
                row.add(r.loose);
                row.add(r.kind == null ? JsonNull.INSTANCE : new JsonPrimitive(r.kind.name()));
                rolls.add(row);
            }
            o.add("rolls", rolls);
            // the sunk clots merge as the vent's magma (flag: the one they sank into is not kept)
            JsonArray sunk = new JsonArray();
            for (Sunk k : v.sunk) {
                JsonArray row = new JsonArray();
                row.add(k.launch);
                row.add(k.x);
                row.add(k.z);
                for (double d : new double[] {k.kg, k.dueS, k.tempC, k.silica}) row.add(number(d));
                sunk.add(row);
            }
            o.add("sunk", sunk);
            out.add(o);
        }
        return out;
    }

    /**
     * Takes back what {@link #toJson} saved: the vents wait with their mass, and work their patterns out again from the
     * saved keys. What is still to land starts the books.
     */
    public void load(JsonArray array) throws IOException {
        vents.clear();
        craterHolds.clear();
        launchedKg = depositedKg = underwaterKg = splashedKg = raftedKg = drainedBackKg = 0;
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a bomb vent is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "bomb vent", "id", "uid", "name", "x", "topY", "z", "kind", "magma", "numbers", "apparent", "aged", "sources", "launches",
                    "airs", "seas", "rolls", "sunk");
            long uid;
            try {
                uid = Long.parseUnsignedLong(Json.string(o, "uid"), 16);
            } catch (NumberFormatException bad) {
                throw new IOException("a bomb vent of no volcano");
            }
            String id = Json.string(o, "id");
            Vent v = new Vent(uid, Json.string(o, "name"));
            v.x = Json.int32(o, "x");
            v.topY = Json.int32(o, "topY");
            v.z = Json.int32(o, "z");
            v.kind = o.get("kind").isJsonNull() ? null : kind(o.get("kind"));
            v.magma = o.get("magma").isJsonNull() ? null : me.alex4386.typhon.core.plumbing.Plumbing.magma(Json.object(o, "magma"));
            double[] n = numbers(Json.array(o, "numbers"), 17);
            v.metresPerBlock = n[0];
            v.areaM2 = n[1];
            v.bulkDensity = n[2];
            v.reposeTan = n[3];
            v.clastDensity = n[4];
            v.secondsPerTick = n[5];
            v.heatTransfer = n[6];
            v.heatCapacity = n[7];
            v.bookC = n[8];
            v.silicaWt = n[9];
            v.coalescedKg = n[10];
            v.liquid = n[11] != 0;
            v.drains = n[12] != 0;
            v.fedClockS = n[13];
            v.fedDtS = n[14];
            v.pours = n[15] != 0;
            v.fillRadiusM = n[16];
            if (!(v.fillRadiusM >= 0)) throw new IOException("a bomb vent's crater fill radius is out of range");
            if (!(v.metresPerBlock > 0) || !(v.areaM2 > 0) || !(v.bulkDensity > 0)) throw new IOException("a bomb vent's scale is out of range");
            v.apparent = Json.bool(o, "apparent");
            v.aged = Json.bool(o, "aged");
            JsonArray sources = Json.array(o, "sources");
            v.srcX = new int[sources.size()];
            v.srcZ = new int[sources.size()];
            v.srcShare = new double[sources.size()];
            for (int i = 0; i < sources.size(); i++) {
                if (!sources.get(i).isJsonArray() || sources.get(i).getAsJsonArray().size() != 3) throw new IOException("a bomb source is not three numbers");
                JsonArray src = sources.get(i).getAsJsonArray();
                v.srcX[i] = src.get(0).getAsInt();
                v.srcZ[i] = src.get(1).getAsInt();
                v.srcShare[i] = value(src.get(2));
            }
            List<Column.Air> airs = new ArrayList<>();
            for (JsonElement a : Json.array(o, "airs")) {
                if (!a.isJsonArray()) throw new IOException("a launch's air is not numbers");
                JsonArray arr = a.getAsJsonArray();
                double[] d = new double[arr.size()];
                for (int i = 0; i < d.length; i++) d[i] = value(arr.get(i));
                Column.Air air = Column.Air.of(d);
                if (air == null) throw new IOException("a launch's air is not a table");
                airs.add(air);
            }
            JsonArray launches = Json.array(o, "launches");
            if (launches.size() != LAUNCHES) throw new IOException("a bomb vent without its " + LAUNCHES + " launches");
            for (int l = 0; l < LAUNCHES; l++) {
                if (!launches.get(l).isJsonArray() || launches.get(l).getAsJsonArray().size() != 9) throw new IOException("a launch is not nine values");
                JsonArray row = launches.get(l).getAsJsonArray();
                double[] w = new double[8];
                for (int i = 0; i < 8; i++) w[i] = value(row.get(i));
                for (double d : w) if (!(d >= 0)) throw new IOException("a launch's mass is out of range");
                v.waitingKg[l] = w[0];
                v.waitingS[l] = w[1];
                v.unsplitKg[l] = w[2];
                v.waitingLavaKg[l] = w[3];
                v.spanKg[l] = w[4];
                v.spanWetKg[l] = w[5];
                v.spanTuffKg[l] = w[6];
                v.lastKgPerS[l] = w[7];
                v.want[l] = row.get(8).isJsonNull() ? null : key(row.get(8), airs);
            }
            JsonArray seas = Json.array(o, "seas");
            if (seas.size() != v.sea.length) throw new IOException("a bomb vent without its beds");
            for (int i = 0; i < v.sea.length; i++) {
                if (!seas.get(i).isJsonArray()) throw new IOException("a bed is not numbers");
                double[] d = numbers(seas.get(i).getAsJsonArray(), 7);
                Sea sea = v.sea[i];
                sea.kg = d[0];
                sea.radiusKgM = d[1];
                sea.tempKgC = d[2];
                sea.fragKg = d[3];
                sea.silicaKg = d[4];
                sea.silicaWeightKg = d[5];
                sea.sizeKgM = d[6];
                if (!(sea.kg >= 0)) throw new IOException("a bed's mass is out of range");
            }
            for (JsonElement r : Json.array(o, "rolls")) {
                if (!r.isJsonArray() || r.getAsJsonArray().size() != 10) throw new IOException("a rolling deposit is not ten values");
                JsonArray row = r.getAsJsonArray();
                Roll roll = new Roll(row.get(0).getAsInt(), row.get(1).getAsInt(), value(row.get(3)), value(row.get(4)), value(row.get(5)),
                        value(row.get(6)), value(row.get(7)), row.get(8).getAsBoolean(), row.get(9).isJsonNull() ? null : kind(row.get(9)));
                roll.hop = row.get(2).getAsInt();
                if (!(roll.kg >= 0)) throw new IOException("a rolling deposit's mass is out of range");
                v.rolls.addLast(roll);
            }
            for (JsonElement r : Json.array(o, "sunk")) {
                if (!r.isJsonArray() || r.getAsJsonArray().size() != 7) throw new IOException("a sunk clot is not seven values");
                JsonArray row = r.getAsJsonArray();
                int launch = row.get(0).getAsInt();
                double kg = value(row.get(3));
                if (launch < 0 || launch >= LAUNCHES) throw new IOException("a sunk clot's launch is out of range");
                if (!(kg >= 0)) throw new IOException("a sunk clot's mass is out of range");
                // saved records are kept apart, as they were
                addSunk(v, launch, row.get(1).getAsInt(), row.get(2).getAsInt(), kg, value(row.get(4)), value(row.get(5)), value(row.get(6)),
                        v.magma, -1);
            }
            vents.put(id, v);
            if (id.startsWith("blast/")) {
                try {
                    blasts = Math.max(blasts, Long.parseLong(id.substring(6)) + 1);
                } catch (NumberFormatException bad) {
                    throw new IOException("a blast of no number");
                }
            }
        }
        launchedKg = airborneKg();
    }

    /** A launch's key as values in the order of its components; its air as an index into {@code airs}. */
    private static JsonArray key(Key k, List<Column.Air> airs) {
        JsonArray out = new JsonArray();
        try {
            for (java.lang.reflect.RecordComponent c : Key.class.getRecordComponents()) {
                Object value = c.getAccessor().invoke(k);
                if (value instanceof Column.Air a) {
                    int at = airs.indexOf(a);
                    if (at < 0) {
                        at = airs.size();
                        airs.add(a);
                    }
                    out.add(at);
                } else if (value instanceof Double d) out.add(number(d));
                else if (value instanceof Integer i) out.add(i);
                else if (value instanceof Boolean b) out.add(b);
                else throw new IllegalStateException("a key component of no saved kind: " + c.getName());
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static Key key(JsonElement e, List<Column.Air> airs) throws IOException {
        java.lang.reflect.RecordComponent[] cs = Key.class.getRecordComponents();
        if (!e.isJsonArray() || e.getAsJsonArray().size() != cs.length) throw new IOException("a launch's key is not " + cs.length + " values");
        JsonArray row = e.getAsJsonArray();
        Object[] args = new Object[cs.length];
        Class<?>[] types = new Class<?>[cs.length];
        try {
            for (int i = 0; i < cs.length; i++) {
                Class<?> t = cs[i].getType();
                types[i] = t;
                JsonElement v = row.get(i);
                if (t == Column.Air.class) {
                    int at = v.getAsInt();
                    if (at < 0 || at >= airs.size()) throw new IOException("a launch's key names no air");
                    args[i] = airs.get(at);
                } else if (t == double.class) args[i] = value(v);
                else if (t == int.class) args[i] = v.getAsInt();
                else if (t == boolean.class) args[i] = v.getAsBoolean();
                else throw new IOException("a key component of no saved kind");
            }
            return Key.class.getDeclaredConstructor(types).newInstance(args);
        } catch (ReflectiveOperationException | RuntimeException bad) {
            throw new IOException("a launch's key is not one: " + bad);
        }
    }

    /** A double as JSON: a number, or the name of one JSON has none for. */
    private static JsonPrimitive number(double d) {
        return Double.isFinite(d) ? new JsonPrimitive(d) : new JsonPrimitive(Double.toString(d));
    }

    private static double value(JsonElement e) throws IOException {
        if (!e.isJsonPrimitive()) throw new IOException("a value that is not a number");
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isNumber()) return p.getAsDouble();
        return switch (p.getAsString()) {
            case "Infinity" -> Double.POSITIVE_INFINITY;
            case "-Infinity" -> Double.NEGATIVE_INFINITY;
            case "NaN" -> Double.NaN;
            default -> throw new IOException("a value that is not a number");
        };
    }

    private static double[] numbers(JsonArray a, int n) throws IOException {
        if (a.size() != n) throw new IOException("not " + n + " numbers");
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = value(a.get(i));
        return out;
    }

    private static BlockKind kind(JsonElement e) throws IOException {
        try {
            return BlockKind.valueOf(e.getAsString());
        } catch (RuntimeException bad) {
            throw new IOException("a deposit of no kind");
        }
    }

    // ---- readouts ----

    /** Mass launched and not booked yet (kg): waiting for a pattern or a pass, in a pass, or rolling to its rest. */
    public double airborneKg() {
        double kg = 0;
        for (Vent v : vents.values()) {
            for (int l = 0; l < LAUNCHES; l++) {
                kg += v.waitingKg[l];
                if (v.pass[l] != null) kg += v.pass[l].kg - v.pass[l].bookedKg;
            }
            for (Sea s : v.sea) {
                kg += s.kg;
                if (s.pass != null) kg += s.pass.kg - s.pass.bookedKg;
            }
            kg += rollingKg(v) + sunkKg(v);
        }
        return kg;
    }

    /** The farthest the bombs a vent throws now land (m): 0 while it throws none, or before its pattern is worked out. */
    public double reachM(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null) return 0;
        double reach = 0;
        for (int l = 0; l < LAUNCHES; l++) if (v.lastKgPerS[l] > 0 && v.pattern[l] != null) reach = Math.max(reach, v.pattern[l].reachM);
        return reach;
    }

    /**
     * How far from the vent's nearest column a launch's molten clots coalesce at the rate it throws now (m): the farthest
     * column where any of them pile up faster than they freeze through, or fall into liquid. NaN before its pile-up table is
     * worked out, 0 while it throws none. For tests and the inspect tool.
     */
    public double coalescingReachM(long uid, String vent, int launch) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null || launch < 0 || launch >= STEADY) return Double.NaN;
        Pile p = v.pile[launch];
        if (p == null || !p.ready()) return Double.NaN;
        double rate = v.lastKgPerS[launch];
        if (!(rate > 0)) return 0;
        long rateBin = Pile.bin(rate);
        double best = 0;
        for (int c = 0; c < p.columns; c++) {
            if (p.end[c] <= p.start[c] || p.bin[p.start[c]] > rateBin) continue;
            long key = p.key(c);
            int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
            double near = Double.POSITIVE_INFINITY;
            for (int i = 0; i < p.srcX.length; i++) near = Math.min(near, Math.hypot(x - p.srcX[i], z - p.srcZ[i]));
            best = Math.max(best, near);
        }
        return best * p.pattern.key.metresPerBlock;
    }

    /**
     * The block over which a vent's launch leaves now: the ground's top, or over a submerged vent the water's surface;
     * {@link Integer#MIN_VALUE} where it throws nothing. For tests and the inspect tool.
     */
    public int launchTopY(long uid, String vent, int launch) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null || !(v.lastKgPerS[launch] > 0) || v.want[launch] == null) return Integer.MIN_VALUE;
        return v.want[launch].topY;
    }

    /** Mass of a vent's cooled clots sunk into liquid and still being heated through (kg); for tests. */
    public double sunkKg(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        return v == null ? 0 : sunkKg(v);
    }

    /** How many records a vent keeps of its sunk clots, and at how many columns; for tests. */
    public int[] sunkRecords(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        return v == null ? new int[2] : new int[] {v.sunk.size(), v.sunkAt.size()};
    }

    /** Mass a submerged vent waits to lay on the floor or is laying (kg); for tests. */
    public double seaKg(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        if (v == null) return 0;
        double kg = 0;
        for (Sea s : v.sea) kg += s.kg + (s.pass != null ? s.pass.kg - s.pass.bookedKg : 0);
        return kg;
    }

    /** Vents with bombs flying, waiting or being worked out. */
    public int vents() {
        return vents.size();
    }

    /** Whether any work is left: patterns being worked out or mass not booked. */
    public boolean busy() {
        for (Vent v : vents.values()) if (!v.idle()) return true;
        return false;
    }

    // ---- helpers ----

    static long pack(int dx, int dz) {
        return (long) dx << 32 | dz & 0xffffffffL;
    }

    static int unpackX(long p) {
        return (int) (p >> 32);
    }

    static int unpackZ(long p) {
        return (int) p;
    }

    /** Standard normal CDF (Abramowitz &amp; Stegun 7.1.26 through erf). */
    static double cdf(double z) {
        return 0.5 * (1 + DepositLedger.erf(z / Math.sqrt(2)));
    }

    /** Inverse of the standard normal CDF (Acklam's rational approximation, relative error under 1.2e-9). */
    public static double inverseCdf(double p) {
        if (p <= 0) return Double.NEGATIVE_INFINITY;
        if (p >= 1) return Double.POSITIVE_INFINITY;
        double[] a = {-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02, -3.066479806614716e+01,
                2.506628277459239e+00};
        double[] b = {-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01, -1.328068155288572e+01};
        double[] c = {-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00, 4.374664141464968e+00,
                2.938163982698783e+00};
        double[] d = {7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00};
        double lo = 0.02425;
        if (p < lo) {
            double q = Math.sqrt(-2 * Math.log(p));
            return (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
        }
        if (p > 1 - lo) {
            double q = Math.sqrt(-2 * Math.log(1 - p));
            return -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
        }
        double q = p - 0.5, r = q * q;
        return (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q
                / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1);
    }

    /** All launches booked or waiting, for tests: deposited + splashed + airborne. */
    public double accountedKg() {
        return depositedKg + splashedKg + airborneKg();
    }

    /** The pattern of the first hydrothermal blast still in work that has one, or null; for tests. */
    Pattern blastPattern() {
        for (Vent v : vents.values()) if (v.pattern[BLAST] != null) return v.pattern[BLAST];
        return null;
    }

    /** The patterns of a vent's launches now, for tests and the inspect tool. */
    List<Pattern> patterns(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        List<Pattern> out = new ArrayList<>();
        if (v != null) for (Pattern p : v.pattern) if (p != null) out.add(p);
        return out;
    }
}
