package me.alex4386.typhon.core.products;

/**
 * The air blast of an explosion at the ground (products plan P17d). Pure: no world, no settings, no randomness.
 *
 * <p>Kingery &amp; Bulmash 1984 for hemispherical TNT surface bursts, in Swisdak 1994's simplified fits (read: Table 1,
 * metric; within 1 % of the originals, Table 5). Each quantity is exp(A + B L + C L² + … + G L⁶), L = ln Z, Z = R/W^(1/3) the
 * scaled range (m/kg^(1/3)); times and impulses are per kg^(1/3) and scale with W^(1/3). The fits are not extrapolated past
 * their ranges (Swisdak):
 * <ul>
 *   <li>incident (side-on) overpressure: Z 0.2–198.5. Past 198.5 nothing is applied: no blast.</li>
 *   <li>reflected overpressure: Z 0.06–40. Past 40 the normal reflection of a weak shock in air, Glasstone &amp; Dolan 1977
 *   eq. 3.56.2 (read), P_r = 2p (7P₀ + 4p)/(7P₀ + p): 4.80 kPa at Z 40 against the fit's 4.78.</li>
 *   <li>arrival: Z 0.06–40. Past 40 the front runs at the speed of sound (Table 3's shock front speed is 0.344 km/s there).</li>
 *   <li>positive phase duration: Z 0.2–40; incident impulse: Z 0.2–158.7. Past them: none (NaN).</li>
 * </ul>
 * Closer than Z 0.2 the values at 0.2 are taken (flag: inside the fireball's reach, where only the crater's physics speaks).
 *
 * <p>W is the explosion's energy over TNT's, 4.184 MJ/kg (flag: a volcanic blast is no point charge; its gas is released over
 * the explosion's duration, not at once). The fits are for sea level; no altitude correction (flag: Sachs scaling,
 * **verify**). Weather is in the data (Swisdak).
 *
 * <p>Behind the front (Glasstone &amp; Dolan 1977 §§ 3.53–3.56, the Rankine–Hugoniot conditions for air, γ = 1.4): the wind
 * u = (5p/7P₀) c₀ / √(1 + 6p/7P₀) and the dynamic pressure q = 5p² / (2(7P₀ + p)).
 *
 * <p>A buried explosion puts only a share of its energy into the air: Sonder et al. 2022 (read, abstract and section 3.3.1,
 * Table 3) find about 1 % at a scaled depth of 4e-3 m J^-1/3 and 5.5–7.5 % at 2.75e-3, and the air's overpressure decaying
 * with scaled depth as e^(−d̄/d̄₀), d̄₀ = 6.47e-4 m J^-1/3. The share is taken as 1 % e^(−(d̄ − 4e-3)/d̄₀), at most 1 (that
 * law through their 1 %: 6.9 % at 2.75e-3); the whole energy within 1.0e-3 of the surface. Their experiments reach
 * d̄ = 5e-3; deeper it is extrapolated (flag) up to the contained limit ({@link ExplosionCrater#CONTAINED}), past which
 * nothing reaches the air.
 */
public final class BlastWave {
    private BlastWave() {}

    /** Energy of a kilogram of TNT (J). */
    public static final double TNT_J_PER_KG = 4.184e6;
    /** Sea-level air: pressure (Pa) and speed of sound (m/s, 15 °C). The fits' conditions. */
    public static final double SEA_LEVEL_PA = 101_325, SOUND_M_PER_S = 340.3;
    /** The incident overpressure's range (m/kg^(1/3)): no blast past its end. */
    public static final double Z_MIN = 0.2, Z_MAX = 198.5;
    /** Where the reflected and arrival fits end (m/kg^(1/3)). */
    public static final double Z_FIT_END = 40;
    /** Where the incident impulse's fit ends (m/kg^(1/3)). */
    public static final double Z_IMPULSE_END = 158.7;
    /** Sonder et al. 2022: the share of a buried blast's energy in the air at their reference scaled depth (m J^-1/3), and its decay. */
    public static final double AIR_SHARE_REF = 0.01, AIR_SHARE_REF_DEPTH = 4e-3, AIR_SHARE_DECAY = 6.47e-4;

