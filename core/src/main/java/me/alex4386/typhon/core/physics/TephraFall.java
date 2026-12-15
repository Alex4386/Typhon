package me.alex4386.typhon.core.physics;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Tephra fall from an eruption column: an analytic advection-diffusion sum of the Tephra2 type (Suzuki
 * 1983; Bonadonna et al. 2005, read, and Tephra2's source code, read). Pure: no world, no clock, no dice.
 *
 * <p>The mass is split into {@link #BINS} grain-size classes one φ wide, centred on φ = −6 to +8
 * (φ = −log2 of the size in mm), plus one class of {@link #AGGREGATES aggregates} of fine ash. Each class
 * is released at a set of heights. From each height it falls at its settling velocity
 * ({@link #settlingMPerS}, the three regimes of Bonadonna et al. 1998) through the layers of the air,
 * drifts with each layer's wind, and spreads. Where it lands it is a 2-D Gaussian ({@link Puff}):
 * <pre>
 *   load(x, z) = Σ m / (2π σ²) · exp(−((x − X)² + (z − Z)²) / (2σ²))
 * </pre>
 * with X, Z the source plus the drift summed over the fall, and σ² = σ₀² + (4/5) C t^{5/2}: the
 * source's own width σ₀ (the plume or umbrella it falls from) plus the atmospheric spreading over the
 * fall time t (Suzuki 1983's power law, Bonadonna et al. 2005 eq. 8, eddy constant C = {@link #EDDY_C}).
 *
 * <p>Bonadonna et al. 2005 write that law as 1.6 C t^{5/2} and its linear partner as 4 K t (eqs. 6, 8) in
 * a Gaussian exp(−r²/(2σ²)) (eq. 5); Tephra2's code puts the same 4 K t into exp(−r²/(4 K t)), a
 * variance of 2 K t per axis, which is Fick's. The code's convention is kept (per axis: 2 K t, and
 * (4/5) C t^{5/2}); it is the one the published fits (Colima, Kaharoa, Ruapehu) were made with.
 *
 * <p>Tephra2 adds the linear law with a fitted coefficient K for falls shorter than a fitted fall-time
 * threshold, and widens the source by diffusion times of the column's height (eqs. 6–9). The fits put
 * K at 1 to 10 m²/s for Ruapehu and Kaharoa (Table 1), so short falls spread by little more than the
 * source; here the plume and umbrella are solved ({@link Column}), their width is the source width, and
 * the power law added to it stays small for short falls. So neither K nor the threshold (which the
 * paper says is "not well defined based on theory") is needed. The Tephra2 form can still be built
 * from the same pieces ({@link Puff} takes any σ²): the reference test does.
 */
public final class TephraFall {
    private TephraFall() {}

    /** φ of the coarsest bin's centre and the number of one-φ bins (−6 to +8: 64 mm to 4 µm). */
    public static final int PHI_MIN = -6, BINS = 15;
    /** The class of aggregated fine ash, and the number of classes. */
    public static final int AGGREGATES = BINS, CLASSES = BINS + 1;
    /** First bin of fine ash: φ 4 (63 µm) and finer aggregate (Van Eaton et al. 2012). */
    public static final int FINE_BIN = 4 - PHI_MIN;
    /** Standard gravity (m/s²). */
    public static final double G = 9.80665;
    /**
     * Eddy constant of the power-law spreading σ² = (4/5) C t^{5/2} (m²/s^{5/2} as Tephra2 uses it):
     * 0.04, Suzuki 1983's value as Bonadonna et al. 2005 (read) quote it, Tephra2's default and the Colima
     * case's (flagged <b>verify</b>: Suzuki 1983 not read).
     */
    public static final double EDDY_C = 0.04;
    /**
     * Grain sizes at and coarser than which clasts have the pumice's density, and at and finer than which
     * the dense glass's; linear in φ between (Bonadonna &amp; Phillips 2003 as Bonadonna et al. 2005, read,
     * describe it, between the densities of centimetric pumice and lithics; the thresholds −1 and 7 are
     * Tephra2's code's; flagged <b>verify</b>: Bonadonna &amp; Phillips 2003 not read).
     */
    public static final double PUMICE_PHI = -1, LITHIC_PHI = 7;
    /**
     * Aggregates of wet fine ash: diameter (m) and density (kg/m³). Estimates (flagged): accretionary
     * pellets and ash clusters are about 0.1–1 mm across and less dense than the glass (Van Eaton et al.
     * 2012, Costa et al. 2010 not read in full).
     */
    public static final double AGGREGATE_DIAMETER_M = 5e-4, AGGREGATE_DENSITY = 1000;
    /**
     * Most of the fine ash that aggregates where the plume has liquid water to spare, and the water per
     * kg of fine ash it needs for that: about 95 % at Redoubt 2009 (Van Eaton et al. 2015), well-formed
     * pellets at about 15 wt% water (Van Eaton et al. 2012). Linear between dry and that much water
     * (flagged <b>verify</b>: both papers and Costa et al. 2010's model not read in full).
     */
    public static final double AGGREGATED_MAX = 0.95, WATER_PER_FINE_ASH = 0.15;
    /** Height of the air's layers (m): the column's air table's spacing. */
    public static final double LEVEL_M = Column.Air.SPACING_M;

    /** φ of a bin's centre. */
    public static double phi(int bin) {
        return PHI_MIN + bin;
    }

    /** Diameter (m) of a class: a bin's centre, or the aggregates'. */
    public static double diameterM(int cls) {
        return cls == AGGREGATES ? AGGREGATE_DIAMETER_M : 1e-3 * Math.pow(2, -phi(cls));
    }

    /** Dynamic viscosity of air (Pa·s): Sutherland's law with the ICAO constants (ICAO Doc 7488). */
    public static double airViscosity(double temperatureK) {
        return 1.458e-6 * Math.pow(temperatureK, 1.5) / (temperatureK + 110.4);
    }

    /**
     * Terminal velocity of a sphere (m/s): the slowest of Stokes's v = ρ g d² / (18 μ), the intermediate
     * law v = d (4 g² ρ² / (225 μ ρa))^{1/3} and Newton's v = √(3.1 ρ g d / ρa) (Bonadonna et al. 1998 eqs.
     * 1–3, read; Kunii &amp; Levenspiel 1969).
     *
     * <p>Each law holds in its own regime and overestimates outside it, so the slowest is the one that
     * holds. The laws meet at a Stokes Reynolds number of 5.76 and an intermediate one of 541: those are
     * the switches, and the velocity is continuous across them. Tephra2's code switches at 6 and 500,
     * next to these. Bonadonna et al. 1998 name Re 0.4 and 500 as the regimes' bounds; switching at 0.4
     * would make the velocity jump 2.4-fold there (eq. 3 over eq. 2 is (5.76 / Re)^{1/3}).
     */
    public static double settlingMPerS(double d, double density, double airDensity, double viscosity) {
        double stokes = density * G * d * d / (18 * viscosity);
        double intermediate = d * Math.cbrt(4 * G * G * density * density / (225 * viscosity * airDensity));
        double newton = Math.sqrt(3.1 * density * G * d / airDensity);
        return Math.min(stokes, Math.min(intermediate, newton));
    }

    /**
     * Density of each class (kg/m³): the pumice's (1 − porosity) ρ_melt at and above {@link #PUMICE_PHI},
     * the bubble-free melt's at and below {@link #LITHIC_PHI}, linear in φ between; aggregates their own.
     */
    public static double[] densities(double meltDensity, double porosity) {
        double[] rho = new double[CLASSES];
        double pumice = meltDensity * (1 - Math.clamp(porosity, 0, 1));
        for (int b = 0; b < BINS; b++) {
            double p = phi(b);
            double w = Math.clamp((p - PUMICE_PHI) / (LITHIC_PHI - PUMICE_PHI), 0, 1);
            rho[b] = pumice + w * (meltDensity - pumice);
        }
        rho[AGGREGATES] = AGGREGATE_DENSITY;
        return rho;
    }

    /**
     * Mass share of each bin of a log-normal size distribution (median d50, sorting σφ), cut at dMax
     * (the jet's sieve; infinite for none), of which only the finest {@code held} share is taken (what the
     * column lifted to its umbrella). Sizes coarser than the coarsest bin go into it, finer than the
     * finest into that: the shares sum to 1. Aggregates get none.
     */
    public static double[] sizes(double d50, double sigmaPhi, double dMax, double held) {
        double[] share = new double[CLASSES];
        if (!(d50 > 0) || !(sigmaPhi > 0)) {
            int b = (int) Math.clamp(Math.round(-Math.log(Math.max(d50, 1e-9) * 1e3) / Math.log(2)) - PHI_MIN, 0, BINS - 1);
            share[b] = 1;
            return share;
        }
        double phi50 = -Math.log(d50 * 1e3) / Math.log(2);
        double phiCut = dMax > 0 && dMax < Double.POSITIVE_INFINITY ? -Math.log(dMax * 1e3) / Math.log(2) : Double.NEGATIVE_INFINITY;
        // mass coarser than φ: the normal's upper tail in φ; the cut drops everything coarser than φCut
        double total = Math.clamp(held, 0, 1) * (1 - normalCdf((phiCut - phi50) / sigmaPhi));
        if (!(total > 0)) {
            int b = (int) Math.clamp(Math.round(Math.max(phiCut, phi50)) - PHI_MIN, 0, BINS - 1);
            share[b] = 1;
            return share;
        }
        double below = 0; // share of the cut distribution in bins coarser than b
        for (int b = 0; b < BINS; b++) {
            double edge = b == BINS - 1 ? Double.POSITIVE_INFINITY : phi(b) + 0.5;
            double upTo = edge == Double.POSITIVE_INFINITY ? 1 : Math.clamp((normalCdf((edge - phi50) / sigmaPhi) - (1 - total)) / total, 0, 1);
            share[b] = Math.max(0, upTo - below);
            below = Math.max(below, upTo);
        }
        return share;
    }

    /**
     * Share of the fine ash ({@link #FINE_BIN} and finer) that aggregates, from the liquid water the plume
     * has to spare (kg) for that fine ash (kg): see {@link #AGGREGATED_MAX}.
     */
    public static double aggregatedShare(double condensateKg, double fineAshKg) {
        if (!(condensateKg > 0) || !(fineAshKg > 0)) return 0;
        return AGGREGATED_MAX * Math.min(1, condensateKg / (WATER_PER_FINE_ASH * fineAshKg));
    }

    /** Moves the given share of each fine bin into the aggregates' class, in place; returns the shares. */
    public static double[] aggregate(double[] share, double aggregated) {
        if (!(aggregated > 0)) return share;
        for (int b = FINE_BIN; b < BINS; b++) {
            double moved = share[b] * aggregated;
            share[b] -= moved;
            share[AGGREGATES] += moved;
        }
        return share;
    }

    /**
     * Mass of water vapour per kg of moist air at saturation over liquid water: e_s = 611.2 exp(17.67 T/(T + 243.5))
     * (T in °C; Bolton 1980), q = 0.622 e_s / (p − 0.378 e_s).
     */
    public static double saturationSpecificHumidity(double temperatureK, double pressurePa) {
        double c = temperatureK - 273.15;
        double es = 611.2 * Math.exp(17.67 * c / (c + 243.5));
        es = Math.min(es, 0.99 * pressurePa);
        return 0.622 * es / (pressurePa - 0.378 * es);
    }

    /** Standard normal distribution function. */
    public static double normalCdf(double z) {
        if (z == Double.POSITIVE_INFINITY) return 1;
        if (z == Double.NEGATIVE_INFINITY) return 0;
        return 0.5 * erfc(-z / Math.sqrt(2));
    }

    /**
     * Complementary error function, fractional error under 1.2e-7 everywhere (the Chebyshev fit of
     * Numerical Recipes, 2nd ed., §6.2).
     */
    public static double erfc(double x) {
        double z = Math.abs(x);
        double t = 1 / (1 + 0.5 * z);
        double r = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806
                + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? r : 2 - r;
    }

    // ---- the air ----

    /**
     * The air a fall goes through: layers {@link #LEVEL_M} thick from {@code groundM} (metres above the
     * vent; below the vent where negative) up. Per level: density, viscosity and the wind (towards +x, +z).
     * Immutable.
     */
    public static final class Air {
        public final double groundM;
        final double[] rho, mu, wx, wz;

        public Air(double groundM, double[] rho, double[] mu, double[] wx, double[] wz) {
            if (rho.length < 2 || mu.length != rho.length || wx.length != rho.length || wz.length != rho.length)
                throw new IllegalArgumentException("levels");
            this.groundM = groundM;
            this.rho = rho;
            this.mu = mu;
            this.wx = wx;
            this.wz = wz;
        }

        /** The column's air table from {@code groundM} above the vent (the table's lowest values below the vent) to its top. */
        public static Air of(Column.Air air, double groundM) {
            int n = (int) Math.ceil((Column.Air.TOP_M - groundM) / LEVEL_M) + 1;
            double[] rho = new double[n], mu = new double[n], wx = new double[n], wz = new double[n], s = new double[5];
            for (int i = 0; i < n; i++) {
                air.at(groundM + i * LEVEL_M, s);
                rho[i] = s[2];
                mu[i] = airViscosity(s[0]);
                wx[i] = s[3];
                wz[i] = s[4];
            }
            return new Air(groundM, rho, mu, wx, wz);
        }

        public int levels() {
            return rho.length;
        }

        public double topM() {
            return groundM + (rho.length - 1) * LEVEL_M;
        }

        /** Wind towards +x at a level. */
        public double windX(int level) {
            return wx[level];
        }

        public double windZ(int level) {
            return wz[level];
        }

        /**
         * The two airs weighted by mass: densities, viscosities and winds averaged level by level (the
         * plan's merge of waiting phases: mass-weighted wind). Of different layouts, the heavier's.
         */
        public static Air merge(Air a, double wa, Air b, double wb) {
            if (a.groundM != b.groundM || a.rho.length != b.rho.length) return wa >= wb ? a : b;
            double fa = wa + wb > 0 ? wa / (wa + wb) : 0.5, fb = 1 - fa;
            int n = a.rho.length;
            double[] rho = new double[n], mu = new double[n], wx = new double[n], wz = new double[n];
            for (int i = 0; i < n; i++) {
                rho[i] = fa * a.rho[i] + fb * b.rho[i];
                mu[i] = fa * a.mu[i] + fb * b.mu[i];
                wx[i] = fa * a.wx[i] + fb * b.wx[i];
                wz[i] = fa * a.wz[i] + fb * b.wz[i];
            }
            return new Air(a.groundM, rho, mu, wx, wz);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Air a && a.groundM == groundM && Arrays.equals(a.rho, rho) && Arrays.equals(a.mu, mu)
                    && Arrays.equals(a.wx, wx) && Arrays.equals(a.wz, wz);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(wx) + Arrays.hashCode(wz);
        }
    }

    /**
     * One clast class's fall through the air: from each level down to the ground, the time it takes (s)
     * and the drift (m); and its settling velocity at each level (m/s). Built level by level from the
     * ground up, each layer at its mid-height's air.
     */
    public static final class Fall {
        final Air air;
        final double[] t, x, z, v;

        public Fall(Air air, double diameterM, double density) {
            this.air = air;
            int n = air.levels();
            t = new double[n];
            x = new double[n];
            z = new double[n];
            v = new double[n];
            v[0] = settlingMPerS(diameterM, density, air.rho[0], air.mu[0]);
            for (int i = 1; i < n; i++) {
                double rho = 0.5 * (air.rho[i - 1] + air.rho[i]), mu = 0.5 * (air.mu[i - 1] + air.mu[i]);
                double vs = settlingMPerS(diameterM, density, rho, mu);
                double dt = vs > 0 ? LEVEL_M / vs : Double.POSITIVE_INFINITY;
                t[i] = t[i - 1] + dt;
                x[i] = x[i - 1] + 0.5 * (air.wx[i - 1] + air.wx[i]) * dt;
                z[i] = z[i - 1] + 0.5 * (air.wz[i - 1] + air.wz[i]) * dt;
                v[i] = settlingMPerS(diameterM, density, air.rho[i], air.mu[i]);
            }
        }

        /** Fall time (s) from a height above the vent to the ground; drift into {@code drift[0..1]}. */
        public double from(double heightM, double[] drift) {
            double f = Math.clamp((heightM - air.groundM) / LEVEL_M, 0, t.length - 1);
            int i = Math.min(t.length - 2, (int) f);
            double w = f - i;
            drift[0] = x[i] + w * (x[i + 1] - x[i]);
            drift[1] = z[i] + w * (z[i + 1] - z[i]);
            return t[i] + w * (t[i + 1] - t[i]);
        }

        /** Settling velocity at the ground (m/s). */
        public double groundSpeed() {
            return v[0];
        }
    }

    // ---- the sum ----

    /**
     * Where one class released at one height lands: a 2-D Gaussian of mass {@code massKg} around
     * (xM, zM) from the vent, of variance {@code sigma2M2} per axis, after a fall of {@code fallS}.
     */
    public record Puff(int cls, double massKg, double xM, double zM, double sigma2M2, double fallS) {}

    /** The power-law spreading of a fall of t seconds (m², per axis): (4/5) C t^{5/2}. */
    public static double spreading(double fallS) {
        return 0.8 * EDDY_C * Math.pow(fallS, 2.5);
    }

    /**
     * What a column releases over one phase.
     *
     * @param massKg tephra released
     * @param share mass share per class (sums to 1)
     * @param density per class (kg/m³)
     * @param baseM,topM the layer it is released from, evenly by height (m above the vent)
     * @param sourceXM,sourceZM the layer's centre from the vent (m)
     * @param sourceSigma2M2 its width as a Gaussian's variance per axis (m²)
     */
    public record Release(double massKg, double[] share, double[] density, double baseM, double topM, double sourceXM, double sourceZM,
                          double sourceSigma2M2) {}

    /** The falls of the classes of a release through the air (null where a class has no mass). */
    public static Fall[] falls(Release r, Air air) {
        Fall[] f = new Fall[CLASSES];
        for (int k = 0; k < CLASSES; k++) if (r.share[k] > 0) f[k] = new Fall(air, diameterM(k), r.density[k]);
        return f;
    }

    /** Release heights of a layer: one per air level it spans, at least one (m above the vent). */
    public static double[] releaseHeights(double baseM, double topM) {
        double thick = Math.max(0, topM - baseM);
        int n = Math.max(1, (int) Math.ceil(thick / LEVEL_M));
        double[] h = new double[n];
        for (int j = 0; j < n; j++) h[j] = baseM + (j + 0.5) * thick / n;
        return h;
    }

    /** The release as Gaussians on the ground. */
    public static Puff[] puffs(Release r, Fall[] falls) {
        double[] heights = releaseHeights(r.baseM, r.topM), drift = new double[2];
        ArrayList<Puff> out = new ArrayList<>();
        for (int k = 0; k < CLASSES; k++) {
            double m = r.massKg * r.share[k] / heights.length;
            if (!(m > 0)) continue;
            for (double h : heights) {
                double t = falls[k].from(h, drift);
                out.add(new Puff(k, m, r.sourceXM + drift[0], r.sourceZM + drift[1], r.sourceSigma2M2 + spreading(t), t));
            }
        }
        return out.toArray(new Puff[0]);
    }

    /** Load (kg/m²) at a point from the vent (m): the sum of the Gaussians there. */
    public static double load(Puff[] puffs, double xM, double zM) {
        double sum = 0;
        for (Puff p : puffs) {
            double s2 = Math.max(p.sigma2M2, 1e-6), dx = xM - p.xM, dz = zM - p.zM;
            sum += p.massKg / (2 * Math.PI * s2) * Math.exp(-(dx * dx + dz * dz) / (2 * s2));
        }
        return sum;
    }
}
