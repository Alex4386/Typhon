package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.EruptionClassifier.Cause;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;

/**
 * Works a requested eruption style backwards to a configuration under which the conduit physics
 * gives that style. Nothing is forced: the forward model is {@link Conduit#solve} at steady state and
 * the classifier's own rule, so the solver and the observer cannot disagree. Deterministic: a coarse
 * scan of the admissible box, then a pattern search around the best point; no random numbers.
 */
public final class StyleSolver {
    private StyleSolver() {}

    /** What {@link #solve} returns. */
    public sealed interface Result permits StyleSolution, Infeasible {}

    /**
     * @param margin distance to the nearest style boundary in normalised parameters (0 on a boundary)
     * @param predicted the steady output of that configuration
     */
    public record StyleSolution(Magma magma, double overpressurePa, double fluxM3PerS, double radiusM, double margin,
                                VentOutput predicted, String notes) implements Result {}

    /** @param needed what would have to be different for the style to exist here */
    public record Infeasible(String reason, String needed) implements Result {}

    /**
     * The conduit the style has to come out of, and what bounds the search.
     *
     * @param maxOverpressurePa the wall's rupture limit
     * @param fixedMagma true keeps {@code start} as it is and solves for overpressure and radius only (a real reservoir)
     * @param fixedWater true keeps the water of {@code start} (the vent's {@code magma.water}, or the site's {@code source.water}),
     *                   within what dissolves at the feed; the solver then chooses only silica, crystals, overpressure and
     *                   radius ({@code guided.water magma}). False lets it choose the water too, as it chooses the rest
     * @param fissure the slots of the fissure the vent opens as, or null for a pipe: the radius searched for is the pipe of
     *                their conductance, and the conduit solves the slots ({@link ConduitInput})
     * @param ageS how long the conduit will have held magma when the eruption solved for ends (s): the radius has to stay
     *             open that long, on the freezing speed of that age ({@link ConduitInput#freezingSpeedMPerS(double)}), as the
     *             runtime stops it, pipe or fissure. Infinite for an eruption with no end in view: the steady freezing speed
     */
    public record Conditions(double lengthM, double crustDensityKgPerM3, ConduitConfig config, double maxOverpressurePa,
                             boolean fixedMagma, boolean fixedWater, Fissure fissure, double ageS) {
        /** The water free where the rest of the magma is. */
        public Conditions(double lengthM, double crustDensityKgPerM3, ConduitConfig config, double maxOverpressurePa, boolean fixedMagma,
                          Fissure fissure, double ageS) {
            this(lengthM, crustDensityKgPerM3, config, maxOverpressurePa, fixedMagma, fixedMagma, fissure, ageS);
        }

        /** A conduit held to the steady freezing speed. */
        public Conditions(double lengthM, double crustDensityKgPerM3, ConduitConfig config, double maxOverpressurePa, boolean fixedMagma,
                          Fissure fissure) {
            this(lengthM, crustDensityKgPerM3, config, maxOverpressurePa, fixedMagma, fissure, Double.POSITIVE_INFINITY);
        }

        /** A pipe. */
        public Conditions(double lengthM, double crustDensityKgPerM3, ConduitConfig config, double maxOverpressurePa, boolean fixedMagma) {
            this(lengthM, crustDensityKgPerM3, config, maxOverpressurePa, fixedMagma, null);
        }
    }

    private static final double HOUR_S = 3600, DAY_S = 86400;

    /**
     * How long an eruption of a style typically lasts (s), when a user gives no duration: the
     * geometric middle of the range reported for it. Hawaiian episodes run hours to days (Wolfe et al.
     * 1987, Pu'u 'O'o episodes), Strombolian phases hours to days (Rosi et al. 2013), a Vulcanian
     * explosion minutes to hours (Morrissey & Mastin 2000), a Plinian phase hours to a day (Carey &
     * Sigurdsson 1989; Cioni et al. 2015), Pelean dome collapse weeks to months (Mt Pelée 1902), dome
     * growth months to years (Sherrod et al. 2008). A Surtseyan phase weeks to months: Surtsey's explosive phase ran about five
     * months from November 1963 (Thorarinsson 1967, **verify**); about 30 days.
     */
    public static double typicalDurationS(Style style) {
        return switch (style) {
            case HAWAIIAN -> 2 * DAY_S;
            case STROMBOLIAN -> DAY_S;
            case VULCANIAN -> HOUR_S;
            case PLINIAN -> 12 * HOUR_S;
            case PELEAN -> 30 * DAY_S;
            case LAVA_DOME -> 365 * DAY_S;
            case SURTSEYAN -> 30 * DAY_S;
        };
    }

