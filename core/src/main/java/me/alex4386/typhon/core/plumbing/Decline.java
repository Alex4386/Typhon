package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * The pressure decline of an elastic feed through an open conduit, dP/dt = (q − Q(P)) / C, as the
 * conduit integrator runs it: from where it starts down to the pressure at which the conduit can no
 * longer stay open (the flow stops, or rises too slowly to keep the conduit molten). Used to size a
 * guided eruption so that physics ends it after about the time asked for: its duration is
 * {@code C ∫ dP / (Q(P) − q)} over that range.
 */
public final class Decline {
    /**
     * Samples of Q over the decline. Near its end the flux falls like the square root of the driving
     * pressure, so the integral is taken in {@code s = √(P − P_end)} (where the integrand 2s / Q stays
     * finite), by the midpoint rule.
     */
    static final int SAMPLES = 128;

    private final ConduitInput in;
    private final Magma magma;
    private final VentEnvironment env;
    private final double startPa, endPa, startFlow, endFlow, ds;
    private final double[] s = new double[SAMPLES], q = new double[SAMPLES];

    /**
     * @param startPa the overpressure the eruption starts at (Pa)
     */
    public Decline(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
        this.in = in;
        this.magma = magma;
        this.env = env;
        this.startPa = startPa;
        this.endPa = endPressure(in, magma, env, startPa);
        this.ds = Math.sqrt(Math.max(0, startPa - endPa)) / SAMPLES;
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) {
            s[i] = (i + 0.5) * ds;
            q[i] = flowM3PerS(endPa + s[i] * s[i]);
            least = Math.min(least, q[i]);
        }
        this.startFlow = flowM3PerS(startPa);
        this.endFlow = Double.isFinite(least) ? least : 0;
    }

    /** Dense-rock flux through the conduit at an overpressure (m³/s); 0 where it would not stay open. */
    public double flowM3PerS(double overpressurePa) {
        VentOutput o = Conduit.solve(in, magma, overpressurePa, env);
        return o.drainM3PerS > 0 && o.ascentSpeedMPerS >= in.freezingSpeedMPerS() ? o.drainM3PerS : 0;
    }

    /** The overpressure at which the eruption ends (Pa). */
    public double endPa() {
        return endPa;
    }

    public double startPa() {
        return startPa;
    }

    /** Flux at the start (m³/s): what a steady state at the start pressure needs as recharge. */
    public double startFlowM3PerS() {
        return startFlow;
    }

    /** The least flux on the way down (m³/s): a recharge at or above it never lets the eruption end. */
    public double endFlowM3PerS() {
        return endFlow;
    }

    /**
     * {@code ∫ dP / (Q(P) − q)} from the end pressure to the start (s/(m³/Pa), i.e. duration per
     * capacity). Infinite when the recharge keeps up with the flow anywhere on the way.
     */
    public double timePerCapacity(double rechargeM3PerS) {
        double sum = 0;
        for (int i = 0; i < SAMPLES; i++) {
            double net = q[i] - rechargeM3PerS;
            if (!(net > 0)) return Double.POSITIVE_INFINITY;
            sum += 2 * s[i] * ds / net;
        }
        return sum;
    }

    /** Duration of the decline (s) for a capacity and a recharge. */
    public double durationS(double capacityM3PerPa, double rechargeM3PerS) {
        return capacityM3PerPa * timePerCapacity(rechargeM3PerS);
    }

    /** The capacity at which the decline lasts {@code durationS} with that recharge (m³/Pa). */
    public double capacityFor(double durationS, double rechargeM3PerS) {
        double t = timePerCapacity(rechargeM3PerS);
        return Double.isFinite(t) && t > 0 ? durationS / t : Double.NaN;
    }

    /**
     * The recharge at which a feed of that capacity declines for {@code durationS} (m³/s): 0 if it
     * lasts that long without any, and NaN where even a recharge just short of the end flux does not
     * make it last that long (that cannot happen: the duration grows without bound towards it).
     */
    public double rechargeFor(double capacityM3PerPa, double durationS) {
        if (durationS(capacityM3PerPa, 0) >= durationS) return 0;
        double lo = 0, hi = endFlow;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi);
            if (durationS(capacityM3PerPa, mid) < durationS) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** The lowest overpressure at which the conduit still flows and stays open, below {@code startPa}. */
    static double endPressure(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
        double lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM(), hi = startPa;
        if (flows(in, magma, env, lo)) return lo;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (flows(in, magma, env, mid)) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    private static boolean flows(ConduitInput in, Magma magma, VentEnvironment env, double pa) {
        VentOutput o = Conduit.solve(in, magma, pa, env);
        return o.drainM3PerS > 0 && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
    }
}
