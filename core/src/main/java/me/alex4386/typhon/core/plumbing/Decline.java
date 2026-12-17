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
        this(new Build(in, magma, env, startPa).all());
    }

    private Decline(Build b) {
        this.in = b.in;
        this.magma = b.magma;
        this.env = b.env;
        this.startPa = b.startPa;
        this.endPa = b.hi;
        this.ds = b.ds;
        System.arraycopy(b.s, 0, s, 0, SAMPLES);
        System.arraycopy(b.q, 0, q, 0, SAMPLES);
        this.startFlow = b.startFlow;
        this.endFlow = Double.isFinite(b.least) ? b.least : 0;
    }

    /**
     * A decline worked out a flow at a time ({@link #step}), so that it can be spread over steps within a
     * budget: the end pressure's bisection, then the samples, then the start's flow. The same numbers as
     * the constructor's.
     */
    public static final class Build {
        private final ConduitInput in;
        private final Magma magma;
        private final VentEnvironment env;
        private final double startPa;
        private double lo, hi, ds, least = Double.POSITIVE_INFINITY, startFlow;
        private final double[] s = new double[SAMPLES], q = new double[SAMPLES];
        /** -1: the lowest pressure not tried yet; 0..59 the bisection; then the samples; then the start's flow. */
        private int at = -1;
        private Decline done;

        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.startPa = startPa;
            this.lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM();
            this.hi = startPa;
        }

        /** Works until {@code stop} says so (one flow at least); true when the decline is done. */
        public boolean step(java.util.function.BooleanSupplier stop) {
            while (done == null) {
                one();
                if (done == null && stop.getAsBoolean()) return false;
            }
            return true;
        }

        private Build all() {
            while (at <= BISECTIONS + SAMPLES) one();
            return this;
        }

        /** The decline, once {@link #step} said it is done. */
        public Decline decline() {
            return done;
        }

        private void one() {
            if (at == -1) {
                if (flows(in, magma, env, lo)) {
                    hi = lo;
                    at = BISECTIONS;
                } else {
                    at = 0;
                }
                return;
            }
            if (at < BISECTIONS) {
                double mid = 0.5 * (lo + hi);
                if (flows(in, magma, env, mid)) hi = mid;
                else lo = mid;
                at++;
                if (at == BISECTIONS) ds = Math.sqrt(Math.max(0, startPa - hi)) / SAMPLES;
                return;
            }
            int i = at - BISECTIONS;
            if (i == 0 && ds == 0) ds = Math.sqrt(Math.max(0, startPa - hi)) / SAMPLES;
            if (i < SAMPLES) {
                s[i] = (i + 0.5) * ds;
                q[i] = flow(in, magma, env, hi + s[i] * s[i]);
                least = Math.min(least, q[i]);
                at++;
                return;
            }
            startFlow = flow(in, magma, env, startPa);
            at++;
            done = new Decline(this);
        }
    }

    /** Bisection steps of the end pressure. */
    private static final int BISECTIONS = 60;

    private static double flow(ConduitInput in, Magma magma, VentEnvironment env, double overpressurePa) {
        VentOutput o = Conduit.drain(in, magma, overpressurePa, env);
        return o.drainM3PerS > 0 && o.ascentSpeedMPerS >= in.freezingSpeedMPerS() ? o.drainM3PerS : 0;
    }

    /** Dense-rock flux through the conduit at an overpressure (m³/s); 0 where it would not stay open. */
    public double flowM3PerS(double overpressurePa) {
        return flow(in, magma, env, overpressurePa);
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

    /**
     * The lowest overpressure at which the conduit still drains at all, below {@code startPa}, whatever its freezing
     * speed (Pa): where a feed's pressure falls to when nothing freezes the conduit first. Bisected as {@link #endPressure}.
     */
    public static double drainEndPa(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
        double lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM(), hi = startPa;
        if (Conduit.drain(in, magma, lo, env).drainM3PerS > 0) return lo;
        for (int i = 0; i < BISECTIONS; i++) {
            double mid = 0.5 * (lo + hi);
            if (Conduit.drain(in, magma, mid, env).drainM3PerS > 0) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    /** The lowest overpressure at which the conduit still flows and stays open, below {@code startPa}. */
    static double endPressure(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
        EndSearch search = new EndSearch(in, magma, env, startPa);
        while (!search.done()) search.step();
        return search.endPa();
    }

    /**
     * {@link #endPressure} a conduit solve at a time, so that it can be spread over steps within a budget: the lowest pressure
     * first, then the bisection. The same numbers.
     */
    static final class EndSearch {
        private final ConduitInput in;
        private final Magma magma;
        private final VentEnvironment env;
        private double lo, hi;
        /** -1: the lowest pressure not tried yet; 0..BISECTIONS - 1 the bisection; BISECTIONS done. */
        private int at = -1;

        EndSearch(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM();
            this.hi = startPa;
        }

        /** One conduit solve. */
        void step() {
            if (at == -1) {
                if (flows(in, magma, env, lo)) {
                    hi = lo;
                    at = BISECTIONS;
                } else {
                    at = 0;
                }
                return;
            }
            if (at >= BISECTIONS) return;
            double mid = 0.5 * (lo + hi);
            if (flows(in, magma, env, mid)) hi = mid;
            else lo = mid;
            at++;
        }

        boolean done() {
            return at >= BISECTIONS;
        }

        /** The end pressure (Pa), once {@link #done}. */
        double endPa() {
            return hi;
        }
    }

    private static boolean flows(ConduitInput in, Magma magma, VentEnvironment env, double pa) {
        VentOutput o = Conduit.drain(in, magma, pa, env);
        return o.drainM3PerS > 0 && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
    }
}
