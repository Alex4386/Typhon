package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.plumbing.MagmaFeed;

/**
 * The integrator of one conduit, stepped on the physical clock: while its feed has a conduit open to
 * the surface and enough pressure to keep magma rising faster than it freezes, it erupts and drains
 * the feed; the eruption ends when the flow becomes too slow to keep the conduit molten. Where the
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
        ConduitConfig c = config;
        boolean started = false, ended = false;
        VentOutput vent = new VentOutput();
        double eruptingS = 0, imposed = feed.imposedFluxM3PerS();
        boolean isImposed = imposed == imposed;
        for (double left = dtS, dt; left > 0; left -= dt) {
            ConduitInput in = new ConduitInput(feed.conduitLengthM(), feed.conduitRadiusM(), feed.meanCrustDensityKgPerM3(), c);
            Magma magma = feed.magma();
            VentOutput now = feed.open() && magma != null ? Conduit.solve(in, magma, feed.overpressurePa(), env) : null;
            if (isImposed) {
                // an imposed-flux boundary: the conduit carries what the user set until the user closes it
                if (now == null || !(imposed > 0)) {
                    if (erupting) ended = true;
                    erupting = false;
                    break;
                }
                if (!erupting) {
                    erupting = started = true;
                    eruptionElapsedS = eruptedM3 = 0;
                    classifier.reset();
                }
                dt = left;
                if (now.drainM3PerS > 0) now.scaleRates(imposed / now.drainM3PerS);
                feed.withdraw(imposed * dt, now);
                eruptedM3 += imposed * dt;
                eruptionElapsedS += dt;
                eruptingS += dt;
                classifier.observe(now, dt);
                vent.add(now, dt / dtS);
                continue;
            }
            double plug = feed.plugPa();
            if (now == null || now.drainM3PerS <= 0 || now.ascentSpeedMPerS < in.freezingSpeedMPerS() && !feed.heldOpen()
                    || !erupting && plug == plug && feed.overpressurePa() < plug) {
                if (erupting) {
                    erupting = false;
                    ended = true;
                }
                break; // between eruptions the feed pressurises itself; a plugged conduit waits for its plug to break
            }
            if (!erupting) {
                erupting = started = true;
                eruptionElapsedS = eruptedM3 = 0;
                classifier.reset();
            }
            // Exact relaxation of the driving pressure towards the balance with the inflow (stable for any dt),
            // cut where the pressure has changed enough for the conduit to flow differently.
            double capacity = feed.capacityM3PerPa(), supply = Math.max(0, feed.inflowM3PerS());
            double conductance = now.drainM3PerS / now.drivingPressurePa;
            double balance = supply / conductance, relaxationS = capacity / conductance;
            double gap = Math.abs(now.drivingPressurePa - balance);
            double allowed = MAX_CHANGE_PER_SUBSTEP * now.drivingPressurePa;
            dt = gap > allowed ? Math.min(left, -relaxationS * Math.log(1 - allowed / gap)) : left;
            double change = (now.drivingPressurePa - balance) * Math.expm1(-dt / relaxationS);
            double erupted = supply * dt - capacity * change;
            now.scaleRates(erupted / (now.drainM3PerS * dt));
            feed.overpressurePa(feed.overpressurePa() + change);
            feed.withdraw(erupted, now);
            eruptedM3 += erupted;
            eruptionElapsedS += dt;
            eruptingS += dt;
            classifier.observe(now, dt);
            vent.add(now, dt / dtS);
        }

        // Voight (1988): the quake rate grows as 1/(distance to failure).
        double stress = Math.clamp(feed.overpressurePa() / feed.ruptureLimitPa(), 0, 0.99);
        double quakes = c.backgroundQuakesPerDay / (1 - stress);
        double tremor = c.seismicEfficiency * vent.drainM3PerS * vent.drivingPressurePa;
        // uplift and the gas that leaks between eruptions are the plumbing's (Deformation, outgassing)
        return new Step(vent, new Unrest(quakes, tremor, 0, vent.gasKgPerS), started, ended, eruptingS);
    }
}