    // Swisdak 1994 Table 1 (metric): {Z from, Z to, A, B, C, D, E, F, G}
    private static final double[][] INCIDENT_KPA = {
            {0.2, 2.9, 7.2106, -2.1069, -0.3229, 0.1117, 0.0685, 0, 0},
            {2.9, 23.8, 7.5938, -3.0523, 0.40977, 0.0261, -0.01267, 0, 0},
            {23.8, 198.5, 6.0536, -1.4066, 0, 0, 0, 0, 0}};
    private static final double[][] REFLECTED_KPA = {
            {0.06, 2.00, 9.006, -2.6893, -0.6295, 0.1011, 0.29255, 0.13505, 0.019736},
            {2.00, 40, 8.8396, -1.733, -2.64, 2.293, -0.8232, 0.14247, -0.0099}};
    private static final double[][] ARRIVAL_MS = {
            {0.06, 1.50, -0.7604, 1.8058, 0.1257, -0.0437, -0.0310, -0.00669, 0},
            {1.50, 40, -0.7137, 1.5732, 0.5561, -0.4213, 0.1054, -0.00929, 0}};
    private static final double[][] DURATION_MS = {
            {0.2, 1.02, 0.5426, 3.2299, -1.5931, -5.9667, -4.0815, -0.9149, 0},
            {1.02, 2.80, 0.5440, 2.7082, -9.7354, 14.3425, -9.7791, 2.8535, 0},
            {2.80, 40, -2.4608, 7.1639, -5.6215, 2.2711, -0.44994, 0.03486, 0}};
    private static final double[][] IMPULSE_KPA_MS = {
            {0.2, 0.96, 5.522, 1.117, 0.6, -0.292, -0.087, 0, 0},
            {0.96, 2.38, 5.465, -0.308, -1.464, 1.362, -0.432, 0, 0},
            {2.38, 33.7, 5.2749, -0.4677, -0.2499, 0.0588, -0.00554, 0, 0},
            {33.7, 158.7, 5.9825, -1.062, 0, 0, 0, 0, 0}};

    /** A fit at Z; NaN outside its rows. A Z on a row's border takes the lower row, as Swisdak's tables do. */
    static double fit(double[][] rows, double z) {
        for (double[] r : rows) {
            if (z >= r[0] && z <= r[1]) {
                double l = Math.log(z), sum = 0, p = 1;
                for (int k = 2; k < 9; k++) {
                    sum += r[k] * p;
                    p *= l;
                }
                return Math.exp(sum);
            }
        }
        return Double.NaN;
    }

    /** The TNT equivalent of an energy (kg). */
    public static double tntKg(double energyJ) {
        return energyJ > 0 ? energyJ / TNT_J_PER_KG : 0;
    }

    /** Scaled range Z (m/kg^(1/3)) at range {@code rangeM} from a charge of {@code tntKg}. */
    public static double scaledRange(double rangeM, double tntKg) {
        return tntKg > 0 ? Math.max(0, rangeM) / Math.cbrt(tntKg) : Double.POSITIVE_INFINITY;
    }

    /** The range (m) at which the blast of {@code tntKg} ends ({@link #Z_MAX}). */
    public static double reachM(double tntKg) {
        return tntKg > 0 ? Z_MAX * Math.cbrt(tntKg) : 0;
    }

    /** Incident (side-on) peak overpressure (Pa) at scaled range Z; 0 past {@link #Z_MAX}. */
    public static double incidentPa(double z) {
        if (!(z <= Z_MAX)) return 0;
        return 1e3 * fit(INCIDENT_KPA, Math.max(z, Z_MIN));
    }

    /** Peak overpressure (Pa) on a face the front meets head on, at scaled range Z; 0 past {@link #Z_MAX}. */
    public static double reflectedPa(double z) {
        if (!(z <= Z_MAX)) return 0;
        if (z <= Z_FIT_END) return 1e3 * fit(REFLECTED_KPA, Math.max(z, Z_MIN));
        return reflectedPa(incidentPa(z), SEA_LEVEL_PA);
    }

    /** Glasstone &amp; Dolan 1977 eq. 3.56.2: normal reflection of a shock of overpressure p in air at P₀ (Pa). */
    public static double reflectedPa(double p, double ambientPa) {
        return p > 0 ? 2 * p * (7 * ambientPa + 4 * p) / (7 * ambientPa + p) : 0;
    }

    /** Glasstone &amp; Dolan 1977 eq. 3.55.1: peak dynamic pressure behind a shock of overpressure p in air at P₀ (Pa). */
    public static double dynamicPa(double p, double ambientPa) {
        return p > 0 ? 2.5 * p * p / (7 * ambientPa + p) : 0;
    }

    /** Glasstone &amp; Dolan 1977 § 3.55: peak wind speed behind a shock of overpressure p in air at P₀ with sound speed c₀ (m/s). */
    public static double windMPerS(double p, double ambientPa, double soundMPerS) {
        if (!(p > 0)) return 0;
        double r = p / (7 * ambientPa);
        return 5 * r * soundMPerS / Math.sqrt(1 + 6 * r);
    }

