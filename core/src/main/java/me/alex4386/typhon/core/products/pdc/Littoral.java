package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.physics.Column;

/**
 * Steam from a dense pyroclastic current that enters water, and the rate past which it makes a littoral blast (products
 * plan P12d). Pure. After Dufek, Manga &amp; Staedter 2007 (read in full).
 *
 * <p>Steam: hot pumice floats on the water for seconds, ingests water and boils some of it; about a tenth of its heat goes
 * into steam (their eq. 6), m_v = v_e E / (c_w ΔT_v + L), E the clasts' heat above the water's temperature. Dense glass
 * beads sank at once and made almost no net steam: the steam they made condensed in the colder water above them.
 *
 * <p>Blast: a one-dimensional wave runs up from the water's surface through the flow; it is a shock strong enough to lift
 * the flow when the steam's pressure behind it beats the flow's weight (their eqs. 21–27):
 * <ul>
 * <li>P* = (ρp αp g H + P_atm) / P_atm (eq. 24), ρp αp the dense layer's bulk density, H its thickness;</li>
 * <li>a = (γ R T / X)^½ (X + (1 − X) ρg / ρp), the dusty gas's sound speed (eq. 25), X its gas mass fraction
 *     (1 + αp ρp / ((1 − αp) ρg))⁻¹ (eq. 26);</li>
 * <li>R_v,crit = ρg a [(γ − 1) / (2γ) + (γ + 1) / (2γ) P*]^½ (P* − 1) (kg m⁻² s⁻¹).</li>
 * </ul>
 * Eq. 27 as printed has no ρg and so the units of a speed; it follows from eqs. 21–23 with P₂ / P₁ = (ρ₀ + R_v / c) / ρ₀,
 * which gives the gas density ρ₀ in front. Here it is put back (flag). A thicker flow needs more steam.
 */
public final class Littoral {
    private Littoral() {}

    /**
     * Steam efficiency v_e: 0.114 of the clasts' heat goes into steam, fitted to the pumice of Medicine Lake (550 kg/m³,
     * 5–15 mm, 100–700 °C) dropped into water (Dufek et al. 2007, Fig. 4 and eq. 6). A calibration of one material.
     */
    public static final double STEAM_EFFICIENCY = 0.114;
    /**
     * Ratio of the gas's heat capacities γ in the blast criterion: 1.4, dry air's (flag). The gas in the flow is taken as
     * air; Dufek et al. 2007 give no value.
     */
    public static final double GAMMA = 1.4;
    /** Water's heat capacity (J/kg/K), latent heat of boiling (J/kg) and boiling point (°C, at one atmosphere: flag). */
    public static final double C_WATER = Column.C_WATER, LATENT = Column.LATENT_J_PER_KG, BOILING_C = Column.BOILING_K - 273.15;

    /**
     * Steam (kg) per kg of clasts that enter water (Dufek et al. 2007 eq. 6): v_e c (T − T_w) / (c_w (100 °C − T_w) + L),
     * 0 where the clasts are no hotter than the water.
     *
     * @param heatCapacity the clasts' heat capacity (J/kg/K), constant over the range (flag)
     * @param clastC the clasts' temperature
     * @param waterC the water's temperature, below boiling
     */
    public static double steamPerKg(double heatCapacity, double clastC, double waterC) {
        if (!(clastC > waterC) || !(heatCapacity > 0)) return 0;
        double tw = Math.min(waterC, BOILING_C);
        return STEAM_EFFICIENCY * heatCapacity * (clastC - tw) / (C_WATER * (BOILING_C - tw) + LATENT);
    }

    /** The heat (J) per kg of clasts above the water (E of eq. 6, per kg). */
    public static double heatPerKg(double heatCapacity, double clastC, double waterC) {
        return clastC > waterC && heatCapacity > 0 ? heatCapacity * (clastC - waterC) : 0;
    }

