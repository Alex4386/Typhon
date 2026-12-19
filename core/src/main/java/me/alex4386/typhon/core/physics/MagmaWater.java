package me.alex4386.typhon.core.physics;

import java.util.concurrent.ConcurrentHashMap;

import me.alex4386.typhon.core.field.Iapws97;

/**
 * How much of the magma's heat external water turns into work, by the method Wohletz 2002 describes (read; his source,
 * Wohletz 1986, not read, **verify**): magma and water mix to thermal equilibrium at the confining pressure, then the
 * water expands isentropically to the pressure it is let out at, apart from the fragments ("steam separates from fragmented
 * magma"). That is the air's on land; under standing water, for the jet's share that mixes with the water, the water's
 * where it mixes and the steam condenses ({@link SubmarineJet}, {@link Conduit}). Nothing is fitted: the curve over the water/magma mass ratio R, its peak and the share of the water that ends
 * liquid come out of the water's properties (IAPWS-IF97, {@link Iapws97}).
 *
 * <ul>
 *   <li>Equilibrium, at constant pressure: R (h_w(T_e, p) − h_w(T_w, p)) = C_m (T_m − T_e), with the water liquid,
 *       boiling or steam at T_e. Without the phase change and with constant heat capacities this is Wohletz 2002 eq. 8.
 *   <li>Expansion: the water's entropy at equilibrium is kept down to the pressure it is let out at. Its work is −Δu, that of a
 *       closed mass expanding adiabatically (flag: Wohletz 1986's own form is not read).
 *   <li>Conversion ratio: that work per kg of magma over the magma's heat down to the water's temperature,
 *       R (u_e − u_f) / (C_m (T_m − T_w)).
 *   <li>Condensed share: the water's liquid share after the expansion (all of it where it never boiled).
 * </ul>
 *
 * <p>Flags: the pressure is held at or below {@link Iapws97#MAX_PRESSURE_PA} (16.5 MPa, about 650 m of rock), where
 * region 3 begins; Wohletz 2002 finds 30 MPa changes the conversion little. Water let out at that pressure or above (a vent
 * under some 1.7 km of water) does no work here (flag). Head &amp; Wilson 2003 (section 3, read) find bulk steam explosivity needs
 * a large expansion and so is limited to depths well above the critical pressure of seawater, about 3 km; Kokelaar 1986,
 * whom they cite, **verify**. The magma's own gas and the sediment of wet
 * ground are left out of the mix. Steam above 1073.15 K is region 2 extrapolated.
 *
 * <p>Cost: a mix is a few tens of IF97 evaluations (microseconds). A peak is about a hundred mixes (a millisecond); peaks are cached on the
 * quantised conditions, with the mix at the peak (water short of the peak mixes there, so a conduit solve below it
 * solves no mix), and the quantised conditions are what is solved, so a result never depends on what was solved before.
 * A conduit's pressure drifts a step of the quantum at a time as an eruption goes on, and each new step cost the world's
 * thread a peak: so each peak asked for also has those of the {@value #AHEAD} pressures either side of it solved on a
 * thread of their own ({@link #ahead}), and found in the cache when the conduit gets there (performance; the same peaks).
 */
public final class MagmaWater {
    private MagmaWater() {}

    /** Coldest water taken (K): the triple point. */
    static final double MIN_WATER_K = 273.16;
    /** Ratios searched for the peak (kg/kg): from a trace of water to a hundred times the magma. */
    static final double MIN_RATIO = 1e-3, MAX_RATIO = 100;