    /**
     * Whether a style is transient by nature and has no steady state to hold: a Vulcanian eruption is
     * a train of discrete explosions as a plug fails (Morrissey & Mastin 2000), a Plinian one drains
     * its reservoir in hours (Cioni et al. 2015). An indefinite request for one repeats instead.
     */
    public static boolean transientStyle(Style style) {
        return style == Style.VULCANIAN || style == Style.PLINIAN;
    }

    /**
     * Time between two eruptions of a repeating transient style (s): Vulcanian explosions came every
     * 3 to 30 hours at Soufrière Hills in 1997 (Druitt et al. 2002), about 10 h; for Plinian phases no
     * such series exists, and ten times the phase's typical duration is used (a closure, flagged).
     */
    public static double repeatIntervalS(Style style) {
        return style == Style.VULCANIAN ? 10 * HOUR_S : 10 * typicalDurationS(style);
    }

    /**
     * The mass rates observed for a style (kg/s), low and high: without a given intensity the solver
     * aims inside this range, centred on its geometric middle. Hawaiian from effusion to fountaining, 1e3 to 1e6 (Houghton &
     * Gonnermann 2008; verify). Strombolian to violent Strombolian, 1e2 to 1e5 (Houghton & Gonnermann
     * 2008; Mastin et al. 2009 type M1, 5e3; verify). Vulcanian explosions, 1e5 to 1e7 (Morrissey &
     * Mastin 2000; Mastin et al. 2009; verify). Plinian columns, 1e6 to 1e9 (Carey & Sigurdsson 1989;
     * verify). Pelean, vigorous dome growth that collapses, 4 to 40 m³/s of dense lava at 2600 kg/m³
     * (Soufrière Hills 1997, Sparks et al. 1998; verify). Dome growth, 0.5 to 6 m³/s (Mount St Helens
     * 2004–2006, Sherrod et al. 2008) at 2600 kg/m³. Surtseyan, 1e4 to 1e6: about 1e5 at Surtsey, its tephra over its
     * explosive phase (Thorarinsson 1967, **verify**; an estimate, flagged).
     */
    public static double[] observedMassRateKgPerS(Style style) {
        return switch (style) {
            case HAWAIIAN -> new double[] {1e3, 1e6};
            case STROMBOLIAN -> new double[] {1e2, 1e5};
            case VULCANIAN -> new double[] {1e5, 1e7};
            case PLINIAN -> new double[] {1e6, 1e9};
            case PELEAN -> new double[] {4 * DOME_DENSITY, 40 * DOME_DENSITY};
            case LAVA_DOME -> new double[] {0.5 * DOME_DENSITY, 6 * DOME_DENSITY};
            case SURTSEYAN -> new double[] {1e4, 1e6};
        };
    }

    /** Dense dome lava (kg/m³), for the dome rows above. */
    private static final double DOME_DENSITY = 2600;

    /** The mass rate aimed at without a given intensity: √(low × high) of {@link #observedMassRateKgPerS}. */
    public static double defaultIntensityKgPerS(Style style) {
        double[] range = observedMassRateKgPerS(style);
        return Math.sqrt(range[0] * range[1]);
    }

    private static final double[] SILICA = {48, 52, 56, 60, 64, 68, 72, 76};
    private static final double[] WATER = {0.1, 0.3, 0.6, 1, 2, 3, 4, 6};
    private static final double[] MELT = {1, 0.85, 0.7, 0.55};
    private static final double[] PRESSURE = {0.03, 0.1, 0.3, 0.6, 1};
    private static final double[] RADIUS = {1, 2, 4, 8, 15, 25, 50};
    /** How strongly the departure from the start configuration breaks ties between equal margins. */
    private static final double TIE = 1e-3;

    private static final class Point {
        double silica, water, melt, pressure, radius, score = Double.NEGATIVE_INFINITY, margin;
        VentOutput out;
        Magma magma;

