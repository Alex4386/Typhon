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
        solvedFor = magma;
        if (!(fluxM3PerS > 0)) {
            pressurePa = DEFAULT_OVERPRESSURE_PA;
            VentOutput o = Conduit.solve(in, magma, pressurePa, env);
            effectiveFluxM3PerS = o.drainM3PerS;
            matched = o.drainM3PerS > 0;
            selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
            return;
        }
        double lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM(), hi = MAX_OVERPRESSURE_PA;
        matched = Conduit.solve(in, magma, hi, env).drainM3PerS >= fluxM3PerS;
        if (matched) {
            for (int i = 0; i < 60; i++) {
                double mid = 0.5 * (lo + hi);
                if (Conduit.solve(in, magma, mid, env).drainM3PerS >= fluxM3PerS) hi = mid;
                else lo = mid;
            }
        }
        pressurePa = hi;
        VentOutput o = Conduit.solve(in, magma, pressurePa, env);
        effectiveFluxM3PerS = matched ? fluxM3PerS : o.drainM3PerS;
        selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
    }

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