    /**
     * What the water and magma meet at.
     *
     * @param magmaK the magma's temperature (K)
     * @param magmaHeatCapacity its specific heat (J/kg/K)
     * @param waterK the water's temperature before it meets the magma (K)
     * @param pressurePa the confining pressure they mix at (Pa)
     * @param airPa the pressure the water expands to (Pa): the air's, or under standing water the water's where it mixes
     * @param sedimentPerWater kg of the wet ground's grains per kg of its water (0 for pure water): heated with the water to
     *        equilibrium, not expanded (Wohletz 2002 eqs. 6 and 7)
     * @param sedimentHeatCapacity the grains' specific heat (J/kg/K)
     */
    public record Conditions(double magmaK, double magmaHeatCapacity, double waterK, double pressurePa, double airPa, double sedimentPerWater,
                             double sedimentHeatCapacity) {
        /** Pure water. */
        public Conditions(double magmaK, double magmaHeatCapacity, double waterK, double pressurePa, double airPa) {
            this(magmaK, magmaHeatCapacity, waterK, pressurePa, airPa, 0, 0);
        }

        /**
         * Temperatures to the kelvin and pressures to 1 % (numerical, flagged), with the pressure held between the air's
         * and {@link Iapws97#MAX_PRESSURE_PA} and the water liquid: these are what is solved. A pressure at that cap stays
         * there, so that quantising again changes nothing.
         */
        public Conditions quantised() {
            double max = Iapws97.MAX_PRESSURE_PA;
            double air = airPa >= max ? max : Math.min(max, q(Math.max(Iapws97.saturationPressurePa(MIN_WATER_K + 1), airPa)));
            double p = pressurePa >= max ? max : Math.clamp(q(pressurePa), air, max);
            double boiling = Iapws97.saturationTemperatureK(p);
            double water = Math.clamp(Math.rint(waterK), MIN_WATER_K, Math.floor(boiling));
            return new Conditions(Math.rint(magmaK), magmaHeatCapacity, water, p, air, sedimentPerWater, sedimentHeatCapacity);
        }

        private static double q(double v) {
            return Math.exp(Math.rint(Math.log(v) * 100) / 100);
        }

        /** The magma's heat per kg down to the water's temperature (J/kg). */
        double magmaHeatJPerKg() {
            return magmaHeatCapacity * (magmaK - waterK);
        }
    }

    /**
     * One mix and its expansion.
     *
     * @param conversion the magma's heat turned into work (0 to 1)
     * @param temperatureK the equilibrium temperature (K)
     * @param pressurePa the pressure it was reached at (Pa)
     * @param steamShare the water's vapour share at equilibrium
     * @param condensedShare the water's liquid share after the expansion
     * @param expandedK the water's temperature after the expansion (K)
     */
    public record Mix(double conversion, double temperatureK, double pressurePa, double steamShare, double condensedShare, double expandedK) {}

    /** The ratio of most work, that work, and the mix there (kept, so that a mix at the peak is not solved again). */
    public record Peak(double ratio, double conversion, Mix mix) {}

    private static final ConcurrentHashMap<Conditions, Peak> PEAKS = new ConcurrentHashMap<>();
    /** Peaks kept before the cache is emptied (numerical). */
    private static final int MAX_CACHED = 4096;

    /** The mix at water/magma mass ratio {@code ratio} under the quantised conditions. */
    public static Mix mix(double ratio, Conditions at) {
        return new Water(at).mix(ratio);
    }

    /**
     * The water's states that do not depend on the ratio, under one set of quantised conditions: the water as it comes, and
     * boiling at the pressure it mixes at and at the one it is let out at. A peak's search solves some hundred mixes under the
     * same conditions; this solves those states once (performance, the same numbers to the bit).
     */
    private static final class Water {
        final Conditions c;
        final double p, hw, cm, tm, tw, grains, ts, pa, tsa;
        final double[] f = new double[5], g = new double[5], fa = new double[5], ga = new double[5], w = new double[5];
        /** No work can be had: no water, magma no hotter than it, or let out at region 3's pressure. */
        final boolean none;