        Point copy() {
            Point p = new Point();
            p.silica = silica;
            p.water = water;
            p.melt = melt;
            p.pressure = pressure;
            p.radius = radius;
            return p;
        }
    }

    /**
     * @param cause null for any; phreatomagmatic needs water at the vent or an aquifer inflow
     * @param intensityKgPerS wanted mass rate, or NaN to aim inside the style's observed range
     *     ({@link #defaultIntensityKgPerS}), as near as the style allows here
     * @param start the configuration to stay close to (the vent's magma nodes, or the reservoir's magma)
     */
    public static Result solve(Style target, Cause cause, double intensityKgPerS, VentEnvironment env, Conditions at, Magma start) {
        boolean wet = env.wet();
        if (cause == Cause.PHREATOMAGMATIC && !wet)
            return new Infeasible("no water reaches this vent", "standing water over the vent, or groundwater entering the conduit");
        if (target == Style.SURTSEYAN && !(env.waterDepthM() > 0))
            return new Infeasible("no water stands over this vent", "a vent under standing water, shallow enough for its jet to reach the surface");
        Point best = null, nearest = null;
        double startMelt = 1 - Math.clamp(start.crystalFraction(), 0, 1);
        double[] silicas = at.fixedMagma() ? new double[] {start.silicaWt()} : SILICA;
        double[] waters = at.fixedMagma() || at.fixedWater() ? new double[] {start.waterWt()} : WATER;
        double[] melts = at.fixedMagma() ? new double[] {startMelt} : MELT;
        for (double silica : silicas) {
            for (double water : waters) {
                for (double melt : melts) {
                    for (double pressure : PRESSURE) {
                        for (double radius : RADIUS) {
                            Point p = new Point();
                            p.silica = silica;
                            p.water = water;
                            p.melt = melt;
                            p.pressure = pressure * at.maxOverpressurePa();
                            p.radius = radius;
                            evaluate(p, target, cause, intensityKgPerS, env, at, start);
                            if (p.score > Double.NEGATIVE_INFINITY && (best == null || p.score > best.score)) best = p;
                            if (p.out != null && (nearest == null || p.out.massRateKgPerS > nearest.out.massRateKgPerS)) nearest = p;
                        }
                    }
                }
            }
        }
        if (best == null) {
            // the strongest flow found, with its column, for the answer
            if (nearest != null) Conduit.column(nearest.out, env.air(), at.config());
            return infeasible(target, cause, nearest, at);
        }
        // pattern search: each unknown in turn, the step halved when no neighbour is better
        double[] step = {2, 0.5, 0.08, 0.15, 0.3}; // silica wt%, water (relative), melt share, pressure (relative), radius (relative)
        for (int round = 0; round < 24; round++) {
            boolean improved = false;
            for (int k = at.fixedMagma() ? 3 : 0; k < 5; k++) {
                if (k == 1 && at.fixedWater()) continue;
                for (int sign = -1; sign <= 1; sign += 2) {
                    Point p = best.copy();
                    switch (k) {
                        case 0 -> p.silica = Math.clamp(p.silica + sign * step[0], 45, 77);
                        case 1 -> p.water = Math.clamp(p.water * (1 + sign * step[1]), 0.01, 8);
                        case 2 -> p.melt = Math.clamp(p.melt + sign * step[2], 0.45, 1);
                        case 3 -> p.pressure = Math.clamp(p.pressure * (1 + sign * step[3]), 1e4, at.maxOverpressurePa());
                        default -> p.radius = Math.clamp(p.radius * (1 + sign * step[4]), 0.5, 100);
                    }
                    evaluate(p, target, cause, intensityKgPerS, env, at, start);
                    if (p.score > best.score) {
                        best = p;
                        improved = true;
                    }
                }
            }
            if (!improved) for (int k = 0; k < step.length; k++) step[k] /= 2;
        }
        String notes = String.format("%.1f wt%% SiO2, %.0f C, %.2f wt%% H2O, %.0f%% crystals, %.1f MPa over lithostatic, radius %.1f m",
                best.magma.silicaWt(), best.magma.temperatureC(), best.magma.waterWt(), best.magma.crystalFraction() * 100,
                best.pressure / 1e6, best.radius);
        return new StyleSolution(best.magma, best.pressure, best.out.drainM3PerS, best.radius, best.margin, best.out, notes);
    }

