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
    static double exponent(double silicaWt) {
        return 1 - 0.5 * Magma.felsic(silicaWt);
    }

    /** Share that is molten, 0..1. The crystal fraction is one minus this. */
    public static double meltFraction(double tC, double silicaWt, double waterWt) {
        double solidus = solidusC(silicaWt, waterWt), liquidus = liquidusC(silicaWt, waterWt);
        if (tC <= solidus) return 0;
        if (tC >= liquidus) return 1;
        double x = (tC - solidus) / (liquidus - solidus), b = exponent(silicaWt);
        return b == 1 ? x : Math.pow(x, b);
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
        double liquidus = liquidusC(silicaWt, waterWt), latent = rho * LATENT_HEAT_J_PER_KG;
        if (hJPerM3 >= rhoC * liquidus + latent) return (hJPerM3 - latent) / rhoC;
        double span = liquidus - solidus, b = exponent(silicaWt);
        if (b == 1) return solidus + (hJPerM3 - rhoC * solidus) / (rhoC + latent / span);
        // h = ρc (T_sol + span u^(1/b)) + L u
        double p = 1 / b, target = hJPerM3 - rhoC * solidus, u = 1;
        for (int i = 0; i < 40; i++) {
            double f = rhoC * span * Math.pow(u, p) + latent * u - target;
            double next = u - f / (rhoC * span * p * Math.pow(u, p - 1) + latent);
            if (!(next > 0)) next = 0;
            if (Math.abs(next - u) < 1e-14) {
                u = next;
                break;
            }
            u = next;
        }
        return solidus + span * Math.pow(u, p);
    }

    /** The rock a body freezes to at depth, by the TAS silica limits that {@code LavaRheology.rock} uses for lava. */
    public static PlutonicRock plutonic(double silicaWt) {
        return silicaWt < 52 ? PlutonicRock.GABBRO : silicaWt < 63 ? PlutonicRock.DIORITE : PlutonicRock.GRANITE;
    }

    /**
     * The plutonic rock classes: {@link #kind} is the block a frozen intrusion is written as, and
     * {@link #volcanic} the extrusive rock of the same silica range, whose law the heat field steps
     * a magma of that composition with.
     */
    public enum PlutonicRock {
        GABBRO(BlockKind.BASALT, BlockKind.GABBRO), DIORITE(BlockKind.ANDESITE, BlockKind.DIORITE), GRANITE(BlockKind.RHYOLITE, BlockKind.GRANITE);

        /** The extrusive rock of the same silica range. */
        public final BlockKind volcanic;
        /** The block kind expression writes. */
        public final BlockKind kind;

        PlutonicRock(BlockKind volcanic, BlockKind kind) {
            this.volcanic = volcanic;
            this.kind = kind;
        }
    }
}
