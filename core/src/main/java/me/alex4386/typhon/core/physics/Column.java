package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.atmos.Atmosphere;
import me.alex4386.typhon.core.atmos.AtmosphereInput;

import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * The eruption column over a vent: a one-dimensional steady integral plume (Morton, Taylor &amp; Turner
 * 1956; Woods 1988), bent over by the wind (Bursik 2001). Pure: what goes in is a {@link Source} and the
 * {@link Air} over the vent, what comes out is a {@link Result}.
 *
 * <p>Along the plume's axis it carries the mass flux Q = π ρ U r², the momentum flux (two horizontal
 * components and the vertical one) and the enthalpy flux. Air comes in at the edge at the speed
 * U_e = α_e |U − V·t| + β |V × t| (t the axis, V the wind; Bursik 2001); it brings the wind's momentum and
 * its own enthalpy. α_e is not a constant: it follows the local Richardson number (Kaminski, Tait &amp; Carazzo
 * 2005; Carazzo, Kaminski &amp; Tait 2008, see {@link #entrainment}). A dense jet at the vent entrains less than a
 * neutral jet (about 0.07), a buoyant plume more (about 0.13). Gravity acts on the density difference; the
 * enthalpy loses the potential energy the mixture gains (Woods 1988, eq. 3; kinetic energy left out). The mixture is ash in thermal equilibrium
 * with magmatic vapour and air, ideal gases, at the air's pressure.
 *
 * <p>What comes out of the equations, with no threshold of our own:
 * <ul>
 * <li>collapse: the jet's vertical momentum runs out while it is still denser than the air;
 * <li>the neutral height H_b, where the rising plume becomes as dense as the air again; the umbrella
 *     spreads there;
 * <li>the top H_t, where the vertical momentum is spent above H_b.
 * </ul>
 *
 * <p>Partial collapse (owner decision D3): laboratory jets split into a buoyant column and a collapsing
 * fountain where the top-hat model says total collapse (Carazzo, Kaminski &amp; Tait 2008, EGU abstract
 * EGU2008-A-05573: the top-hat limit is the last condition of a fully buoyant column, not the first of
 * a fountain). Where the top-hat jet stalls while denser than the air, the jet is read with Gaussian
 * profiles instead of the top hat: the magma's share across the jet is wider than its mass flux by
 * {@link #JET_SCALAR_WIDTH}. The mixed margins, where air took enough of the magma's heat, are lighter
 * than the air; the less mixed core is not (Trolese et al. 2019: "the less mixed, dense part of the
 * column collapses"). The magma in the buoyant margins goes on as a plume from the stall height with
 * the air it mixed with; the rest collapses. So the band's near edge is the top-hat limit and its far
 * edge is where no ring of the jet is buoyant; the share in between comes out of the jet. The share
 * jumps at the near edge (over 0.9 of the magma of a dry jet with 1 % gas collapses there), as Carazzo,
 * Kaminski &amp; Tait (2015, abstract: the intensity of collapse "always exceeds 40 %") report. Flagged: the 2015 scaling itself
 * could not be read in full (see products.md P1).
 *
 * <p>Checked against the multiphase runs of Neri, Di Muro &amp; Rosi (2002) and Neri et al. (2003), read in full (vent
 * conditions in {@code ColumnTest}). The fountains collapse as high as theirs: about 1 km while collapsing, 3 km in the
 * transitional run, 5 km at the band's far side. The column is fully buoyant from about 3.1 wt% of water (their D1:
 * 3.0). Less rises above the fountain: nothing while collapsing (theirs 2 to 10 %), about 14 % at the far side (theirs
 * about 30 %). Their convective shares also count the phoenix column and thermals lofted from the currents, which are
 * not the column's. The onset for Mount St Helens 1980 falls in the field band of Carazzo et al. 2008. See products.md P1.
 *
 * <p>Water: external water mixes into the source and takes its heat, first to boil, then as vapour
 * (Koyaguchi &amp; Woods 1996). A wet source is cooler and denser and collapses sooner; with enough water
 * some stays liquid. No phase change of water further up (flagged: moist convection, Woods 1993).
 *
 * <p>Cost: about 200 to 500 RK4 steps; a partial collapse adds one closed-form split. Results are
 * cached on quantised inputs, and the quantised inputs are what is solved, so a result never depends
 * on what was solved before.
 */
public final class Column {
    private Column() {}

    /** Gravity (m/s²) and the gas constants of air and water vapour (J/kg/K). */
    public static final double G = Magma.GRAVITY, R_AIR = Atmosphere.R_AIR, R_VAPOUR = Magma.WATER_GAS_CONSTANT;
    /** Specific heat of dry air at constant pressure (J/kg/K). */
    public static final double C_AIR = 1005;
    /**
     * Specific heat of water vapour (J/kg/K): 2.0 to 2.3 kJ/kg/K between 400 and 1300 K at one bar
     * (steam tables); 2000 is the low end (flagged estimate, the ash's heat dominates the mixture).
     */
    public static final double C_VAPOUR = 2000;
    /** Specific heat of liquid water (J/kg/K), its latent heat at boiling (J/kg), boiling point (K), density (kg/m³). */
    public static final double C_WATER = 4186, LATENT_J_PER_KG = 2.26e6, BOILING_K = 373.15, WATER_DENSITY = 1000;
    /** Points of the centreline a {@link Result} keeps (dx, dz, height, radius each). */
    public static final int CENTRELINE = 16;
    /**
     * Extinction efficiency of ash grains much larger than the light's wavelength: about 2, half from the rays that
     * strike the grain, half from diffraction at its edge (Lock 1995, J. Opt. Soc. Am. A 12, 929, read; the large-x
     * limit of Mie theory). Q_ext oscillates about 2 with size. Retrieved Eyjafjallajökull ash of effective radius
     * 1.2 µm had 2.48 at 532 nm, near the first peak (Gasteiger et al. 2011, ACP 11, 2209, read): finer than any
     * class here.
     */
    public static final double EXTINCTION_EFFICIENCY = 2;
    /**
     * Width of a jet's scalar (here the magma's mass fraction) over the width of its velocity, both
     * Gaussian: λ about 1.1 in a round jet (van Reeuwijk et al. 2016, DNS, read: "for jets, we observe
     * that λ ≈ 1.1"; experiments agree the scalar is the wider). The mass flux is given the velocity's
     * width (flagged: the density's change across the jet is left out).
     */
    static final double JET_SCALAR_WIDTH = 1.1;
    /**
     * C of the entrainment law: the share of the mean flow's kinetic-energy flux that the turbulent stress spends on
     * entrainment, constant at 0.135 (Carazzo, Kaminski &amp; Tait 2008, JVGR 178 and JGR 113, read; from Carazzo et al.
     * 2006). Kaminski et al. 2005 (read, Table 3) found 0.12 ± 0.02 from the four of their eight plume studies with
     * turbulent-stress profiles (0.11, 0.10, 0.14, 0.14), one of them (Panchapakesan &amp; Lumley 1993) more an
     * intermediate than a pure plume. A pure jet entrains at C/2.
     */
    static final double ENTRAINMENT_C = 0.135;
    /**
     * A at the vent (λ 0.65, dA/dz 0 there): the fit of Carazzo et al. 2008 (JVGR, read, fig. 3b) to the collapse
     * threshold of the laboratory jets with reversing buoyancy of Kaminski et al. 2005 (read).
     */
    static final double JET_SHAPE_AT_VENT = 1.1;
    /**
     * A of a pure jet beyond ten diameters, A = 2.45 − 1.05 e^{−0.00465 z/D} (Carazzo et al. 2008, JGR eq. 13, from
     * Carazzo et al. 2006), and the cubic that joins it from {@link #JET_SHAPE_AT_VENT} with A and dA/dz continuous at
     * z/D = 10 and dA/dz = 0 at the vent (JVGR eq. 12): A = a + c s² + d s³.
     */
    static final double JET_SHAPE_FAR = 2.45, JET_SHAPE_DROP = 1.05, JET_SHAPE_RATE = 0.00465, JET_SHAPE_NEAR = 10;
    private static final double SHAPE_C, SHAPE_D;
    /**
     * A of a buoyant plume: the pure plume's far-field value, A = 1.42 − 4.42 e^{−0.2188 z/D} → 1.42 (Carazzo et al.
     * 2008, JGR eq. 14, from Carazzo et al. 2006). The equation is printed with both minus signs (checked in the
     * PDF's text: the same glyph as every other minus in the paper), so A is 0.92 at z/D = 10, and the cubic from
     * Ap(0) = 1.33 dips to about 0.83 at z/D ≈ 8: a pure plume's profiles developing from a source with no momentum.
     * Taken constant (closure, flagged chosen): the column's buoyant part grows out of a jet whose profiles have
     * already developed (A ≥ 1.1 and rising), not from a pure plume's source, so the near part does not apply.
     */
    static final double PLUME_SHAPE = 1.42;

    static {
        double s = JET_SHAPE_NEAR, a = JET_SHAPE_FAR - JET_SHAPE_DROP * Math.exp(-JET_SHAPE_RATE * s);
        double slope = JET_SHAPE_DROP * JET_SHAPE_RATE * Math.exp(-JET_SHAPE_RATE * s);
        // a0 + c s² + d s³ = a, 2 c s + 3 d s² = slope
        SHAPE_D = (slope * s - 2 * (a - JET_SHAPE_AT_VENT)) / (s * s * s);
        SHAPE_C = (a - JET_SHAPE_AT_VENT - SHAPE_D * s * s * s) / (s * s);
    }

    /** A of the jet at s = z/D (Carazzo et al. 2008). */
    static double jetShape(double s) {
        if (s >= JET_SHAPE_NEAR) return JET_SHAPE_FAR - JET_SHAPE_DROP * Math.exp(-JET_SHAPE_RATE * s);
        s = Math.max(0, s);
        return JET_SHAPE_AT_VENT + (SHAPE_C + SHAPE_D * s) * s * s;
    }

    /** dA/ds of the jet at s = z/D. */
    static double jetShapeSlope(double s) {
        if (s >= JET_SHAPE_NEAR) return JET_SHAPE_DROP * JET_SHAPE_RATE * Math.exp(-JET_SHAPE_RATE * s);
        s = Math.max(0, s);
        return (2 * SHAPE_C + 3 * SHAPE_D * s) * s;
    }

    /**
     * The top-hat entrainment coefficient α_e = C/2 + (1 − 1/A) Ri + (R/2) d ln A/dz (Kaminski, Tait &amp; Carazzo 2005,
     * eq. 3.33; Carazzo et al. 2008, JVGR eq. 9), with Ri = g′R/W² the local Richardson number, g′ = g (ρa − ρ)/ρa.
     * Negative buoyancy cuts the entrainment of the jet at the vent below the pure jet's C/2 ≈ 0.07; a buoyant plume's
     * rises to about 0.13 (a pure plume's Ri is 8α/5; 0.12 to 0.16 measured). Never below 0: the law has no floor of its own, and the column has
     * no detrainment (flagged). W is the rise speed: in a bent plume, buoyancy works on the rise only.
     *
     * @param reducedGravity g′ (m/s²), positive where the mixture is lighter than the air
     * @param radiusM top-hat radius R
     * @param riseMPerS W
     * @param s distance along the axis over the vent's diameter
     * @param diameterM the vent's diameter (m)
     */
    static double entrainment(double reducedGravity, double radiusM, double riseMPerS, double s, double diameterM) {
        boolean buoyant = reducedGravity > 0;
        double a = buoyant ? PLUME_SHAPE : jetShape(s), drift = buoyant ? 0 : radiusM / 2 * jetShapeSlope(s) / (a * diameterM);
        double w2 = riseMPerS * riseMPerS;
        double ri = w2 > 0 ? reducedGravity * radiusM / w2 : buoyant ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        double alpha = ENTRAINMENT_C / 2 + (1 - 1 / a) * ri + drift;
        return alpha > 0 ? alpha : 0;
    }
    /**
     * RK4 step: a share of the plume radius, and a share of the length over which the mass or the rise
     * momentum would change by itself (the second keeps the step short where a jet stalls and its radius
     * grows without bound); bounds in metres. Numerical.
     */
    static final double STEP_RADII = 0.5, STEP_CHANGE = 0.25, MAX_STEP_M = 250, MIN_STEP_M = 0.25;
    static final int MAX_STEPS = 20_000;
    /**
     * Relative width of the quantisation buckets of the cache (1 %; numerical: a column's height moves by
     * about a quarter of that), and the most results kept.
     */
    static final double BUCKET = 0.01;
    static final int CACHE_SIZE = 4096;
    /** Smallest source solved (kg/s): a gram a second; below it the arithmetic underflows (numerical). */
    public static final double MIN_SOURCE_KG_PER_S = 1e-3;

    private static final ConcurrentHashMap<Key, Result> CACHE = new ConcurrentHashMap<>();

    /**
     * What leaves the vent into the column.
     *
     * @param solidsKgPerS ash and lapilli (kg/s)
     * @param gasKgPerS magmatic gas, taken as water vapour (kg/s)
     * @param waterKgPerS external water mixed in at the vent (kg/s), liquid at the air's temperature
     * @param speedMPerS exit speed, decompressed to the air's pressure (m/s)
     * @param temperatureK of the magma (K)
     * @param solidHeatCapacity of the clasts (J/kg/K)
     * @param solidDensity of the clasts (kg/m³)
     * @param windEntrainment β, entrainment by the cross wind (Bursik 2001)
     * @param grainMedianM median of the clasts' log-normal sizes (m)
     * @param grainSigmaPhi their sorting (φ units)
     * @param grainMaxM the largest clast the column gets (m): the jet's sieve truncates the sizes there;
     *        infinite for none
     * @param dragCoefficient of the clasts (Newton drag)
     * @param airKgPerS air already in the mixture at the source (kg/s), at its temperature: a vent's jet has none; a
     *        co-PDC plume carries the air its current took in (products plan P12c). It counts as entrained air from there.
     */
    public record Source(double solidsKgPerS, double gasKgPerS, double waterKgPerS, double speedMPerS, double temperatureK,
                         double solidHeatCapacity, double solidDensity, double windEntrainment,
                         double grainMedianM, double grainSigmaPhi, double grainMaxM, double dragCoefficient, double airKgPerS) {
        /** A vent's source: no air in it yet. */
        public Source(double solidsKgPerS, double gasKgPerS, double waterKgPerS, double speedMPerS, double temperatureK,
                      double solidHeatCapacity, double solidDensity, double windEntrainment,
                      double grainMedianM, double grainSigmaPhi, double grainMaxM, double dragCoefficient) {
            this(solidsKgPerS, gasKgPerS, waterKgPerS, speedMPerS, temperatureK, solidHeatCapacity, solidDensity, windEntrainment, grainMedianM,
                    grainSigmaPhi, grainMaxM, dragCoefficient, 0);
        }

        Source scaled(double k) {
            return new Source(solidsKgPerS * k, gasKgPerS * k, waterKgPerS * k, speedMPerS, temperatureK, solidHeatCapacity, solidDensity,
                    windEntrainment, grainMedianM, grainSigmaPhi, grainMaxM, dragCoefficient, airKgPerS * k);
        }

        Source withSolids(double kgPerS) {
            return new Source(kgPerS, gasKgPerS, waterKgPerS, speedMPerS, temperatureK, solidHeatCapacity, solidDensity,
                    windEntrainment, grainMedianM, grainSigmaPhi, grainMaxM, dragCoefficient, airKgPerS);
        }

        Source quantised() {
            return new Source(q(solidsKgPerS), q(gasKgPerS), q(waterKgPerS), q(speedMPerS), Math.rint(temperatureK), solidHeatCapacity,
                    solidDensity, windEntrainment, q(grainMedianM), Math.rint(grainSigmaPhi * 100) / 100,
                    grainMaxM == Double.POSITIVE_INFINITY ? grainMaxM : q(grainMaxM), dragCoefficient, q(airKgPerS));
        }

        private static double q(double v) {
            if (!(v > 0)) return 0;
            return Math.exp(Math.rint(Math.log(v) / BUCKET) * BUCKET);
        }

        /**
         * Mass share of the clasts the column can hold up at a rise speed w in air of density ρa: those whose
         * terminal velocity √(4 ρs g d / (3 C_d ρa)) is below w (Newton drag), from the log-normal sizes
         * truncated at {@link #grainMaxM}.
         */
        double supported(double w, double rhoA) {
            if (!(grainMedianM > 0) || !(grainSigmaPhi > 0)) return 1;
            double size = 3 * dragCoefficient * rhoA * w * w / (4 * solidDensity * G);
            if (!(size > 0)) return 0;
            if (size >= grainMaxM) return 1;
            double all = grainMaxM > 0 ? finerThan(grainMaxM) : 1;
            return all > 0 ? Math.min(1, finerThan(size) / all) : 1;
        }

        /** Mass share of the source's clasts finer than d (m), from the log-normal sizes truncated at {@link #grainMaxM}; 1 without sizes. */
        public double finerShare(double d) {
            if (!(grainMedianM > 0) || !(grainSigmaPhi > 0)) return 1;
            if (d >= grainMaxM) return 1;
            double all = grainMaxM > 0 ? finerThan(grainMaxM) : 1;
            return all > 0 ? Math.min(1, finerThan(d) / all) : 1;
        }

        /** Mass share of the untruncated log-normal sizes finer than d. */
        private double finerThan(double d) {
            if (d == Double.POSITIVE_INFINITY) return 1;
            double z = Math.log(d / grainMedianM) / Math.log(2) / grainSigmaPhi;
            return 0.5 * (1 + erf(z / Math.sqrt(2)));
        }
    }

    /** Standard normal distribution function (1 at +∞). */
    static double normalCdf(double z) {
        return z == Double.POSITIVE_INFINITY ? 1 : 0.5 * (1 + erf(z / Math.sqrt(2)));
    }

    /** Abramowitz &amp; Stegun 7.1.26, |error| &lt; 1.5e-7. */
    static double erf(double x) {
        double t = 1 / (1 + 0.3275911 * Math.abs(x));
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }

    /**
     * The column: what collapsed, how high it rose, its umbrella. Heights and offsets are metres from the
     * vent; the centreline is {@link #CENTRELINE} points of (dx, dz, height, radius), from the vent to the top.
     *
     * @param collapseShare share of the source's mass that collapses into pyroclastic density currents
     * @param fallShare share of the source's clasts the jet cannot lift into the buoyant column: they fall
     *        back around the vent as a fountain's do
     * @param topM H_t: highest the column reaches (the fountain's height where it all collapses)
     * @param neutralM H_b: where the umbrella spreads (0 where nothing stays buoyant)
     * @param neutralRadiusM the plume's radius at H_b
     * @param umbrellaM3PerS volume flux into the umbrella
     * @param buoyancyFrequency N of the air at H_b (1/s)
     * @param windXMPerS,windZMPerS the wind at H_b, which carries the umbrella
     * @param tropopauseM the tropopause above the vent
     * @param stratosphereShare share of the umbrella's mass above the tropopause
     * @param sourceRadiusM radius of the decompressed jet at the vent
     * @param sourceTemperatureK of the mixture at the vent, after any external water took its heat
     * @param liquidShare of the external water, the share left liquid at the vent
     * @param centrelineSpeed the mean speed along the axis (m/s) at each point of the centreline
     * @param collapseM height of the collapsing fountain: where the jet stalls (0 where nothing collapses)
     * @param collapseDensity density of the collapsing mixture where the jet stalls (kg/m³; 0 where nothing collapses): the
     *        core left when the buoyant margins go on (products plan P12b), or the whole jet at its top in a total collapse
     * @param collapseTemperatureK its temperature (K; 0 where nothing collapses)
     * @param collapseSolidsShare the clasts' share of its mass; the rest is magmatic vapour, entrained air and liquid water
     */
    public record Result(Source source, Air air, double collapseShare, double fallShare, double topM, double neutralM, double neutralRadiusM,
                         double umbrellaM3PerS, double buoyancyFrequency, double windXMPerS, double windZMPerS, double tropopauseM,
                         double stratosphereShare, double sourceRadiusM, double sourceTemperatureK, double liquidShare, float[] centreline,
                         float[] centrelineSpeed, double collapseM, double collapseDensity, double collapseTemperatureK, double collapseSolidsShare) {
        /** Whether part of the column stays buoyant and spreads as an umbrella. */
        public boolean buoyant() {
            return neutralM > 0;
        }

        /**
         * Ash concentration (kg/m³) at a centreline point for an ash flux the plume carries: the flux over
         * the volume flux π r² u of the top-hat plume there. 0 where the plume does not move.
         */
        public double ashKgPerM3(int point, double ashKgPerS) {
            double r = centreline[4 * point + 3], u = centrelineSpeed[point];
            return r > 0 && u > 0 ? ashKgPerS / (Math.PI * r * r * u) : 0;
        }

        /**
         * Visible-light extinction per kg of the column's ash (m²/kg): (3/2) Q_ext / (ρ d32), with
         * Q_ext = 2, the large-particle limit ({@link #EXTINCTION_EFFICIENCY}; Gasteiger et al. 2011 eq. 11
         * for spheres), ρ the clasts' density and d32 the Sauter diameter of the source's
         * log-normal sizes by mass, cut at the largest clast the column gets:
         * d32 = d50 e^{-σ²/2} Φ(a) / Φ(a + σ), σ = σφ ln 2, a = ln(d_max / d50) / σ
         * (Hatch &amp; Choate 1929, the uncut case; the cut follows from the same moments). The
         * smallest grains dominate, so the median alone would make the column too clear.
         */
        public double extinctionM2PerKg() {
            double d50 = source.grainMedianM(), rho = source.solidDensity();
            if (!(d50 > 0) || !(rho > 0)) return 0;
            double sigma = Math.max(0, source.grainSigmaPhi()) * Math.log(2);
            double max = source.grainMaxM() > 0 ? source.grainMaxM() : Double.POSITIVE_INFINITY;
            double d32;
            if (sigma == 0) {
                d32 = Math.min(d50, max);
            } else {
                double a = Math.log(max / d50) / sigma; // +inf without a cut
                double below = normalCdf(a), shifted = normalCdf(a + sigma);
                d32 = shifted > 0 ? d50 * Math.exp(-sigma * sigma / 2) * below / shifted : d50 * Math.exp(-sigma * sigma / 2);
            }
            return d32 > 0 ? 1.5 * EXTINCTION_EFFICIENCY / (rho * d32) : 0;
        }

        /** Bottom of the umbrella (m above the vent): as far below H_b as its top is above it (flagged estimate). */
        public double umbrellaBaseM() {
            return Math.max(0, 2 * neutralM - topM);
        }

        /** Thickness of the umbrella (m). */
        public double umbrellaThicknessM() {
            return buoyant() ? topM - umbrellaBaseM() : 0;
        }

        /**
         * Radius of the umbrella after it has been fed for {@code ageS}: a buoyancy-driven intrusion fed at a
         * constant rate, R = (3 λ N q / 2π)^{1/3} t^{2/3} (Woods &amp; Kienle 1994; Costa et al. 2013, λ
         * <b>verify</b>), no smaller than the plume at H_b.
         */
        public double umbrellaRadiusM(double ageS, double lambda) {
            if (!buoyant() || !(ageS > 0)) return buoyant() ? neutralRadiusM : 0;
            double k = Math.cbrt(3 * lambda * buoyancyFrequency * umbrellaM3PerS / (2 * Math.PI));
            return Math.max(neutralRadiusM, k * Math.pow(ageS, 2.0 / 3));
        }

        /**
         * How far upwind the umbrella front gets (m): where its spreading speed dR/dt = (2/3) K t^{-1/3} falls
         * to the wind at H_b; infinite in calm air.
         */
        public double upwindReachM(double lambda) {
            if (!buoyant()) return 0;
            double wind = Math.hypot(windXMPerS, windZMPerS);
            double k = Math.cbrt(3 * lambda * buoyancyFrequency * umbrellaM3PerS / (2 * Math.PI));
            if (!(wind > 0)) return Double.POSITIVE_INFINITY;
            double t = Math.pow(2 * k / (3 * wind), 3);
            return Math.max(neutralRadiusM, k * Math.pow(t, 2.0 / 3));
        }
    }

    private record Key(Source source, Air air) {}

    /** The column of a source under the air over its vent; null where nothing goes up. */
    public static Result solve(Source source, Air air) {
        if (source == null || air == null) return null;
        Source s = source.quantised();
        if (!(s.solidsKgPerS + s.gasKgPerS > MIN_SOURCE_KG_PER_S) || !(s.speedMPerS > 0)) return null;
        Key key = new Key(s, air);
        Result r = CACHE.get(key);
        if (r != null) return r;
        Deferred deferred = DEFERRED.get();
        if (deferred != null) {
            r = deferred.ready.get(key);
            if (r != null) return r;
            if (!deferred.failed.contains(key)) {
                deferred.miss(key);
                return null;
            }
        }
        r = compute(s, air);
        keep(key, r);
        return r;
    }

    private static void keep(Key key, Result r) {
        if (CACHE.size() >= CACHE_SIZE) CACHE.clear();
        CACHE.put(key, r);
    }

    private static final ThreadLocal<Deferred> DEFERRED = new ThreadLocal<>();

    /**
     * Columns for a thread that must not solve one (the world thread; a column takes milliseconds). Inside
     * {@link #run}, a column that is not in the cache is not solved where it is asked for: it is handed to the
     * executor, {@link #solve} returns null for it, and {@link #missed} tells the caller to drop what it
     * worked out and ask again once {@link #waiting} is false. The column is then here. The same quantised
     * inputs are solved as in place, so the results do not change; only when they are ready does.
     * A column whose solve failed on the executor is solved in place, so that the failure shows where it
     * was asked for.
     */
    public static final class Deferred {
        private final Executor executor;
        private final ConcurrentHashMap<Key, Result> ready = new ConcurrentHashMap<>();
        private final Set<Key> pending = ConcurrentHashMap.newKeySet(), failed = ConcurrentHashMap.newKeySet();
        private boolean missed;

        public Deferred(Executor executor) {
            this.executor = executor;
        }

        /** Runs {@code work} on this thread with the columns deferred; {@link #missed} says whether one was missing. */
        public <T> T run(Supplier<T> work) {
            Deferred outer = DEFERRED.get();
            missed = false;
            DEFERRED.set(this);
            try {
                return work.get();
            } finally {
                if (outer == null) DEFERRED.remove();
                else DEFERRED.set(outer);
            }
        }

        /** Whether the last {@link #run} asked for a column that was not ready (its result is to be dropped). */
        public boolean missed() {
            return missed;
        }

        /** Whether a column asked for is still being solved. */
        public boolean waiting() {
            return !pending.isEmpty();
        }

        /** Forgets the columns handed back (they stay in the shared cache while it keeps them). */
        public void clear() {
            ready.clear();
            failed.clear();
        }

        private void miss(Key key) {
            missed = true;
            if (!pending.add(key)) return;
            try {
                executor.execute(() -> {
                    try {
                        Result r = compute(key.source(), key.air());
                        ready.put(key, r);
                        keep(key, r);
                    } catch (RuntimeException | Error e) {
                        failed.add(key);
                    } finally {
                        pending.remove(key);
                    }
                });
            } catch (RuntimeException e) {
                // the executor takes no work (shut down): solved in place on the next try
                failed.add(key);
                pending.remove(key);
            }
        }
    }

    /** Solves without the cache (benchmarks and the cache-independence test). */
    static Result uncached(Source source, Air air) {
        Source s = source.quantised();
        if (!(s.solidsKgPerS + s.gasKgPerS > 0) || !(s.speedMPerS > 0)) return null;
        return compute(s, air);
    }

    /** The column of a source with its mass rates scaled by {@code k}: the forecast's range. */
    public static Result rescaled(Result r, double k) {
        return r == null ? null : solve(r.source.scaled(k), r.air);
    }

    private static Result compute(Source s, Air air) {
        Run run = new Run(s, air, 1);
        double collapse = run.collapseShare;
        // Clasts the column cannot carry to its umbrella fall back around the vent: those falling faster than the plume
        // rises at its neutral height (Carey & Sparks 1986: a clast leaves the column where its terminal velocity passes
        // the rise speed; only what reaches H_b spreads with the umbrella). Where below H_b they leave, and so how far out
        // they land, is not followed (flagged). Their heat leaves with them. One correction step (flagged: not iterated
        // to a fixed point). A whole column loses them at the vent, a partly collapsing one where its margins rise.
        double held = run.neutralM > 0 ? s.supported(run.riseAt(run.neutralM), run.airAt(run.neutralM)) : 1;
        if (held < 1 && s.solidsKgPerS > 0) {
            double r0 = run.r0;
            Run kept = collapse > 0 ? new Run(s, air, held) : new Run(s.withSolids(s.solidsKgPerS * held), air, 1);
            if (kept.neutralM > 0 && kept.collapseShare == collapse) {
                kept.r0 = r0;
                run = kept;
            }
        }
        return run.result(s, collapse, (1 - collapse) * (1 - held));
    }

    /** One integration of the plume equations. */
    private static final class Run {
        final Air air;
        final double beta;
        /** Diameter of the decompressed jet at the vent (m): the length the profiles' drift is measured in. */
        final double diameter;
        /** Fixed fluxes (kg/s): solids, magmatic and boiled vapour, liquid water; the margins' share of them after a partial collapse. */
        double solids, vapour, liquid;
        /** Heat capacity of the clasts (J/kg/K), their density, the share of the margins' clasts the plume keeps. */
        final double cs, rhoS, held;
        double t0, r0, liquidShare;
        /** Share of the source's magma that collapses: 0 for a whole column, 1 for a fountain. */
        double collapseShare;
        boolean buoyantSeen;
        /** Rise speed (m/s) and the air's density (kg/m³) at each point of the track. */
        double[] trackW = new double[256], trackRho = new double[256];
        /** Mean speed along the axis (m/s) at each point of the track. */
        double[] trackU = new double[256];
        double topM, stallM, neutralM = 0, neutralRadiusM, neutralQ, neutralBeta;
        /** The collapsing core at the stall of a partial collapse, and the whole jet at its top: density, temperature, solids' share. */
        double coreRho, coreT, coreSolids, topRho, topT, topSolids;
        // the track, for the centreline
        double[] track = new double[4 * 256];
        int points;
        final double[] amb = new double[5], ambRecord = new double[5];
        final double[] y = new double[9], k1 = new double[9], k2 = new double[9], k3 = new double[9], k4 = new double[9], tmp = new double[9];
        /** Mixture of the last derivative evaluation: density, radius; the radius before the last step. */
        double beta0, radius, rBefore;

        Run(Source s, Air air, double held) {
            this.air = air;
            this.beta = s.windEntrainment;
            this.cs = s.solidHeatCapacity;
            this.rhoS = s.solidDensity;
            this.held = held;
            air.at(0, amb);
            double ta = amb[0], pa = amb[1], rhoA = amb[2];
            // the external water takes its heat from the ash and gas (Koyaguchi & Woods 1996)
            // the source's own air (a co-PDC plume's) is at the mixture's temperature and counts as entrained air from here
            double air0 = s.airKgPerS;
            double hot = s.solidsKgPerS * cs + s.gasKgPerS * C_VAPOUR + air0 * C_AIR, w = s.waterKgPerS, tm = s.temperatureK, boiled, t;
            double tw = Math.min(ta, BOILING_K);
            if (!(w > 0)) {
                t = tm;
                boiled = 0;
            } else {
                t = (hot * tm - w * (C_WATER * (BOILING_K - tw) + LATENT_J_PER_KG - C_VAPOUR * BOILING_K)) / (hot + w * C_VAPOUR);
                if (t >= BOILING_K) {
                    boiled = w;
                } else {
                    double spare = hot * (tm - BOILING_K) - w * C_WATER * (BOILING_K - tw);
                    if (spare >= 0) {
                        t = BOILING_K;
                        boiled = Math.min(w, spare / LATENT_J_PER_KG);
                    } else {
                        t = (hot * tm + w * C_WATER * tw) / (hot + w * C_WATER);
                        boiled = 0;
                    }
                }
            }
            this.solids = s.solidsKgPerS;
            this.vapour = s.gasKgPerS + boiled;
            this.liquid = w - boiled;
            this.liquidShare = w > 0 ? liquid / w : 0;
            this.t0 = t;
            double q = solids + vapour + liquid + air0;
            double rho = 1 / ((vapour * R_VAPOUR * t / pa + air0 * R_AIR * t / pa + solids / rhoS + liquid / WATER_DENSITY) / q);
            double u = s.speedMPerS;
            r0 = Math.sqrt(q / (Math.PI * rho * u));
            diameter = 2 * r0;
            y[0] = q;
            y[1] = 0;
            y[2] = 0;
            y[3] = q * u;
            y[4] = (solids * cs + vapour * C_VAPOUR + liquid * C_WATER + air0 * C_AIR) * t;
            y[5] = y[6] = y[7] = y[8] = 0;
            buoyantSeen = rho < rhoA;
            integrate();
        }

        private void integrate() {
            record();
            derivs(y, k1);
            double lastExcess = amb[2] - beta0; // ρa − ρ
            for (int n = 0; n < MAX_STEPS; n++) {
                double ds = Math.min(STEP_RADII * radius, STEP_CHANGE * Math.min(y[0] / Math.abs(k1[0]), Math.abs(y[3] / k1[3])));
                ds = ds == ds ? Math.clamp(ds, MIN_STEP_M, MAX_STEP_M) : MIN_STEP_M;
                double hBefore = y[7], mvBefore = y[3];
                rBefore = radius;
                rk4(ds);
                derivs(y, k1); // the state's own mixture, for the checks and the next step
                double excess = amb[2] - beta0;
                if (excess > 0 && !buoyantSeen) buoyantSeen = true;
                if (buoyantSeen && neutralM == 0 && lastExcess > 0 && excess <= 0) {
                    double f = lastExcess / (lastExcess - excess);
                    neutralM = hBefore + f * (y[7] - hBefore);
                    neutralRadiusM = radius;
                    neutralQ = y[0];
                    neutralBeta = beta0;
                }
                lastExcess = excess;
                record();
                if (y[3] <= 0 && excess > 0 && neutralM == 0) {
                    // a jet that turns buoyant as its momentum runs out goes on as a lazy plume: restarted at the speed its
                    // buoyancy gives over its own radius, √(g' r) (numerical; only at the edge of the collapse band)
                    y[3] = y[0] * Math.sqrt(G * excess / amb[2] * radius);
                    derivs(y, k1);
                    lastExcess = excess;
                    continue;
                }
                if (y[3] <= 0 && !buoyantSeen && collapseShare == 0 && margins()) {
                    lastExcess = amb[2] - beta0;
                    continue;
                }
                if (y[3] <= 0) {
                    double f = mvBefore / (mvBefore - y[3]);
                    topM = hBefore + f * (y[7] - hBefore);
                    // the whole jet where it stalls: its mixture at the end of the step the stall lies in
                    double entrained = Math.max(0, y[0] - solids - vapour - liquid);
                    topRho = beta0;
                    topT = y[4] / (solids * cs + vapour * C_VAPOUR + liquid * C_WATER + entrained * C_AIR);
                    topSolids = y[0] > 0 ? solids / y[0] : 0;
                    if (!buoyantSeen) collapseShare = 1;
                    return;
                }
                if (y[7] >= Air.TOP_M) break;
            }
            // still rising at the top of the table: the umbrella is taken to spread there
            topM = y[7];
            if (buoyantSeen && neutralM == 0) {
                neutralM = topM;
                neutralRadiusM = radius;
                neutralQ = y[0];
                neutralBeta = beta0;
            }
        }

        /**
         * The jet has stalled denser than the air. Read across it with Gaussian profiles: the mass flux
         * through the ring at η = r²/b² goes as e^{−η}, the magma's mass fraction as ξ = ξ_c e^{−η/λ²},
         * capped at 1 (an unmixed core) and set so that the flux-weighted mean is the top hat's. Each ring
         * is magma and entrained air mixed at constant enthalpy, so its temperature and density follow
         * from ξ alone; it is buoyant where its specific volume exceeds the air's, a quadratic in ξ. The
         * buoyant range of ξ that carries the most magma goes on as a plume from here with its air and
         * heat; its magma share is the column's, the rest collapses. False where no ring is buoyant.
         */
        private boolean margins() {
            double q = y[0], qm = solids + vapour + liquid, airFlux = q - qm;
            if (!(airFlux > 0) || !(qm > 0)) return false;
            double h = y[7], ta, pa = amb[1], rhoA = amb[2];
            // the magma's specific heat and enthalpy (its potential energy spent), the entrained air's from the rest
            double hm = solids * cs + vapour * C_VAPOUR + liquid * C_WATER, cm = hm / qm;
            double enM = cm * t0 - G * h, enA = (y[4] - qm * enM) / airFlux;
            double gasM = vapour * R_VAPOUR / qm, condM = (solids / rhoS + liquid / WATER_DENSITY) / qm;
            // ρa (a h + pa w ξ c) − pa c > 0 with a, h, c linear in ξ
            double a0 = R_AIR, a1 = gasM - R_AIR, h0 = enA, h1 = enM - enA, c0 = C_AIR, c1 = cm - C_AIR;
            double f2 = rhoA * (a1 * h1 + pa * condM * c1);
            double f1 = rhoA * (a0 * h1 + a1 * h0 + pa * condM * c0) - pa * c1;
            double f0 = rhoA * a0 * h0 - pa * c0;
            // the profile: the core is unmixed out to η0, then ξ = ξc e^{−η/λ²}
            double lam2 = JET_SCALAR_WIDTH * JET_SCALAR_WIDTH, k = 1 + 1 / lam2, mean = qm / q;
            double eta0 = mean > lam2 / (1 + lam2) ? -Math.log((1 - mean) * (1 + lam2)) : 0;
            double xic = eta0 > 0 ? Math.exp(eta0 / lam2) : mean * k, top = Math.min(1, xic);
            // the ranges of ξ in (0, top] between the roots of f
            double[] cuts = new double[4];
            int n = 0;
            cuts[n++] = 0;
            if (f2 != 0) {
                double disc = f1 * f1 - 4 * f2 * f0;
                if (disc > 0) {
                    double sq = Math.sqrt(disc), r1 = (-f1 - sq) / (2 * f2), r2 = (-f1 + sq) / (2 * f2);
                    if (r1 > r2) { double t = r1; r1 = r2; r2 = t; }
                    if (r1 > 0 && r1 < top) cuts[n++] = r1;
                    if (r2 > 0 && r2 < top) cuts[n++] = r2;
                }
            } else if (f1 != 0) {
                double r = -f0 / f1;
                if (r > 0 && r < top) cuts[n++] = r;
            }
            cuts[n++] = top;
            double bestMagma = 0, bestAir = 0;
            for (int i = 0; i + 1 < n; i++) {
                double lo = cuts[i], hi = cuts[i + 1], mid = 0.5 * (lo + hi);
                if (!(f2 * mid * mid + f1 * mid + f0 > 0)) continue;
                double etaLo = lo > 0 ? lam2 * Math.log(xic / lo) : Double.POSITIVE_INFINITY;
                double etaHi = hi >= top ? 0 : lam2 * Math.log(xic / hi);
                double magma = magmaWithin(etaLo, eta0, xic, k) - magmaWithin(etaHi, eta0, xic, k);
                double all = -Math.expm1(-etaLo) + Math.expm1(-etaHi);
                if (magma > bestMagma) {
                    bestMagma = magma;
                    bestAir = all - magma;
                }
            }
            double b = bestMagma / mean;
            if (!(b > 0)) return false;
            b = Math.min(1, b);
            // the margins: their magma and air, mixed; the clasts the plume cannot keep leave with their heat
            double airW = bestAir * q, magmaW = b * qm;
            double heatW = magmaW * cm + airW * C_AIR, enW = magmaW * enM + airW * enA, tw = enW / heatW;
            double lost = b * solids * (1 - held);
            double gasW = (b * vapour * R_VAPOUR + airW * R_AIR) * tw / pa;
            double rhoW = (magmaW + airW) / (gasW + b * solids / rhoS + b * liquid / WATER_DENSITY);
            if (!(rhoW < rhoA)) return false;
            // the core that collapses: the rest of the magma and of the air, mixed at constant enthalpy as the margins are
            double magmaC = qm - magmaW, airC = Math.max(0, airFlux - airW), heatC = magmaC * cm + airC * C_AIR;
            if (magmaC > 0 && heatC > 0) {
                double tc = (qm * enM + airFlux * enA - enW) / heatC;
                double volC = ((1 - b) * vapour * R_VAPOUR + airC * R_AIR) * tc / pa + (1 - b) * solids / rhoS + (1 - b) * liquid / WATER_DENSITY;
                coreT = tc;
                coreRho = (magmaC + airC) / volC;
                coreSolids = (1 - b) * solids / (magmaC + airC);
            }
            collapseShare = 1 - b;
            stallM = h;
            double qOld = q, rStall = rBefore; // the jet's radius before it stalled: at the stall itself it grows without bound
            solids = b * solids - lost;
            vapour *= b;
            liquid *= b;
            y[0] = magmaW - lost + airW;
            y[1] *= y[0] / qOld;
            y[2] *= y[0] / qOld;
            // the margins go on as a lazy plume at the speed their buoyancy gives over the jet's radius (numerical, as below)
            y[3] = y[0] * Math.sqrt(G * (rhoA - rhoW) / rhoA * rStall);
            y[4] = enW - lost * cs * tw;
            buoyantSeen = true;
            derivs(y, k1);
            return true;
        }

        /** Share of the mass flux in magma from the axis out to η, for the profile of {@link #margins}. */
        private static double magmaWithin(double eta, double eta0, double xic, double k) {
            if (eta <= eta0) return -Math.expm1(-eta);
            double core = -Math.expm1(-eta0);
            double outer = eta == Double.POSITIVE_INFINITY ? Math.exp(-k * eta0) : Math.exp(-k * eta0) - Math.exp(-k * eta);
            return core + xic / k * outer;
        }

        /** One classical Runge–Kutta step; {@link #k1} already holds the derivative at the current state. */
        private void rk4(double ds) {
            for (int i = 0; i < 9; i++) tmp[i] = y[i] + 0.5 * ds * k1[i];
            derivs(tmp, k2);
            for (int i = 0; i < 9; i++) tmp[i] = y[i] + 0.5 * ds * k2[i];
            derivs(tmp, k3);
            for (int i = 0; i < 9; i++) tmp[i] = y[i] + ds * k3[i];
            derivs(tmp, k4);
            for (int i = 0; i < 9; i++) y[i] += ds / 6 * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]);
        }

        /** d/ds of the state: Q, Mx, Mz, Mv, E, x, z, h, s (the arc length). Leaves the air in {@link #amb}, density and radius in fields. */
        private void derivs(double[] s, double[] d) {
            air.at(s[7], amb);
            double ta = amb[0], pa = amb[1], rhoA = amb[2], vx = amb[3], vz = amb[4];
            double q = s[0], a = Math.max(0, q - solids - vapour - liquid);
            double heat = solids * cs + vapour * C_VAPOUR + liquid * C_WATER + a * C_AIR;
            double t = s[4] / heat;
            double gas = (vapour * R_VAPOUR + a * R_AIR) * t / pa;
            double rho = q / (gas + solids / rhoS + liquid / WATER_DENSITY);
            double m = Math.sqrt(s[1] * s[1] + s[2] * s[2] + s[3] * s[3]);
            double u = m / q;
            double r = Math.sqrt(q / (Math.PI * rho * u));
            beta0 = rho;
            radius = r;
            double tx = s[1] / m, tz = s[2] / m, tv = s[3] / m;
            double along = vx * tx + vz * tz;
            double across = Math.sqrt(Math.max(0, vx * vx + vz * vz - along * along));
            double ue = entrainment(G * (rhoA - rho) / rhoA, r, s[3] / q, s[8] / diameter, diameter) * Math.abs(u - along) + beta * across;
            double dq = 2 * Math.PI * r * rhoA * ue;
            d[0] = dq;
            d[1] = vx * dq;
            d[2] = vz * dq;
            d[3] = Math.PI * r * r * G * (rhoA - rho);
            d[4] = C_AIR * ta * dq - q * G * tv;
            d[5] = tx;
            d[6] = tz;
            d[7] = tv;
            d[8] = 1;
        }

        private void record() {
            if (4 * points + 4 > track.length) track = Arrays.copyOf(track, track.length * 2);
            if (points + 1 > trackW.length) {
                trackW = Arrays.copyOf(trackW, trackW.length * 2);
                trackRho = Arrays.copyOf(trackRho, trackRho.length * 2);
                trackU = Arrays.copyOf(trackU, trackU.length * 2);
            }
            track[4 * points] = y[5];
            track[4 * points + 1] = y[6];
            track[4 * points + 2] = y[7];
            track[4 * points + 3] = points == 0 ? r0 : radius;
            trackW[points] = y[3] / y[0];
            trackU[points] = Math.sqrt(y[1] * y[1] + y[2] * y[2] + y[3] * y[3]) / y[0];
            air.at(y[7], ambRecord);
            trackRho[points] = ambRecord[2];
            points++;
        }

        /** Index and weight of the track around a height. */
        private double trackAt(double h) {
            int j = 0;
            while (j + 1 < points && track[4 * (j + 1) + 2] < h) j++;
            int k = Math.min(points - 1, j + 1);
            double h0 = track[4 * j + 2], h1 = track[4 * k + 2];
            return j + (h1 > h0 ? Math.clamp((h - h0) / (h1 - h0), 0, 1) : 0);
        }

        double riseAt(double h) {
            double f = trackAt(h);
            int j = (int) f, k = Math.min(points - 1, j + 1);
            return trackW[j] + (f - j) * (trackW[k] - trackW[j]);
        }

        double airAt(double h) {
            double f = trackAt(h);
            int j = (int) f, k = Math.min(points - 1, j + 1);
            return trackRho[j] + (f - j) * (trackRho[k] - trackRho[j]);
        }

        Result result(Source s, double collapseShare, double fallShare) {
            float[] line = new float[4 * CENTRELINE], speed = new float[CENTRELINE];
            double top = Math.max(topM, 0);
            int j = 0;
            for (int i = 0; i < CENTRELINE; i++) {
                double h = top * i / (CENTRELINE - 1);
                while (j + 1 < points && track[4 * (j + 1) + 2] < h) j++;
                int k = Math.min(points - 1, j + 1);
                double h0 = track[4 * j + 2], h1 = track[4 * k + 2];
                double f = h1 > h0 ? Math.clamp((h - h0) / (h1 - h0), 0, 1) : 0;
                for (int c = 0; c < 4; c++) line[4 * i + c] = (float) (track[4 * j + c] + f * (track[4 * k + c] - track[4 * j + c]));
                speed[i] = (float) (trackU[j] + f * (trackU[k] - trackU[j]));
            }
            double n = 0, wx = 0, wz = 0, q = 0, strato = 0;
            double trop = air.tropopauseM - air.ventM;
            if (neutralM > 0) {
                n = air.buoyancyFrequency(neutralM);
                air.at(neutralM, amb);
                wx = amb[3];
                wz = amb[4];
                q = neutralQ / neutralBeta;
                double base = Math.max(0, 2 * neutralM - top);
                strato = top > base ? Math.clamp((top - Math.max(trop, base)) / (top - base), 0, 1) : 0;
            } else {
                collapseShare = 1;
                fallShare = 0;
            }
            double fountain = collapseShare >= 1 ? top : collapseShare > 0 ? stallM : 0;
            boolean whole = collapseShare >= 1, part = !whole && collapseShare > 0;
            double rhoC = whole ? topRho : part ? coreRho : 0, tC = whole ? topT : part ? coreT : 0;
            double solidsC = whole ? topSolids : part ? coreSolids : 0;
            return new Result(s, air, collapseShare, fallShare, top, neutralM, neutralRadiusM, q, n, wx, wz, trop, strato, r0, t0, liquidShare, line, speed,
                    fountain, rhoC, tC, solidsC);
        }
    }

    /**
     * The air over one vent, tabulated every {@link #SPACING_M} from the vent to {@link #TOP_M} above it
     * from the world's {@link Atmosphere} (its own profile and any {@link AtmosphereInput}). Immutable; two
     * tables of the same values are equal, so a vent whose air did not change is not solved again.
     */
    public static final class Air {
        public static final double SPACING_M = 250, TOP_M = 50_000;
        static final int LEVELS = (int) (TOP_M / SPACING_M) + 1;
        /** The ICAO standard atmosphere, calm: 288.15 K at the datum, tropopause at 11 km (ICAO Doc 7488). */
        public static final Atmosphere.Column ICAO = new Atmosphere.Column(288.15, 0, 11_000, 0, 0, 0, false, 0);
        /** Standard calm air over a vent at the datum. */
        public static final Air STANDARD = of(ICAO, null, 0, 0, 0, 0);

        /** The vent above the datum and the tropopause above the datum (m). */
        public final double ventM, tropopauseM;
        private final double[] t, p, rho, wx, wz;
        private final int hash;
        private final Atmosphere.Column from;
        private final boolean input;

        private Air(double ventM, double tropopauseM, double[] t, double[] p, double[] rho, double[] wx, double[] wz,
                    Atmosphere.Column from, boolean input) {
            this.ventM = ventM;
            this.tropopauseM = tropopauseM;
            this.t = t;
            this.p = p;
            this.rho = rho;
            this.wx = wx;
            this.wz = wz;
            this.from = from;
            this.input = input;
            int h = Double.hashCode(ventM);
            h = 31 * h + Arrays.hashCode(t);
            h = 31 * h + Arrays.hashCode(p);
            h = 31 * h + Arrays.hashCode(wx);
            h = 31 * h + Arrays.hashCode(wz);
            this.hash = h;
        }

        /**
         * The table as numbers, to save what waits on it (the bombs' launches, {@code products.BombField}): the vent's
         * height, the tropopause, then temperature, pressure, density and the two winds by level.
         */
        public double[] numbers() {
            double[] out = new double[2 + 5 * LEVELS];
            out[0] = ventM;
            out[1] = tropopauseM;
            System.arraycopy(t, 0, out, 2, LEVELS);
            System.arraycopy(p, 0, out, 2 + LEVELS, LEVELS);
            System.arraycopy(rho, 0, out, 2 + 2 * LEVELS, LEVELS);
            System.arraycopy(wx, 0, out, 2 + 3 * LEVELS, LEVELS);
            System.arraycopy(wz, 0, out, 2 + 4 * LEVELS, LEVELS);
            return out;
        }

        /** The table {@link #numbers} gave; null where they are not one. It equals the one saved. */
        public static Air of(double[] numbers) {
            if (numbers.length != 2 + 5 * LEVELS) return null;
            for (int i = 2; i < numbers.length; i++) if (!Double.isFinite(numbers[i])) return null;
            if (!Double.isFinite(numbers[0])) return null;
            return new Air(numbers[0], numbers[1], Arrays.copyOfRange(numbers, 2, 2 + LEVELS), Arrays.copyOfRange(numbers, 2 + LEVELS, 2 + 2 * LEVELS),
                    Arrays.copyOfRange(numbers, 2 + 2 * LEVELS, 2 + 3 * LEVELS), Arrays.copyOfRange(numbers, 2 + 3 * LEVELS, 2 + 4 * LEVELS),
                    Arrays.copyOfRange(numbers, 2 + 4 * LEVELS, 2 + 5 * LEVELS), null, true);
        }

        /** Standard calm air over a vent {@code ventM} above the datum. */
        public static Air standard(double ventM) {
            return of(ICAO, null, 0, 0, ventM, 0);
        }

        /** The air of a column of the world over a vent at {@code ventM} above the datum. */
        public static Air of(Atmosphere.Column column, AtmosphereInput input, int x, int z, double ventM, double timeS) {
            double[] t = new double[LEVELS], p = new double[LEVELS], rho = new double[LEVELS], wx = new double[LEVELS], wz = new double[LEVELS];
            Atmosphere.Sample s = new Atmosphere.Sample();
            double tropopause = Double.NaN;
            for (int i = 0; i < LEVELS; i++) {
                Atmosphere.sample(column, input, x, z, ventM + i * SPACING_M, timeS, s);
                if (i == 0) tropopause = s.tropopauseM;
                t[i] = s.temperatureK;
                p[i] = s.pressurePa;
                rho[i] = s.densityKgPerM3;
                wx[i] = s.windXMPerS;
                wz[i] = s.windZMPerS;
            }
            return new Air(ventM, tropopause, t, p, rho, wx, wz, column, input != null);
        }

        /**
         * {@code previous} where it was made from the same column and vent height with no input (nothing
         * in it can have changed), else a new table.
         */
        public static Air of(Air previous, Atmosphere.Column column, AtmosphereInput input, int x, int z, double ventM, double timeS) {
            if (previous != null && input == null && !previous.input && previous.ventM == ventM && column.equals(previous.from)) return previous;
            return of(column, input, x, z, ventM, timeS);
        }

        /** Temperature, pressure, density and wind (x, z) at a height above the vent into out[0..4]. */
        public void at(double h, double[] out) {
            double f = Math.clamp(h, 0, TOP_M) / SPACING_M;
            int i = Math.min(LEVELS - 2, (int) f);
            double w = f - i;
            out[0] = t[i] + w * (t[i + 1] - t[i]);
            out[1] = p[i] + w * (p[i + 1] - p[i]);
            out[2] = rho[i] + w * (rho[i + 1] - rho[i]);
            out[3] = wx[i] + w * (wx[i + 1] - wx[i]);
            out[4] = wz[i] + w * (wz[i + 1] - wz[i]);
        }

        /**
         * Temperature, pressure and density (out[0..2]; out[3..4] the wind where {@code h ≥ 0}) at a height above the vent,
         * below the vent too: there the lowest
         * layer's lapse rate goes on down and the air is hydrostatic, p = p₀ (T/T₀)^{g/(R Γ)} (isothermal where Γ is 0).
         * Flagged: the world's air below a vent is not tabulated (products plan P12b, a density current's air over ground
         * lower than its vent).
         */
        public void extended(double h, double[] out) {
            if (h >= 0) {
                at(h, out);
                return;
            }
            double t0 = t[0], lapse = -(t[1] - t[0]) / SPACING_M, temp = t0 - lapse * h;
            double ratio = Math.abs(lapse) > 1e-9 ? Math.pow(temp / t0, G / (R_AIR * lapse)) : Math.exp(-G * h / (R_AIR * t0));
            out[0] = temp;
            out[1] = p[0] * ratio;
            out[2] = rho[0] * ratio * t0 / temp; // ρ = p / (R T), continuous with the table at the vent
        }

        /** Air pressure at the vent (Pa). */
        public double pressurePa() {
            return p[0];
        }

        /** Temperature of the air at a height above the vent (K). */
        public double temperatureK(double h) {
            double[] out = new double[5];
            at(h, out);
            return out[0];
        }

        /** Brunt–Väisälä frequency at a height above the vent: N² = g/T (dT/dz + g/c_p) (1/s). */
        public double buoyancyFrequency(double h) {
            double f = Math.clamp(h, 0, TOP_M) / SPACING_M;
            int i = Math.min(LEVELS - 2, (int) f);
            double dt = (t[i + 1] - t[i]) / SPACING_M, temp = t[i] + (f - i) * (t[i + 1] - t[i]);
            return Math.sqrt(Math.max(0, G / temp * (dt + G / C_AIR)));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Air a)) return false;
            return hash == a.hash && ventM == a.ventM && tropopauseM == a.tropopauseM && Arrays.equals(t, a.t) && Arrays.equals(p, a.p)
                    && Arrays.equals(wx, a.wx) && Arrays.equals(wz, a.wz);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