    /**
     * The aquifer inflows over which a solved configuration keeps its outcome, the surroundings being
     * otherwise those it was solved for: a result stays valid while the inflow it meets has moved less
     * than what would change its style (or, where one was asked for, its cause). The water standing over
     * the vent and the air are not given a range: they are compared exactly (they change in steps of a
     * block or of the weather, not by a drift).
     */
    public record Holds(VentEnvironment env, double minAquiferKgPerS, double maxAquiferKgPerS) {
        /** Whether the configuration keeps its outcome in the surroundings {@code now}. */
        public boolean covers(VentEnvironment now) {
            if (now == null || now.waterDepthM() != env.waterDepthM() || now.weirHeadM() != env.weirHeadM() || !now.air().equals(env.air())) return false;
            double q = Math.max(0, now.aquiferInflowKgPerS());
            return q >= minAquiferKgPerS && q <= maxAquiferKgPerS;
        }
    }

    /**
     * How far the aquifer inflow can move before a configuration solved for {@code target} in {@code env}
     * gives another style. The inflow enters the forward model only as water mixed with the erupted magma,
     * whose own rate it does not change; the scale it is measured on is the inflow of peak explosivity,
     * the erupted mass rate times the ratio of most work for this magma ({@link Conduit#optimalWaterRatio}, {@link MagmaWater}). On x = ln(inflow + that scale)
     * the range is widened in steps that double from {@link Column#BUCKET}, the relative resolution the
     * column tells its inputs apart at, until the style changes, then bisected down to that resolution.
     * Upwards it is open once the water is past its peak (ratio above twice the optimum, where the wet
     * share and the water it carries up only fall) and both are below that resolution of the mass rate:
     * more water no longer registers. Points between those checked are taken to keep the style (flagged:
     * a change narrower than the step between them is not seen). Costs some tens of conduit and column
     * solves: for a worker.
     *
     * @param cause the cause the configuration was solved for, or null for any
     */
    public static Holds holds(Style target, Cause cause, ConduitInput in, Magma m, double overpressurePa, VentEnvironment env) {
        double q0 = Math.max(0, env.aquiferInflowKgPerS());
        VentOutput dry = Conduit.flow(in, m, overpressurePa, env);
        double optimum = Conduit.optimalWaterRatio(in, m, overpressurePa, env);
        double scale = dry.massRateKgPerS * optimum;
        VentOutput at = Conduit.solve(in, m, overpressurePa, env);
        if (!(scale > 0) || !keeps(at, target, cause)) return new Holds(env, q0, q0);
        return new Holds(env, edge(-1, q0, scale, optimum, target, cause, in, m, overpressurePa, env),
                edge(1, q0, scale, optimum, target, cause, in, m, overpressurePa, env));
    }

    private static boolean keeps(VentOutput o, Style target, Cause cause) {
        if (EruptionClassifier.style(o) != target) return false;
        return cause == null || (o.wetKgPerS >= 0.5 * o.massRateKgPerS ? Cause.PHREATOMAGMATIC : Cause.MAGMATIC) == cause;
    }

    /** The last inflow on one side of {@code q0} (sign −1 below, +1 above) at which the style holds; 0 or +∞ where it holds to the end. */
    private static double edge(int sign, double q0, double scale, double optimum, Style target, Cause cause, ConduitInput in, Magma m,
                               double overpressurePa, VentEnvironment env) {
        double x0 = Math.log(q0 + scale), floor = Math.log(scale), good = x0, bad = Double.NaN;
        if (sign < 0 && q0 == 0) return 0;
        // 2^k Column.BUCKET: past k = 60 the step exceeds any inflow a double holds (it is a guard, never reached)
        for (int k = 0; k <= 60; k++) {
            double x = x0 + sign * Column.BUCKET * Math.scalb(1.0, k);
            if (sign < 0) x = Math.max(x, floor);
            double q = Math.max(0, Math.exp(x) - scale);
            VentOutput o = Conduit.solve(in, m, overpressurePa, env.withAquifer(q));
            if (!keeps(o, target, cause)) {
                bad = x;
                break;
            }
            good = x;
            if (sign < 0 && x == floor) return 0;
            if (sign > 0 && o.waterMagmaRatio > 2 * optimum && o.wetKgPerS < Column.BUCKET * o.massRateKgPerS
                    && o.columnWaterKgPerS < Column.BUCKET * o.massRateKgPerS) return Double.POSITIVE_INFINITY;
        }
        if (bad != bad) return side(sign, q0, good, scale);
        while (Math.abs(bad - good) > Column.BUCKET) {
            double x = 0.5 * (good + bad), q = Math.max(0, Math.exp(x) - scale);
            if (keeps(Conduit.solve(in, m, overpressurePa, env.withAquifer(q)), target, cause)) good = x;
            else bad = x;
        }
        return side(sign, q0, good, scale);
    }

