package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * A manual eruption: a steady state a user holds on a real body (the reservoir under the vent, else
 * the deep source). It holds one of two boundaries ({@code manual.hold}):
 * <ul>
 * <li>pressure: the body is held at the overpressure at which the conduit carries the asked flux, and
 * every step as much magma comes in from below as the conduit erupted. The vent erupts the flux at once.</li>
 * <li>supply: the asked flux comes in from below and the body is not held. Its pressure, the conduit's
 * flow and the level of its magma follow physics: the flow relaxes towards the supply, a body under the
 * pressure that lifts the column to the vent erupts nothing, and its magma stands under the vent.</li>
 * </ul>
 * Where water stands in the conduit's hole, two pressures can carry a flux: one whose column stands with its top under the
 * water, which breaks up what rises to it (the wet-fill state, {@code Conduit}), and a higher one whose column reaches the vent.
 * The pressure hold takes the lower where it exists: a body pressurising from below reaches it first (flag). Of the wet
 * states it takes the shallowest level whose water breaks up the flux, found by scanning the levels down.
 * Either way the conduit is held open: the eruption cannot end by freezing; {@code stop} ends it, and the
 * body keeps the state it has. The pressure solved ({@link #overpressurePa}) is the steady state of both.
 */
public final class ManualHold {
    /** The overpressure whose natural flux is erupted when the user set no flux and asked for no style (Pa). Chosen: half of a typical rupture limit. */
    public static final double DEFAULT_OVERPRESSURE_PA = 1e7;
    static final double MAX_OVERPRESSURE_PA = 3e8;

    /** Dense-rock flux the user set (m³/s); 0 = the conduit's own flux at {@link #DEFAULT_OVERPRESSURE_PA}, or the solved style's. */
    public double fluxM3PerS;
    /** The style the user asked for (the solver set the flux and the radius for it on the body's magma), or null. */
    public EruptionClassifier.Style requested;
    /** Whether the solver runs again when the vent's surroundings change the observed style. */
    public boolean keepStyle = true;
    /** Whether it holds the supply (the body's pressure free) rather than the pressure; set from {@code manual.hold} by the plumbing. */
    boolean supply;
    /** Under a supply hold on a reservoir, what comes in from below this step (m³/s): the conduit's inflow; 0 else. */
    double inflowM3PerS;

    double pressurePa = DEFAULT_OVERPRESSURE_PA, effectiveFluxM3PerS;
    private boolean matched;
    /** How long from the solve until a natural conduit at this flux would freeze (s); infinite where it would not. */
    private double freezesInS = Double.POSITIVE_INFINITY;
    /** Erupted since the influx was last booked (m³). */
    double pendingM3;
    /** The magma the pressure was last solved for; null: solve again. */
    Magma solvedFor;

    /**
     * Finds the overpressure at which the conduit carries the flux on the body's magma: the
     * pressure the body is held at. Without a flux it is {@link #DEFAULT_OVERPRESSURE_PA}; where
     * no pressure up to {@link #MAX_OVERPRESSURE_PA} is enough, the conduit carries what it can there.
     */
    void solve(ConduitInput in, Magma magma, VentEnvironment env, double ageS) {
        begin(in, magma, env, ageS);
        step(() -> false);
    }

    /** A solve begun ({@link #begin}) and not finished: its inputs and the bracket of the bisection; null between. */
    private ConduitInput solvingIn;
    private Magma solvingMagma;
    private VentEnvironment solvingEnv;
    private double lo, hi, solvingAgeS;
    private int bisections;
    /**
     * The wet-fill state's search: the water's top (m under the vent; NaN: none), the next level scanned (past
     * {@link #SCAN_LEVELS}: done), whether a level carries the flux, and the bracket bisected (m under the vent).
     */
    private double wetTop = Double.NaN;
    private int scan;
    private boolean wetLevel;
    private double levelLo, levelHi;

    /** The k-th level scanned: (k / n)² of the way from the water's top to the conduit's base, short of it. */
    private double scanLevel(ConduitInput in, int k) {
        double s = (double) k / SCAN_LEVELS, bottom = in.lengthM() * (1 - DEEPEST_LEVEL);
        return wetTop + (bottom - wetTop) * s * s;
    }

    /**
     * Begins {@link #solve}; {@link #step} goes on with it.
     *
     * @param ageS how long the conduit has held magma (s), as its integrator counts it ({@link MagmaFeed#ageS})
     */
    void begin(ConduitInput in, Magma magma, VentEnvironment env, double ageS) {
        solvingIn = in;
        solvingAgeS = ageS;
        solvingMagma = magma;
        solvingEnv = env;
        bisections = -1;
    }

    /** Whether a solve was begun and is not finished. */
    boolean solving() {
        return solvingIn != null;
    }

    /**
     * Goes on with the solve begun, a drain solve at a time, until it is done or {@code stop} says to
     * stop (asked after each). The pressure is the same however the solve is cut.
     *
     * @return true once it is done
     */
    boolean step(java.util.function.BooleanSupplier stop) {
        ConduitInput in = solvingIn;
        Magma magma = solvingMagma;
        VentEnvironment env = solvingEnv;
        if (bisections < 0) {
            solvedFor = magma;
            if (!(fluxM3PerS > 0)) {
                pressurePa = DEFAULT_OVERPRESSURE_PA;
                VentOutput o = Conduit.drain(in, magma, pressurePa, env);
                effectiveFluxM3PerS = o.drainM3PerS;
                matched = o.drainM3PerS > 0;
                freezesInS = freezesIn(in, o, solvingAgeS);
                solvingIn = null;
                return true;
            }
            lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM();
            hi = MAX_OVERPRESSURE_PA;
            wetLevel = false;
            wetTop = Conduit.wetTopM(in, env);
            // the wet-fill state first: its levels are scanned down from the water's top (below); the column standing with its
            // top at the water's carries nothing either way, so the flow to the vent is bisected over the pressures above it
            if (wetTop == wetTop) lo = Conduit.standingOverpressurePa(in, magma, env, wetTop);
            if (wetTop == wetTop) {
                scan = 1;
                bisections = 0;
            } else {
                scan = SCAN_LEVELS + 1;
                matched = Conduit.drain(in, magma, hi, env).drainM3PerS >= fluxM3PerS;
                bisections = matched ? 0 : BISECTIONS;
            }
            if (stop.getAsBoolean()) return false;
        }
        // the shallowest level whose water breaks up the flux: what the water breaks up does not grow evenly with the depth
        // (a shallow aquifer over tight rock), so the levels are scanned down, graded as the ground's samples, and the first
        // that carries the flux is bisected against the one over it
        while (scan <= SCAN_LEVELS) {
            double h = scanLevel(in, scan);
            if (Conduit.drain(in, magma, Conduit.standingOverpressurePa(in, magma, env, h), env).drainM3PerS >= fluxM3PerS) {
                wetLevel = true;
                levelLo = scanLevel(in, scan - 1);
                levelHi = h;
                scan = SCAN_LEVELS + 1;
            } else {
                scan++;
            }
            if (scan > SCAN_LEVELS && !wetLevel) {
                matched = Conduit.drain(in, magma, hi, env).drainM3PerS >= fluxM3PerS;
                bisections = matched ? 0 : BISECTIONS;
            } else if (wetLevel) {
                matched = true;
            }
            if (stop.getAsBoolean()) return false;
        }
        while (bisections < BISECTIONS) {
            if (wetLevel) {
                double mid = 0.5 * (levelLo + levelHi);
                if (Conduit.drain(in, magma, Conduit.standingOverpressurePa(in, magma, env, mid), env).drainM3PerS >= fluxM3PerS) levelHi = mid;
                else levelLo = mid;
            } else {
                double mid = 0.5 * (lo + hi);
                if (Conduit.drain(in, magma, mid, env).drainM3PerS >= fluxM3PerS) hi = mid;
                else lo = mid;
            }
            bisections++;
            if (bisections < BISECTIONS && stop.getAsBoolean()) return false;
        }
        pressurePa = wetLevel ? Conduit.standingOverpressurePa(in, magma, env, levelHi) : hi;
        VentOutput o = Conduit.drain(in, magma, pressurePa, env);
        effectiveFluxM3PerS = matched ? fluxM3PerS : o.drainM3PerS;
        freezesInS = freezesIn(in, o, solvingAgeS);
        solvingIn = null;
        return true;
    }

    /**
     * When a natural conduit of that age with this flow would freeze (s from now), as the integrator freezes one: once the
     * rise is slower than the freezing speed of the age it then has ({@link ConduitInput#freezingSpeedMPerS(double)}). A
     * young conduit's magma is as hot as it came; it freezes once it has had the time to cool, if at all. 0 for no flow.
     */
    private static double freezesIn(ConduitInput in, VentOutput o, double ageS) {
        if (!(o.drainM3PerS > 0)) return 0;
        if (o.ascentSpeedMPerS >= in.freezingSpeedMPerS()) return Double.POSITIVE_INFINITY;
        return Math.max(0, in.freezingAgeS() - ageS);
    }

    /** Halvings of the bracket of overpressure: 3e8 Pa to below a micropascal; of the level, a conduit's length to below a nanometre. */
    private static final int BISECTIONS = 60;
    /** The deepest level tried, short of the conduit's base by this share of its length (numerical: the base holds no column). */
    static final double DEEPEST_LEVEL = 1e-9;
    /** Levels scanned for the wet-fill state (numerical): a 5 km conduit's first is 1.2 m under the water's top. */
    static final int SCAN_LEVELS = 64;

    /** The overpressure the body is held at (Pa); under a supply hold, the one its flow settles at. */
    public double overpressurePa() {
        return pressurePa;
    }

    /** The flux the conduit erupts, and the influx from below that replaces it (m³/s); under a supply hold, the flux it settles at. */
    public double fluxNowM3PerS() {
        return effectiveFluxM3PerS;
    }

    /** Whether it holds the supply, not the pressure. */
    public boolean holdsSupply() {
        return supply;
    }

    /**
     * What comes in from below under a supply hold (m³/s): the asked flux, else (none asked) the flux the
     * pressure hold would erupt, the conduit's own at {@link #DEFAULT_OVERPRESSURE_PA}.
     */
    public double supplyM3PerS() {
        return fluxM3PerS > 0 ? fluxM3PerS : effectiveFluxM3PerS;
    }

    /** Whether a pressure exists at which this conduit carries the asked flux. */
    public boolean matched() {
        return matched;
    }

    /** Whether the flux would keep a natural conduit molten for good; false is a warning only ("not self-sustaining"). */
    public boolean selfSustaining() {
        return matched && Double.isInfinite(freezesInS);
    }

    /**
     * How long from when the pressure was solved a natural conduit at this flux would stay molten (s), at the conduit's age
     * then, as the integrator counts it; infinite where it would not freeze. A warning only: the conduit is held open.
     */
    public double freezesInS() {
        return freezesInS;
    }
}
