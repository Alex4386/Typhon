package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.EruptionClassifier.Style;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.physics.VentSurface;

/**
 * The pressure decline of an elastic feed through an open conduit, dP/dt = (q − Q(P)) / C, as the
 * conduit integrator runs it: from where it starts down to the pressure at which the conduit can no
 * longer stay open, by the same ends ({@code MagmaSystem}): the flow stops, rises too slowly to keep the
 * conduit molten at the age it has when the eruption ends ({@link ConduitInput#freezingSpeedMPerS(double)}),
 * or brings less heat than the crust over its free surface at the vent loses at the crust's age ({@link VentSurface}).
 * Used to size a guided eruption: its duration is {@code C ∫ dP / (Q(P) − q)} over that range.
 *
 * <p>The crust starts where the flow falls below what keeps the surface molten, and its loss falls as it ages, so where the
 * crust ends the flow depends on how fast the pressure falls, that is on the capacity and the recharge: {@link #end} walks
 * the samples down with the clock. The samples reach down to where the conduit would end with no free surface.
 *
 * <p>A guided eruption's time counts only while the vent shows the style asked for (owner decision 11: a Hawaiian's time is
 * its fountain's). A decline built for a style finds the pressure below which the steady vent no longer shows it
 * ({@link #styleEndPa}); {@link #styleDurationS} is the time down to there, and the decline runs on below it to its end.
 */
public final class Decline {
    /**
     * Samples of Q over the decline, taken evenly in x = ln(P − P₀), P₀ = −(ρ_crust − ρ) g L the pressure at which a
     * bubble-free column stands at the vent. Near P₀ such a flow is linear in P − P₀, so the integrand (P − P₀) / Q stays even
     * there; where the flow steps up (the magma starts to fragment) it is a step the midpoint rule takes to within a sample.
     * Where the magma's bubbles carry the flow below P₀ to an end of its own, the samples are taken over another base
     * ({@link Build#basePa}). The midpoint rule.
     */
    static final int SAMPLES = 128;

    private final ConduitInput in;
    private final Magma magma;
    private final VentEnvironment env;
    private final double startPa, endPa, lowestPa, startFlow, endFlow, ageS, surfaceM3PerS;
    /** The pressure the samples are even in the logarithm over ({@link Build#basePa}; Pa). */
    private final double basePa;
    /**
     * The overpressure below which the steady vent no longer shows the style the decline was built for (Pa); NaN where none
     * was asked, the start does not show it, or it holds down to the lowest sample.
     */
    private final double styleEndPa;
    /**
     * Where the recharge holds the flow up before an end: when the conduit, held there, freezes (s from the start), once it
     * has cooled ({@link #followed}); NaN where it is held for good.
     */
    private final double heldEndS;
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

    /**
     * As {@link #Decline(ConduitInput, Magma, VentEnvironment, double, double)}, with the pressure where the vent stops
     * showing {@code style} found ({@link #styleEndPa}); null for none.
     */
    public Decline(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS, Style style) {
        this(new Build(in, magma, env, startPa, ageAtEndS, style).all());
    }