    /** The inflow at x on one side of q0, never across it by rounding. */
    private static double side(int sign, double q0, double x, double scale) {
        double q = Math.max(0, Math.exp(x) - scale);
        return sign < 0 ? Math.min(q0, q) : Math.max(q0, q);
    }

    /** Scores one configuration: its margin inside the target style, less a small price for leaving the start; −∞ outside the style or the box. */
    private static void evaluate(Point p, Style target, Cause cause, double intensity, VentEnvironment env, Conditions at, Magma start) {
        double lithostatic = at.config().atmosphericPressurePa + at.crustDensityKgPerM3() * Magma.GRAVITY * at.lengthM();
        double feedPressure = lithostatic + p.pressure;
        Magma m;
        if (at.fixedMagma()) {
            m = start;
        } else {
            // admissible box: volatiles at or below solubility at the feed, temperature between solidus and liquidus
            double water = Math.min(p.water, Magma.waterSolubilityWt(feedPressure));
            double co2 = Math.min(start.co2Wt(), Magma.co2SolubilityWt(feedPressure));
            double liquidus = PhaseModel.liquidusC(p.silica, water), solidus = PhaseModel.solidusC(p.silica, water);
            double b = 1 - 0.5 * Magma.felsic(p.silica);
            double t = solidus + (liquidus - solidus) * Math.pow(p.melt, 1 / b);
            m = new Magma(p.silica, t, water, co2, start.sulfurWt(), 1 - p.melt, start.metals());
        }
        ConduitInput in = new ConduitInput(at.lengthM(), p.radius, at.crustDensityKgPerM3(), at.config(), at.fissure());
        // the conduit first; its column only where the style can still come out (the column splits the products,
        // it changes neither the mass rate, the viscosity nor the water)
        VentOutput o = Conduit.flow(in, m, p.pressure, env);
        if (!(o.massRateKgPerS > 0)) return;
        p.out = o;
        p.magma = m;
        // the radius has to be one the conduit's heat balance can hold open for as long as the eruption is asked to run
        if (o.ascentSpeedMPerS < in.freezingSpeedMPerS(at.ageS())) return;
        if (!EruptionClassifier.possible(target, o.exitViscosityPaS)) return;
        if (cause != null && (o.wetKgPerS >= 0.5 * o.massRateKgPerS ? Cause.PHREATOMAGMATIC : Cause.MAGMATIC) != cause) return;
        if (intensity == intensity && Math.abs(Math.log10(o.massRateKgPerS / intensity)) > 0.5) return;
        Conduit.column(o, env.air(), at.config());
        if (EruptionClassifier.style(o) != target) return;
        // the style's own traits, beyond what the classifier names it by: outside them the point is not that style. They bound
        // the search; inside them the classifier's margin ranks the points, as before (the reported margin counts both)
        double traits = traitMargin(target, o);
        if (!(traits >= 0)) return;
        double margin = EruptionClassifier.margin(o);
        if (intensity == intensity) {
            margin -= Math.abs(Math.log10(o.massRateKgPerS / intensity));
        } else {
            // no intensity asked: inside the style's observed range, as near as the conduit allows (never refused for it);
            // within the range the configuration deepest inside the style wins
            double[] range = observedMassRateKgPerS(target);
            double half = 0.5 * Math.log10(range[1] / range[0]);
            margin -= Math.max(0, Math.abs(Math.log10(o.massRateKgPerS / defaultIntensityKgPerS(target))) - half);
        }
        double departure = Math.abs(m.silicaWt() - start.silicaWt()) / 30 + Math.abs(m.waterWt() - start.waterWt()) / 6
                + Math.abs(m.temperatureC() - start.temperatureC()) / 500;
        p.margin = Math.min(EruptionClassifier.margin(o), traits);
        p.score = margin - TIE * departure;
    }

