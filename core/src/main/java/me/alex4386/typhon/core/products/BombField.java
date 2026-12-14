package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.plumbing.BombListener;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The bombs' mass tier (products plan P3): the ballistic clasts of every erupting vent land where drag
 * and wind put them, and build cones, spatter and splashes through the deposit ledger. No dice.
 *
 * <p>Three launches, each with its own sizes (decision D19: jet, Strombolian; steam-blast clasts fall
 * back from a wet column as the column's fall-back):
 * <ul>
 * <li>{@link #JET}: the clasts too big for the jet ({@link VentOutput#carriedSizeM} and up, log-normal
 * from the conduit), launched by gas drag from the fragmentation level ({@link Launcher#gasDragLaunch});
 * <li>{@link #FALL}: what the column could not lift ({@link VentOutput#columnFallKgPerS}), the coarsest
 * {@code fallShare} of the column's sizes, launched the same way at the column's exit speed;
 * <li>{@link #BURST}: clots of bursting gas slugs at the burst speed ({@link VentOutput#burstSpeedMPerS}).
 * </ul>
 * Only the clasts the conduit books as landing solid ({@link VentOutput#bombKgPerS}) come here; the share
 * it books as landing molten is lava (flag: the lumped split stays until P10's fountains).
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
 * inside is molten. A molten core is ductile when the Deborah number (η/G∞)(v/d) of the impact is below
 * {@link #DEBORAH} (Dingwell &amp; Webb 1989, Maxwell relaxation; flagged). Ductile cores coalesce into lava
 * ({@code LavaField.add}) where the hot clasts pile up faster than one clast's size before it freezes through
 * (Head &amp; Wilson 1989); else they weld as spatter. Cold clasts are loose and roll down to the angle of repose
 * ({@code bombs.reposeAngle}; Wood 1980). Hot deposits in air oxidise red ({@link #OXIDISE_C}).
 *
 * <p>Mass books: erupted bombs = deposited (on land and under water) + splashed into lava + airborne
 * (waiting for a pattern or a pass); {@link #launchedKg} and the rest. Fissures: one launcher per segment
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

    /** The launches. */
    public static final int JET = 0, FALL = 1, BURST = 2, LAUNCHES = 3;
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
    /** Most cells a loose deposit rolls over before it stays (bounds the work; flag). */
    static final int MAX_HOPS = 32;

    private final DepositLedger ledger;
    private final World world;

    /** Books since this was made (kg): launched, deposited (all, and the part under water), splashed into lava. */
    public double launchedKg, depositedKg, underwaterKg, splashedKg;
    /** Patterns worked out, trajectories flown, passes finished and columns booked since this was made. */
    public long patterns, trajectories, passes, columnsBooked;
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

    /** A launch, quantised: equal keys give the same pattern. */
    record Key(int launch, int x, int topY, int z, double metresPerBlock, double median, double sigma, double min, double max,
               double density, double drag, double length, double gasStart, double gasVent, double startPa, double ventPa,
               double rt, double reducedDragM, double spreadRad, double kappa, double viscosity, double temperatureC, Column.Air air) {}

    private static double q(double v) {
        if (v == Double.POSITIVE_INFINITY) return v;
        if (!(v > 0)) return 0;
        return Math.exp(Math.rint(Math.log(v) / BUCKET) * BUCKET);
    }

    /** A vent's landing pattern of one launch: offsets from the vent's block and their shares. */
    static final class Pattern {
        final Key key;
        /** Offsets (dx, dz) packed; the share of the launch's mass, the share of that landing as ductile melt, the
         *  pile-up rate (m/s) at which that melt coalesces, and the mean landing temperature (°C). */
        final long[] offsets;
        final double[] share, molten, need, temperatureC;
        /** Farthest landing from the vent (m). */
        final double reachM;
        /** The quadrature's sizes (m) and their launch speeds (m/s; 0: the gas cannot lift them out). */
        final double[] sizes, speeds;

        Pattern(Key key, long[] offsets, double[] share, double[] molten, double[] need, double[] temperatureC, double reachM, double[] sizes,
                double[] speeds) {
            this.key = key;
            this.sizes = sizes;
            this.speeds = speeds;
            this.offsets = offsets;
            this.share = share;
            this.molten = molten;
            this.need = need;
            this.temperatureC = temperatureC;
            this.reachM = reachM;
        }
    }

    /** A pattern being worked out, a piece at a time. */
    private static final class Plan {
        final Key key;
        final double[] sizes = new double[SIZES], speeds = new double[SIZES];
        final int n;
        final double[] lx, lz, molten, need, temp;
        int cursor;
        double reach;
        final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
        long[] offsets = new long[64];
        double[] share = new double[64], moltenW = new double[64], needW = new double[64], tempW = new double[64];
        int count;

        Plan(Key key) {
            this.key = key;
            n = SIZES * (POLAR + 1) * AZIMUTHS;
            lx = new double[n];
            lz = new double[n];
            molten = new double[n];
            need = new double[n];
            temp = new double[n];
            index.defaultReturnValue(-1);
        }
    }

    /** A pass over a pattern: the mass that landed over {@code seconds}, booked a column at a time. */
    private static final class Pass {
        final Pattern pattern;
        final double kg, seconds;
        final int[] srcX, srcZ;
        final double[] srcShare;
        final Magma magma;
        int cursor;
        double bookedKg;

        Pass(Pattern pattern, double kg, double seconds, int[] srcX, int[] srcZ, double[] srcShare, Magma magma) {
            this.pattern = pattern;
            this.kg = kg;
            this.seconds = seconds;
            this.srcX = srcX;
            this.srcZ = srcZ;
            this.srcShare = srcShare;
            this.magma = magma;
        }

        int length() {
            return srcX.length * pattern.offsets.length;
        }
    }

    private static final class Vent {
        final long uid;
        final String name;
        int x, topY, z;
        Magma magma;
        double metresPerBlock, areaM2, bulkDensity, reposeTan;
        int[] srcX = new int[0], srcZ = new int[0];
        double[] srcShare = new double[0];
        final Key[] want = new Key[LAUNCHES];
        final Plan[] plan = new Plan[LAUNCHES];
        final Pattern[] pattern = new Pattern[LAUNCHES];
        final Pass[] pass = new Pass[LAUNCHES];
        final double[] waitingKg = new double[LAUNCHES], waitingS = new double[LAUNCHES], lastKgPerS = new double[LAUNCHES];
        boolean fed;
        // the display tier: the vent's clock and clast heat, bombs owed to the display per launch and size, bombs drawn
        double secondsPerTick, heatTransfer, heatCapacity;
        final double[][] owed = new double[LAUNCHES][SIZES];
        long drawn;
        long lastShowTick = Long.MIN_VALUE;

        Vent(long uid, String name) {
            this.uid = uid;
            this.name = name;
        }

        boolean idle() {
            for (int l = 0; l < LAUNCHES; l++) if (waitingKg[l] > 0 || pass[l] != null || plan[l] != null) return false;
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
        double fall = Math.max(0, out.columnFallKgPerS * (1 - out.fallMoltenShare));
        double jet = Math.max(0, out.bombKgPerS - burst - fall);
        double[] kg = {jet, fall, burst};
        double total = jet + fall + burst;
        v.x = c.ventX;
        v.topY = c.ventY + 1;
        v.z = c.ventZ;
        if (c.magma() != null) v.magma = c.magma();
        v.metresPerBlock = scale.metresPerBlock();
        v.areaM2 = scale.columnAreaM2();
        double clast = settings.get(Settings.CLAST_DENSITY);
        v.bulkDensity = clast * settings.get(Settings.BOMBS_PACKING);
        v.reposeTan = Math.tan(Math.toRadians(settings.get(Settings.BOMBS_REPOSE_ANGLE)));
        v.secondsPerTick = settings.get(Settings.SCALE_TIME);
        v.heatTransfer = settings.get(Settings.CLAST_HEAT_TRANSFER);
        v.heatCapacity = settings.get(Settings.CLAST_HEAT_CAPACITY);
        List<ConduitState.Source> sources = c.sources(v.metresPerBlock);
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
        for (int l = 0; l < LAUNCHES; l++) {
            v.lastKgPerS[l] = kg[l];
            if (!(kg[l] > 0) && v.waitingKg[l] <= 0) {
                v.waitingS[l] = 0; // the pile-up rate of the next pass counts from when this launch throws again
                continue;
            }
            v.waitingS[l] += dtS;
            if (!(kg[l] > 0)) continue;
            Key key = key(l, c, out, v, settings);
            if (key != null) v.want[l] = key;
            v.waitingKg[l] += kg[l] * dtS;
        }
        launchedKg += total * dtS;
    }

    /** The quantised launch of one kind out of a vent's output; null where it cannot fly. */
    private static Key key(int launch, ConduitState c, VentOutput out, Vent v, SettingsLayer settings) {
        Column.Air air = c.air() != null ? c.air() : Column.Air.STANDARD;
        double ventPa = air.pressurePa();
        double tempK = out.exitTemperatureK > 0 ? out.exitTemperatureK : v.magma != null ? v.magma.temperatureK() : 1400;
        double rt = Magma.WATER_GAS_CONSTANT * tempK;
        // what drags a clast up is the gas with the fine fragments it carries: a dusty gas n⁻¹ times as dense as the gas alone
        // (the pseudo-gas of Wilson 1980 and Woods 1995; flag: all fragments counted as carried); taken as the gas's R T × n
        double dusty = rt * Math.clamp(out.exitGasFraction, 1e-3, 1);
        double r = Math.max(c.radiusM, 0.01);
        double median, sigma, min = 0, max = Double.POSITIVE_INFINITY, length = 0, gasStart = 0, gasVent, startPa = ventPa, rd;
        double porosity = Math.clamp(out.porosity, 0, 0.99);
        double rJet = out.column != null && out.column.sourceRadiusM() > 0 ? out.column.sourceRadiusM() : r;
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
                    if (out.column == null) return null;
                    median = out.columnGrainMedianM;
                    max = out.carriedSizeM > 0 ? out.carriedSizeM : Double.POSITIVE_INFINITY;
                    min = coarsest(median, sigma, max, out.column.fallShare());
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
        return new Key(launch, c.ventX, c.ventY + 1, c.ventZ, v.metresPerBlock, q(median), Math.rint(sigma * 100) / 100, q(min), q(max),
                q(settings.get(Settings.CLAST_DENSITY)), q(settings.get(Settings.CLAST_DRAG)), q(length), q(gasStart), q(gasVent), q(startPa),
                q(ventPa), q(launch == BURST ? rt : dusty), q(rd), spread, q(settings.get(Settings.CONDUIT_THERMAL_DIFFUSIVITY)), q(out.exitViscosityPaS),
                Math.rint(tempK - 273.15), air);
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
        for (Iterator<Vent> it = vents.values().iterator(); it.hasNext(); ) {
            Vent v = it.next();
            // the display tier first: its work is bounded by display.bombsPerTick, and booking that waits is booked next tick
            long t2 = System.nanoTime();
            show(v, budget);
            drawNanos += System.nanoTime() - t2;
            for (int l = 0; l < LAUNCHES; l++) {
                if (budget.spent()) continue;
                long t0 = System.nanoTime();
                plan(v, l, budget);
                long t1 = System.nanoTime();
                planNanos += t1 - t0;
                if (!budget.spent()) book(v, l, clockS, budget);
                bookNanos += System.nanoTime() - t1;
            }
            if (!v.fed && v.idle()) it.remove();
            v.fed = false;
            budget.work(1);
        }
    }

    /** Works on the pattern a launch wants. A plan in flight finishes before a newer one starts, so a pattern always comes. */
    private void plan(Vent v, int l, StepBudget budget) {
        Plan p = v.plan[l];
        if (p == null) {
            Key want = v.want[l];
            if (want == null || (v.pattern[l] != null && v.pattern[l].key.equals(want))) return;
            if (v.waitingKg[l] <= 0 && v.pass[l] == null && v.pattern[l] != null) return; // nothing flies now: worked out when it does
            v.plan[l] = p = start(want);
        }
        if (work(p, budget)) {
            v.pattern[l] = finish(p);
            v.plan[l] = null;
            patterns++;
        }
    }

    private static Plan start(Key k) {
        Plan p = new Plan(k);
        double fa = k.min > 0 ? cdf(Math.log(k.min / k.median) / Math.log(2) / k.sigma) : 0;
        double fb = k.max == Double.POSITIVE_INFINITY ? 1 : cdf(Math.log(k.max / k.median) / Math.log(2) / k.sigma);
        for (int i = 0; i < SIZES; i++) {
            double f = fb - fa > 1e-12 ? fa + (i + 0.5) / SIZES * (fb - fa) : fa;
            double d = f <= 0 ? k.min : f >= 1 ? k.max : k.median * Math.pow(2, k.sigma * inverseCdf(f));
            if (!(d > 0) || Double.isInfinite(d)) d = k.median;
            p.sizes[i] = d;
            p.speeds[i] = k.launch == BURST ? k.gasVent
                    : Launcher.gasDragLaunch(d, k.density, k.drag, k.length, k.gasStart, k.gasVent, k.startPa, k.ventPa, k.rt);
        }
        return p;
    }

    /** Flies the plan's trajectories, then spreads its cells; true when done. */
    private boolean work(Plan p, StepBudget budget) {
        Key k = p.key;
        double[] a = new double[5];
        k.air.at(0, a);
        double airC = a[0] - 273.15;
        Launcher.Air air = k.air::at;
        Launcher.Ground ground = groundOf(k);
        Launcher.Flight f = new Launcher.Flight();
        int cellsTotal = SIZES * POLAR * AZIMUTHS;
        while (p.cursor < p.n + cellsTotal) {
            if (p.cursor < p.n) {
                int t = p.cursor, j = t % AZIMUTHS, i = t / AZIMUTHS % (POLAR + 1), s = t / AZIMUTHS / (POLAR + 1);
                double cos = 1 - (double) i / POLAR * (1 - Math.cos(k.spreadRad));
                double polar = Math.acos(Math.clamp(cos, -1, 1)), azimuth = 2 * Math.PI * j / AZIMUTHS;
                double d = p.sizes[s], speed = p.speeds[s];
                if (speed > 0) {
                    Launcher.fly(d, k.density, k.drag, speed, polar, azimuth, air, k.reducedDragM, ground, f);
                    p.lx[t] = f.xM;
                    p.lz[t] = f.zM;
                    p.reach = Math.max(p.reach, Math.hypot(f.xM, f.zM));
                    landing(p, t, d, f.timeS, f.speedMPerS, k, airC);
                } else {
                    // the gas could not lift it out: it drops back into the crater, piled there hot and loose (flag)
                    p.lx[t] = p.lz[t] = 0;
                    p.molten[t] = 0;
                    p.need[t] = Double.POSITIVE_INFINITY;
                    p.temp[t] = k.temperatureC;
                }
                trajectories++;
                budget.work(1);
            } else {
                cell(p, p.cursor - p.n);
                budget.work(1);
            }
            p.cursor++;
            if (budget.spent()) return p.cursor >= p.n + cellsTotal;
        }
        return true;
    }

    /** What a clast is when it lands: its ductile molten share, the pile-up rate that keeps it molten, its mean temperature. */
    private static void landing(Plan p, int t, double d, double timeS, double speed, Key k, double airC) {
        double crust = 2 * Math.sqrt(k.kappa * timeS);
        double core = d > 2 * crust ? Math.pow(1 - 2 * crust / d, 3) : 0;
        double deborah = k.viscosity / G_INFINITY * speed / d;
        p.molten[t] = deborah < DEBORAH ? core : 0;
        double left = d * d / (16 * k.kappa) - timeS;
        p.need[t] = d / Math.max(left, 1e-6);
        // the crust's mean is taken halfway between the core and the air (flag: a linear profile)
        p.temp[t] = airC + (k.temperatureC - airC) * (core + (1 - core) / 2);
    }

    /** Spreads one quadrature cell's mass over the quadrilateral its four corner trajectories landed on. */
    private void cell(Plan p, int c) {
        int j = c % AZIMUTHS, i = c / AZIMUTHS % POLAR, s = c / AZIMUTHS / POLAR;
        int j1 = (j + 1) % AZIMUTHS;
        int c00 = idx(s, i, j), c10 = idx(s, i + 1, j), c01 = idx(s, i, j1), c11 = idx(s, i + 1, j1);
        double mpb = p.key.metresPerBlock;
        double edge = Math.max(Math.max(Math.hypot(p.lx[c00] - p.lx[c10], p.lz[c00] - p.lz[c10]),
                        Math.hypot(p.lx[c01] - p.lx[c11], p.lz[c01] - p.lz[c11])),
                Math.max(Math.hypot(p.lx[c00] - p.lx[c01], p.lz[c00] - p.lz[c01]), Math.hypot(p.lx[c10] - p.lx[c11], p.lz[c10] - p.lz[c11])));
        int m = Math.clamp((int) Math.ceil(edge / mpb) + 1, 1, MAX_SUB);
        double w = 1.0 / SIZES / POLAR / AZIMUTHS / (m * m);
        for (int a = 0; a < m; a++) {
            double u = (a + 0.5) / m;
            for (int b = 0; b < m; b++) {
                double vv = (b + 0.5) / m;
                double w00 = (1 - u) * (1 - vv), w10 = u * (1 - vv), w01 = (1 - u) * vv, w11 = u * vv;
                double x = w00 * p.lx[c00] + w10 * p.lx[c10] + w01 * p.lx[c01] + w11 * p.lx[c11];
                double z = w00 * p.lz[c00] + w10 * p.lz[c10] + w01 * p.lz[c01] + w11 * p.lz[c11];
                double molten = w00 * p.molten[c00] + w10 * p.molten[c10] + w01 * p.molten[c01] + w11 * p.molten[c11];
                double need = w00 * p.need[c00] + w10 * p.need[c10] + w01 * p.need[c01] + w11 * p.need[c11];
                double temp = w00 * p.temp[c00] + w10 * p.temp[c10] + w01 * p.temp[c01] + w11 * p.temp[c11];
                int dx = (int) Math.floor(x / mpb + 0.5), dz = (int) Math.floor(z / mpb + 0.5);
                long key = pack(dx, dz);
                int e = p.index.get(key);
                if (e < 0) {
                    e = p.count++;
                    if (e == p.offsets.length) {
                        int n = e * 2;
                        p.offsets = Arrays.copyOf(p.offsets, n);
                        p.share = Arrays.copyOf(p.share, n);
                        p.moltenW = Arrays.copyOf(p.moltenW, n);
                        p.needW = Arrays.copyOf(p.needW, n);
                        p.tempW = Arrays.copyOf(p.tempW, n);
                    }
                    p.offsets[e] = key;
                    p.index.put(key, e);
                }
                p.share[e] += w;
                p.moltenW[e] += w * molten;
                p.needW[e] += w * molten * need;
                p.tempW[e] += w * temp;
            }
        }
    }

    private static int idx(int s, int i, int j) {
        return (s * (POLAR + 1) + i) * AZIMUTHS + j;
    }

    private static Pattern finish(Plan p) {
        int n = p.count;
        double[] share = new double[n], molten = new double[n], need = new double[n], temp = new double[n];
        double sum = 0;
        for (int e = 0; e < n; e++) sum += p.share[e];
        for (int e = 0; e < n; e++) {
            // the shares are made to sum to one exactly enough for the books: the cells' weights already do
            share[e] = p.share[e] / sum;
            molten[e] = p.share[e] > 0 ? p.moltenW[e] / p.share[e] : 0;
            need[e] = p.moltenW[e] > 0 ? p.needW[e] / p.moltenW[e] : Double.POSITIVE_INFINITY;
            temp[e] = p.share[e] > 0 ? p.tempW[e] / p.share[e] : 0;
        }
        return new Pattern(p.key, Arrays.copyOf(p.offsets, n), share, molten, need, temp, p.reach, p.sizes.clone(), p.speeds.clone());
    }

    /** The ground around a launch, as the terrain has it now, in metres over the vent's top. */
    private Launcher.Ground groundOf(Key k) {
        double mpb = k.metresPerBlock;
        return (xM, zM) -> {
            double y = world.surfaceY(k.x + (int) Math.floor(xM / mpb + 0.5), k.z + (int) Math.floor(zM / mpb + 0.5));
            return y == y ? (y - k.topY) * mpb : 0;
        };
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
            double y = world.surfaceY(sx + (int) Math.floor(xM / mpb + 0.5), sz + (int) Math.floor(zM / mpb + 0.5));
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

    /** Books what a launch has landed: a pass over its pattern at a time, within the budget. */
    private void book(Vent v, int l, double clockS, StepBudget budget) {
        Pass pass = v.pass[l];
        if (pass == null) {
            Pattern pattern = v.pattern[l];
            if (pattern == null || !(v.waitingKg[l] > 0)) return;
            pass = v.pass[l] = new Pass(pattern, v.waitingKg[l], Math.max(v.waitingS[l], 1e-9), v.srcX.clone(), v.srcZ.clone(),
                    v.srcShare.clone(), v.magma);
            v.waitingKg[l] = 0;
            v.waitingS[l] = 0;
        }
        Pattern pt = pass.pattern;
        int entries = pt.offsets.length, length = pass.length();
        double mpb = v.metresPerBlock;
        while (pass.cursor < length) {
            int src = pass.cursor / entries, e = pass.cursor % entries;
            int x = pass.srcX[src] + unpackX(pt.offsets[e]), z = pass.srcZ[src] + unpackZ(pt.offsets[e]);
            double kg = pass.kg * pass.srcShare[src] * pt.share[e];
            pass.cursor++;
            if (kg > 0) {
                double molten = kg * pt.molten[e];
                double silica = pass.magma != null ? pass.magma.silicaWt() : 50;
                double temp = pt.temperatureC[e];
                double cold = kg - molten;
                if (molten > 0) {
                    // the ductile clots of this pass piled up at this rate (m/s): faster than they freeze through, they flow as one
                    double rate = molten / (v.bulkDensity * v.areaM2 * pass.seconds);
                    boolean flows = rate >= pt.need[e] && pass.magma != null
                            && world.splash(v.uid, v.name, x, z, molten / pass.magma.density(), pass.magma);
                    if (flows) splashedKg += molten;
                    else deposit(v, x, z, molten, temp, silica, clockS, false, budget);
                }
                if (cold > 0) deposit(v, x, z, cold, temp, silica, clockS, true, budget);
                pass.bookedKg += kg;
                columnsBooked++;
            }
            budget.work(1);
            if (budget.spent()) break;
        }
        if (pass.cursor >= length) {
            // what the shares' rounding left goes with the next pass: nothing is lost
            v.waitingKg[l] += pass.kg - pass.bookedKg;
            v.pass[l] = null;
            passes++;
        }
    }

    /** Books a deposit of {@code kg} at a column; a loose one rolls down where it would stand steeper than its angle of repose. */
    private void deposit(Vent v, int x, int z, double kg, double tempC, double silica, double clockS, boolean loose, StepBudget budget) {
        double th = kg / (v.bulkDensity * v.areaM2);
        double mpb = v.metresPerBlock;
        for (int hop = 0; loose && hop < MAX_HOPS; hop++) {
            double here = heightM(x, z, mpb);
            if (here != here) break;
            int bx = 0, bz = 0;
            double best = 0, bestRun = 0, bestH = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    double h = heightM(x + dx, z + dz, mpb);
                    if (h != h) continue;
                    double run = (dx != 0 && dz != 0 ? Math.sqrt(2) : 1) * mpb;
                    double slope = (here + th - h) / run;
                    if (slope > best) {
                        best = slope;
                        bx = dx;
                        bz = dz;
                        bestRun = run;
                        bestH = h;
                    }
                }
            }
            budget.work(1);
            if (best <= v.reposeTan) break;
            // what can stay here at the angle of repose stays; the rest rolls on
            double keep = Math.clamp(bestH + v.reposeTan * bestRun - here, 0, th);
            if (keep > 0) put(v, x, z, keep, tempC, silica, clockS, kg * keep / th);
            kg -= kg * keep / th;
            th -= keep;
            x += bx;
            z += bz;
        }
        put(v, x, z, th, tempC, silica, clockS, kg);
    }

    private void put(Vent v, int x, int z, double th, double tempC, double silica, double clockS, double kg) {
        if (!(th > 0)) return;
        double y = world.surfaceY(x, z);
        int floor = y == y ? (int) Math.floor(y) - 1 : HostWorld.UNKNOWN;
        boolean wet = world.waterBlocks(x, z) > 0;
        BlockKind kind = !wet && tempC >= OXIDISE_C ? BlockKind.RED_SCORIA : BlockKind.SCORIA;
        if (floor == HostWorld.UNKNOWN) floor = v.topY - 1; // flag: unknown ground is taken at the vent's level
        ledger.book(x, z, floor, th, v.metresPerBlock, kind, DepositGround.Source.BALLISTIC, silica, tempC, clockS, wet);
        depositedKg += kg;
        if (wet) underwaterKg += kg;
    }

    /** Height of a column's top (m): the ground, the blocks the ledger owes there and what no block shows yet. */
    private double heightM(int x, int z, double mpb) {
        double y = world.surfaceY(x, z);
        if (y != y) return Double.NaN;
        int floor = (int) Math.floor(y) - 1;
        DepositGround.Column g = ledger.stored(x, floor, z);
        double extra = g != null && g.topY == floor ? g.owed * mpb + g.residualM / g.blockM * mpb : 0;
        return y * mpb + extra;
    }

    // ---- readouts ----

    /** Mass launched and not booked yet (kg): waiting for a pattern or a pass, or in a pass. */
    public double airborneKg() {
        double kg = 0;
        for (Vent v : vents.values()) {
            for (int l = 0; l < LAUNCHES; l++) {
                kg += v.waitingKg[l];
                if (v.pass[l] != null) kg += v.pass[l].kg - v.pass[l].bookedKg;
            }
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
    static double inverseCdf(double p) {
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

    /** The patterns of a vent's launches now, for tests and the inspect tool. */
    List<Pattern> patterns(long uid, String vent) {
        Vent v = vents.get(uid + "/" + vent);
        List<Pattern> out = new ArrayList<>();
        if (v != null) for (Pattern p : v.pattern) if (p != null) out.add(p);
        return out;
    }
}