    /** P* of eq. 24: the flow's weight over the air's pressure, plus one. */
    public static double overpressureRatio(double bulkDensity, double thicknessM, double pressurePa) {
        return (bulkDensity * DenseLayer.G * Math.max(0, thicknessM) + pressurePa) / pressurePa;
    }

    /** X of eq. 26: the gas's mass fraction of the flow, αp its clasts' volume fraction. */
    public static double gasMassFraction(double solidsFraction, double clastDensity, double gasDensity) {
        return 1 / (1 + solidsFraction * clastDensity / ((1 - solidsFraction) * gasDensity));
    }

    /** a of eq. 25: the dusty gas's sound speed (m/s), the gas of gas constant {@code r} at {@code temperatureK}. */
    public static double soundSpeed(double gamma, double r, double temperatureK, double gasMassFraction, double gasDensity, double clastDensity) {
        double x = gasMassFraction;
        return Math.sqrt(gamma * r * temperatureK / x) * (x + (1 - x) * gasDensity / clastDensity);
    }

    /** R_v,crit of eq. 27 with the gas density put back (kg m⁻² s⁻¹). */
    public static double criticalRate(double gasDensity, double soundSpeed, double gamma, double pStar) {
        return gasDensity * soundSpeed * Math.sqrt((gamma - 1) / (2 * gamma) + (gamma + 1) / (2 * gamma) * pStar) * (pStar - 1);
    }

    /**
     * The critical steam rate (kg m⁻² s⁻¹) under a dense layer {@code thicknessM} thick: its gas air at the flow's
     * temperature and the air's pressure, its clasts at the volume fraction {@code solidsFraction}.
     */
    public static double criticalRate(double bulkDensity, double solidsFraction, double clastDensity, double temperatureK, double thicknessM,
                                      double pressurePa) {
        double rhoG = DiluteLayer.gasDensity(temperatureK - 273.15, pressurePa);
        double x = gasMassFraction(solidsFraction, clastDensity, rhoG);
        double a = soundSpeed(GAMMA, Column.R_AIR, temperatureK, x, rhoG, clastDensity);
        return criticalRate(rhoG, a, GAMMA, overpressureRatio(bulkDensity, thicknessM, pressurePa));
    }

    /**
     * What the solver needs at the shore: steam per kg of the dense layer's own part entering water; for the part that
     * settled from the surge, steam per kg and kelvin above the water ({@code tracedSteamPerKgK}, its temperature varies as
     * the surge takes in air) and the water's temperature (°C) (each 0 for clasts with no pores); the flow's temperature,
     * clasts and their volume fraction for the critical rate; the air's pressure over each cell (Pa).
     */
    public record Shore(double steamPerKg, double tracedSteamPerKgK, double waterC, double temperatureK, double bulkDensity, double solidsFraction,
                        double clastDensity, float[] pressurePa) {
        /** Steam per kg of clasts that settled from the surge, entering water at {@code clastC} (eq. 6). */
        public double tracedSteamPerKg(double clastC) {
            return clastC > waterC ? tracedSteamPerKgK * (clastC - Math.min(waterC, BOILING_C)) : 0;
        }

        /** Steam per kg and kelvin of clasts of specific heat {@code heatCapacity} entering water at {@code waterC} (eq. 6). */
        public static double steamPerKgK(double heatCapacity, double waterC) {
            double tw = Math.min(waterC, BOILING_C);
            return heatCapacity > 0 ? STEAM_EFFICIENCY * heatCapacity / (C_WATER * (BOILING_C - tw) + LATENT) : 0;
        }

        /** The critical steam rate (kg m⁻² s⁻¹) at a cell under a dense layer {@code thicknessM} thick. */
        public double critical(int cell, double thicknessM) {
            return criticalRate(bulkDensity, solidsFraction, clastDensity, temperatureK, thicknessM, pressurePa[cell]);
        }

        /** Whether any of what enters water makes steam. */
        public boolean steams() {
            return steamPerKg > 0 || tracedSteamPerKgK > 0;
        }
    }
}
