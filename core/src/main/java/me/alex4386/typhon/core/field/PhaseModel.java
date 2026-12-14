package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * The one phase diagram of silicate rock and magma: liquidus, solidus, melt fraction and the
 * enthalpy that goes with them. Composition is SiO2 and dissolved (or bound) H2O in wt%, temperatures
 * are °C, enthalpy is volumetric (J/m³, from 0 °C).
 *
 * <pre>
 * T_liq(S, w) = 1250 − 11.1 (clamp(S, 45, 77) − 48) − ΔT_w(w)
 * T_sol(S, w) = clamp(1000 − 11.1 (S − 48), 700, 1000) − 0.5 ΔT_w(w)
 * ΔT_w(w)     = 40.4 w − 2.97 w² + 0.0761 w³            (Médard &amp; Grove 2008; to be checked against the paper)
 * f_melt(T)   = clamp((T − T_sol)/(T_liq − T_sol), 0, 1)^b,  b = 1 − 0.5 felsic(S)   (the form of Huber et al. 2009)
 * H(T)        = ρ c T + ρ L f_melt(T),  L = 4e5 J/kg
 * </pre>
 *
 * There is no cap on the crystal fraction: a body can lock up and freeze through.
 */
public final class PhaseModel {
    private PhaseModel() {}

    /** Latent heat of crystallisation (J/kg): 3.5 to 4.2e5 for basalt. */
    public static final double LATENT_HEAT_J_PER_KG = 4e5;
    /** The water term is fitted up to about 12 wt%; beyond it the polynomial is not used. */
    private static final double MAX_WATER_WT = 12;

    /** How far dissolved water lowers the liquidus (K). Monotone over the range used. */
    public static double waterDepressionK(double waterWt) {
        double w = Math.clamp(waterWt, 0, MAX_WATER_WT);
        return w * (40.4 + w * (-2.97 + w * 0.0761));
    }

    public static double liquidusC(double silicaWt, double waterWt) {
        return 1250 - 11.1 * (Math.clamp(silicaWt, 45, 77) - 48) - waterDepressionK(waterWt);
    }

    public static double solidusC(double silicaWt, double waterWt) {
        return Math.clamp(1000 - 11.1 * (silicaWt - 48), 700, 1000) - 0.5 * waterDepressionK(waterWt);
    }

    /** Exponent of the melt-fraction curve: 1 for basalt, 0.5 for rhyolite, whose melt appears close to the solidus. */
    public static double exponent(double silicaWt) {
        return 1 - 0.5 * Magma.felsic(silicaWt);
    }

    /** Share that is molten, 0..1. The crystal fraction is one minus this. */
    public static double meltFraction(double tC, double silicaWt, double waterWt) {
        double solidus = solidusC(silicaWt, waterWt), liquidus = liquidusC(silicaWt, waterWt);
        if (tC <= solidus) return 0;
        if (tC >= liquidus) return 1;
        return meltFraction(tC, solidus, liquidus, exponent(silicaWt));
    }

    /** {@link #meltFraction(double, double, double)} of a composition whose solidus, liquidus and exponent are known. */
    public static double meltFraction(double tC, double solidusC, double liquidusC, double exponent) {
        if (tC <= solidusC) return 0;
        if (tC >= liquidusC) return 1;
        double x = (tC - solidusC) / (liquidusC - solidusC);
        return exponent == 1 ? x : Math.pow(x, exponent);
    }

    /**
     * Volumetric enthalpy (J/m³) at a temperature.
     *
     * @param rhoC volumetric heat capacity ρc (J/m³/K)
     * @param rho density (kg/m³), for the latent heat
     */
    public static double enthalpyJPerM3(double tC, double rhoC, double rho, double silicaWt, double waterWt) {
        return rhoC * tC + rho * LATENT_HEAT_J_PER_KG * meltFraction(tC, silicaWt, waterWt);
    }

    /**
     * Inverse of {@link #enthalpyJPerM3}: closed form below the solidus, above the liquidus and where
     * the melt curve is linear; otherwise Newton in u = f_melt, in which the enthalpy is convex and
     * rising, so the iteration from the liquidus side cannot overshoot. Monotone in {@code hJPerM3}.
     */
    public static double temperatureC(double hJPerM3, double rhoC, double rho, double silicaWt, double waterWt) {
        double solidus = solidusC(silicaWt, waterWt);
        if (hJPerM3 <= rhoC * solidus) return hJPerM3 / rhoC;
        return temperatureC(hJPerM3, rhoC, rho, solidus, liquidusC(silicaWt, waterWt), exponent(silicaWt));
    }

