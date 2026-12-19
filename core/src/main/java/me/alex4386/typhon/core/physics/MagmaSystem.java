package me.alex4386.typhon.core.physics;

import java.util.function.BooleanSupplier;

import me.alex4386.typhon.core.plumbing.MagmaFeed;

/**
 * The integrator of one conduit, stepped on the physical clock: while its feed has a conduit open to
 * the surface and enough pressure to keep magma rising faster than it freezes, it erupts and drains
 * the feed; the eruption ends when the flow becomes too slow to keep the conduit molten, or to keep its
 * free surface at the vent from crusting over ({@link VentSurface}). Where the
 * magma comes from, how it got its pressure and how the conduit opened are the feed's business
 * ({@code core.plumbing}); nothing here cools, crystallises or recharges anything.
 */
public final class MagmaSystem {
    /**
     * One step's results.
     *
     * @param eruptingS the part of the step during which the conduit flowed (s); the feed's inflow over
     *     that time is already in its pressure
     */
    public record Step(VentOutput vent, Unrest unrest, boolean started, boolean ended, double eruptingS) {}

    public final ConduitConfig config;

    /** True while magma flows through the open conduit. */
    public boolean erupting;
    /** Physical time since the current (or last) eruption started (s). */
    public double eruptionElapsedS;
    /** Dense-rock volume of the current (or last) eruption (m³). */
    public double eruptedM3;
    /** Estimates the style of the current (or last) eruption from what it did. */
    public final EruptionClassifier classifier = new EruptionClassifier();

    public MagmaSystem(ConduitConfig config) {
        this.config = config;
    }

    /**
     * Numerical tolerance, not physics: the largest change of the driving pressure (as a share of
     * it) before the conduit and the feed are solved again. Keeps the result independent of the step size.
     */
    static final double MAX_CHANGE_PER_SUBSTEP = 0.01;

    /**
     * Advances the conduit by {@code dtS} physical seconds. A step of any length gives the same
     * history: an eruption may start, end, or do both inside one step.
     */
    public Step step(double dtS, MagmaFeed feed, VentEnvironment env) {
        begin(dtS, feed);
        return advance(feed, env, null);
    }

    /** A step under way: what is left of it and what it has given so far; null between steps. */
    private Run run;

    private static final class Run {
        final double dtS, imposed;
        final boolean isImposed;
        final VentOutput vent = new VentOutput();
        double left, eruptingS;
        boolean started, ended;

        Run(double dtS, double imposed) {
            this.dtS = dtS;
            this.imposed = imposed;
            this.isImposed = imposed == imposed;
            this.left = dtS;
        }
    }

    /** Starts a step of {@code dtS} seconds, to be taken by {@link #advance}; a step under way is dropped. */
    public void begin(double dtS, MagmaFeed feed) {
        run = new Run(dtS, feed.imposedFluxM3PerS());
    }

    /** Whether a step begun is not finished yet. */
    public boolean stepping() {
        return run != null;
    }

    /**
     * Goes on with the step begun: at least one sub-step, then more until {@code stop} says to stop
     * (null: to the end). The sub-steps are the same however the step is cut, so the history is too.
     *
     * @return the step's results once it is finished, else null
     */
    public Step advance(MagmaFeed feed, VentEnvironment env, BooleanSupplier stop) {
        return advance(feed, env, stop, null);
    }

