package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * A manual eruption: a steady state a user holds on a real body. The body the conduit draws on (the
 * reservoir under the vent, else the deep source) is held at the overpressure at which the conduit
 * carries the asked flux, and every step as much magma comes in from below as the conduit erupted.
 * So the eruption cannot end by itself; {@code stop} ends it, and the body keeps the state it has.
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

    double pressurePa = DEFAULT_OVERPRESSURE_PA, effectiveFluxM3PerS;
    private boolean matched, selfSustaining;
    /** Erupted since the influx was last booked (m³). */
    double pendingM3;
    /** The magma the pressure was last solved for; null: solve again. */
    Magma solvedFor;

    /**
     * Finds the overpressure at which the conduit carries the flux on the body's magma: the
     * pressure the body is held at. Without a flux it is {@link #DEFAULT_OVERPRESSURE_PA}; where
     * no pressure up to {@link #MAX_OVERPRESSURE_PA} is enough, the conduit carries what it can there.
     */
    void solve(ConduitInput in, Magma magma, VentEnvironment env) {
        begin(in, magma, env);
        step(() -> false);
    }

    /** A solve begun ({@link #begin}) and not finished: its inputs and the bracket of the bisection; null between. */
    private ConduitInput solvingIn;
    private Magma solvingMagma;
    private VentEnvironment solvingEnv;
    private double lo, hi;
    private int bisections;

    /** Begins {@link #solve}; {@link #step} goes on with it. */
    void begin(ConduitInput in, Magma magma, VentEnvironment env) {
        solvingIn = in;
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
                selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
                solvingIn = null;
                return true;
            }
            lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM();
            hi = MAX_OVERPRESSURE_PA;
            matched = Conduit.drain(in, magma, hi, env).drainM3PerS >= fluxM3PerS;
            bisections = matched ? 0 : BISECTIONS;
            if (stop.getAsBoolean()) return false;
        }
        while (bisections < BISECTIONS) {
            double mid = 0.5 * (lo + hi);
            if (Conduit.drain(in, magma, mid, env).drainM3PerS >= fluxM3PerS) hi = mid;
            else lo = mid;
            bisections++;
            if (bisections < BISECTIONS && stop.getAsBoolean()) return false;
        }
        pressurePa = hi;
        VentOutput o = Conduit.drain(in, magma, pressurePa, env);
        effectiveFluxM3PerS = matched ? fluxM3PerS : o.drainM3PerS;
        selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
        solvingIn = null;
        return true;
    }

    /** Halvings of the bracket of overpressure: 3e8 Pa to below a micropascal. */
    private static final int BISECTIONS = 60;

    /** The overpressure the body is held at (Pa). */
    public double overpressurePa() {
        return pressurePa;
    }

    /** The flux the conduit erupts, and the influx from below that replaces it (m³/s). */
    public double fluxNowM3PerS() {
        return effectiveFluxM3PerS;
    }

    /** Whether a pressure exists at which this conduit carries the asked flux. */
    public boolean matched() {
        return matched;
    }

    /** Whether the flux would keep a natural conduit molten; false is a warning only ("not self-sustaining"). */
    public boolean selfSustaining() {
        return selfSustaining;
    }
}