    private Decline(Build b) {
        this.in = b.in;
        this.magma = b.magma;
        this.env = b.env;
        this.startPa = b.startPa;
        this.ageS = b.ageS;
        this.surfaceM3PerS = b.surfaceM3PerS;
        this.heldEndS = Double.NaN;
        this.endPa = b.openEnd;
        this.lowestPa = b.lowest;
        this.basePa = b.basePa;
        this.styleEndPa = b.styleEnd;
        System.arraycopy(b.p, 0, p, 0, SAMPLES);
        System.arraycopy(b.w, 0, w, 0, SAMPLES);
        System.arraycopy(b.q, 0, q, 0, SAMPLES);
        this.startFlow = b.startFlow;
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) if (w[i] > 0 && p[i] >= endPa) least = Math.min(least, q[i]);
        this.endFlow = Double.isFinite(least) ? least : 0;
    }

    /**
     * A decline worked out a flow at a time ({@link #step}), so that it can be spread over steps within a
     * budget: the lowest end's bisection (no free surface), the uncrusted surface's end's, then the samples, then the
     * start's flow, then, for a style, where the vent stops showing it. The same numbers as the constructor's.
     */
    public static final class Build {
        private final ConduitInput in;
        private final Magma magma;
        private final VentEnvironment env;
        private final double startPa, ageS, surfaceM3PerS, floorPa;
        /**
         * The pressure the samples are even in ln(P − base) over: P₀ where the decline ends above it. Where it ends below (the
         * magma's bubbles carry it there, {@link Conduit}), the flow does not fall towards P₀ and the samples are near even
         * in P: the base lies as far under the lowest end as the start lies over it.
         */
        private double basePa;
        private final Style style;
        private double lo, hi, lowest, openEnd, x0, dx, startFlow;
        /** The style's search: -1 the start not tried; then the bisection over the samples; then that of the pressure. */
        private int styleAt = -1, styleBisections, styleLow, styleHigh;
        private double styleGood, styleBad = Double.NaN, styleEnd = Double.NaN;
        private final double[] p = new double[SAMPLES], w = new double[SAMPLES], q = new double[SAMPLES];
        /**
         * -1: the lowest pressure not tried yet; 0..59 the bisection of the end with no free surface; 60: its lowest tried
         * against the uncrusted surface; 61..120 that bisection; then the samples; then the start's flow.
         */
        private int at = -1;
        private boolean grid;
        private Decline done;

        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa) {
            this(in, magma, env, startPa, Double.POSITIVE_INFINITY);
        }

        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
            this(in, magma, env, startPa, ageAtEndS, null);
        }

        /** @param style the style whose end to find ({@link Decline#styleEndPa}); null for none */
        public Build(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS, Style style) {
            this.style = style;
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
            while (done == null) one();
            return this;
        }

        /** The decline, once {@link #step} said it is done. */
        public Decline decline() {
            return done;
        }

        private static final int OPEN = BISECTIONS, SAMPLING = 2 * BISECTIONS + 1;

        private void one() {
            if (at == -1) {
                if (flows(in, magma, env, lo, ageS, 0)) {
                    hi = lo;
                    at = BISECTIONS;
                } else {
                    at = 0;
                }
                return;
            }
            if (at < OPEN) {
                double mid = 0.5 * (lo + hi);
                if (flows(in, magma, env, mid, ageS, 0)) hi = mid;
                else lo = mid;
                at++;
                return;
            }
            if (at == OPEN) {
                // the uncrusted surface's end lies at or above the lowest
                lowest = hi;
                lo = lowest;
                hi = startPa;
                if (!(surfaceM3PerS > 0) || flows(in, magma, env, lo, ageS, surfaceM3PerS)) {
                    hi = lo;
                    at = SAMPLING;
                } else {
                    at++;
                }
                if (at == SAMPLING) openEnd = hi;
                return;
            }
            if (at < SAMPLING) {
                double mid = 0.5 * (lo + hi);
                if (flows(in, magma, env, mid, ageS, surfaceM3PerS)) hi = mid;
                else lo = mid;
                at++;
                if (at == SAMPLING) openEnd = hi;
                return;
            }
            if (!grid) {
                grid = true;
                basePa = lowest > floorPa ? floorPa : lowest - (startPa - lowest);
                double top = startPa - basePa;
                if (top > 0 && startPa > lowest) {
                    x0 = Math.log(Math.max(lowest - basePa, 1e-12 * top));
                    dx = (Math.log(top) - x0) / SAMPLES;
                }
            }
            int i = at - SAMPLING;
            if (i < SAMPLES) {
                double over = Math.exp(x0 + (i + 0.5) * dx);
                p[i] = basePa + over;
                w[i] = over * dx;
                q[i] = dx > 0 ? flow(in, magma, env, p[i], ageS, 0) : 0;
                at++;
                return;
            }
            if (at == SAMPLING + SAMPLES) {
                startFlow = flow(in, magma, env, startPa, ageS, surfaceM3PerS);
                at++;
                if (style == null) done = new Decline(this);
                return;
            }
            if (styleStep()) done = new Decline(this);
        }

        /**
         * One conduit solve of the style's search; true once it is done. The start first: where it does not show the style,
         * none is found. Then a bisection over the samples for the highest that does not show it, below the lowest that does
         * (flag: the style is taken to hold above its end and not below, as a waning feed shows it), and the bisection of the
         * pressure between the two.
         */
        private boolean styleStep() {
            if (styleAt == -1) {
                if (!shows(startPa)) return true;
                styleAt = 0;
                styleLow = 0;
                while (styleLow < SAMPLES && !(w[styleLow] > 0)) styleLow++;
                if (styleLow == SAMPLES) return true; // no samples: a decline with no length
                styleLow--; // below the lowest sample: taken as not showing it until a sample says
                styleHigh = SAMPLES; // the start, which shows it
                return false;
            }
            if (styleBad != styleBad) {
                if (styleHigh - styleLow > 1) {
                    int mid = (styleLow + styleHigh) >>> 1;
                    if (shows(p[mid])) styleHigh = mid;
                    else styleLow = mid;
                    return false;
                }
                if (styleLow < 0 || !(w[styleLow] > 0)) return true; // it holds down to the lowest sample
                styleGood = styleHigh == SAMPLES ? startPa : p[styleHigh];
                styleBad = p[styleLow];
            }
            double mid = 0.5 * (styleGood + styleBad);
            if (shows(mid)) styleGood = mid;
            else styleBad = mid;
            if (++styleBisections < STYLE_BISECTIONS) return false;
            styleEnd = styleGood;
            return true;
        }

        private boolean shows(double pa) {
            return EruptionClassifier.style(Conduit.solve(in, magma, pa, env)) == style;
        }
    }

    /** Bisection steps of the style's end (numerical): 2^-24 of a sample's span. */
    private static final int STYLE_BISECTIONS = 24;

    /** The overpressure at which a bubble-free column stands with its top at the vent (Pa): −(ρ_crust − ρ) g L. */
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

    /** Dense-rock flux through the conduit at an overpressure (m³/s); 0 where it would not stay open with its surface uncrusted. */
    public double flowM3PerS(double overpressurePa) {
        return flow(in, magma, env, overpressurePa, ageS, surfaceM3PerS);
    }

    /**
     * The decline's samples, from its lowest end up: their overpressure (Pa), the span of pressure each stands for (Pa) and
     * its flux (m³/s). They reach below {@link #endPa} where a crust can carry the flow further ({@link #end}).
     */
    public double samplePa(int i) {
        return p[i];
    }

    public double sampleWidthPa(int i) {
        return w[i];
    }

    public double sampleFlowM3PerS(int i) {
        return q[i];
    }

    /** The overpressure at which the flow can no longer keep the surface uncrusted, or the conduit ends before that (Pa). */
    public double endPa() {
        return endPa;
    }

    /** The overpressure at which the conduit ends with no free surface (Pa): the samples' lowest edge. */
    public double lowestPa() {
        return lowestPa;
    }

    public double startPa() {
        return startPa;
    }

    /** Flux at the start (m³/s): what a steady state at the start pressure needs as recharge. */
    public double startFlowM3PerS() {
        return startFlow;
    }

    /**
     * The least flux down to {@link #endPa} (m³/s): a recharge at or above it never lets the eruption end, as it holds the
     * surface uncrusted.
     */
    public double endFlowM3PerS() {
        return endFlow;
    }

    /**
     * Where and when the decline ends for a capacity, a recharge and the age the vent's crust has at its start.
     *
     * @param durationS from the start (s); infinite where the recharge holds the flow up before an end
     * @param endPa the overpressure it ends at (Pa); NaN where it does not end
     * @param crusted whether the crust over the free surface ended it
     * @param lowest the lowest sample reached, or −1 for none
     */
    public record End(double durationS, double endPa, boolean crusted, int lowest) {
        public boolean endless() {
            return Double.isInfinite(durationS);
        }
    }

    /**
     * Walks the samples down with the clock t = C ∫ dP / (Q − q). Where the flow falls below the uncrusted surface's
     * freezing flux a crust starts (interpolated between samples); the decline ends where the flow falls below the freezing
     * flux of the crust of its age ({@link VentSurface#freezingFluxM3PerS(ConduitInput, Magma, VentEnvironment, double)}),
     * interpolated between the samples' midpoints, else at the lowest sample. A flow back above the uncrusted surface's flux
     * carries the crust off, as the integrator does.
     *
     * @param crustAgeS the age of the crust at the start (s), 0 for an uncrusted surface
     */
    public End end(double capacityM3PerPa, double rechargeM3PerS, double crustAgeS) {
        double floor = basePa, skin = VentSurface.skinAgeS(magma);
        double t = 0, onset = crustAgeS > 0 ? -crustAgeS : Double.NaN;
        boolean crusting = crustAgeS > 0;
        double prevMid = Double.NaN, prevQ = Double.NaN, prevX = Double.NaN, prevG = Double.NaN;
        int lowest = -1;
        for (int i = SAMPLES - 1; i >= 0; i--) {
            if (!(w[i] > 0)) continue;
            double net = q[i] - rechargeM3PerS;
            if (!(net > 0)) return heldEndS == heldEndS ? new End(Math.max(t, heldEndS), p[i], false, i) : new End(Double.POSITIVE_INFINITY, Double.NaN, false, i);
            double dt = capacityM3PerPa * w[i] / net, mid = t + 0.5 * dt, over = p[i] - floor, x = Math.log(over);
            if (surfaceM3PerS > 0) {
                if (q[i] >= surfaceM3PerS) {
                    crusting = false;
                    prevG = Double.NaN;
                } else {
                    if (!crusting) {
                        crusting = true;
                        onset = prevQ == prevQ ? prevMid + (prevQ - surfaceM3PerS) / (prevQ - q[i]) * (mid - prevMid) : 0;
                    }
                    double age = mid - onset;
                    if (age > skin) {
                        double g = VentSurface.freezingFluxM3PerS(in, magma, env, age) - q[i];
                        if (g > 0) {
                            if (prevG == prevG) {
                                double f = -prevG / (g - prevG);
                                return new End(prevMid + f * (mid - prevMid), floor + Math.exp(prevX + f * (x - prevX)), true, i);
                            }
                            // its upper edge: the samples are even in ln(P − base), each w = (P − base) dx wide
                            return new End(t, floor + over * Math.exp(0.5 * w[i] / over), true, i);
                        }
                        prevG = g;
                    }
                }
            }
            prevMid = mid;
            prevQ = q[i];
            prevX = x;
            t += dt;
            lowest = i;
        }
        return new End(t, Math.min(startPa, lowestPa), false, lowest);
    }

    /** Duration of the decline (s) for a capacity and a recharge, from an uncrusted surface. */
    public double durationS(double capacityM3PerPa, double rechargeM3PerS) {
        return durationS(capacityM3PerPa, rechargeM3PerS, 0);
    }

    /** Duration of the decline (s) for a capacity, a recharge and the age of the vent's crust at the start ({@link #end}). */
    public double durationS(double capacityM3PerPa, double rechargeM3PerS, double crustAgeS) {
        return end(capacityM3PerPa, rechargeM3PerS, crustAgeS).durationS();
    }

    /**
     * The overpressure below which the steady vent no longer shows the style the decline was built for (Pa); NaN where none
     * was asked, the start does not show it, or it holds down to the lowest sample.
     */
    public double styleEndPa() {
        return styleEndPa;
    }

    /**
     * How long the vent shows the style the decline was built for (s): the time down to {@link #styleEndPa}, or the whole
     * decline where that comes first or none was found ({@link #durationS(double, double, double)}). Infinite where the
     * recharge holds the flow up before.
     */
    public double styleDurationS(double capacityM3PerPa, double rechargeM3PerS, double crustAgeS) {
        double whole = durationS(capacityM3PerPa, rechargeM3PerS, crustAgeS);
        if (styleEndPa != styleEndPa) return whole;
        return Math.min(whole, timeDownToS(styleEndPa, capacityM3PerPa, rechargeM3PerS));
    }

    /**
     * The time the feed takes from the start down to {@code pa} (s), C ∫ dP / (Q − q) over the samples above it, the sample
     * that holds it by its share above it; infinite where the recharge holds the flow up before.
     */
    private double timeDownToS(double pa, double capacityM3PerPa, double rechargeM3PerS) {
        double floor = basePa, t = 0;
        for (int i = SAMPLES - 1; i >= 0; i--) {
            if (!(w[i] > 0)) continue;
            double net = q[i] - rechargeM3PerS;
            if (!(net > 0)) return Double.POSITIVE_INFINITY;
            // the samples are even in ln(P − base), each w = (P − base) dx wide about its pressure
            double over = p[i] - floor, half = 0.5 * w[i] / over;
            double upper = floor + over * Math.exp(half), lower = floor + over * Math.exp(-half);
            double share = lower >= pa ? 1 : Math.clamp((upper - pa) / (upper - lower), 0, 1);
            t += capacityM3PerPa * w[i] * share / net;
            if (share < 1) return t;
        }
        return t;
    }

    /** The capacity at which the vent shows the style for {@code durationS} ({@link #styleDurationS}; m³/Pa); NaN where none does. */
    public double capacityForStyle(double durationS, double rechargeM3PerS, double crustAgeS) {
        CapacitySearch search = styleCapacitySearch(durationS, rechargeM3PerS, crustAgeS);
        search.step(() -> false);
        return search.capacity();
    }

    /** {@link #capacityForStyle} a walk of the samples at a time, to spread over steps within a budget. */
    public CapacitySearch styleCapacitySearch(double durationS, double rechargeM3PerS, double crustAgeS) {
        return new CapacitySearch(durationS, rechargeM3PerS, crustAgeS, true);
    }

    /** The capacity at which the decline lasts {@code durationS} with that recharge (m³/Pa), from an uncrusted surface. */
    public double capacityFor(double durationS, double rechargeM3PerS) {
        return capacityFor(durationS, rechargeM3PerS, 0);
    }

    /**
     * The capacity at which the decline lasts {@code durationS} with that recharge and crust (m³/Pa); NaN where none does.
     * The duration grows with the capacity (the pressure falls more slowly, and the crust is older where the flow meets
     * it), so it is bisected: first a capacity that lasts longer, by doubling from the one of the decline with no crust.
     */
    public double capacityFor(double durationS, double rechargeM3PerS, double crustAgeS) {
        CapacitySearch search = capacitySearch(durationS, rechargeM3PerS, crustAgeS);
        search.step(() -> false);
        return search.capacity();
    }

    /** {@link #capacityFor(double, double, double)} a walk of {@link #end} at a time, to spread over steps within a budget. */
    public CapacitySearch capacitySearch(double durationS, double rechargeM3PerS, double crustAgeS) {
        return new CapacitySearch(durationS, rechargeM3PerS, crustAgeS, false);
    }

    /** {@link #capacityFor(double, double, double)} a walk of {@link #end} at a time: the same numbers. */
    public final class CapacitySearch {
        private final double durationS, recharge, crustAgeS;
        /** Whether the time asked is the style's ({@link #styleDurationS}), not the whole decline's. */
        private final boolean style;
        private double hi = Double.NaN, lo;
        private int grow, bisections;
        private boolean bracketed, done;
        private double capacity = Double.NaN;

        private CapacitySearch(double durationS, double rechargeM3PerS, double crustAgeS, boolean style) {
            this.style = style;
            this.durationS = durationS;
            this.recharge = rechargeM3PerS;
            this.crustAgeS = crustAgeS;
            done = !(durationS > 0);
        }

        /** Walks until done, or until {@code stop} says so after a walk; true once done. */
        public boolean step(java.util.function.BooleanSupplier stop) {
            while (!done) {
                one();
                if (!done && stop.getAsBoolean()) return false;
            }
            return true;
        }

        private void one() {
            if (hi != hi) {
                // first a capacity that lasts longer, by doubling from the one of the decline with no crust
                double unit = lasts(1);
                hi = Double.isFinite(unit) && unit > 0 ? durationS / unit : 1;
                return;
            }
            if (!bracketed) {
                if (lasts(hi) >= durationS) bracketed = true;
                else if (++grow > CAPACITY_DOUBLINGS) done = true;
                else hi *= 2;
                return;
            }
            double mid = 0.5 * (lo + hi);
            if (lasts(mid) < durationS) lo = mid;
            else hi = mid;
            if (++bisections < CAPACITY_BISECTIONS) return;
            double c = 0.5 * (lo + hi);
            capacity = c > 0 ? c : Double.NaN;
            done = true;
        }

        private double lasts(double capacity) {
            return style ? styleDurationS(capacity, recharge, crustAgeS) : durationS(capacity, recharge, crustAgeS);
        }

        /** The capacity (m³/Pa), once done; NaN where none lasts that long. */
        public double capacity() {
            return capacity;
        }
    }

    /** Numerical, not physics: the doublings a capacity's bracket may take, and its bisections (to round-off). */
    private static final int CAPACITY_DOUBLINGS = 200, CAPACITY_BISECTIONS = 64;

    /**
     * The recharge at which a feed of that capacity declines for {@code durationS} (m³/s): 0 if it
     * lasts that long without any, and NaN where even a recharge just short of the end flux does not
     * make it last that long (that cannot happen: the duration grows without bound towards it).
     */
    public double rechargeFor(double capacityM3PerPa, double durationS) {
        return rechargeFor(capacityM3PerPa, durationS, 0);
    }

    /** As {@link #rechargeFor(double, double)}, with the vent's crust that old at the start. */
    public double rechargeFor(double capacityM3PerPa, double durationS, double crustAgeS) {
        if (durationS(capacityM3PerPa, 0, crustAgeS) >= durationS) return 0;
        double lo = 0, hi = endFlow;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi);
            if (durationS(capacityM3PerPa, mid, crustAgeS) < durationS) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** As {@link #rechargeFor(double, double, double)}, for the time the vent shows the style ({@link #styleDurationS}). */
    public double rechargeForStyle(double capacityM3PerPa, double durationS, double crustAgeS) {
        if (styleDurationS(capacityM3PerPa, 0, crustAgeS) >= durationS) return 0;
        // a recharge at the least flow over the style's span holds it there for good
        double least = endFlow;
        if (styleEndPa == styleEndPa) {
            least = Double.POSITIVE_INFINITY;
            for (int i = 0; i < SAMPLES; i++) if (w[i] > 0 && p[i] >= styleEndPa) least = Math.min(least, q[i]);
            if (!Double.isFinite(least)) least = endFlow;
        }
        double lo = 0, hi = least;
        for (int i = 0; i < 80; i++) {
            double mid = 0.5 * (lo + hi);
            if (styleDurationS(capacityM3PerPa, mid, crustAgeS) < durationS) lo = mid;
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
     * Its {@link #end} is taken with the vent's crust as old as it is now ({@code crustAgeS}).
     */
    public static Decline followed(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageNowS, double capacityM3PerPa,
                                   double rechargeM3PerS, double crustAgeS) {
        Follow f = new Follow(in, magma, env, startPa, ageNowS, capacityM3PerPa, rechargeM3PerS, crustAgeS);
        while (!f.done()) f.step();
        return f.decline();
    }

    /**
     * {@link #followed} a conduit solve at a time, so that it can be spread over steps within a budget: the steady decline,
     * then, where the conduit is still young when that one would end, the young one. The same numbers.
     */
    public static final class Follow {
        private final ConduitInput in;
        private final Magma magma;
        private final VentEnvironment env;
        private final double startPa, ageNowS, capacity, recharge, crustAgeS;
        private final Build steady;
        private Build young;
        private Decline done;

        public Follow(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageNowS, double capacityM3PerPa, double rechargeM3PerS,
                      double crustAgeS) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.startPa = startPa;
            this.ageNowS = ageNowS;
            this.capacity = capacityM3PerPa;
            this.recharge = rechargeM3PerS;
            this.crustAgeS = crustAgeS;
            this.steady = new Build(in, magma, env, startPa);
        }

        /** One conduit solve, or the end's walk. */
        public void step() {
            if (done != null) return;
            if (young == null) {
                if (steady.done == null) {
                    steady.one();
                    return;
                }
                double cools = in.freezingAgeS() - ageNowS;
                Decline s = steady.done;
                if (!(cools > 0) || s.durationS(capacity, recharge, crustAgeS) >= cools) {
                    done = s;
                    return;
                }
                young = new Build(in, magma, env, startPa, ageNowS);
                return;
            }
            if (young.done == null) {
                young.one();
                return;
            }
            done = cut(young.done, in.freezingAgeS() - ageNowS, capacity, recharge, crustAgeS);
        }

        public boolean done() {
            return done != null;
        }

        /** The decline, once {@link #done}. */
        public Decline decline() {
            return done;
        }

        /** Where it ends, once {@link #done}. */
        public End end() {
            return done.end(capacity, recharge, crustAgeS);
        }
    }

    /**
     * The young decline, ended at the pressure it has once the conduit has cooled ({@code coolsS} from now), if it gets there.
     * Where the recharge holds its flow up before then, it is held there until the conduit has cooled, and the steady freezing
     * speed, whose end lies above (the steady decline ends before the conduit cools), freezes it then: as the integrator.
     */
    private static Decline cut(Decline young, double coolsS, double capacityM3PerPa, double rechargeM3PerS, double crustAgeS) {
        if (!(young.durationS(capacityM3PerPa, rechargeM3PerS, crustAgeS) > coolsS)) return young;
        // from the top down to where the young decline has run for as long as the conduit takes to cool
        double t = 0;
        for (int i = SAMPLES - 1; i >= 0; i--) {
            if (!(young.w[i] > 0)) continue;
            double net = young.q[i] - rechargeM3PerS;
            double over = young.p[i] - young.basePa;
            if (!(net > 0)) return new Decline(young, young.p[i], coolsS); // the recharge holds it up there until it has cooled
            t += capacityM3PerPa * young.w[i] / net;
            if (t >= coolsS) {
                // the sample's lower edge: the samples are even in ln(P − base), each w = (P − base) dx wide
                return new Decline(young, young.p[i] - over * -Math.expm1(-0.5 * young.w[i] / over), Double.NaN);
            }
        }
        return young;
    }

    /** This decline ended at {@code endPa} instead: the samples below it dropped; {@code heldEndS} as {@link #heldEndS}. */
    private Decline(Decline d, double endPa, double heldEndS) {
        this.heldEndS = heldEndS;
        this.in = d.in;
        this.magma = d.magma;
        this.env = d.env;
        this.startPa = d.startPa;
        this.ageS = d.ageS;
        this.surfaceM3PerS = d.surfaceM3PerS;
        this.lowestPa = Math.max(d.lowestPa, endPa);
        this.basePa = d.basePa;
        this.endPa = Math.max(d.endPa, endPa);
        this.styleEndPa = d.styleEndPa;
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) {
            p[i] = d.p[i];
            q[i] = d.q[i];
            w[i] = d.p[i] >= this.lowestPa ? d.w[i] : 0;
            if (w[i] > 0 && p[i] >= this.endPa) least = Math.min(least, q[i]);
        }
        this.startFlow = d.startFlow;
        this.endFlow = Double.isFinite(least) ? least : 0;
    }

    /**
     * The lowest overpressure at which the conduit still flows and stays open, below {@code startPa}, at that age, with its
     * free surface uncrusted.
     */
    static double endPressure(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
        EndSearch search = new EndSearch(in, magma, env, startPa, ageAtEndS);
        while (!search.done()) search.step();
        return search.endPa();
    }

    /**
     * The lowest overpressure at which the conduit still flows and stays open, below {@code startPa}, at that age, under a
     * crust: with no end from its free surface (the decline's {@link #lowestPa}).
     */
    static double lowestPressure(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
        EndSearch search = new EndSearch(in, magma, env, startPa, ageAtEndS, false);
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

        EndSearch(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS) {
            this(in, magma, env, startPa, ageAtEndS, true);
        }

        /** @param surface whether the uncrusted free surface ends it */
        EndSearch(ConduitInput in, Magma magma, VentEnvironment env, double startPa, double ageAtEndS, boolean surface) {
            this.in = in;
            this.magma = magma;
            this.env = env;
            this.ageS = ageAtEndS;
            this.surfaceM3PerS = surface ? VentSurface.freezingFluxM3PerS(in, magma, env) : 0;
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