    /**
     * As {@link #advance(MagmaFeed, VentEnvironment, BooleanSupplier)}, with the eruption columns solved
     * through {@code columns} (null: in place): a sub-step whose column is not solved yet is not taken,
     * and null is returned until it is, without a sub-step. The sub-steps and so the history are the same.
     */
    public Step advance(MagmaFeed feed, VentEnvironment env, BooleanSupplier stop, Column.Deferred columns) {
        Run r = run;
        ConduitConfig c = config;
        double dtS = r.dtS, imposed = r.imposed;
        boolean isImposed = r.isImposed;
        VentOutput vent = r.vent;
        boolean first = true;
        for (double dt; r.left > 0; r.left -= dt) {
            // each call takes one sub-step at least
            if (!first && stop != null && stop.getAsBoolean()) return null;
            first = false;
            ConduitInput in = new ConduitInput(feed.conduitLengthM(), feed.conduitRadiusM(), feed.meanCrustDensityKgPerM3(), c, feed.fissure());
            VentOutput now;
            if (columns == null) {
                now = solve(in, feed, env, imposed, isImposed);
            } else {
                // nothing is changed before the sub-step's columns are all there
                if (columns.waiting()) return null;
                now = columns.run(() -> solve(in, feed, env, imposed, isImposed));
                if (columns.missed()) return null;
            }
            if (isImposed) {
                // an imposed-flux boundary: the conduit carries what the user set until the user closes it
                if (now == null || !(imposed > 0)) {
                    if (erupting) r.ended = true;
                    erupting = false;
                    break;
                }
                if (!erupting) {
                    erupting = r.started = true;
                    eruptionElapsedS = eruptedM3 = 0;
                    classifier.reset();
                }
                dt = r.left;
                feed.withdraw(imposed * dt, now);
                eruptedM3 += imposed * dt;
                eruptionElapsedS += dt;
                r.eruptingS += dt;
                classifier.observe(now, dt);
                vent.add(now, dt / dtS);
                continue;
            }
            double plug = feed.plugPa();
            // the conduit's age at this sub-step: the feed's is advanced once the step is done
            double age = feed.ageS() + (dtS - r.left);
            boolean free = !feed.heldOpen();
            double freezing = free ? in.freezingSpeedMPerS(age) : 0;
            double surface = free ? VentSurface.freezingFluxM3PerS(in, feed.magma(), env) : 0;
            if (now == null || now.drainM3PerS <= 0 || now.ascentSpeedMPerS < freezing || now.drainM3PerS < surface
                    || !erupting && plug == plug && feed.overpressurePa() < plug) {
                if (erupting) {
                    erupting = false;
                    r.ended = true;
                }
                break; // between eruptions the feed pressurises itself; a plugged conduit waits for its plug to break
            }
            if (!erupting) {
                erupting = r.started = true;
                eruptionElapsedS = eruptedM3 = 0;
                classifier.reset();
            }
            // Exact relaxation of the pressure towards the balance with the inflow (stable for any dt), on the
            // drain's local slope: C dp/dt = S - Q(p) with Q linearised at p. Cut where the pressure has changed
            // enough for the conduit to flow differently.
            double capacity = feed.capacityM3PerPa(), supply = Math.max(0, feed.inflowM3PerS());
            double conductance = slope(in, feed, env, now, supply);
            double gap = Math.abs(now.drainM3PerS - supply) / conductance, relaxationS = capacity / conductance;
            double allowed = MAX_CHANGE_PER_SUBSTEP * now.drivingPressurePa;
            dt = gap > allowed ? Math.min(r.left, -relaxationS * Math.log(1 - allowed / gap)) : r.left;
            dt = Math.min(dt, untilEnd(in, feed, now, supply, conductance, relaxationS, age, free, surface));
            double change = (now.drainM3PerS - supply) / conductance * Math.expm1(-dt / relaxationS);
            double erupted = supply * dt - capacity * change;
            now.scaleRates(erupted / (now.drainM3PerS * dt));
            feed.overpressurePa(feed.overpressurePa() + change);
            feed.withdraw(erupted, now);
            eruptedM3 += erupted;
            eruptionElapsedS += dt;
            r.eruptingS += dt;
            classifier.observe(now, dt);
            vent.add(now, dt / dtS);
        }
        run = null;
        if (columns != null) columns.clear();
        double tremor = c.seismicEfficiency * vent.drainM3PerS * vent.drivingPressurePa;
        // quakes (stress.Seismicity), uplift and the gas that leaks between eruptions are the plumbing's (Deformation, outgassing)
        return new Step(vent, new Unrest(0, 0, tremor, 0, vent.gasKgPerS), r.started, r.ended, r.eruptingS);
    }

    /**
     * Numerical tolerance, not physics: how far past a criterion a sub-step cut at its crossing goes (as a share), so that
     * the next sub-step finds it crossed whatever the rounding.
     */
    static final double CROSSING_MARGIN = 1e-6;

    /**
     * Numerical tolerance, not physics: the largest fall of the flow (as a share of it) the line it is taken on is followed
     * for in one sub-step. Where the magma stops fragmenting the flow drops by two orders within a kilopascal, and the
     * line on the branch above would carry the pressure far down the coherent flow below: the waning flow then started
     * from a pressure the step size chose, and its end with it.
     */
    static final double MAX_FLOW_FALL_PER_SUBSTEP = 0.1;

