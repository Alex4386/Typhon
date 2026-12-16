package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.field.Iapws97;

/**
 * A steady jet of fragments and gas leaving a vent under standing water, by Head &amp; Wilson 2003 (section 2.5, read). Closed
 * form, nothing fitted.
 *
 * <ul>
 *   <li>The jet mixes with the water around it over a height h_m = 6 W (W the vent's width); mixed, it is (5/2) W wide. This is
 *       Prandtl's (1949) geometry for a jet in a fluid of similar density, carried over to volcanic jets (flag).
 *   <li>In the mixing all the steam condenses and the CO2 dissolves (Head &amp; Wilson check this: the mixed temperature is always
 *       far below boiling).
 *   <li>Mixed density, their eq. 17, generalised to liquid water already in the jet: the jet's reference volume grows to 5/2 of
 *       itself; the rock keeps its volume, the steam and the liquid take the water's, the CO2 none, and the sea fills the rest.
 *   <li>Momentum is kept: u = u_v (0.4 ρ_m / ρ)^(1/2) (their eq. 19).
 *   <li>Mixed temperature by enthalpy (their eq. 20), the water's enthalpy by IAPWS-IF97 ({@link Iapws97}) at the vent's
 *       pressure, where they used the UK steam tables.
 *   <li>The mixed jet rises to h_f = u² / 2g over the vent and falls back as a fountain that feeds density currents running out
 *       about twice its height (Head &amp; Wilson's "about twice"; flag).
 * </ul>
 *
 * <p>Where the water over the vent is shallower than h_m, only the share d / h_m of the jet mixes (a closure, flag): the rest
 * reaches the surface as it left the vent.
 *
 * <p>Cost: a few IF97 evaluations a solve; nothing is cached.
 */
public final class SubmarineJet {
    private SubmarineJet() {}

    /** The jet has mixed with the water this many vent widths over the vent (Head &amp; Wilson 2003, h_m = 6 W). */
    public static final double MIXING_WIDTHS = 6;
    /** The mixed jet's width over the vent's (Head &amp; Wilson 2003: W + 2 h_m / 8 = 5/2 W). */
    public static final double MIXED_WIDTHS = 2.5;
    /** Specific heat of CO2 between about 273 and 1528 K (J/kg/K), Head &amp; Wilson 2003's c_c. */
    public static final double CO2_HEAT_CAPACITY = 900;
    /** The fountain's density currents run out about this many times its height (Head &amp; Wilson 2003; flag). */
    public static final double RUNOUT_HEIGHTS = 2;

    /** Height over the vent at which the jet has mixed with the water (m): h_m = 6 W. */
    public static double mixingHeightM(double widthM) {
        return MIXING_WIDTHS * widthM;
    }

    /**
     * The share of the jet that mixes with the water standing {@code depthM} over a vent {@code widthM} wide: all of it where the
     * water is deeper than h_m, else d / h_m (closure, flag). 0 on dry land.
     */
    public static double mixedShare(double widthM, double depthM) {
        if (!(depthM > 0)) return 0;
        double hm = mixingHeightM(widthM);
        return hm > depthM ? depthM / hm : 1;
    }

    /**
     * The jet after mixing.
     *
     * @param densityKgPerM3 its bulk density ρ
     * @param speedMPerS its mean upward speed u
     * @param temperatureK the equilibrium temperature T_e
     * @param riseM how high it rises over the vent, h_f = u² / 2g
     * @param entrainedKgPerKg the water it took in, per kg of the jet that left the vent
     */
    public record Mixed(double densityKgPerM3, double speedMPerS, double temperatureK, double riseM, double entrainedKgPerKg) {
        /** Speed at the surface of water {@code depthM} deep (m/s): √(u² − 2 g d); 0 where it does not reach it. */
        public double surfaceSpeedMPerS(double depthM) {
            double v2 = speedMPerS * speedMPerS - 2 * Magma.GRAVITY * depthM;
            return riseM > depthM && v2 > 0 ? Math.sqrt(v2) : 0;
        }

        /** How far its density currents run out from the vent (m): about twice its rise. */
        public double runoutM() {
            return RUNOUT_HEIGHTS * riseM;
        }
    }