    /** Arrival of the front (s) at scaled range Z for a charge of {@code tntKg}; NaN past {@link #Z_MAX}. */
    public static double arrivalS(double z, double tntKg) {
        if (!(z <= Z_MAX) || !(tntKg > 0)) return Double.NaN;
        double w = Math.cbrt(tntKg), ms;
        if (z <= Z_FIT_END) ms = fit(ARRIVAL_MS, Math.max(z, Z_MIN));
        else ms = fit(ARRIVAL_MS, Z_FIT_END) + (z - Z_FIT_END) / SOUND_M_PER_S * 1e3; // past the fit: at the speed of sound
        return ms * w * 1e-3;
    }

    /** Positive phase duration (s) at scaled range Z for a charge of {@code tntKg}; NaN past the fit ({@link #Z_FIT_END}). */
    public static double durationS(double z, double tntKg) {
        if (!(z <= Z_FIT_END) || !(tntKg > 0)) return Double.NaN;
        return fit(DURATION_MS, Math.max(z, Z_MIN)) * Math.cbrt(tntKg) * 1e-3;
    }

    /** Incident positive impulse (Pa s) at scaled range Z for a charge of {@code tntKg}; 0 past the fit ({@link #Z_IMPULSE_END}). */
    public static double impulsePaS(double z, double tntKg) {
        if (!(z <= Z_IMPULSE_END) || !(tntKg > 0)) return 0;
        return fit(IMPULSE_KPA_MS, Math.max(z, Z_MIN)) * Math.cbrt(tntKg); // kPa ms = Pa s
    }

    /**
     * The share of a buried explosion's energy that makes its air blast (Sonder et al. 2022): 1 at the surface or above it,
     * 0 at or past the contained limit.
     *
     * @param depthM the explosion's depth below the nearest surface (m)
     */
    public static double airShare(double depthM, double energyJ) {
        if (!(energyJ > 0)) return 0;
        if (!(depthM > 0)) return 1;
        double dBar = depthM / Math.cbrt(energyJ);
        if (dBar >= ExplosionCrater.CONTAINED) return 0;
        return Math.min(1, AIR_SHARE_REF * Math.exp(-(dBar - AIR_SHARE_REF_DEPTH) / AIR_SHARE_DECAY));
    }

    /**
     * What the blast of {@code tntKg} is at {@code rangeM} from it, or null past {@link #Z_MAX}.
     *
     * @param z scaled range (m/kg^(1/3))
     * @param incidentPa side-on peak overpressure
     * @param reflectedPa peak overpressure on a face the front meets head on
     * @param dynamicPa peak dynamic pressure behind the front
     * @param windMPerS peak wind behind the front
     * @param arrivalS when the front arrives after the explosion
     * @param durationS positive phase duration; NaN past {@link #Z_FIT_END}
     * @param impulsePaS incident positive impulse; 0 past {@link #Z_IMPULSE_END}
     */
    public record Wave(double z, double incidentPa, double reflectedPa, double dynamicPa, double windMPerS, double arrivalS, double durationS,
                       double impulsePaS) {}

    /** The blast at a range, or null past its end. */
    public static Wave at(double rangeM, double tntKg) {
        double z = scaledRange(rangeM, tntKg);
        if (!(z <= Z_MAX)) return null;
        double p = incidentPa(z);
        return new Wave(z, p, reflectedPa(z), dynamicPa(p, SEA_LEVEL_PA), windMPerS(p, SEA_LEVEL_PA, SOUND_M_PER_S), arrivalS(z, tntKg),
                durationS(z, tntKg), impulsePaS(z, tntKg));
    }

    /**
     * The work a gas does as it expands adiabatically from {@code fromPa} to {@code toPa} (J): m R T/(γ − 1)
     * [1 − (P_to/P_from)^((γ−1)/γ)]; the isothermal m R T ln(P_from/P_to) as γ → 1.
     */
    public static double expansionJ(double gasKg, double gasConstant, double temperatureK, double gamma, double fromPa, double toPa) {
        if (!(gasKg > 0) || !(fromPa > toPa) || !(toPa > 0)) return 0;
        double mrt = gasKg * gasConstant * temperatureK, k = (gamma - 1) / gamma;
        if (!(k > 1e-9)) return mrt * Math.log(fromPa / toPa);
        return mrt / (gamma - 1) * (1 - Math.pow(toPa / fromPa, k));
    }
}
