package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.job.Jobs;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.TephraListener;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * Tephra fall (products plan P6): the column's ash, in release phases per vent, summed off the tick into
 * the world's {@link AshGround} raster.
 *
 * <p>Phases: each step of an erupting vent adds its ash to the vent's open phase. A phase closes when the
 * column's top moves by {@link #HEIGHT_CHANGE} from where it began, when the air over the vent changes
 * (wind, weather), or after {@link #PHASE_S} (flagged choices of the plan). A closed phase is a pure
 * snapshot ({@link Input}). Its sum ({@link #compute}) runs on a worker ({@link Solvers}): the column's
 * sizes and densities, aggregation of the ash by the plume's spare water, the fall of each class
 * from the umbrella through the air ({@link TephraFall}), integrated over the adaptive raster of the
 * domain ({@link AshRaster}). What falls past the domain ({@link #DOMAIN_M}, at most {@link #MAX_REACH_TILES}) is
 * booked as lofted. The tephra is the ash's solids ({@link VentOutput#ashSolidsKgPerS}); the fluoride the grains take
 * leaves the plume's HF ({@link #step} returns it).
 *
 * <p>Landing: each class of a phase lands at once, at the middle of its window (the phase's span shifted
 * by the class's mean fall time). Over the whole window its concentration at the ground is the deposition
 * rate over the settling speed ({@link #airborneKgPerM3}), before and after it landed. Layers land in the order of their
 * landing times. A layer lands only once no phase still open or unsummed could land before it, and sums
 * are taken up in the order the phases closed: the raster is the same whatever the workers' speed.
 *
 * <p>Backlogs are bounded by merging, never by skipping: a vent keeps at most {@link #MAX_WAITING} closed
 * phases waiting for its solver (more merge: masses summed, heights, wind and the rest mass-weighted),
 * and at most {@link #MAX_PENDING} airborne layers per vent and size class, those already due included (more
 * merge into its latest: mass summed, landing time mass-weighted). Which phases merge depends on how far the workers are behind; a
 * run whose workers keep up merges nothing and repeats bit for bit.
 *
 * <p>Books: erupted = landed + into water + lofted + airborne ({@link #eruptedKg} and the rest). Of what went into water, a class
 * that floats is handed to the {@link Rafts} ({@link #raftedKg}); the raster holds landed + into water − rafted.
 *
 * <p>Used on the world's thread only, but for {@link #compute}, which is pure.
 */
public final class Tephra implements TephraListener, ProductsEngine.Phase {
    /** What the phases read of the world. */
    public interface World {
        /** The world's clock (s). */
        double clockS();

        /** Relative humidity of the air at the ground of a column now, 0 to 1. */
        double humidity(int x, int z);

        /** Rain reaching the ground of a column now (m/s). */
        double rainMPerS(int x, int z);

        /** Whether what is known of a column's surface can be read now without waiting for the disk. */
        boolean known(int x, int z);

        /** Whether water stands on a column, as last observed. */
        boolean wet(int x, int z);

        /** Whether a block column's chunk is loaded: tiles there land first. */
        boolean loaded(int x, int z);
    }

    /** Longest a release phase lasts (s): the plan's "about 10 min of simulated time" (flagged choice). */
    public static final double PHASE_S = 600;
    /** Change of the column's top that closes a phase: the plan's 10 % (flagged choice). */
    public static final double HEIGHT_CHANGE = 0.1;
    /**
     * Half-width of the square around a vent the raster covers (m): the plan's 50 km domain (estimate). What
     * falls outside is carried away for good, as far as the world's deposits are concerned: booked as lofted.
     */
    public static final double DOMAIN_M = 50_000;
    /**
     * Most tiles the domain reaches from the vent on each side (a storage bound, flagged): the 50 km domain at the
     * default 10 m a block. Tiles are fixed in blocks, so at finer scales the domain in metres shrinks to this and
     * what falls past it is booked as lofted: a raster never holds more tiles than at the default scale.
     */
    public static final int MAX_REACH_TILES = 80;
    /**
     * Share of a puff's mass below which a tile or cell gets none of it (a storage bound, flagged): the far tails
     * make no tiles. What is left out is booked as lofted; a puff loses about e^(−r²/2σ²) past the radius where its
     * cells fall under this, a few parts in a million for the widest puffs the domain holds.
     */
    public static final double MIN_UNIT_SHARE = 1e-9;
    /** Closed phases a vent keeps waiting for its solver, and airborne layers per vent and class, before merging (storage bounds, flag). */
    public static final int MAX_WAITING = 2, MAX_PENDING = 4;
    /**
     * Soluble fluoride an ash surface holds at most (kg per m² of geometric surface): an estimate (flagged).
     * Fresh ash leaches up to about 1000–2000 mg F per kg (Hekla 1970, Óskarsson 1980, not read) on fine ash
     * of about 1 m²/g measured area, about ten times its geometric area: about 1e-6 kg/m² measured, 1e-5
     * geometric. Ash takes the plume's HF up to that (D29: magma F, gas:ash ratio, grain surface area).
     */
    public static final double FLUORIDE_KG_PER_M2 = 1e-5;
    /** Fluorine's share of HF's mass. */
    static final double F_PER_HF = 18.998 / 20.006;
    /** Coarsest cut a column without a sieve stands for (φ; about 1 km: no cut). */
    static final double NO_CUT_PHI = -20;
    /**
     * Air temperature (K) above which the plume's condensate is liquid and grows aggregates wet: −20 °C. Colder,
     * liquid water is sparse and growth is dry (Van Eaton et al. 2015, Discussion, read); ice alone holds only a
     * monolayer of ash (Van Eaton et al. 2012, Hail-1, read). A step at that isotherm (flagged).
     */
    static final double WET_GROWTH_K = 273.15 - 20;

    /** A vent's phases: its column's, or its density currents' co-PDC plumes ({@code coPdc}), which never merge with the column's. */
    record VentKey(long uid, String vent, boolean coPdc) {
        VentKey(long uid, String vent) {
            this(uid, vent, false);
        }
    }

    /**
     * What a density current's surge lofted (products plan P12c), as {@link #lofted} takes it.
     *
     * @param x,z the lofted clasts' mass-weighted centre (blocks, continuous)
     * @param startS,endS the span it lofted in (world clock, s)
     * @param massKg the clasts lofted
     * @param column the co-PDC plume solved over the footprint, or null where none could be (released at the ground)
     * @param vapourKgPerS,liquidKgPerS the magmatic vapour and liquid water the plume's source carried (for aggregation)
     * @param clastDensity the clasts' density (kg/m³)
     * @param diameterM the surge's one particle size (m)
     * @param footprintRadiusM radius of a disc of the area that lofted (m)
     * @param umbrellaShape λ of the umbrella's spreading
     * @param air the air over the vent the plume rose through
     */
    public record Lofted(double x, double z, double metresPerBlock, double startS, double endS, double massKg, Column.Result column,
                         double vapourKgPerS, double liquidKgPerS, double clastDensity, double silicaWt, double diameterM, double footprintRadiusM,
                         double umbrellaShape, Column.Air air) {}

    /** Mass-weighted values of a phase, as sums of mass × value. */
    static final int W_PHI50 = 0, W_SIGMA = 1, W_PHI_MAX = 2, W_HELD = 3, W_MELT = 4, W_POROSITY = 5, W_SILICA = 6, W_BASE = 7, W_TOP = 8,
            W_CX = 9, W_CZ = 10, W_RADIUS = 11, W_GLASS = 12, W_HAIR = 13, WEIGHTS = 14;

    /**
     * A closed phase: what its sum needs, immutable once closed.
     *
     * @param seq the order phases closed in
     * @param massKg tephra released
     * @param weighted sums of mass × value ({@code W_*})
     * @param condensateKg water the plume could not hold as vapour at its umbrella
     * @param fluorideKg fluorine the grains took from the plume's HF (it left the gas: {@link #step})
     * @param rainKg of the mass, what fell while it rained at the vent
     */
    record Input(long seq, VentKey vent, int ventX, int ventZ, double metresPerBlock, double startS, double endS, double massKg, double[] weighted,
                 double condensateKg, double fluorideKg, double rainKg, TephraFall.Air air) {
        double w(int i) {
            return massKg > 0 ? weighted[i] / massKg : 0;
        }

        /** This phase and the next of the same vent as one (the plan's merge of waiting phases). */
        Input merge(Input b) {
            double[] w = new double[WEIGHTS];
            for (int i = 0; i < WEIGHTS; i++) w[i] = weighted[i] + b.weighted[i];
            return new Input(seq, vent, ventX, ventZ, metresPerBlock, startS, b.endS, massKg + b.massKg, w, condensateKg + b.condensateKg,
                    fluorideKg + b.fluorideKg, rainKg + b.rainKg, TephraFall.Air.merge(air, massKg, b.air, b.massKg));
        }
    }

    /** A vent's phase while steps add to it. */
    static final class Open {
        final VentKey key;
        final int ventX, ventZ;
        final double metresPerBlock, startS, topRefM;
        final Column.Air columnAir;
        final TephraFall.Air air;
        double endS, massKg, condensateKg, fluorideKg, rainKg;
        final double[] weighted = new double[WEIGHTS];

        Open(VentKey key, int ventX, int ventZ, double metresPerBlock, double startS, double topRefM, Column.Air columnAir) {
            this.key = key;
            this.ventX = ventX;
            this.ventZ = ventZ;
            this.metresPerBlock = metresPerBlock;
            this.startS = startS;
            this.topRefM = topRefM;
            this.columnAir = columnAir;
            this.air = TephraFall.Air.of(columnAir, 0);
        }
    }

    /** One size class of one (or several merged) phases, airborne until it lands. */
    static final class Layer {
        final VentKey vent;
        final int cls;
        final long seq;
        final AshRaster raster;
        final double metresPerBlock;
        double massKg, landS, startS, endS, groundSpeed, silicaWt, wetShare, fluoridePerKg, volumePerKg;
        /** The clasts' glass density, the bubble-free melt's (kg/m³): their porosity is 1 − 1 / (volumePerKg × glassDensity). */
        double glassDensity;
        /** Pele's hair and tears per kg of the layer, and of it the hair (kg/kg). */
        double glassPerKg, hairPerKg;
        /** Tiles in landing order and how many have landed; while the order is being made, the tiles looked at so far. */
        long[] order;
        int next, scanned;
        long[] scanKeys;
        it.unimi.dsi.fastutil.longs.LongArrayList near, far;
        /** Rasters merged in that are still being added to this one, a tile at a time (each loses a tile as it is added). */
        final ArrayDeque<AshRaster> absorbing = new ArrayDeque<>();
        long[] absorbKeys;
        int absorbNext;

        Layer(VentKey vent, int cls, long seq, AshRaster raster, double metresPerBlock) {
            this.vent = vent;
            this.cls = cls;
            this.seq = seq;
            this.raster = raster;
            this.metresPerBlock = metresPerBlock;
        }

        /**
         * Takes {@code b} in: the rest mass-weighted and the window spanning both now; its raster is added a tile
         * at a time within the budget ({@link #absorb}), before this layer lands.
         */
        void merge(Layer b) {
            absorbing.addLast(b.raster);
            absorbing.addAll(b.absorbing);
            double m = massKg + b.massKg, fa = m > 0 ? massKg / m : 0.5, fb = 1 - fa;
            landS = fa * landS + fb * b.landS;
            startS = Math.min(startS, b.startS);
            endS = Math.max(endS, b.endS);
            groundSpeed = fa * groundSpeed + fb * b.groundSpeed;
            silicaWt = fa * silicaWt + fb * b.silicaWt;
            wetShare = fa * wetShare + fb * b.wetShare;
            fluoridePerKg = fa * fluoridePerKg + fb * b.fluoridePerKg;
            volumePerKg = fa * volumePerKg + fb * b.volumePerKg;
            glassDensity = fa * glassDensity + fb * b.glassDensity;
            glassPerKg = fa * glassPerKg + fb * b.glassPerKg;
            hairPerKg = fa * hairPerKg + fb * b.hairPerKg;
            massKg = m;
        }

        /** Adds the merged rasters within the budget; true once none is left. */
        boolean absorb(StepBudget budget) {
            while (!absorbing.isEmpty()) {
                AshRaster from = absorbing.peekFirst();
                if (absorbKeys == null) {
                    absorbKeys = from.keys();
                    absorbNext = 0;
                }
                while (absorbNext < absorbKeys.length) {
                    if (budget.spent()) return false;
                    long key = absorbKeys[absorbNext++];
                    raster.add(key, from.remove(key));
                    budget.work(4);
                }
                absorbing.pollFirst();
                absorbKeys = null;
            }
            return true;
        }

        /** Mass in the cell holding block column x, z, the rasters still being added included. */
        double cell(int x, int z) {
            double m = raster.cell(0, x, z);
            for (AshRaster a : absorbing) m += a.cell(0, x, z);
            return m;
        }
    }

    /** A phase's sum: its layers and what fell past the domain. */
    static final class Result implements ApplyQueue.Result {
        final Input input;
        final Layer[] layers;
        final double beyondKg;
        /** Of {@link #beyondKg}, the glass. */
        double beyondGlassKg;
        final boolean failed;
        /** Wall time of the sum (ns): the benchmark's; never read by the simulation. */
        long nanos;
        Tephra into;

        Result(Input input, Layer[] layers, double beyondKg, boolean failed) {
            this.input = input;
            this.layers = layers;
            this.beyondKg = beyondKg;
            this.failed = failed;
        }

        @Override
        public Object source() {
            return input.vent;
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            return new Batch(this, later);
        }

        @Override
        public boolean apply(StepBudget budget) {
            into.arrived.put(input.seq, this);
            budget.work(1);
            return true;
        }
    }

    /** Two results of a vent that waited in the apply queue together: handed over as they are. */
    record Batch(ApplyQueue.Result a, ApplyQueue.Result b) implements ApplyQueue.Result {
        @Override
        public Object source() {
            return a.source();
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            return new Batch(this, later);
        }

        @Override
        public boolean apply(StepBudget budget) {
            a.apply(budget);
            b.apply(budget);
            return true;
        }
    }

    private final AshGround ground;
    private final Solvers solvers;
    private final World world;
    private final LinkedHashMap<VentKey, Open> open = new LinkedHashMap<>();
    private final LinkedHashMap<VentKey, ArrayDeque<Input>> waiting = new LinkedHashMap<>();
    /** Closed phases not taken up yet, by seq: their start (s). */
    private final TreeMap<Long, Double> unsummed = new TreeMap<>();
    /** Sums come back, waiting their turn. */
    private final HashMap<Long, Result> arrived = new HashMap<>();
    private final PriorityQueue<Layer> pending = new PriorityQueue<>(
            Comparator.<Layer>comparingDouble(l -> l.landS).thenComparingLong(l -> l.seq).thenComparingInt(l -> l.cls));
    private Layer current;
    private long nextSeq;
    /** Layers landed whose window has not ended: still falling as far as the air near the ground is concerned ({@link #air}). */
    private final ArrayList<Layer> falling = new ArrayList<>();
    /** Layers with merged rasters still to add, in the order they merged. */
    private final java.util.LinkedHashSet<Layer> absorbing = new java.util.LinkedHashSet<>();

    /** Books since this was made (kg): erupted into phases, landed on land and into standing water, carried past the domain. */
    public double eruptedKg, landedKg, intoWaterKg, loftedKg;
    /** Of what went into water, what floated and was handed to the rafts (products P15c), and of it the glass (kg). */
    public double raftedKg, glassRaftedKg;
    /** Of the erupted, what density currents lofted as co-PDC plumes ({@link #lofted}), and how many plumes (products plan P12c). */
    public double coPdcKg;
    public long coPdcPlumes;
    /** No layer lands at or after this time: a co-PDC plume may still come from a density current not solved yet ({@link #upstream}). */
    private java.util.function.DoubleSupplier upstream = () -> Double.POSITIVE_INFINITY;
    /** In phases not summed yet, and airborne in summed layers (kg). */
    public double phaseKg, pendingKg;
    /**
     * The same books of the Pele's hair and tears in the tephra (kg): erupted, landed on land, into water, carried past the
     * domain, in phases and airborne. They are part of the books above.
     */
    public double glassEruptedKg, glassLandedKg, glassIntoWaterKg, glassLoftedKg, glassPhaseKg, glassPendingKg;
    /** Phases closed, merged while waiting, sums taken up, layers merged, sums that failed, tiles landed. */
    public long phases, phasesMerged, sums, layersMerged, failures, tilesLanded;
    /** The most closed phases waiting at once, and the most layers airborne at once. */
    public int peakWaiting, peakPending;
    /** Wall time of the sums on the workers (ns), for the benchmark; never read by the simulation. */
    public long sumNanos;

    public Tephra(AshGround ground, Solvers solvers, World world) {
        this.ground = ground;
        this.solvers = solvers;
        this.world = world;
    }

    public AshGround ground() {
        return ground;
    }

    /**
     * Sets what may still hand on a co-PDC plume: no layer lands at or after the time it gives (s), so the raster does not
     * depend on when the density currents' solvers finish ({@code Pdc#loftGate}).
     */
    public void upstream(java.util.function.DoubleSupplier gate) {
        this.upstream = gate == null ? () -> Double.POSITIVE_INFINITY : gate;
    }

    /** Tephra not on the ground yet (kg): in phases and airborne. */
    public double airborneKg() {
        return phaseKg + pendingKg;
    }

    /** Pele's hair and tears not on the ground yet (kg): in phases and airborne. */
    public double glassAirborneKg() {
        return glassPhaseKg + glassPendingKg;
    }

    /** Closed phases waiting for a solver, now. */
    public int waiting() {
        int n = 0;
        for (ArrayDeque<Input> q : waiting.values()) n += q.size();
        return n;
    }

    /** Airborne layers now. */
    public int pending() {
        return pending.size() + (current == null ? 0 : 1);
    }

    /** Layers whose ash is in the air near the ground now or later: the airborne ones and the landed ones whose window has not ended. */
    public int inAir() {
        return pending() + falling.size();
    }

    /** Whether anything is still to fall or to be summed: landed layers whose window has not ended are still in the air. */
    public boolean busy() {
        return !open.isEmpty() || !unsummed.isEmpty() || current != null || !pending.isEmpty() || !falling.isEmpty();
    }

    // ---- steps of the vents ----

    @Override
    public double step(long uid, ConduitState c, VentOutput out, double umbrellaRadiusM, double dtS, GeoScale scale, SettingsLayer settings) {
        Column.Result col = out.column;
        double ash = out.ashSolidsKgPerS();
        if (col == null || !(ash > 0) || !(dtS > 0)) return 0;
        double now = world.clockS(), mass = ash * dtS;
        VentKey key = new VentKey(uid, c.vent);
        Open o = open.get(key);
        double top = col.topM();
        if (o != null && (Math.abs(top - o.topRefM) > HEIGHT_CHANGE * o.topRefM || !col.air().equals(o.columnAir) || o.ventX != c.ventX
                || o.ventZ != c.ventZ || o.metresPerBlock != scale.metresPerBlock())) {
            close(o);
            o = null;
        }
        if (o == null) {
            o = new Open(key, c.ventX, c.ventZ, scale.metresPerBlock(), now - dtS, top, col.air());
            open.put(key, o);
        }
        o.endS = now;
        o.massKg += mass;
        eruptedKg += mass;
        phaseKg += mass;
        double[] w = new double[WEIGHTS];
        weigh(w, mass, col, out, c.magma().silicaWt(), umbrellaRadiusM, settings.get(Settings.COLUMN_UMBRELLA_SHAPE));
        for (int i = 0; i < WEIGHTS; i++) o.weighted[i] += w[i];
        glassEruptedKg += w[W_GLASS];
        glassPhaseKg += w[W_GLASS];
        // liquid water the plume cannot hold as vapour where its condensate is still liquid: aggregation's water
        double condensate = condensateKgPerS(col, out, world.humidity(c.ventX, c.ventZ)) * dtS;
        o.condensateKg += condensate;
        // the plume's HF meets this step's ash: the grains take it up to what their surfaces hold; it leaves the gas
        double fluorine = out.hfKgPerS * out.buoyantGasShare() * F_PER_HF * dtS;
        double taken = fluorideTakenKg(mass, w, condensate, fluorine);
        o.fluorideKg += taken;
        if (world.rainMPerS(c.ventX, c.ventZ) > 0) o.rainKg += mass;
        return taken / F_PER_HF;
    }

    /**
     * Fluorine (kg) a release's grains take from the plume's HF ({@code fluorineKg} of F): up to {@link #FLUORIDE_KG_PER_M2}
     * of their geometric surface, the sizes, aggregation and densities as {@link #sum} makes them.
     */
    static double fluorideTakenKg(double massKg, double[] weighted, double condensateKg, double fluorineKg) {
        if (!(massKg > 0) || !(fluorineKg > 0)) return 0;
        Classes c = classes(massKg, weighted, condensateKg);
        double area = 0;
        for (int k = 0; k < TephraFall.CLASSES; k++) area += massKg * c.share[k] * 6 * c.volumePerKg(k) / TephraFall.diameterM(k);
        return Math.min(fluorineKg, FLUORIDE_KG_PER_M2 * area);
    }

    /**
     * A release's classes: the mass share of each (the column's cut, then aggregation by the condensate), the
     * density each falls with, the liquid share of its aggregates, and the shares before aggregation ({@code sized}).
     */
    record Classes(double[] share, double[] rho, double liquid, double[] sized) {
        /** Clast volume per kg of ash (m³/kg): an aggregate's is its dry one, the water in it not being ash. */
        double volumePerKg(int k) {
            return k == TephraFall.AGGREGATES ? 1 / TephraFall.aggregateDryDensity(liquid > 0 ? liquid : TephraFall.CRITICAL_LIQUID) : 1 / rho[k];
        }
    }

    /** The classes of a release (sums of mass × value {@code weighted}). */
    static Classes classes(double massKg, double[] weighted, double condensateKg) {
        double phi50 = weighted[W_PHI50] / massKg, phiMax = weighted[W_PHI_MAX] / massKg;
        double[] share = TephraFall.sizes(Math.exp(-phi50 * Math.log(2)) * 1e-3, weighted[W_SIGMA] / massKg,
                phiMax <= NO_CUT_PHI ? Double.POSITIVE_INFINITY : Math.exp(-phiMax * Math.log(2)) * 1e-3, weighted[W_HELD] / massKg);
        double[] sized = share.clone();
        double liquid = TephraFall.aggregate(share, massKg, condensateKg);
        return new Classes(share, TephraFall.densities(weighted[W_MELT] / massKg, weighted[W_POROSITY] / massKg, liquid), liquid, sized);
    }

    /**
     * Pele's hair and tears per kg of each class of a release of {@code massKg} holding {@code glassKg} of it: the glass
     * is the fluid fines ({@link VentOutput#glassKgPerS}), so it lies in the bins whose centre is finer than
     * {@link Conduit#GLASS_MAX_M}, the same share of each by mass (the fluid and brittle fragments share one log-normal
     * in {@link Conduit}), and goes into the aggregates with the share of each bin they took. Where those bins hold less
     * than the glass (the column's and the conduit's sizes are binned apart), it is spread over every bin by mass.
     */
    static double[] glassPerKg(Classes c, double massKg, double glassKg) {
        double[] perKg = new double[TephraFall.CLASSES];
        if (!(massKg > 0) || !(glassKg > 0)) return perKg;
        double fine = 0;
        for (int b = 0; b < TephraFall.BINS; b++) if (TephraFall.diameterM(b) < Conduit.GLASS_MAX_M) fine += c.sized[b];
        double whole = Math.min(1, glassKg / massKg), inFine = fine > 0 ? glassKg / (massKg * fine) : Double.POSITIVE_INFINITY;
        double aggregated = 0;
        for (int b = 0; b < TephraFall.BINS; b++) {
            double g = inFine <= 1 ? (TephraFall.diameterM(b) < Conduit.GLASS_MAX_M ? inFine : 0) : whole;
            perKg[b] = c.share[b] > 0 ? g : 0;
            aggregated += Math.max(0, c.sized[b] - c.share[b]) * g;
        }
        double agg = c.share[TephraFall.AGGREGATES];
        perKg[TephraFall.AGGREGATES] = agg > 0 ? Math.min(1, aggregated / agg) : 0;
        return perKg;
    }

    /** Adds a column's release, weighted by {@code mass}, to the sums {@code w} ({@code W_*}); λ the umbrella's shape. */
    static void weigh(double[] w, double mass, Column.Result col, VentOutput out, double silicaWt, double umbrellaRadiusM, double umbrellaShape) {
        double top = col.topM();
        // the sizes: the conduit's log-normal cut at the jet's sieve, of which the column lifts the finest share to its umbrella
        Column.Source s = col.source();
        double held = 1 - col.collapseShare() < 1e-12 ? 0 : Math.clamp(1 - col.fallShare() / (1 - col.collapseShare()), 0, 1);
        double phi50 = s.grainMedianM() > 0 ? -Math.log(s.grainMedianM() * 1e3) / Math.log(2) : 0;
        double phiMax = s.grainMaxM() > 0 && s.grainMaxM() < Double.POSITIVE_INFINITY ? -Math.log(s.grainMaxM() * 1e3) / Math.log(2) : NO_CUT_PHI;
        w[W_PHI50] += mass * phi50;
        w[W_SIGMA] += mass * s.grainSigmaPhi();
        w[W_PHI_MAX] += mass * Math.max(NO_CUT_PHI, phiMax);
        w[W_HELD] += mass * held;
        w[W_MELT] += mass * (out.magmaDensityKgPerM3 > 0 ? out.magmaDensityKgPerM3 : s.solidDensity());
        w[W_POROSITY] += mass * Math.clamp(out.porosity, 0, 1);
        w[W_SILICA] += mass * silicaWt;
        // the Pele's hair and tears in it: a part of the ash's solids, and of that the hair
        double solids = out.ashSolidsKgPerS(), glass = solids > 0 ? Math.clamp(out.glassKgPerS / solids, 0, 1) : 0;
        w[W_GLASS] += mass * glass;
        w[W_HAIR] += mass * glass * (out.glassKgPerS > 0 ? Math.clamp(out.hairKgPerS / out.glassKgPerS, 0, 1) : 0);
        // the release: the umbrella, from its base to the column's top, centred where the bent plume reaches H_b
        boolean buoyant = col.buoyant();
        double hb = buoyant ? col.neutralM() : top;
        w[W_BASE] += mass * (buoyant ? col.umbrellaBaseM() : 0);
        w[W_TOP] += mass * top;
        double[] centre = centreline(col, hb);
        w[W_CX] += mass * centre[0];
        w[W_CZ] += mass * centre[1];
        // its width: the umbrella as far as it spreads against the wind; the plume's own radius where there is none
        double radius = buoyant ? Math.min(Math.max(umbrellaRadiusM, col.neutralRadiusM()), col.upwindReachM(umbrellaShape)) : centre[2];
        w[W_RADIUS] += mass * radius;
    }

    /**
     * An eruption's column as the phases weigh it, per kg of its ash: the {@code W_*} values, then the condensate and
     * the fluoride per kg (products plan P8: kept with the record of an eruption of a sprint, released by {@link #aged}).
     */
    @Override
    public double[] summary(int x, int z, double silicaWt, VentOutput out, double umbrellaRadiusM, SettingsLayer settings) {
        Column.Result col = out.column;
        double ash = out.ashSolidsKgPerS();
        if (col == null || !(ash > 0)) return null;
        double[] w = new double[WEIGHTS + 2];
        weigh(w, 1, col, out, silicaWt, umbrellaRadiusM, settings.get(Settings.COLUMN_UMBRELLA_SHAPE));
        w[WEIGHTS] = condensateKgPerS(col, out, world.humidity(x, z)) / ash;
        w[WEIGHTS + 1] = fluorideTakenKg(1, w, w[WEIGHTS], out.hfKgPerS * out.buoyantGasShare() * F_PER_HF / ash);
        return w;
    }

    /**
     * The ash of an eruption that ran inside a sprint (products plan P8): one closed phase of {@code massKg}, released
     * as {@code perKg} ({@link #summary}) says, over the eruption's duration up to now, through the air over the vent now.
     */
    public void aged(long uid, String vent, int x, int z, double metresPerBlock, double durationS, double massKg, double[] perKg, Column.Air air) {
        if (!(massKg > 0) || perKg == null || perKg.length != WEIGHTS + 2) return;
        VentKey key = new VentKey(uid, vent);
        Open o = open.get(key);
        if (o != null) close(o);
        double now = world.clockS();
        double[] w = new double[WEIGHTS];
        for (int i = 0; i < WEIGHTS; i++) w[i] = perKg[i] * massKg;
        double rain = world.rainMPerS(x, z) > 0 ? massKg : 0;
        Input in = new Input(nextSeq++, key, x, z, metresPerBlock, now - Math.max(durationS, 0), now, massKg, w, perKg[WEIGHTS] * massKg,
                perKg[WEIGHTS + 1] * massKg, rain, TephraFall.Air.of(air, 0));
        eruptedKg += massKg;
        phaseKg += massKg;
        glassEruptedKg += w[W_GLASS];
        glassPhaseKg += w[W_GLASS];
        waiting.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(in);
        unsummed.put(in.seq, in.startS);
        phases++;
        peakWaiting = Math.max(peakWaiting, waiting());
    }

    /**
     * A density current's lofted clasts (products plan P12c): one closed phase under the vent's co-PDC key, so the vent's
     * open phase stays open and the two never merge. Weighed as a column's release ({@link #weigh}) from its plume and a
     * made-up output of its rates: its sizes are the surge's one, its clasts' density with no pores, its water the plume's
     * own for aggregation; no glass and no fluoride (the collapse's gas stays where the density current left it). The
     * umbrella is as old as half the span. Where no plume was solved, it is released at the ground over the footprint.
     */
    public void lofted(long uid, String vent, Lofted l) {
        if (l == null || !(l.massKg() > 0)) return;
        VentKey key = new VentKey(uid, vent, true);
        double mass = l.massKg(), span = Math.max(l.endS() - l.startS(), 1e-9), mpb = l.metresPerBlock();
        int x = (int) Math.floor(l.x()), z = (int) Math.floor(l.z());
        double[] w = new double[WEIGHTS];
        Column.Result col = l.column();
        double condensate = 0;
        if (col != null) {
            VentOutput out = new VentOutput();
            out.ashKgPerS = mass / span;
            out.magmaDensityKgPerM3 = l.clastDensity();
            out.columnGasKgPerS = out.gasKgPerS = out.h2oKgPerS = Math.max(0, l.vapourKgPerS());
            out.columnWaterKgPerS = Math.max(0, l.liquidKgPerS());
            out.column = col;
            weigh(w, mass, col, out, l.silicaWt(), col.umbrellaRadiusM(span / 2, l.umbrellaShape()), l.umbrellaShape());
            condensate = condensateKgPerS(col, out, world.humidity(x, z)) * span;
        } else {
            double phi = l.diameterM() > 0 ? -Math.log(l.diameterM() * 1e3) / Math.log(2) : 0;
            w[W_PHI50] = mass * phi;
            w[W_PHI_MAX] = mass * NO_CUT_PHI;
            w[W_HELD] = mass;
            w[W_MELT] = mass * l.clastDensity();
            w[W_SILICA] = mass * l.silicaWt();
            w[W_RADIUS] = mass * l.footprintRadiusM();
        }
        // the centre's place within its block
        w[W_CX] += mass * (l.x() - x - 0.5) * mpb;
        w[W_CZ] += mass * (l.z() - z - 0.5) * mpb;
        double rain = world.rainMPerS(x, z) > 0 ? mass : 0;
        Column.Air air = col != null ? col.air() : l.air();
        TephraFall.Air fallAir = air != null ? TephraFall.Air.of(air, 0) : TephraFall.Air.of(Column.Air.STANDARD, 0);
        Input in = new Input(nextSeq++, key, x, z, mpb, l.startS(), l.endS(), mass, w, condensate, 0, rain, fallAir);
        eruptedKg += mass;
        phaseKg += mass;
        coPdcKg += mass;
        coPdcPlumes++;
        waiting.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(in);
        unsummed.put(in.seq, in.startS);
        phases++;
        peakWaiting = Math.max(peakWaiting, waiting());
    }

    /** Whether a vent's column has a phase open now (its co-PDC plumes never do: each is closed as it comes). */
    public boolean phaseOpen(long uid, String vent) {
        return open.containsKey(new VentKey(uid, vent));
    }

    /** Whether a vent has no phase open, waiting or being summed: the next eruption of a sprint may go (it merges with none). */
    public boolean idle(long uid, String vent) {
        VentKey key = new VentKey(uid, vent);
        ArrayDeque<Input> q = waiting.get(key);
        return !open.containsKey(key) && (q == null || q.isEmpty()) && !solvers.busy(key);
    }

    /** The centreline's offset from the vent at a height (m) and its radius there: {dx, dz, r}. */
    static double[] centreline(Column.Result col, double heightM) {
        float[] cl = col.centreline();
        int n = cl.length / 4;
        if (n == 0) return new double[] {0, 0, col.sourceRadiusM()};
        for (int i = 1; i < n; i++) {
            double h0 = cl[4 * (i - 1) + 2], h1 = cl[4 * i + 2];
            if (h1 >= heightM) {
                double f = h1 > h0 ? Math.clamp((heightM - h0) / (h1 - h0), 0, 1) : 1;
                return new double[] {cl[4 * (i - 1)] + f * (cl[4 * i] - cl[4 * (i - 1)]), cl[4 * (i - 1) + 1] + f * (cl[4 * i + 1] - cl[4 * (i - 1) + 1]),
                        cl[4 * (i - 1) + 3] + f * (cl[4 * i + 3] - cl[4 * (i - 1) + 3])};
            }
        }
        return new double[] {cl[4 * (n - 1)], cl[4 * (n - 1) + 1], cl[4 * (n - 1) + 3]};
    }

    /**
     * Liquid water the plume carries beyond what its gas holds as vapour (kg/s): the water that wets aggregates.
     * The magmatic water and any external water of the buoyant column, plus the vapour of the air it entrained
     * (taken at the vent's humidity, flagged), less saturation (Bolton 1980), taken at the highest level where
     * that water is still liquid: H_b, or below it the {@link #WET_GROWTH_K} isotherm of the air. What condenses
     * above that freezes and grows no wet aggregates. The plume's mass flux there is its volume flux at the
     * air's density and its temperature the air's (both flagged: the plume below H_b is lighter and warmer, so
     * this is an upper bound). The column's gas is water ({@link VentOutput#buoyantGasShare}); the vent's other
     * species go up in the water's share.
     */
    static double condensateKgPerS(Column.Result col, VentOutput out, double humidity) {
        if (!col.buoyant()) return 0;
        double level = wetLevelM(col);
        if (!(level > 0)) return 0;
        double up = 1 - col.collapseShare();
        double water = (out.columnGasKgPerS + out.columnSteamKgPerS + out.columnWaterKgPerS) * up;
        double otherGas = Math.max(0, out.gasKgPerS - out.h2oKgPerS) * out.buoyantGasShare();
        double[] at = new double[5], vent = new double[5];
        col.air().at(level, at);
        col.air().at(0, vent);
        double plume = at[2] * (level < col.neutralM() ? volumeFluxM3PerS(col, level) : col.umbrellaM3PerS());
        double air = Math.max(0, plume - out.ashSolidsKgPerS() - water - otherGas);
        double entrainedVapour = air * Math.clamp(humidity, 0, 1) * TephraFall.saturationSpecificHumidity(vent[0], vent[1]);
        double capacity = TephraFall.saturationSpecificHumidity(at[0], at[1]) * (air + water + otherGas);
        return Math.max(0, water + entrainedVapour - capacity);
    }

    /**
     * Highest level (m over the vent) at which the plume's condensate is liquid: H_b where the air there is
     * warmer than {@link #WET_GROWTH_K}, else the lowest height where the air falls to it (0 where the vent's
     * air is already colder). The air table is linear between its levels, so the crossing is solved in its level.
     */
    static double wetLevelM(Column.Result col) {
        double hb = col.neutralM();
        Column.Air air = col.air();
        double below = air.temperatureK(0);
        if (!(below > WET_GROWTH_K)) return 0;
        for (double h = 0; h < hb; ) {
            double next = Math.min(hb, h + Column.Air.SPACING_M), t = air.temperatureK(next);
            if (!(t > WET_GROWTH_K)) return h + (next - h) * (below - WET_GROWTH_K) / (below - t);
            h = next;
            below = t;
        }
        return hb;
    }

    /** Volume flux of the plume (m³/s) at a height on its centreline: π r² u, linear between the points. */
    static double volumeFluxM3PerS(Column.Result col, double heightM) {
        float[] cl = col.centreline();
        float[] u = col.centrelineSpeed();
        int n = cl.length / 4;
        if (n == 0 || u == null || u.length < n) return col.umbrellaM3PerS();
        double previous = Math.PI * cl[3] * cl[3] * u[0];
        if (heightM <= cl[2]) return previous;
        for (int i = 1; i < n; i++) {
            double q = Math.PI * cl[4 * i + 3] * cl[4 * i + 3] * u[i], h0 = cl[4 * (i - 1) + 2], h1 = cl[4 * i + 2];
            if (h1 >= heightM) return h1 > h0 ? previous + (q - previous) * (heightM - h0) / (h1 - h0) : q;
            previous = q;
        }
        return previous;
    }

    private void close(Open o) {
        open.remove(o.key);
        if (!(o.massKg > 0)) return;
        Input in = new Input(nextSeq++, o.key, o.ventX, o.ventZ, o.metresPerBlock, o.startS, o.endS, o.massKg, o.weighted.clone(),
                o.condensateKg, o.fluorideKg, o.rainKg, o.air);
        waiting.computeIfAbsent(o.key, k -> new ArrayDeque<>()).addLast(in);
        unsummed.put(in.seq, in.startS);
        phases++;
        peakWaiting = Math.max(peakWaiting, waiting());
    }

    // ---- the engine's step ----

    @Override
    public void step(double clockS, StepBudget budget) {
        // landed layers whose window ended are out of the air
        falling.removeIf(l -> l.endS < clockS);
        // phases that have run their time close
        for (Iterator<Open> it = new ArrayList<>(open.values()).iterator(); it.hasNext(); ) {
            Open o = it.next();
            if (clockS - o.startS >= PHASE_S) close(o);
        }
        // each vent's oldest waiting phase goes to a worker; the backlog behind it merges
        for (Map.Entry<VentKey, ArrayDeque<Input>> e : waiting.entrySet()) {
            ArrayDeque<Input> q = e.getValue();
            while (q.size() > MAX_WAITING) {
                Input a = q.pollFirst(), b = q.pollFirst();
                unsummed.remove(b.seq);
                q.addFirst(a.merge(b));
                phasesMerged++;
            }
            if (q.isEmpty() || solvers.busy(e.getKey())) continue;
            Input in = q.pollFirst();
            solvers.submit(e.getKey(), Jobs.done(in), x -> {
                Result r = compute(x);
                r.into = this;
                return r;
            });
        }
        waiting.values().removeIf(ArrayDeque::isEmpty);
        // sums are taken up in the order their phases closed; layers land in the order of their landing
        while (!budget.spent()) {
            double gate = gate();
            Layer head = current != null ? current : pending.peek();
            if (head != null && head.landS <= clockS && head.landS < gate) {
                if (current == null) current = pending.poll();
                if (!land(current, budget)) break; // waits for the disk
                if (current.endS >= clockS) falling.add(current);
                current = null;
                continue;
            }
            Map.Entry<Long, Double> first = unsummed.firstEntry();
            if (first != null && arrived.containsKey(first.getKey())) {
                unsummed.pollFirstEntry();
                takeUp(arrived.remove(first.getKey()), budget);
                continue;
            }
            break;
        }
        // merged rasters are added with what is left, so that the merge frees their memory
        for (Iterator<Layer> it = absorbing.iterator(); it.hasNext() && !budget.spent(); ) {
            if (it.next().absorb(budget)) it.remove();
        }
    }

    /** No layer may land at or after this time (s): a phase still open or not summed may land something then. */
    private double gate() {
        double g = upstream.getAsDouble();
        for (Open o : open.values()) g = Math.min(g, o.startS);
        for (double s : unsummed.values()) g = Math.min(g, s);
        return g;
    }

    /** A phase's sum comes in: its layers go airborne, merging into the vent's latest of a class past the bound. */
    private void takeUp(Result r, StepBudget budget) {
        sums++;
        sumNanos += r.nanos;
        phaseKg -= r.input.massKg;
        loftedKg += r.beyondKg;
        glassPhaseKg -= r.input.weighted[W_GLASS];
        glassLoftedKg += r.beyondGlassKg;
        if (r.failed) failures++;
        for (Layer l : r.layers) {
            if (l == null) continue;
            pendingKg += l.massKg;
            glassPendingKg += l.massKg * l.glassPerKg;
            // every airborne layer of this vent and class counts, those already due too (their landing may wait for the disk or
            // the budget): the bound holds however far landing is behind
            Layer latest = null;
            int count = 0;
            for (Layer p : pending) {
                if (p.cls != l.cls || !p.vent.equals(l.vent)) continue;
                count++;
                if (latest == null || p.landS > latest.landS || p.landS == latest.landS && p.seq > latest.seq) latest = p;
            }
            if (count >= MAX_PENDING && latest != null) {
                pending.remove(latest);
                latest.merge(l);
                pending.add(latest);
                absorbing.add(latest);
                layersMerged++;
            } else {
                pending.add(l);
            }
        }
        peakPending = Math.max(peakPending, pending());
        budget.work(1);
    }

    /** Lands a layer's tiles within the budget; true once all have landed, false while one waits for the disk or the budget. */
    private boolean land(Layer l, StepBudget budget) {
        if (!l.absorb(budget)) return false;
        absorbing.remove(l);
        if (!order(l, budget)) return false;
        while (l.next < l.order.length) {
            if (budget.spent()) return false;
            long key = l.order[l.next];
            int tx = AshRaster.tileX(key), tz = AshRaster.tileZ(key);
            int x0 = tx << AshRaster.TILE_SHIFT, z0 = tz << AshRaster.TILE_SHIFT;
            if (!ground.ready(tx, tz) || !world.known(x0, z0)) return false;
            AshRaster.Tile from = l.raster.tile(key), to = ground.tileForWrite(tx, tz);
            // clasts that float on the water are handed to the rafts, cold (products P15c); what lands on land and what sinks goes
            // to the ground's raster as before
            boolean floats = rafts != null && l.cls != TephraFall.AGGREGATES && l.volumePerKg > 0
                    && rafts.floats(x0 + AshRaster.TILE / 2, z0 + AshRaster.TILE / 2, 1 / l.volumePerKg, l.glassDensity, Double.NaN);
            if (!floats) {
                addInto(to, from.coarse[0], l, true, 0);
                if (from.cells != null) for (int c = 0; c < AshRaster.CELLS; c++) addInto(to, from.cells[c], l, false, c);
            }
            for (int c = 0; c < AshRaster.CELLS; c++) {
                double m = from.cell(0, c);
                if (m == 0) continue;
                int x = x0 + (c % AshRaster.SIDE << AshRaster.CELL_SHIFT) + AshRaster.CELL / 2, z = z0 + (c / AshRaster.SIDE << AshRaster.CELL_SHIFT) + AshRaster.CELL / 2;
                boolean wet = world.wet(x, z);
                if (floats) {
                    double taken = wet ? rafts.offer(l.vent.uid(), l.vent.vent(), x + 0.5, z + 0.5, TephraFall.diameterM(l.cls), m, 1 / l.volumePerKg,
                            l.glassDensity, Double.NaN, l.silicaWt, l.metresPerBlock, budget) : 0;
                    if (taken > 0) {
                        raftedKg += m;
                        glassRaftedKg += m * l.glassPerKg;
                    } else {
                        addInto(to, m, l, false, c);
                    }
                }
                if (wet) {
                    intoWaterKg += m;
                    glassIntoWaterKg += m * l.glassPerKg;
                } else {
                    landedKg += m;
                    glassLandedKg += m * l.glassPerKg;
                }
                pendingKg -= m;
                glassPendingKg -= m * l.glassPerKg;
            }
            l.next++;
            tilesLanded++;
            if (landing != null) landing.landed(tx, tz);
            budget.work(AshRaster.CELLS);
        }
        return true;
    }

    private static void addInto(AshRaster.Tile to, double m, Layer l, boolean coarse, int cell) {
        if (m == 0) return;
        double[] t;
        int i;
        if (coarse) {
            t = to.coarse;
            i = 0;
        } else {
            t = to.cells(AshGround.CHANNELS);
            i = cell;
        }
        int n = coarse ? 1 : AshRaster.CELLS;
        t[l.cls * n + i] += m;
        t[AshGround.SILICA * n + i] += m * l.silicaWt;
        t[AshGround.WET * n + i] += m * l.wetShare;
        t[AshGround.FLUORIDE * n + i] += m * l.fluoridePerKg;
        t[AshGround.VOLUME * n + i] += m * l.volumePerKg;
        t[AshGround.GLASS * n + i] += m * l.glassPerKg;
        t[AshGround.HAIR * n + i] += m * l.hairPerKg;
        // what the ledger has yet to take (P7): ash below 2 mm, lapilli from 2 mm on
        double lapilli = lapilliShare(l.cls);
        t[AshGround.BOOK_MASS * n + i] += m;
        t[AshGround.BOOK_ASH_VOLUME * n + i] += m * (1 - lapilli) * l.volumePerKg;
        t[AshGround.BOOK_LAPILLI_VOLUME * n + i] += m * lapilli * l.volumePerKg;
        t[AshGround.BOOK_LAPILLI_MASS * n + i] += m * lapilli;
        t[AshGround.BOOK_WET * n + i] += m * l.wetShare;
        t[AshGround.BOOK_FLUORIDE * n + i] += m * l.fluoridePerKg;
        t[AshGround.BOOK_SILICA * n + i] += m * l.silicaWt;
        t[AshGround.BOOK_GLASS * n + i] += m * l.glassPerKg;
        t[AshGround.BOOK_HAIR * n + i] += m * l.hairPerKg;
    }

    /**
     * Share of a class that is lapilli, 2 mm and coarser (φ ≤ −1): whole bins centred at φ −2 and coarser, half of
     * the bin centred at 2 mm (it spans φ −1.5 to −0.5), none of the finer bins or the aggregates (about 0.5 mm).
     */
    static double lapilliShare(int cls) {
        if (cls == TephraFall.AGGREGATES) return 0;
        double phi = TephraFall.phi(cls);
        return phi <= -2 ? 1 : phi == -1 ? 0.5 : 0;
    }

    /** Told which tile landed, so the chunks there that are open book their share (P7). */
    @FunctionalInterface
    public interface Landing {
        void landed(int tx, int tz);
    }

    private Landing landing;
    /** The pumice rafts (products P15c), or null: floating clasts that land in water go there. */
    private Rafts rafts;

    public void rafts(Rafts rafts) {
        this.rafts = rafts;
    }

    public void landing(Landing landing) {
        this.landing = landing;
    }

    /**
     * Puts a layer's tiles in landing order within the budget: those whose middle chunk is loaded first, each
     * group in the raster's order (the values do not depend on the order). True once the order is made.
     */
    private boolean order(Layer l, StepBudget budget) {
        if (l.order != null) return true;
        if (l.near == null) {
            l.near = new it.unimi.dsi.fastutil.longs.LongArrayList();
            l.far = new it.unimi.dsi.fastutil.longs.LongArrayList();
            l.scanKeys = l.raster.keys();
            l.scanned = 0;
        }
        long[] keys = l.scanKeys;
        while (l.scanned < keys.length) {
            if (budget.spent()) return false;
            long k = keys[l.scanned++];
            int x = (AshRaster.tileX(k) << AshRaster.TILE_SHIFT) + AshRaster.TILE / 2, z = (AshRaster.tileZ(k) << AshRaster.TILE_SHIFT) + AshRaster.TILE / 2;
            (world.loaded(x, z) ? l.near : l.far).add(k);
            budget.work(1);
        }
        l.near.addAll(l.far);
        l.order = l.near.toLongArray();
        l.near = l.far = null;
        l.scanKeys = null;
        return true;
    }

    // ---- what the world reads ----

    /**
     * Ash in the air near the ground over a block column now (kg/m³): for each class falling here, its deposition
     * rate over its settling speed, C_k = Ṁ_k / v_s,k, over its whole window (products plan P6): the layers still
     * airborne and those landed whose window has not ended. The phases not summed yet add nothing.
     */
    public double airborneKgPerM3(int x, int z) {
        double now = world.clockS(), sum = 0;
        for (Layer l : pending) sum += airborne(l, x, z, now);
        if (current != null) sum += airborne(current, x, z, now);
        for (Layer l : falling) sum += airborne(l, x, z, now);
        return sum;
    }

    /** {@link #air}'s slots: all the ash, the PM10 part, the inhalable part (kg/m³), and the extinction coefficient (1/m). */
    public static final int AIR_KG = 0, AIR_PM10 = 1, AIR_EXTINCTION = 2, AIR_INHALABLE = 3, AIR_SLOTS = 4;

    /**
     * Ash in the air near the ground over a block column now, by what it does: {@code out[AIR_KG]} all of it,
     * {@code out[AIR_PM10]} the part finer than 10 µm aerodynamic and {@code out[AIR_INHALABLE]} the inhalable part
     * (kg/m³; {@link AshAir#pm10Share}, {@link AshAir#inhalableShare}), {@code out[AIR_EXTINCTION]} how much light it
     * takes out per metre ({@link AshAir#extinctionPerM}, each class at its own size and density). What is not
     * airborne is zero.
     */
    public void air(int x, int z, double[] out) {
        out[AIR_KG] = out[AIR_PM10] = out[AIR_EXTINCTION] = out[AIR_INHALABLE] = 0;
        if (current == null && pending.isEmpty() && falling.isEmpty()) return;
        double now = world.clockS();
        for (Layer l : pending) air(l, x, z, now, out);
        if (current != null) air(current, x, z, now, out);
        for (Layer l : falling) air(l, x, z, now, out);
    }

    private static void air(Layer l, int x, int z, double now, double[] out) {
        double c = airborne(l, x, z, now);
        if (!(c > 0)) return;
        double density = 1 / l.volumePerKg;
        out[AIR_KG] += c;
        out[AIR_PM10] += c * AshAir.pm10Share(l.cls, density);
        out[AIR_INHALABLE] += c * AshAir.inhalableShare(l.cls, density);
        out[AIR_EXTINCTION] += AshAir.extinctionPerM(c, TephraFall.diameterM(l.cls), density);
    }

    private static double airborne(Layer l, int x, int z, double now) {
        double t0 = l.startS, t1 = l.endS;
        if (now < t0 || now > t1 || !(l.groundSpeed > 0)) return 0;
        double m = l.cell(x, z);
        if (m == 0) return 0;
        double side = AshRaster.CELL * l.metresPerBlock;
        return m / (side * side) / Math.max(1, t1 - t0) / l.groundSpeed;
    }

    // ---- the sum, on a worker ----

    /** A phase's sum: pure, reads only the phase. A sum that fails books its mass as carried away rather than hold every later layer back. */
    static Result compute(Input in) {
        long t0 = System.nanoTime();
        Result r;
        try {
            r = sum(in);
        } catch (RuntimeException failure) {
            r = new Result(in, new Layer[0], in.massKg, true);
            r.beyondGlassKg = in.weighted[W_GLASS];
        }
        r.nanos = System.nanoTime() - t0;
        return r;
    }

    static Result sum(Input in) {
        double mass = in.massKg;
        Classes classes = classes(mass, in.weighted, in.condensateKg);
        double[] share = classes.share, rho = classes.rho;
        double glassKg = in.weighted[W_GLASS], hairShare = glassKg > 0 ? Math.clamp(in.weighted[W_HAIR] / glassKg, 0, 1) : 0;
        double[] glass = glassPerKg(classes, mass, glassKg);
        double radius = in.w(W_RADIUS);
        // a disc of radius R spread evenly has the variance R²/4 per axis
        TephraFall.Release release = new TephraFall.Release(mass, share, rho, in.w(W_BASE), in.w(W_TOP), in.w(W_CX), in.w(W_CZ), radius * radius / 4);
        TephraFall.Fall[] falls = TephraFall.falls(release, in.air);
        TephraFall.Puff[] puffs = TephraFall.puffs(release, falls);
        // the fluoride the grains took from the plume ({@link #step}), shared by surface area
        double[] area = new double[TephraFall.CLASSES];
        double totalArea = 0;
        for (int k = 0; k < TephraFall.CLASSES; k++) {
            area[k] = 6 * classes.volumePerKg(k) / TephraFall.diameterM(k);
            totalArea += mass * share[k] * area[k];
        }
        double adsorbed = in.fluorideKg;
        // the domain, in tiles
        double mpb = in.metresPerBlock;
        int reach = (int) Math.min(Math.ceil(DOMAIN_M / mpb), (long) MAX_REACH_TILES * AshRaster.TILE);
        int tx0 = Math.floorDiv(in.ventX - reach, AshRaster.TILE), tx1 = Math.floorDiv(in.ventX + reach, AshRaster.TILE);
        int tz0 = Math.floorDiv(in.ventZ - reach, AshRaster.TILE), tz1 = Math.floorDiv(in.ventZ + reach, AshRaster.TILE);
        AshRaster.Scratch scratch = new AshRaster.Scratch();
        Layer[] layers = new Layer[TephraFall.CLASSES];
        double[] fallMass = new double[TephraFall.CLASSES];
        double added = 0;
        for (TephraFall.Puff p : puffs) {
            int k = p.cls();
            Layer l = layers[k];
            if (l == null) layers[k] = l = new Layer(in.vent, k, in.seq, new AshRaster(1), mpb);
            double a = l.raster.gaussian(0, p.massKg(), in.ventX + 0.5 + p.xM() / mpb, in.ventZ + 0.5 + p.zM() / mpb, Math.sqrt(p.sigma2M2()) / mpb,
                    tx0, tz0, tx1, tz1, scratch, p.massKg() * MIN_UNIT_SHARE);
            l.massKg += a;
            added += a;
            fallMass[k] += p.massKg() * p.fallS();
        }
        double rainShare = mass > 0 ? Math.clamp(in.rainKg / mass, 0, 1) : 0;
        double glassAdded = 0;
        for (int k = 0; k < TephraFall.CLASSES; k++) {
            Layer l = layers[k];
            if (l == null) continue;
            l.glassPerKg = glass[k];
            l.hairPerKg = glass[k] * hairShare;
            double classKg = mass * share[k];
            double fall = classKg > 0 ? fallMass[k] / classKg : 0;
            l.startS = in.startS + fall;
            l.endS = in.endS + fall;
            l.landS = 0.5 * (l.startS + l.endS);
            l.groundSpeed = falls[k].groundSpeed();
            l.silicaWt = in.w(W_SILICA);
            l.wetShare = k == TephraFall.AGGREGATES && in.condensateKg > 0 ? 1 : rainShare;
            l.fluoridePerKg = totalArea > 0 ? adsorbed * area[k] / totalArea : 0;
            l.volumePerKg = classes.volumePerKg(k);
            l.glassDensity = in.w(W_MELT);
            if (!(l.massKg > 0)) layers[k] = null;
            else glassAdded += l.massKg * l.glassPerKg;
        }
        Result r = new Result(in, layers, mass - added, false);
        // the glass that fell past the domain: what the classes held less what their layers took (the books close by construction)
        r.beyondGlassKg = glassKg - glassAdded;
        return r;
    }
}