    /**
     * Mixes a jet with the water around the vent. The mass shares are of the jet as it leaves the vent; the rest of it
     * (1 − steam − CO2 − liquid) is rock.
     *
     * @param bulkDensity the jet's bulk density at the vent, ρ_m (kg/m³)
     * @param ventSpeed its mean speed there, u_v (m/s)
     * @param ventK its temperature there, T (K): rock, gas and liquid alike
     * @param steamShare mass share of water vapour, n_s
     * @param co2Share mass share of CO2, n_c (dissolves, adds no volume)
     * @param liquidShare mass share of liquid water already in the jet (condenses no further)
     * @param rockDensity the rock's bubble-free density, β_m (kg/m³)
     * @param rockHeatCapacity its specific heat, c_r (J/kg/K)
     * @param pressurePa the water's pressure at the vent (Pa)
     * @param waterDensity the standing water's density, β_w (kg/m³)
     * @param waterK the standing water's temperature (K)
     */
    public static Mixed mix(double bulkDensity, double ventSpeed, double ventK, double steamShare, double co2Share, double liquidShare,
                            double rockDensity, double rockHeatCapacity, double pressurePa, double waterDensity, double waterK) {
        double ns = Math.max(0, steamShare), nc = Math.max(0, co2Share), nl = Math.max(0, liquidShare);
        double nr = Math.max(0, 1 - ns - nc - nl);
        // eq. 17: ρ = ρw + (2 ρm / 5) {1 − ns − nl − nr ρw / βm}
        double rho = waterDensity + bulkDensity / MIXED_WIDTHS * (1 - ns - nl - nr * waterDensity / rockDensity);
        // the sea taken in per kg of the jet: what is left of the widened volume, at the water's density
        double entrained = Math.max(0, waterDensity * (MIXED_WIDTHS / bulkDensity - nr / rockDensity - (ns + nl) / waterDensity));
        // eq. 19: momentum kept over the widened jet
        double u = ventSpeed * Math.sqrt(bulkDensity / (MIXED_WIDTHS * rho));
        double te = temperature(ventK, ns, nc, nl, nr, rockHeatCapacity, entrained, pressurePa, waterK);
        return new Mixed(rho, u, te, u * u / (2 * Magma.GRAVITY), entrained);
    }

    /**
     * Eq. 20: the heat the jet gives down to T_e is what the sea it took in gains up to T_e. The steam gives its enthalpy at
     * the vent's T and pressure down to liquid at T_e, latent heat included; the liquid water its own. Where even the boiling
     * point would leave heat over, the mix stays there (flag: then not all the steam condenses; Head &amp; Wilson never find
     * it). Steam at a pressure past {@link Iapws97#MAX_PRESSURE_PA} is taken at that pressure (flag: region 3 is not built;
     * its enthalpy at magmatic temperature changes little with pressure). Newton on the enthalpy balance, kept in its bracket.
     */
    static double temperature(double ventK, double ns, double nc, double nl, double nr, double rockCp, double entrained, double pressurePa,
                              double waterK) {
        double p = pressurePa;
        double boiling = Iapws97.saturationTemperatureK(Math.min(p, Iapws97.MAX_PRESSURE_PA));
        double[] w = new double[5];
        double tw = Math.max(MagmaWater.MIN_WATER_K, waterK);
        Iapws97.region1(p, Math.min(tw, boiling), w);
        double hw = w[Iapws97.H];
        double steam = 0, liquid = 0;
        if (ns > 0) {
            Iapws97.region2(Math.min(p, Iapws97.MAX_PRESSURE_PA), Math.max(ventK, boiling), w);
            steam = w[Iapws97.H];
        }
        if (nl > 0) {
            Iapws97.region1(p, Math.clamp(ventK, tw, boiling), w);
            liquid = w[Iapws97.H];
        }
        double dry = nr * rockCp + nc * CO2_HEAT_CAPACITY;
        double hi = Math.min(ventK, boiling), lo = Math.min(tw, hi);
        if (!(hi > lo)) return hi;
        if (balance(hi, ventK, dry, ns, nl, steam, liquid, entrained, hw, p, w) > 0) return hi;
        double t = lo;
        for (int i = 0; i < 60; i++) {
            double fx = balance(t, ventK, dry, ns, nl, steam, liquid, entrained, hw, p, w);
            if (fx > 0) lo = t;
            else hi = t;
            double next = t + fx / (dry + (ns + nl + entrained) * w[Iapws97.CP]);
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            if (Math.abs(next - t) < 1e-9 * t) return next;
            t = next;
        }
        return t;
    }

    /** Heat the jet gives down to T less what the sea gains up to T (J per kg of jet); leaves the liquid's state at T in {@code w}. */
    private static double balance(double t, double ventK, double dry, double ns, double nl, double steam, double liquid, double entrained,
                                  double hw, double p, double[] w) {
        Iapws97.region1(p, t, w);
        double h = w[Iapws97.H];
        return dry * (ventK - t) + ns * (steam - h) + nl * (liquid - h) - entrained * (h - hw);
    }
}