    /**
     * {@link #temperatureC(double, double, double, double, double)} of a composition whose solidus,
     * liquidus and melt-curve exponent are known. Newton starts at the smaller of 1 and the u the latent
     * heat alone would give, which is never below the root (the sensible term is not negative).
     */
    public static double temperatureC(double hJPerM3, double rhoC, double rho, double solidusC, double liquidusC, double exponent) {
        if (hJPerM3 <= rhoC * solidusC) return hJPerM3 / rhoC;
        double latent = rho * LATENT_HEAT_J_PER_KG;
        if (hJPerM3 >= rhoC * liquidusC + latent) return (hJPerM3 - latent) / rhoC;
        double span = liquidusC - solidusC;
        if (exponent == 1) return solidusC + (hJPerM3 - rhoC * solidusC) / (rhoC + latent / span);
        // h = ρc (T_sol + span u^(1/b)) + L u
        double p = 1 / exponent, target = hJPerM3 - rhoC * solidusC, a = rhoC * span, u = Math.min(1, target / latent);
        for (int i = 0; i < 40; i++) {
            double below = Math.pow(u, p - 1);
            double f = a * u * below + latent * u - target;
            double next = u - f / (a * p * below + latent);
            if (!(next > 0)) next = 0;
            if (Math.abs(next - u) < 1e-14) {
                u = next;
                break;
            }
            u = next;
        }
        return solidusC + span * Math.pow(u, p);
    }

    // ---- sulfur, iron redox and the saturation of sulfide and magnetite (palette note, step 11) ----

    /**
     * S6+/ΣS of a melt at an oxygen fugacity, log units relative to FMQ: 1 / (1 + 10^(2.1 − 2 ΔFMQ))
     * (Jugo et al. 2010, GCA 74:5926; verify). Half sulfate at FMQ + 1.05.
     */
    public static double sulfateFraction(double dfmq) {
        return 1 / (1 + Math.pow(10, 2.1 - 2 * dfmq));
    }

    /**
     * Fe3+/Fe2+ of a melt at an oxygen fugacity relative to FMQ. The slope is Kress &amp; Carmichael's
     * (1991, Contrib. Mineral. Petrol. 108:82): d log(Fe2O3/FeO) / d log fO2 = 0.196. Their temperature
     * term nearly cancels the slope of the FMQ buffer, so at a fixed ΔFMQ the ratio barely moves with
     * temperature and is taken as constant. Their composition terms are left out: the ratio is anchored
     * at MORB, Fe3+/ΣFe 0.16 at FMQ + 0.1 (Cottrell &amp; Kelley 2011, EPSL 305:270; verify).
     */
    public static double ferricRatio(double dfmq) {
        return FERRIC_RATIO_MORB * Math.pow(10, KRESS_CARMICHAEL_SLOPE * (dfmq - MORB_DFMQ));
    }

    /** The oxygen fugacity (relative to FMQ) at which a melt has a Fe3+/Fe2+ ratio: the inverse of {@link #ferricRatio}. */
    public static double dfmqOfFerricRatio(double ratio) {
        return MORB_DFMQ + Math.log10(Math.max(1e-12, ratio) / FERRIC_RATIO_MORB) / KRESS_CARMICHAEL_SLOPE;
    }

    private static final double KRESS_CARMICHAEL_SLOPE = 0.196, MORB_DFMQ = 0.1, FERRIC_RATIO_MORB = 0.16 / 0.84;

