package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.lava.LavaRheology;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.DenseCurrent;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.stress.Seismicity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a volcano is expected to do (design, "Forecast"): an estimate, never a steer. Nothing in the
 * world changes while it is made.
 *
 * <ul>
 *   <li><b>Erupting:</b> each erupting conduit's decline as the integrator runs it, in closed form
 *   ({@link Decline}): the time and volume left, the styles along the way, the highest column, how far
 *   its lava runs before it cools to a stop, how far its density currents run where its column collapses, and
 *   what ends it.</li>
 *   <li><b>Not erupting:</b> the reduced model of the coarse sprint ({@link CoarseSprint}) on a copy of
 *   the state, run to the first dike that reaches the surface: when, where by the dikes' path rule on
 *   the stress field ({@link Plumbing#path}), the style and size of what it would erupt. Or why none
 *   comes. The model runs over the plumbing's steps within their budget, not at once.</li>
 *   <li>The cells of the stress field closest to failure, grouped by where they are.</li>
 * </ul>
 *
 * <p>Every figure is a range. Its width is what the reduced model is held to against the exact one
 * (step 6's acceptance test): volumes within a factor {@link Plumbing#COARSE_VOLUME_FACTOR}, and so the
 * times that fill or drain them. A column's top is solved again by the column model at both ends of the
 * mass-rate range. A lava length is worked out at both ends of the flux range, a density current's reach at both
 * ends of the mass-rate range.
 */
public final class Forecast {
    /** How far ahead the reduced model looks for the next eruption (years): the span {@code SprintBenchmark} holds it to (flagged). */
    public static final double HORIZON_YEARS = 10_000;
    /**
     * Graetz number at which a cooling-limited lava flow stops, about 300 (Pinkerton &amp; Wilson 1994,
     * from Hawaiian and Etnean channel flows; verify). Not {@code conduit.criticalGraetz}: that is the
     * conduit's, whose flow is confined on all sides.
     */
    public static final double LAVA_CRITICAL_GRAETZ = 300;
    /** Thermal diffusivity of lava (m²/s): the conduit's {@link ConduitState#KAPPA}. */
    static final double LAVA_DIFFUSIVITY = ConduitState.KAPPA;
    /** Tracked cells read for the stressed zones, and zones listed: a cost bound and a display choice (flagged). */
    static final int ZONE_CANDIDATES = 64, ZONES = 3;
    /** Horizontal distance from the slope sample (blocks): one load cell of the stress field (a resolution choice). */
    public static final int SLOPE_BLOCKS = 1 << Deformation.CELL_SHIFT;

    /** A figure and the range it lies in. */
    public record Range(double low, double mid, double high) {
        static Range factor(double mid, double factor) {
            return new Range(mid / factor, mid, mid * factor);
        }

        static final Range NONE = new Range(Double.NaN, Double.NaN, Double.NaN);
    }

    /** Why no eruption is expected. */
    public enum Why {
        /** No magma comes in, and no body stands at its rupture limit. */
        NO_SUPPLY,
        /** A body holds an excess but nothing adds to it: its wall creeps and its pressure falls. */
        PRESSURE_FALLING,
        /** Nothing can leave: the bodies are too crystalline to move, or the source cannot drain. */
        LOCKED_UP,
        /** The mode or a hold keeps dikes in the bodies. */
        HELD,
        /** The model ran its horizon without one. */
        BEYOND_HORIZON,
        /** A sprint is under way. */
        SPRINTING,
        /** The reduced model is still running, over the plumbing's steps: {@link #computedYears} of the horizon so far. */
        COMPUTING
    }

    /** A style the decline passes through, from a time after now (s). */
    public record Phase(EruptionClassifier.Style style, double fromS) {}

    /**
     * An erupting conduit.
     *
     * @param remainingS time left (s); infinite where nothing ends it
     * @param lavaLengthM how far its lava runs on the slope at the vent before it cools to a stop (m); NaN without lava
     * @param pdcReachM how far its density currents run from the vent on the energy line ({@link #pdcReach}, m); NaN where
     *        nothing collapses
     * @param ends what ends it, in words
     */
    public record Erupting(String vent, Range remainingS, Range remainingM3, List<Phase> phases, Range columnM, Range lavaLengthM, Range pdcReachM,
                           String ends) {}

    /**
     * The next eruption.
     *
     * @param inS time until it (s)
     * @param ruptureS time until the next dike leaves a body (s)
     * @param x block x where it reaches the surface, by the path rule
     * @param flank whether that is away from the main vent
     * @param pdcReachM how far its density currents run from the vent on the energy line ({@link #pdcReach}, m); NaN where
     *        nothing collapses
     * @param turnedM elevation at which the path turns into a sill (m), NaN where it reaches the surface
     */
    public record Next(Range inS, double ruptureS, Range volumeM3, EruptionClassifier.Style style, Range columnM, Range lavaLengthM,
                       Range pdcReachM, int x, int z, boolean flank, double turnedM, String where) {}

    /** Cells close to failure in one place: the sector, mean depth below the ground (m), the highest load over strength, how many. */
    public record Zone(String place, double depthM, double ratio, int cells) {}

    /**
     * The least stable trial surface of one flank (products P22e): the compass flank, its factor of safety (Bishop's
     * simplified F; below 1 it fails), the volume of the mass above it (m³) and that mass's horizontal area (m²).
     */
    public record Flank(String place, double factorOfSafety, double volumeM3, double areaM2) {}

    private final double madeAtS;
    private final List<Erupting> erupting;
    private final Next next;
    private final Why why;
    private final List<Zone> zones;
    private final double computedYears;
    private List<Flank> flanks = List.of();

    private Forecast(double madeAtS, List<Erupting> erupting, Next next, Why why, List<Zone> zones) {
        this(madeAtS, erupting, next, why, zones, Double.NaN);
    }

    private Forecast(double madeAtS, List<Erupting> erupting, Next next, Why why, List<Zone> zones, double computedYears) {
        this.madeAtS = madeAtS;
        this.erupting = erupting;
        this.next = next;
        this.why = why;
        this.zones = zones;
        this.computedYears = computedYears;
    }

    /** While the model runs ({@link Why#COMPUTING}): the years of the horizon it has looked through; NaN otherwise. */
    public double computedYears() {
        return computedYears;
    }

    /** The volcano's age when it was made (s). */
    public double madeAtS() {
        return madeAtS;
    }

    public List<Erupting> erupting() {
        return erupting;
    }

    /** The next eruption, or null (erupting, or none expected: {@link #why}). */
    public Next next() {
        return next;
    }

    /** Why no eruption is expected; null when one is. */
    public Why why() {
        return why;
    }

    public List<Zone> zones() {
        return zones;
    }

    /** The flanks' least stable surfaces, least stable first; empty where no flank search has been applied. */
    public List<Flank> flanks() {
        return flanks;
    }

    /**
     * This forecast with the flanks' least stable surfaces (products P22e), sorted least stable first. The flank search
     * is the world's ({@code FlankStability}), not the plumbing's, so the caller adds them.
     */
    public Forecast withFlanks(List<Flank> flanks) {
        Forecast f = new Forecast(madeAtS, erupting, next, why, zones, computedYears);
        List<Flank> sorted = new ArrayList<>(flanks);
        sorted.sort((a, b) -> Double.compare(a.factorOfSafety(), b.factorOfSafety()));
        f.flanks = List.copyOf(sorted);
        return f;
    }

    // ---- making it ----

    /**
     * The forecast of a volcano under the world's lock: the erupting conduits and the reasons none can
     * come at once; the next eruption from the reduced model the plumbing runs over its steps
     * ({@link Plumbing#modelForecast}), {@link Why#COMPUTING} until it is done.
     *
     * @param vent only this vent's eruption, or null for every erupting vent
     */
    public static Forecast of(Plumbing p, String vent) {
        Forecast now = immediate(p, vent);
        return now != null ? now : p.modelForecast();
    }

    /** The whole forecast at once, the model run to its end on the caller's thread: for tests, never for a server's tick. */
    static Forecast now(Plumbing p, String vent) {
        Forecast now = immediate(p, vent, () -> zones(p));
        if (now != null) return now;
        Job job = new Job(p);
        job.step(p, StepBudget.unlimited());
        return job.result(p);
    }

    /**
     * What the forecast says without the reduced model: the erupting conduits, or why no eruption can
     * come. Null where the next eruption needs the model ({@link Job}). The stressed zones are the
     * plumbing's last ({@link Plumbing#stressedZones}): they are worked out again within the step
     * budget, not here.
     */
    static Forecast immediate(Plumbing p, String vent) {
        return immediate(p, vent, p::stressedZones);
    }

    private static Forecast immediate(Plumbing p, String vent, java.util.function.Supplier<List<Zone>> zonesOf) {
        p.ready();
        List<Erupting> now = new ArrayList<>();
        ScaleDomain domain = p.domain();
        for (ConduitState c : p.conduits()) {
            if (!c.system.erupting || vent != null && !vent.equals(c.vent)) continue;
            now.add(erupting(p, c, domain));
        }
        if (!now.isEmpty()) return new Forecast(p.ageS, List.copyOf(now), null, null, zonesOf.get());
        if (p.sprinting()) return new Forecast(p.ageS, List.of(), null, Why.SPRINTING, zonesOf.get());
        if (!p.enabled || p.dikesHeld()) return new Forecast(p.ageS, List.of(), null, Why.HELD, zonesOf.get());
        boolean atLimit = false, excess = false;
        for (Reservoir r : p.reservoirs()) {
            atLimit |= r.overpressurePa() >= r.ruptureLimitPa();
            excess |= r.excessM3 > 0;
        }
        if (!(p.siteSupplyM3PerS() > 0) && !atLimit) return new Forecast(p.ageS, List.of(), null, excess ? Why.PRESSURE_FALLING : Why.NO_SUPPLY, zonesOf.get());
        return null;
    }

    /**
     * The reduced model run for a forecast: up to {@link #HORIZON_YEARS} of it, which can take a good
     * part of a second, so it runs over the plumbing's steps within their budget ({@code Plumbing.step})
     * and the forecast says it is being made meanwhile. It counts the bodies' excess and takes nothing
     * from them, so the world goes on as it would while it runs.
     */
    static final class Job {
        final CoarseSprint model;
        /** After the model: the dike's path to the surface (if one erupts), then the stressed zones; each within the budget. */
        private Plumbing.PathWalk path;
        private Zones zones;

        Job(Plumbing p) {
            p.ready();
            model = new CoarseSprint(p, p.domain(), HORIZON_YEARS, false, false);
        }

        /** Runs the model, then the path and the zones, within the budget; true when all are done. */
        boolean step(Plumbing p, StepBudget work) {
            if (!model.finished && !model.run(work)) return false;
            if (model.atEruption) {
                if (path == null) path = p.new PathWalk(model.nextBaseM, model.nextStartPa);
                if (!path.step(work)) return false;
            }
            if (zones == null) zones = new Zones();
            return zones.step(p, work);
        }

        /** The forecast it made, dated from when the model read the volcano. Call once {@link #step} is done. */
        Forecast result(Plumbing p) {
            CoarseSprint m = model;
            if (!m.atEruption) {
                Why why = m.blocked || m.body.volumeM3 == 0 && locked(p) ? Why.LOCKED_UP : Why.BEYOND_HORIZON;
                return new Forecast(m.ageAtStartS, List.of(), null, why, zones.result());
            }
            return new Forecast(m.ageAtStartS, List.of(), next(p, m, path.result(), p.domain()), null, zones.result());
        }

        /**
         * The forecast while it runs: how far the model has looked ahead. The stressed zones are those
         * of the last forecast the model made ({@code last}, none if there is none): they are worked
         * out again when this one is done, not on every look while it runs.
         */
        Forecast computing(Plumbing p, Forecast last) {
            return new Forecast(p.ageS, List.of(), null, Why.COMPUTING, last != null ? last.zones() : List.of(), model.doneS / Plumbing.YEAR_S);
        }
    }

    /** Whether the volcano has bodies and every one is too crystalline to move. */
    private static boolean locked(Plumbing p) {
        List<Reservoir> own = p.reservoirs();
        if (own.isEmpty()) return false;
        for (Reservoir r : own) if (r.magma.crystalFraction() < p.lockUp()) return false;
        return true;
    }

    private static Next next(Plumbing p, CoarseSprint m, double[] path, ScaleDomain domain) {
        double factor = Plumbing.COARSE_VOLUME_FACTOR;
        VentOutput o = m.nextOutput;
        boolean turned = path[3] > 0;
        int x = (int) Math.floor(path[0]), z = (int) Math.floor(path[1]);
        double dx = x + 0.5 - (p.ventX + 0.5), dz = z + 0.5 - (p.ventZ + 0.5), off = Math.hypot(dx, dz);
        boolean flank = off > Plumbing.MAIN_VENT_BLOCKS;
        String where = turned ? String.format(Locale.ROOT, "the dike's path turns flat %.0f m down, under %s", p.site.crust.surfaceM() - path[2],
                flank ? place(dx, dz, off) : "the summit")
                : flank ? String.format(Locale.ROOT, "a flank vent %.0f blocks %s of the main vent", off, compass(dx, dz)) : "the main vent";
        double ground = domain != null ? p.world.surfaceM(domain, x, z) : Double.NaN;
        if (!(ground == ground)) ground = p.site.crust.surfaceM();
        return new Next(Range.factor(m.doneS, factor), m.firstPulseS, Range.factor(m.nextVolumeM3, factor), EruptionClassifier.style(o),
                column(o), lava(p, m.nextMagma, o.lavaAndHotFallM3PerS(), 2 * m.nextConduit.radiusM(), x, z, domain),
                turned ? Range.NONE : pdcReach(o, p.config.clastDensityKgPerM3, slope(p, x, z), ground), x, z, flank, turned ? path[2] : Double.NaN, where);
    }

    private static Erupting erupting(Plumbing p, ConduitState c, ScaleDomain domain) {
        double factor = Plumbing.COARSE_VOLUME_FACTOR;
        MagmaFeed f = c.feed();
        Magma magma = f.magma();
        VentEnvironment env = p.environment(c, domain);
        ConduitInput in = new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, p.config, c.fissure());
        VentOutput now = Conduit.solve(in, magma, c.overpressurePa(), env);
        double sin = slope(p, c.ventX, c.ventZ), ventM = domain != null ? domain.scale.elevationM(c.ventY + 1) : p.site.crust.surfaceM();
        double clasts = p.config.clastDensityKgPerM3;
        if (c.manual != null) {
            return new Erupting(c.vent, new Range(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY), Range.NONE,
                    List.of(new Phase(EruptionClassifier.style(now), 0)), column(now), lava(p, magma, now.lavaAndHotFallM3PerS(), 2 * c.radiusM, c.ventX, c.ventZ, domain),
                    pdcReach(now, clasts, sin, ventM), "nothing: a user holds it (manual) until stop");
        }
        double start = c.overpressurePa(), capacity = f.capacityM3PerPa();
        // the source's supply is its own inflow already (Plumbing sets it each step), as the integrator takes it
        double recharge = f.inflowM3PerS() + (f instanceof Reservoir r ? r.heldSupplyM3PerS : 0);
        // the decline the integrator runs from now, ended as it ends it at the age the conduit then has
        double crustAge = c.system.crustAgeS;
        Decline d = Decline.followed(in, magma, env, start, c.ageS(), capacity, recharge, crustAge);
        Decline.End ending = d.end(capacity, recharge, crustAge);
        double end = Math.min(start, ending.endPa());
        // the styles on the way down, at the decline's own samples, from the top: t(P) = C ∫ dP / (Q − q). The flow at every
        // sample; the column (tens of µs a solve) at every STRIDE-th, and between two that differ, bisected to where it changes
        int n = Decline.SAMPLES;
        double[] pa = new double[n], at = new double[n];
        int m = 0;
        boolean endless = false;
        double t = 0;
        // down to the sample it ends in (the crust ends it within one), its time the end's
        for (int i = n - 1; i >= 0 && i >= ending.lowest(); i--) {
            if (!(d.sampleWidthPa(i) > 0)) continue;
            pa[m] = d.samplePa(i);
            double q = d.sampleFlowM3PerS(i) - recharge;
            if (!(q > 0)) break; // the recharge holds it up here: for good, or until the conduit has cooled (the end says which)
            t += capacity * d.sampleWidthPa(i) / q;
            at[m++] = Math.min(t, ending.durationS());
        }
        endless = ending.endless();
        if (!endless) t = ending.durationS();
        pa = java.util.Arrays.copyOf(pa, m);
        Sampled sampled = new Sampled(in, magma, env, pa);
        VentOutput peak = now;
        ArrayList<Phase> phases = new ArrayList<>();
        EruptionClassifier.Style last = EruptionClassifier.style(now);
        if (last != null) phases.add(new Phase(last, 0));
        int prev = -1;
        for (int k = 0; k < m; k = k + STRIDE < m || k == m - 1 ? k + STRIDE : m - 1) {
            EruptionClassifier.Style here = sampled.style(k);
            if (here != null && here != last) {
                // the first sample after prev where the style is no longer the last one: bisected between the two solved
                int lo = prev, hi = k;
                while (hi - lo > 1) {
                    int mid = (lo + hi) >>> 1;
                    EruptionClassifier.Style s = sampled.style(mid);
                    if (s != null && s != last) hi = mid;
                    else lo = mid;
                }
                EruptionClassifier.Style first = sampled.style(hi);
                phases.add(new Phase(first, at[hi]));
                last = first;
                if (first != here) {
                    phases.add(new Phase(here, at[k]));
                    last = here;
                }
            }
            prev = k;
            if (k == m - 1) break;
        }
        // the farthest-running collapse on the way down: the hazard the reach is given for
        VentOutput collapse = now;
        double farthest = reachMid(now, clasts, sin, ventM);
        for (VentOutput o : sampled.solved()) {
            if (o.plumeHeightM > peak.plumeHeightM) peak = o;
            double r = reachMid(o, clasts, sin, ventM);
            if (r > farthest || !(farthest == farthest) && r == r) {
                farthest = r;
                collapse = o;
            }
        }
        String ends;
        Range remaining, volume;
        if (c.guidedStyle != null && Double.isInfinite(c.guidedTargetS)) {
            endless = true;
            ends = c.repeats() ? "nothing: it repeats each time the feed breaks the plug, until stop" : "nothing: it is held steady until stop";
        } else if (endless) {
            ends = "nothing while the supply lasts: the recharge keeps up with the flow";
        } else {
            VentOutput below = Conduit.solve(in, magma, end - Math.max(1, 1e-6 * Math.abs(end)), env);
            boolean cooled = c.ageS() + t >= in.freezingAgeS();
            boolean freezes = below.drainM3PerS > 0 && cooled && below.ascentSpeedMPerS < in.freezingSpeedMPerS();
            ends = ending.crusted() ? "the vent crusting over: the flow brings less heat than its crust loses"
                    : freezes ? "the conduit freezing: the flow becomes too slow to keep it molten" : "the pressure being spent";
            if (f instanceof Reservoir r && r.heldSupplyM3PerS > 0 && c.guidedStyle != null) ends += "; the held recharge ends with it";
        }
        if (endless) {
            remaining = new Range(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY);
            volume = Range.NONE;
        } else {
            remaining = Range.factor(t, factor);
            volume = Range.factor(Math.max(0, capacity * (start - end) + recharge * t), factor);
        }
        return new Erupting(c.vent, remaining, volume, List.copyOf(phases), column(peak), lava(p, magma, now.lavaAndHotFallM3PerS(), 2 * c.radiusM, c.ventX, c.ventZ, domain),
                pdcReach(collapse, clasts, sin, ventM), ends);
    }

    /**
     * Decline samples between two whose columns were solved; a style change between them is found by
     * bisection (numerical: a change and back within 8 of 128 samples is not seen; the peak column is the
     * highest of those solved).
     */
    static final int STRIDE = 8;

    /** The decline's samples, their outputs with the column solved only when asked for. */
    private static final class Sampled {
        final ConduitInput in;
        final Magma magma;
        final VentEnvironment env;
        final double[] pa;
        final VentOutput[] out;

        Sampled(ConduitInput in, Magma magma, VentEnvironment env, double[] pa) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.pa = pa;
            this.out = new VentOutput[pa.length];
        }

        EruptionClassifier.Style style(int k) {
            VentOutput o = out[k];
            if (o == null) out[k] = o = Conduit.solve(in, magma, pa[k], env);
            return o.massRateKgPerS > 0 ? EruptionClassifier.style(o) : null;
        }

        List<VentOutput> solved() {
            ArrayList<VentOutput> list = new ArrayList<>();
            for (VentOutput o : out) if (o != null) list.add(o);
            return list;
        }
    }

    /**
     * The column's top over the mass-rate range: the column model ({@link Column}) solved again at the
     * output's source scaled down and up by the volume factor, under the same air; the lowest and highest
     * tops bound it (a heavier source can collapse lower).
     */
    private static Range column(VentOutput o) {
        if (o == null || o.column == null || !(o.plumeHeightM > 0)) return new Range(0, 0, 0);
        double factor = Plumbing.COARSE_VOLUME_FACTOR;
        Column.Result lo = Column.rescaled(o.column, 1 / factor), hi = Column.rescaled(o.column, factor);
        double a = lo == null ? 0 : lo.topM(), b = hi == null ? 0 : hi.topM();
        return new Range(Math.min(a, b), o.plumeHeightM, Math.max(Math.max(a, b), o.plumeHeightM));
    }

    /** The cooling-limited length of the lava (m) over the flux range, in a channel as wide as the vent; NaN without lava. */
    private static Range lava(Plumbing p, Magma magma, double fluxM3PerS, double ventWidthM, int x, int z, ScaleDomain domain) {
        if (magma == null || !(fluxM3PerS > 0)) return Range.NONE;
        double slope = slope(p, x, z), factor = Plumbing.COARSE_VOLUME_FACTOR;
        double eta = LavaRheology.viscosityPaS(magma.temperatureC(), magma.silicaWt(), magma.crystalFraction()), rho = magma.density();
        return new Range(lavaLengthM(fluxM3PerS / factor, eta, rho, slope, ventWidthM), lavaLengthM(fluxM3PerS, eta, rho, slope, ventWidthM),
                lavaLengthM(fluxM3PerS * factor, eta, rho, slope, ventWidthM));
    }

    /**
     * The length at which a lava flow stops by cooling (m), by the Graetz criterion of Pinkerton &amp;
     * Wilson (1994): the flow advances until Gz = u d_e² / (κ L) falls to {@link #LAVA_CRITICAL_GRAETZ}, so
     * L = u d_e² / (κ Gz_c), with d_e the hydraulic diameter 4 w d / (w + 2 d) of an open channel. The
     * channel is as wide as the vent (flagged: it does not widen down the flow), and its depth carries
     * the flux at the speed of a Newtonian sheet, u = ρ g sin α d² / (3 η) (Jeffreys 1925), so
     * d = (3 η Q / (ρ g sin α w))^(1/3). On flat ground the lava piles up at the vent: 0.
     */
    public static double lavaLengthM(double fluxM3PerS, double viscosityPaS, double densityKgPerM3, double sinSlope, double widthM) {
        if (!(fluxM3PerS > 0) || !(widthM > 0)) return Double.NaN;
        if (!(sinSlope > 0)) return 0;
        double d = Math.cbrt(3 * viscosityPaS * fluxM3PerS / (densityKgPerM3 * Magma.GRAVITY * sinSlope * widthM));
        double u = fluxM3PerS / (widthM * d), de = 4 * widthM * d / (widthM + 2 * d);
        return u * de * de / (LAVA_DIFFUSIVITY * LAVA_CRITICAL_GRAETZ);
    }

    /**
     * How far a dense current of an output's collapse runs from the vent (m), on the energy line
     * ({@link DenseCurrent#reachM}): it falls from the column's collapse height (0 for the dome-collapse shortcut,
     * which slumps from the vent) and runs at the ΔH/L of a flow of one release phase's collapse
     * ({@link Tephra#PHASE_S} of {@link VentOutput#pdcSolidsKgPerS} as bulk deposit, {@link DenseCurrent#heightOverLength}),
     * over ground that falls away at the vent's slope ({@code sinSlope}) down to the datum ({@code ventM}, the vent's
     * height above it). Over the mass-rate range: the column solved again at the source scaled down and up by the volume
     * factor, as {@link #column}, the collapse scaled with it (flag: its share is held). {@link Range#NONE} where nothing
     * collapses; a low end of 0 where the lighter source no longer collapses and the dome does not either.
     */
    static Range pdcReach(VentOutput o, double clastDensity, double sinSlope, double ventM) {
        double mid = reachMid(o, clastDensity, sinSlope, ventM);
        if (!(mid == mid)) return Range.NONE;
        double factor = Plumbing.COARSE_VOLUME_FACTOR;
        double a = reachScaled(o, 1 / factor, clastDensity, sinSlope, ventM), b = reachScaled(o, factor, clastDensity, sinSlope, ventM);
        return new Range(Math.min(mid, Math.min(a, b)), mid, Math.max(mid, Math.max(a, b)));
    }

    /** The reach of an output's collapse as it is; NaN where nothing collapses. */
    private static double reachMid(VentOutput o, double clastDensity, double sinSlope, double ventM) {
        if (o == null || !(o.pdcSolidsKgPerS() > 0)) return Double.NaN;
        double height = o.column != null ? o.column.collapseM() : 0;
        return reach(height, o.pdcSolidsKgPerS(), clastDensity, sinSlope, ventM);
    }

    /** The reach with the source's mass rates scaled by {@code k}: the column solved again, the collapse scaled with it. */
    private static double reachScaled(VentOutput o, double k, double clastDensity, double sinSlope, double ventM) {
        double dome = Math.max(0, o.domeCollapseKgPerS), column = o.pdcSolidsKgPerS() - dome;
        Column.Result r = o.column != null && column > 0 ? Column.rescaled(o.column, k) : null;
        boolean collapses = r != null && r.collapseShare() > 0;
        double solids = k * (dome + (collapses ? column : 0));
        if (!(solids > 0)) return 0;
        return reach(collapses ? r.collapseM() : 0, solids, clastDensity, sinSlope, ventM);
    }

    private static double reach(double collapseM, double solidsKgPerS, double clastDensity, double sinSlope, double ventM) {
        double volume = solidsKgPerS * Tephra.PHASE_S / DenseCurrent.bulkDensity(clastDensity);
        return DenseCurrent.reachM(collapseM, DenseCurrent.heightOverLength(volume), sinSlope, ventM);
    }

    /** Sine of the steepest descent from a column over {@link #SLOPE_BLOCKS}, on the ground as the terrain model knows it; 0 where it does not. */
    static double slope(Plumbing p, int x, int z) {
        double s = p.world.terrain.sinDescent(x, z, SLOPE_BLOCKS);
        return s == s ? s : 0;
    }

    /** The tracked cells closest to failure, as load over strength now, grouped by where they are around the main vent: at once. */
    static List<Zone> zones(Plumbing p) {
        Zones z = new Zones();
        z.step(p, StepBudget.unlimited());
        return z.result();
    }

    /**
     * The stressed zones worked out within a step budget: the candidates are taken at once (a bounded
     * heap over the tracked cells, {@code Seismicity.closest}), then each one's load is worked out in
     * turn, one per budget sample, and the zones are made when the last is done.
     */
    static final class Zones {
        private List<int[]> candidates;
        private int next;
        private final List<String> names = new ArrayList<>();
        private final List<double[]> sums = new ArrayList<>(); // depth sum, highest ratio, count
        private List<Zone> result;

        /** True when the zones are made. */
        boolean step(Plumbing p, StepBudget work) {
            if (result != null) return true;
            ScaleDomain domain = p.domain();
            if (domain == null) {
                result = List.of();
                return true;
            }
            if (candidates == null) {
                if (work.spent()) return false;
                candidates = p.closestCells(ZONE_CANDIDATES);
                work.work(StepBudget.SAMPLE);
            }
            while (next < candidates.size()) {
                if (work.spent()) return false;
                add(p, domain, candidates.get(next++));
                work.work(StepBudget.SAMPLE); // a stress load and a ground lookup: tens of microseconds
            }
            List<Zone> zones = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                double[] sum = sums.get(i);
                zones.add(new Zone(names.get(i), sum[0] / sum[2], sum[1], (int) sum[2]));
            }
            zones.sort((a, b) -> Double.compare(b.ratio(), a.ratio()));
            result = List.copyOf(zones.subList(0, Math.min(ZONES, zones.size())));
            return true;
        }

        List<Zone> result() {
            return result;
        }

        private void add(Plumbing p, ScaleDomain domain, int[] cell) {
            Seismicity.Load load = p.stressAt(cell[0], cell[1], cell[2]);
            if (load == null || !(load.ratio() == load.ratio())) return;
            int size = 1 << domain.grid.shift;
            double cx = cell[0] + size / 2.0, cz = cell[2] + size / 2.0, dx = cx - (p.ventX + 0.5), dz = cz - (p.ventZ + 0.5);
            String place = place(dx, dz, Math.hypot(dx, dz));
            double ground = p.world.surfaceM(domain, (int) Math.floor(cx), (int) Math.floor(cz));
            if (!(ground == ground)) ground = p.site.crust.surfaceM();
            double depth = ground - domain.scale.elevationM(cell[1] + 0.5);
            int at = names.indexOf(place);
            if (at < 0) {
                names.add(place);
                sums.add(new double[] {0, 0, 0});
                at = names.size() - 1;
            }
            double[] sum = sums.get(at);
            sum[0] += depth;
            sum[1] = Math.max(sum[1], load.ratio());
            sum[2]++;
        }
    }

    /** "under the summit" within the main vent's reach ({@link Plumbing#MAIN_VENT_BLOCKS}), else the compass flank. */
    static String place(double dx, double dz, double distance) {
        return distance <= Plumbing.MAIN_VENT_BLOCKS ? "under the summit" : compass(dx, dz) + " flank";
    }

    /** Compass name of a horizontal direction in blocks (north is −z). */
    static String compass(double dx, double dz) {
        String[] names = {"south", "south-west", "west", "north-west", "north", "north-east", "east", "south-east"};
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        return names[(int) Math.floorMod(Math.round(yaw / 45), 8)];
    }

    // ---- text ----

    /** Times as the replies give them: a range of durations. */
    public static String span(Range r) {
        if (Double.isInfinite(r.mid())) return "no end";
        return Durations.text(r.low()) + " to " + Durations.text(r.high());
    }

    /** The one line the inspect tool shows, counted from {@code nowS} (the volcano's age now). */
    public String line(double nowS) {
        double since = nowS - madeAtS;
        if (!erupting.isEmpty()) {
            Erupting e = erupting.getFirst();
            if (Double.isInfinite(e.remainingS().mid())) return "erupting at " + e.vent() + ", no end in sight" + currents(e.pdcReachM());
            return "erupting at " + e.vent() + ", ends in " + Durations.text(Math.max(0, e.remainingS().low() - since)) + " to "
                    + Durations.text(Math.max(0, e.remainingS().high() - since)) + currents(e.pdcReachM());
        }
        if (next != null) {
            double low = next.inS().low() - since, high = next.inS().high() - since;
            return (low > 0 ? "eruption in " + Durations.text(low) + " to " + Durations.text(high) : "eruption due, within " + Durations.text(high))
                    + " at " + next.where() + currents(next.pdcReachM());
        }
        if (why == Why.COMPUTING) return String.format(Locale.ROOT, "being made, %.0f of %.0f years looked at", computedYears, HORIZON_YEARS);
        return "no eruption: " + reason(why);
    }

    /** "; density currents reach 1.2 to 3.4 km" where a collapse is forecast, else "". */
    public static String currents(Range reachM) {
        if (!(reachM.mid() == reachM.mid())) return "";
        return "; density currents reach " + distance(reachM.low()) + " to " + distance(reachM.high());
    }

    /** A distance as m below a kilometre, else km. */
    public static String distance(double m) {
        return m < 1000 ? String.format(Locale.ROOT, "%.0f m", m) : String.format(Locale.ROOT, "%.1f km", m / 1000);
    }

    public static String reason(Why why) {
        return switch (why) {
            case NO_SUPPLY -> "no supply";
            case PRESSURE_FALLING -> "no supply, and the pressure is falling";
            case LOCKED_UP -> "the magma is locked up";
            case HELD -> "dikes are held (mode or hold)";
            case BEYOND_HORIZON -> String.format(Locale.ROOT, "none within %.0f years", HORIZON_YEARS);
            case SPRINTING -> "a sprint is under way";
            case COMPUTING -> "the model is still running";
        };
    }
}