        Water(Conditions at) {
            c = at.quantised();
            p = c.pressurePa();
            cm = c.magmaHeatCapacity();
            tm = c.magmaK();
            tw = c.waterK();
            none = !(tm > tw) || c.airPa() >= Iapws97.MAX_PRESSURE_PA;
            if (none) {
                hw = grains = ts = pa = tsa = 0;
                return;
            }
            Iapws97.region1(p, tw, w);
            hw = w[Iapws97.H];
            // the grains take their heat with the water: per kg of water, σ c_s (T − T_w)
            grains = Math.max(0, c.sedimentPerWater()) * c.sedimentHeatCapacity();
            ts = Iapws97.saturationTemperatureK(p);
            Iapws97.region1(p, ts, f);
            Iapws97.region2(p, ts, g);
            pa = c.airPa();
            tsa = Iapws97.saturationTemperatureK(pa);
            Iapws97.region1(pa, tsa, fa);
            Iapws97.region2(pa, tsa, ga);
        }

        Mix mix(double ratio) {
            if (!(ratio > 0) || none) return new Mix(0, tm, p, 0, 0, tm);
            // equilibrium: what the water holds at T against what the magma gave down to T, less the grains' share
            double held = hw + (cm * (tm - ts) - ratio * grains * (ts - tw)) / ratio;
            double te, x, se, ue;
            if (tm <= ts || held <= f[Iapws97.H]) {
                te = solveEnthalpy(true, p, hw, cm, tm, tw, grains, ratio, tw, Math.min(ts, tm), w);
                x = 0;
                se = w[Iapws97.S];
                ue = w[Iapws97.U];
            } else if (held >= g[Iapws97.H]) {
                te = solveEnthalpy(false, p, hw, cm, tm, tw, grains, ratio, ts, tm, w);
                x = 1;
                se = w[Iapws97.S];
                ue = w[Iapws97.U];
            } else {
                te = ts;
                x = (held - f[Iapws97.H]) / (g[Iapws97.H] - f[Iapws97.H]);
                se = f[Iapws97.S] + x * (g[Iapws97.S] - f[Iapws97.S]);
                ue = f[Iapws97.U] + x * (g[Iapws97.U] - f[Iapws97.U]);
            }
            // isentropic expansion to the pressure it is let out at
            double uf, liquid, tf;
            if (se >= ga[Iapws97.S]) {
                tf = solveEntropy(false, pa, se, tsa, Math.max(tsa, te), w);
                uf = w[Iapws97.U];
                liquid = 0;
            } else if (se <= fa[Iapws97.S]) {
                tf = solveEntropy(true, pa, se, MIN_WATER_K, tsa, w);
                uf = w[Iapws97.U];
                liquid = 1;
            } else {
                double xf = (se - fa[Iapws97.S]) / (ga[Iapws97.S] - fa[Iapws97.S]);
                uf = fa[Iapws97.U] + xf * (ga[Iapws97.U] - fa[Iapws97.U]);
                liquid = 1 - xf;
                tf = tsa;
            }
            double conversion = Math.max(0, ratio * (ue - uf) / c.magmaHeatJPerKg());
            return new Mix(conversion, te, p, x, liquid, tf);
        }
    }

    /**
     * The ratio of most work under the quantised conditions, and its conversion: the largest of a log-spaced scan from
     * {@link #MIN_RATIO} to {@link #MAX_RATIO}, refined by golden section between its neighbours, and of the ratio at which the
     * water just boils dry at equilibrium. That ratio is a kink of the curve, and at low pressure its peak: there the curve
     * has a lower shoulder at the ratio where the expanding steam just stays dry.
     */
    public static Peak peak(Conditions at) {
        Conditions c = at.quantised();
        Peak p = PEAKS.get(c);
        if (p == null) {
            p = searchPeak(c);
            keep(c, p);
        }
        ahead(c);
        return p;
    }

    private static void keep(Conditions c, Peak p) {
        if (PEAKS.size() >= MAX_CACHED) PEAKS.clear();
        PEAKS.put(c, p);
    }

