package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.physics.VentSurface;

/**
 * The pressure decline of an elastic feed through an open conduit, dP/dt = (q − Q(P)) / C, as the
 * conduit integrator runs it: from where it starts down to the pressure at which the conduit can no
 * longer stay open, by the same ends ({@code MagmaSystem}): the flow stops, rises too slowly to keep the
 * conduit molten at the age it has when the eruption ends ({@link ConduitInput#freezingSpeedMPerS(double)}),
 * or brings too little heat to keep its free surface at the vent from crusting over ({@link VentSurface}).
 * Used to size a guided eruption so that physics ends it after about the time asked for: its duration is
 * {@code C ∫ dP / (Q(P) − q)} over that range.
 */
public final class Decline {
    /**
     * Samples of Q over the decline, taken evenly in x = ln(P − P₀), P₀ = −(ρ_crust − ρ) g L the pressure below which no
     * magma rises. Near P₀ the coherent magma's flow is linear in P − P₀, so the integrand (P − P₀) / Q stays even there,
     * where a waning conduit spends most of its time; where the flow steps up (the magma starts to fragment) it is a step
     * the midpoint rule takes to within a sample. The midpoint rule.
     */
    static final int SAMPLES = 128;

    private final ConduitInput in;
    private final Magma magma;
    private final VentEnvironment env;
    private final double startPa, endPa, startFlow, endFlow, ageS;
    private final double[] p = new double[SAMPLES], w = new double[SAMPLES], q = new double[SAMPLES];

    /**
     * A decline that ends where the steady freezing speed stops the flow, or the free surface does: a conduit that has
     * held magma for long ({@link ConduitInput#freezingAgeS}).
     *
     * @param startPa the overpressure the eruption starts at (Pa)
     */
    public Decline(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
        this(in, magma, env, startPa, Double.POSITIVE_INFINITY);
    }

    /**
     * @param startPa the overpressure the eruption starts at (Pa)
     * @param ageAtEndS how long the conduit will have held magma when the eruption ends (s): the freezing speed of that age
     *                  ends it, as the integrator's does then
     */
    public Decline(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
        this(new Build(in, magma, env, startPa, ageAtEndS).all());
    }