    /**
     * Sulfur at sulfide saturation (wt%, as sulfide S2−): Li &amp; Ripley 2005 (Mineral. Deposita 40:218; verify),
     * ln X_S = −1.76 − 0.474 · 10⁴/T − 0.021 P + 5.559 X_FeO + 2.565 X_TiO2 + 2.709 X_CaO − 3.192 X_SiO2 − 3.049 X_H2O,
     * T in K, P in kbar, X mole fractions. About 1500 ppm for MORB at 1200 °C, a few hundred for a wet andesite.
     *
     * <p>The palette note named Smythe et al. 2017 or Fortin et al. 2015. Both need a full major-element
     * analysis; core carries SiO2, FeO, MgO and H2O, so the simpler fit is used. TiO2, CaO and Al2O3 are
     * estimated from silica ({@link #majorOxides}); FeO is the ferrous iron, since sulfide capacity goes with Fe2+.
     *
     * @param ferrousFeoWt FeO of the melt as Fe2+ only (wt%)
     */
    public static double scssWt(double tC, double pressurePa, double silicaWt, double ferrousFeoWt, double mgoWt, double waterWt) {
        double[] m = majorOxides(silicaWt);
        double nSi = silicaWt / 60.08, nTi = m[0] / 79.87, nAl = m[1] / 101.96, nCa = m[2] / 56.08, nFe = Math.max(0, ferrousFeoWt) / 71.844,
                nMg = Math.max(0, mgoWt) / 40.30, nAlk = m[3], nH2o = Math.max(0, waterWt) / 18.015;
        double total = nSi + nTi + nAl + nCa + nFe + nMg + nAlk + nH2o;
        double kbar = Math.max(0, pressurePa) / 1e8, tK = tC + 273.15;
        double lnX = -1.76 - 0.474e4 / tK - 0.021 * kbar + 5.559 * nFe / total + 2.565 * nTi / total + 2.709 * nCa / total
                - 3.192 * nSi / total - 3.049 * nH2o / total;
        // a mole fraction of S in a melt whose mean formula weight is 100 g over the moles of oxide
        return Math.exp(lnX) * 32.06 * total;
    }

    /**
     * TiO2, Al2O3, CaO (wt%) and the moles per 100 g of Na2O + K2O that core does not track, from silica:
     * linear between the MORB mean (Gale et al. 2013: SiO2 50.5, TiO2 1.68, Al2O3 14.7, CaO 11.4) and
     * the upper crust (Rudnick &amp; Gao 2003: SiO2 66.6, TiO2 0.64, Al2O3 15.4, CaO 3.59), held at the
     * ends (verify). Alkalis are {@link IgneousRock#alkaliWt}, two parts Na2O to one of K2O by mass (flagged).
     */
    static double[] majorOxides(double silicaWt) {
        double u = Math.clamp((silicaWt - 50.5) / (66.6 - 50.5), 0, 1);
        double alk = IgneousRock.alkaliWt(silicaWt);
        return new double[] {1.68 + u * (0.64 - 1.68), 14.7 + u * (15.4 - 14.7), 11.4 + u * (3.59 - 11.4),
                alk * (2.0 / 3 / 61.98 + 1.0 / 3 / 94.20)};
    }

    /**
     * The solubility product of magnetite in a melt, FeO · Fe2O3 in wt% each, at which magnetite
     * saturates: ln K = ln 20 + 15600 (1/1373 − 1/T). A flagged calibration on two anchors cited from
     * memory (verify): a ferrobasalt of 12.8 wt% FeOt saturates at about 1100 °C at FMQ (Toplis &amp;
     * Carroll 1995, J. Petrol. 36:1137), as does an arc basaltic andesite of about 9 wt% at FMQ + 1.7;
     * both give a product near 20. The temperature term is the rise of about 35 °C per log unit of fO2
     * that Toplis &amp; Carroll found for the saturation temperature. The anchors are melts saturated in
     * natural Ti-magnetite, so K is the bulk product at which that oxide appears, ulvöspinel included;
     * {@code Segregation.magnetite} compares the bulk product with it as it is.
     */
    public static double magnetiteProduct(double tC) {
        return 20 * Math.exp(15600 * (1 / 1373.0 - 1 / (tC + 273.15)));
    }

    /**
     * The silica class of a magma, by the limits of 52 and 63 wt% that {@code LavaRheology.rock} uses for
     * lava. Its {@link PlutonicRock#volcanic} kind is the heat field's law. The block a frozen body is
     * written as is named apart, by silica and grain ({@link IgneousRock#name}).
     */
    public static PlutonicRock plutonic(double silicaWt) {
        return silicaWt < 52 ? PlutonicRock.GABBRO : silicaWt < 63 ? PlutonicRock.DIORITE : PlutonicRock.GRANITE;
    }

    /** The plutonic rock classes, with {@link #volcanic} the extrusive rock of the same silica range: the law the heat field steps a magma of that composition with. */
    public enum PlutonicRock {
        GABBRO(BlockKind.BASALT), DIORITE(BlockKind.ANDESITE), GRANITE(BlockKind.RHYOLITE);

        /** The extrusive rock of the same silica range. */
        public final BlockKind volcanic;

        PlutonicRock(BlockKind volcanic) {
            this.volcanic = volcanic;
        }
    }
}