    /** Pressure steps (of the 1 % quantum) either side of a peak asked for whose peaks are solved ahead. */
    static final int AHEAD = 3;
    /**
     * Peaks waiting to be solved ahead, at most: past it the one waiting longest is dropped for the new one (performance; the
     * conduit has moved on from the pressures asked first).
     */
    private static final int AHEAD_QUEUED = 64;
    /** Peaks waiting to be solved ahead, the newest first: the solver takes the newest, which the conduit is nearest to. */
    private static final java.util.concurrent.ConcurrentLinkedDeque<Conditions> WAITING = new java.util.concurrent.ConcurrentLinkedDeque<>();
    private static final java.util.Set<Conditions> QUEUED = ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ThreadPoolExecutor SOLVER = new java.util.concurrent.ThreadPoolExecutor(1, 1, 30,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "typhon-magma-water");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });

    static {
        SOLVER.allowCoreThreadTimeOut(true);
    }

    /**
     * The last conditions whose neighbours were queued: asked again (a conduit's solves mostly are, by its two expansions in
     * turn), nothing is queued. Shared by threads without a lock: a race only queues a peak twice, which is then not solved twice.
     */
    private static final Conditions[] AHEAD_OF = new Conditions[4];
    private static int aheadAt;

    /** Queues the peaks of the pressures {@value #AHEAD} quanta either side of {@code c} that are not cached yet. */
    private static void ahead(Conditions c) {
        if (!(c.pressurePa() < Iapws97.MAX_PRESSURE_PA)) return;
        for (Conditions done : AHEAD_OF) if (c.equals(done)) return;
        AHEAD_OF[aheadAt++ & AHEAD_OF.length - 1] = c;
        double step = Math.log(c.pressurePa()) * 100;
        for (int d = -AHEAD; d <= AHEAD; d++) {
            if (d == 0) continue;
            Conditions n = new Conditions(c.magmaK(), c.magmaHeatCapacity(), c.waterK(), Math.exp((step + d) / 100), c.airPa(),
                    c.sedimentPerWater(), c.sedimentHeatCapacity()).quantised();
            if (n.equals(c) || PEAKS.containsKey(n) || !QUEUED.add(n)) continue;
            WAITING.addFirst(n);
            while (QUEUED.size() > AHEAD_QUEUED) {
                Conditions oldest = WAITING.pollLast();
                if (oldest == null) break;
                QUEUED.remove(oldest);
            }
            SOLVER.execute(MagmaWater::solveWaiting);
        }
    }

    /** Solves the newest peak waiting, if any is left (one task is queued per peak; a dropped peak leaves a task with none). */
    private static void solveWaiting() {
        Conditions n = WAITING.pollFirst();
        if (n == null) return;
        try {
            if (!PEAKS.containsKey(n)) keep(n, searchPeak(n));
        } finally {
            QUEUED.remove(n);
        }
    }

    /** The peak cached for these quantised conditions, or null: for the tests. */
    static Peak cached(Conditions c) {
        return PEAKS.get(c);
    }

    /** A peak searched for now, not cached: for the tests. */
    static Peak search(Conditions c) {
        return searchPeak(c.quantised());
    }

    private static Peak searchPeak(Conditions c) {
        Water water = new Water(c);
        int n = 81;
        double lo = Math.log(MIN_RATIO), hi = Math.log(MAX_RATIO), step = (hi - lo) / (n - 1);
        int best = 0;
        double bestEta = -1;
        for (int i = 0; i < n; i++) {
            double eta = water.mix(Math.exp(lo + i * step)).conversion();
            if (eta > bestEta) {
                bestEta = eta;
                best = i;
            }
        }
        double a = lo + Math.max(0, best - 1) * step, b = lo + Math.min(n - 1, best + 1) * step;
        double k = (Math.sqrt(5) - 1) / 2;
        double x1 = b - k * (b - a), x2 = a + k * (b - a);
        double f1 = water.mix(Math.exp(x1)).conversion(), f2 = water.mix(Math.exp(x2)).conversion();
        while (b - a > 1e-4) {
            if (f1 < f2) {
                a = x1;
                x1 = x2;
                f1 = f2;
                x2 = a + k * (b - a);
                f2 = water.mix(Math.exp(x2)).conversion();
            } else {
                b = x2;
                x2 = x1;
                f2 = f1;
                x1 = b - k * (b - a);
                f1 = water.mix(Math.exp(x1)).conversion();
            }
        }
        double r = Math.exp((a + b) / 2);
        Mix atPeak = water.mix(r);
        Peak found = new Peak(r, atPeak.conversion(), atPeak);
        double dry = boilsDry(c);
        if (dry >= MIN_RATIO && dry <= MAX_RATIO) {
            Mix atDry = water.mix(dry);
            if (atDry.conversion() > found.conversion()) found = new Peak(dry, atDry.conversion(), atDry);
        }
        return found;
    }

    /** The ratio at which the water is just all steam at equilibrium: C_m (T_m − T_s) = R (h_g(T_s) − h_w + σ c_s (T_s − T_w)). */
    private static double boilsDry(Conditions c) {
        double p = c.pressurePa(), ts = Iapws97.saturationTemperatureK(p);
        if (!(c.magmaK() > ts)) return Double.NaN;
        double[] w = new double[5], g = new double[5];
        Iapws97.region1(p, c.waterK(), w);
        Iapws97.region2(p, ts, g);
        double grains = Math.max(0, c.sedimentPerWater()) * c.sedimentHeatCapacity();
        return c.magmaHeatCapacity() * (c.magmaK() - ts) / (g[Iapws97.H] - w[Iapws97.H] + grains * (ts - c.waterK()));
    }

    /**
     * T in [lo, hi] where R (h(T) − h_w + σ c_s (T − T_w)) = C_m (T_m − T), the water liquid (region 1) or steam (region 2):
     * Newton on f' = R (c_p + σ c_s) + C_m, kept inside the bracket by bisection. Leaves the state at T in {@code out}.
     */
    private static double solveEnthalpy(boolean liquid, double p, double hw, double cm, double tm, double tw, double grains, double ratio,
                                        double lo, double hi, double[] out) {
        double t = 0.5 * (lo + hi);
        for (int i = 0; i < 60; i++) {
            state(liquid, p, t, out);
            double fx = ratio * (out[Iapws97.H] - hw + grains * (t - tw)) - cm * (tm - t);
            if (fx > 0) hi = t;
            else lo = t;
            double next = t - fx / (ratio * (out[Iapws97.CP] + grains) + cm);
            // converged before the bracket is asked: at the root itself (f = 0) the step lands on the bracket's end, and a
            // bisection from there would walk the whole bracket down again
            if (Math.abs(next - t) < 1e-9 * t) {
                if (next >= lo && next <= hi) t = next;
                break;
            }
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            t = next;
        }
        state(liquid, p, t, out);
        return t;
    }

    /** T in [lo, hi] where s(p, T) = s: Newton on ds/dT = c_p / T, kept inside the bracket. Leaves the state in {@code out}. */
    private static double solveEntropy(boolean liquid, double p, double s, double lo, double hi, double[] out) {
        double t = 0.5 * (lo + hi);
        for (int i = 0; i < 60; i++) {
            state(liquid, p, t, out);
            double fx = out[Iapws97.S] - s;
            if (fx > 0) hi = t;
            else lo = t;
            double next = t - fx * t / out[Iapws97.CP];
            // converged before the bracket is asked: at the root itself (f = 0) the step lands on the bracket's end, and a
            // bisection from there would walk the whole bracket down again
            if (Math.abs(next - t) < 1e-9 * t) {
                if (next >= lo && next <= hi) t = next;
                break;
            }
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            t = next;
        }
        state(liquid, p, t, out);
        return t;
    }

    private static void state(boolean liquid, double p, double t, double[] out) {
        if (liquid) Iapws97.region1(p, t, out);
        else Iapws97.region2(p, t, out);
    }
}