    /**
     * Fountain heights observed in Hawaiian eruptions (m), low and high: a fissure fountaining 3-5 m and feeding a channel on
     * Kilauea's east rift during Pu'u 'O'o-Kupaianaha (Flynn 1992, pp. 147-149), to 1,900 ft, about 580 m, in the 15th
     * phase at Kilauea Iki in 1959 (Richter et al. 1970, USGS PP 537-E). Mauna Ulu's first fissure episode, 13-32 m in its
     * western zone (Parcheta 2013), Holuhraun's up to 133 m (Witt et al. 2018), Pu'u 'O'o's up to 470 m (Heliker et al. 2003)
     * and Mauna Ulu's later episodes, 300 m or more in six of them and 540 m at most (Swanson et al. 1979, USGS PP 1056,
     * pp. 1 and 4), lie between. Flag: higher fountains are reported elsewhere
     * (Izu-Oshima 1986, about 1.6 km), not read.
     */
    public static final double[] HAWAIIAN_FOUNTAIN_M = {3, 580};

    /**
     * How far inside a style's own traits an output is, beyond the classifier's naming (0 on an edge, negative outside, +∞ where
     * the style has none here). A Hawaiian eruption fountains lava (owner decisions 7-9 of 2026-12-19): its
     * fountain within {@link #HAWAIIAN_FOUNTAIN_M}, measured as the distance in ln h to the nearer end over half the range's
     * width (1 in its geometric middle). A Plinian eruption is a sustained buoyant column: part of it has to stay buoyant
     * and spread as an umbrella ({@link Column.Result#buoyant}); a column that all collapses is not Plinian, however high its
     * fountain.
     */
    static double traitMargin(Style target, VentOutput o) {
        return switch (target) {
            case HAWAIIAN -> {
                double h = o.fountainHeightM, low = HAWAIIAN_FOUNTAIN_M[0], high = HAWAIIAN_FOUNTAIN_M[1];
                if (!(h > 0)) yield -1;
                yield Math.min(Math.log(h / low), Math.log(high / h)) / (0.5 * Math.log(high / low));
            }
            case PLINIAN -> o.column != null && o.column.buoyant() ? Double.POSITIVE_INFINITY : -1;
            default -> Double.POSITIVE_INFINITY;
        };
    }

    private static Infeasible infeasible(Style target, Cause cause, Point nearest, Conditions at) {
        if (nearest == null)
            return new Infeasible("no magma rises through a conduit of " + Math.round(at.lengthM()) + " m at up to "
                    + Math.round(at.maxOverpressurePa() / 1e6) + " MPa", "more overpressure, or lighter magma");
        Style got = EruptionClassifier.style(nearest.out);
        String needed = switch (target) {
            case PLINIAN -> "a column above " + (int) (EruptionClassifier.PLINIAN_COLUMN_HEIGHT_M / 1000)
                    + " km: a longer conduit or a stronger wall, so that wet silicic magma can fragment at a high rate";
            case PELEAN, LAVA_DOME, VULCANIAN -> "viscous magma (above " + (int) EruptionClassifier.VISCOUS_MAGMA_PA_S
                    + " Pa s at the vent): more silica, cooler, or drier";
            case HAWAIIAN -> "fluid magma (below " + (int) EruptionClassifier.VISCOUS_MAGMA_PA_S
                    + " Pa s at the vent) that fountains " + (int) HAWAIIAN_FOUNTAIN_M[0] + " to " + (int) HAWAIIAN_FOUNTAIN_M[1]
                    + " m high: less silica, hotter, and enough water to fountain";
            case STROMBOLIAN -> "fluid magma (below " + (int) EruptionClassifier.VISCOUS_MAGMA_PA_S
                    + " Pa s at the vent): less silica, hotter";
            case SURTSEYAN -> "magma fragmented by the water and a jet that carries it through the water into the air: shallower water"
                    + " over the vent, or a faster jet";
        };
        if (at.fixedMagma()) needed = "a different magma; this body's is not rewritten. It would take " + needed;
        else if (at.fixedWater()) needed = "other water in the magma (guided.water keeps the vent's magma.water), or " + needed;
        return new Infeasible("no admissible configuration erupts as " + target + (cause == null ? "" : " (" + cause + ")")
                + " here; the strongest flow found is " + got, needed);
    }
}