    private Decline(Build b) {
        this.in = b.in;
        this.magma = b.magma;
        this.env = b.env;
        this.startPa = b.startPa;
        this.ageS = b.ageS;
        this.endPa = b.hi;
        System.arraycopy(b.p, 0, p, 0, SAMPLES);
        System.arraycopy(b.w, 0, w, 0, SAMPLES);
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
        private final double startPa, ageS, surfaceM3PerS, floorPa;
        private double lo, hi, x0, dx, least = Double.POSITIVE_INFINITY, startFlow;
        private final double[] p = new double[SAMPLES], w = new double[SAMPLES], q = new double[SAMPLES];
        /** -1: the lowest pressure not tried yet; 0..59 the bisection; then the samples; then the start's flow. */
        private int at = -1;
        private boolean grid;
        private Decline done;

        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
            this(in, magma, env, startPa, Double.POSITIVE_INFINITY);
        }

        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.startPa = startPa;
            this.ageS = ageAtEndS;
            this.surfaceM3PerS = VentSurface.freezingFluxM3PerS(in, magma, env);
            this.floorPa = floorPa(in, magma);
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
                if (flows(in, magma, env, lo, ageS, surfaceM3PerS)) {
                    hi = lo;
                    at = BISECTIONS;
                } else {
                    at = 0;
                }
                return;
            }
            if (at < BISECTIONS) {
                double mid = 0.5 * (lo + hi);
                if (flows(in, magma, env, mid, ageS, surfaceM3PerS)) hi = mid;
                else lo = mid;
                at++;
                return;
            }
            if (!grid) {
                grid = true;
                double top = startPa - floorPa;
                if (top > 0 && startPa > hi) {
                    x0 = Math.log(Math.max(hi - floorPa, 1e-12 * top));
                    dx = (Math.log(top) - x0) / SAMPLES;
                }
            }
            int i = at - BISECTIONS;
            if (i < SAMPLES) {
                double over = Math.exp(x0 + (i + 0.5) * dx);
                p[i] = floorPa + over;
                w[i] = over * dx;
                q[i] = dx > 0 ? flow(in, magma, env, p[i], ageS, surfaceM3PerS) : 0;
                if (dx > 0) least = Math.min(least, q[i]);
                at++;
                return;
            }
            startFlow = flow(in, magma, env, startPa, ageS, surfaceM3PerS);
            at++;
            done = new Decline(this);
        }
    }

    /** The overpressure below which no magma rises through the conduit, whatever it is (Pa): −(ρ_crust − ρ) g L. */
    static double floorPa(ConduitInput in, Magma magma) {
        return -(in.crustDensityKgPerM3() - magma.density()) * Magma.GRAVITY * in.lengthM();
    }

    /** Bisection steps of the end pressure. */
    private static final int BISECTIONS = 60;

    private static double flow(ConduitInput in, Magma magma, VentEnvironment env, double overpressurePa, double ageS, double surfaceM3PerS) {
        VentOutput o = Conduit.drain(in, magma, overpressurePa, env);
        return open(in, o, ageS, surfaceM3PerS) ? o.drainM3PerS : 0;
    }

    /** Whether a flow keeps the conduit open: it drains, faster than the freezing speed of that age and the free surface's freezing flux. */
    private static boolean open(ConduitInput in, VentOutput o, double ageS, double surfaceM3PerS) {
        return o.drainM3PerS > 0 && o.ascentSpeedMPerS >= in.freezingSpeedMPerS(ageS) && o.drainM3PerS >= surfaceM3PerS;
    }

    /** Dense-rock flux through the conduit at an overpressure (m³/s); 0 where it would not stay open. */
    public double flowM3PerS(double overpressurePa) {
        return flow(in, magma, env, overpressurePa, ageS, VentSurface.freezingFluxM3PerS(in, magma, env));
    }

    /** The decline's samples, from its end up: their overpressure (Pa), the span of pressure each stands for (Pa) and its flux (m³/s). */
    public double samplePa(int i) {
        return p[i];
    }

    public double sampleWidthPa(int i) {
        return w[i];
    }

    public double sampleFlowM3PerS(int i) {
        return q[i];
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
            if (!(w[i] > 0)) continue;
            double net = q[i] - rechargeM3PerS;
            if (!(net > 0)) return Double.POSITIVE_INFINITY;
            sum += w[i] / net;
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

    /**
     * The decline a running conduit follows from now, for a feed of a known capacity and recharge, ended as the integrator
     * ends it at the age the conduit then has. The conduit is {@code ageNowS} old; the freezing speed is the steady one from
     * {@link ConduitInput#freezingAgeS} on, and none before:
     * <ul>
     * <li>where the flow reaches the steady speed's end once the conduit is that old, it ends there;</li>
     * <li>else it runs on to the free surface's end, if it gets there before that age;</li>
     * <li>else it ends at that age, at the pressure it then has (to within a sample).</li>
     * </ul>
     */
    public static Decline followed(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageNowS, double capacityM3PerPa,
                                   double rechargeM3PerS) {
        double cools = in.freezingAgeS() - ageNowS;
        Decline steady = new Decline(in, magma, env, startPa);
        if (!(cools > 0) || steady.durationS(capacityM3PerPa, rechargeM3PerS) >= cools) return steady;
        Decline young = new Decline(in, magma, env, startPa, ageNowS);
        if (!(young.durationS(capacityM3PerPa, rechargeM3PerS) > cools)) return young;
        // from the top down to where the young decline has run for as long as the conduit takes to cool
        double t = 0;
        for (int i = SAMPLES - 1; i >= 0; i--) {
            if (!(young.w[i] > 0)) continue;
            double net = young.q[i] - rechargeM3PerS;
            if (!(net > 0)) break; // the recharge holds it up there (flag: it would freeze once the conduit has cooled)
            t += capacityM3PerPa * young.w[i] / net;
            if (t >= cools) {
                // the sample's lower edge: the samples are even in ln(P − P₀), each w = (P − P₀) dx wide
                double over = young.p[i] - floorPa(in, magma);
                return new Decline(young, young.p[i] - over * -Math.expm1(-0.5 * young.w[i] / over));
            }
        }
        return young;
    }

    /** This decline ended at {@code endPa} instead: the samples below it dropped. */
    private Decline(Decline d, double endPa) {
        this.in = d.in;
        this.magma = d.magma;
        this.env = d.env;
        this.startPa = d.startPa;
        this.ageS = d.ageS;
        this.endPa = Math.max(d.endPa, endPa);
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) {
            p[i] = d.p[i];
            q[i] = d.q[i];
            w[i] = d.p[i] >= this.endPa ? d.w[i] : 0;
            if (w[i] > 0) least = Math.min(least, q[i]);
        }
        this.startFlow = d.startFlow;
        this.endFlow = Double.isFinite(least) ? least : 0;
    }

    /** The lowest overpressure at which the conduit still flows and stays open, below {@code startPa}, at that age. */
    static double endPressure(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
        EndSearch search = new EndSearch(in, magma, env, startPa, ageAtEndS);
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
        private final double ageS, surfaceM3PerS;
        private double lo, hi;
        /** -1: the lowest pressure not tried yet; 0..BISECTIONS - 1 the bisection; BISECTIONS done. */
        private int at = -1;

        /** At the steady freezing speed: a conduit that has held magma for long. */
        EndSearch(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
            this(in, magma, env, startPa, Double.POSITIVE_INFINITY);
        }

        EndSearch(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.ageS = ageAtEndS;
            this.surfaceM3PerS = VentSurface.freezingFluxM3PerS(in, magma, env);
            this.lo = -in.crustDensityKgPerM3() * Magma.GRAVITY * in.lengthM();
            this.hi = startPa;
        }

        /** One conduit solve. */
        void step() {
            if (at == -1) {
                if (flows(in, magma, env, lo, ageS, surfaceM3PerS)) {
                    hi = lo;
                    at = BISECTIONS;
                } else {
                    at = 0;
                }
                return;
            }
            if (at >= BISECTIONS) return;
            double mid = 0.5 * (lo + hi);
            if (flows(in, magma, env, mid, ageS, surfaceM3PerS)) hi = mid;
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

    private static boolean flows(ConduitInput in, Magma magma, VentEnvironment env, double pa, double ageS, double surfaceM3PerS) {
        return open(in, Conduit.drain(in, magma, pa, env), ageS, surfaceM3PerS);
    }
}