    /**
     * How long the sub-step may run (s) on the relaxation C dp/dt = S − Q(p), Q linear at p, before the flow crosses one of
     * its ends, so that the next sub-step solves the conduit there and the eruption ends when physics ends it, not at the
     * end of the step it falls in:
     * <ul>
     * <li>a tenth of the flow ({@link #MAX_FLOW_FALL_PER_SUBSTEP});</li>
     * <li>the free surface's freezing flux ({@link VentSurface}): Q(t) = S + (Q₀ − S) e^(−t/τ) falls to it;</li>
     * <li>the freezing speed, taken as proportional to the flow;</li>
     * <li>the age from which the freezing speed is the steady one ({@link ConduitInput#freezingAgeS}), where the
     * flow is slower than that already;</li>
     * <li>the pressure at which the coherent magma no longer rises at all, P_end = −(ρ_crust − ρ) g L: below it nothing
     * drains, whatever the conduit. Where the line Q is taken on would carry the pressure past it (the flow falls off a
     * steep branch, as where the magma stops fragmenting), the sub-step goes half way there and the conduit is solved
     * again (where the free surface ends the flow, which it then reaches in a few). A step past it would end the eruption
     * at a time the step size sets.</li>
     * </ul>
     */
    private static double untilEnd(ConduitInput in, MagmaFeed feed, VentOutput now, double supply, double conductance, double relaxationS,
                                   double age, boolean free, double surface) {
        double q = now.drainM3PerS, until = Double.POSITIVE_INFINITY;
        if (!(q > supply)) return until; // the flow rises or holds: none of the ends comes nearer
        // the line Q is taken on holds for a small fall only: where the flow falls off a steep branch, it lands within that
        // share of where the branch ends, not as far below as the line would carry it
        double fall = MAX_FLOW_FALL_PER_SUBSTEP * q;
        if (fall < q - supply) until = -relaxationS * Math.log(1 - fall / (q - supply));
        until = Math.min(until, falls(q, supply, surface, relaxationS));
        double steady = in.freezingSpeedMPerS();
        if (free && now.ascentSpeedMPerS > 0) {
            double speed = in.freezingSpeedMPerS(age);
            if (speed > 0) until = Math.min(until, falls(q, supply, q * speed / now.ascentSpeedMPerS, relaxationS));
            else if (now.ascentSpeedMPerS < steady) until = Math.min(until, Math.max(0, in.freezingAgeS() - age) * (1 + CROSSING_MARGIN) + CROSSING_MARGIN);
        }
        Magma m = feed.magma();
        double gap = (q - supply) / conductance, floor = -(in.crustDensityKgPerM3() - m.density()) * Magma.GRAVITY * in.lengthM();
        double over = feed.overpressurePa() - floor;
        // only where the flow has an end above the floor to reach in a few halvings: the free surface's freezing flux, or, in a
        // conduit held open, the supply it relaxes to (with no supply it would halve towards the floor without end)
        if ((surface > 0 || !free && supply > 0) && over > 0 && gap > over) until = Math.min(until, -relaxationS * Math.log(1 - 0.5 * over / gap));
        return until;
    }

    /** When Q(t) = S + (Q₀ − S) e^(−t/τ) falls a margin below {@code to} (s); infinite where it never does. */
    private static double falls(double q, double supply, double to, double relaxationS) {
        double target = to * (1 - CROSSING_MARGIN);
        if (!(target > supply) || !(target < q)) return Double.POSITIVE_INFINITY;
        return relaxationS * Math.log((q - supply) / (target - supply));
    }

    /**
     * The drain's slope dQ/dp (m³/s per Pa) at the feed's pressure now, by one more flow solve a little
     * towards the balance with the supply (no column: the column does not change the drain). The chord
     * Q / p is far too shallow where the flow starts steeply above a threshold pressure (a fissure's
     * slots): there the relaxation ran past the balance to no flow and the eruption stopped and started
     * in every step. The chord is kept where the slope is not positive.
     */
    private static double slope(ConduitInput in, MagmaFeed feed, VentEnvironment env, VentOutput now, double supply) {
        double chord = now.drainM3PerS / now.drivingPressurePa;
        double dp = Math.copySign(SLOPE_STEP * Math.abs(now.drivingPressurePa), supply - now.drainM3PerS);
        if (!(dp != 0)) return chord;
        VentOutput there = Conduit.flow(in, feed.magma(), feed.overpressurePa() + dp, env);
        double q = there == null ? 0 : Math.max(0, there.drainM3PerS);
        double local = (q - now.drainM3PerS) / dp;
        return local > 0 && Double.isFinite(local) ? local : chord;
    }

    /**
     * Numerical tolerance, not physics: the pressure step, as a share of the driving pressure, over which
     * the drain's slope is taken. Small against {@link #MAX_CHANGE_PER_SUBSTEP}, so the slope is the
     * local one.
     */
    static final double SLOPE_STEP = 1e-3;

    /**
     * The conduit's output for the feed now, its column included; null where the conduit is shut or empty. An
     * imposed flux scales the rates to it and solves the column again.
     */
    private VentOutput solve(ConduitInput in, MagmaFeed feed, VentEnvironment env, double imposed, boolean isImposed) {
        Magma magma = feed.magma();
        if (!feed.open() || magma == null) return null;
        VentOutput now = Conduit.solve(in, magma, feed.overpressurePa(), env);
        if (isImposed && imposed > 0 && now.drainM3PerS > 0) Conduit.column(now.scaleRates(imposed / now.drainM3PerS), env.air(), config);
        return now;
    }
}
