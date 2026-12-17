package me.alex4386.typhon.core.heat;

/**
 * Solubility of quartz in liquid water along the boiling curve: what hot water carries of silica, and
 * so what it drops where it boils or cools. Fournier &amp; Potter (1982):
 * {@code T = −42.198 + 0.28831 C − 3.6686e-4 C² + 3.1665e-7 C³ + 77.034 log10 C}, C in mg of SiO2 per
 * kg of water, T in °C, for 20 to 330 °C (verify). It is monotonic over that range; this inverts it
 * once into a table at whole degrees.
 *
 * <p>Below 20 °C the polynomial is still used down to 0 (it meets Fournier's 1977 form there within
 * a few mg/kg). Above 330 °C the value of 330 °C is held: near the critical point the solubility on
 * the boiling curve turns down, which the fit does not follow (a limit, flagged).
 */
public final class QuartzSolubility {
    private QuartzSolubility() {}

    /** The highest temperature (°C) of the fit. */
    public static final int MAX_C = 330;
    /** Density of quartz (kg/m³): what dropped silica fills of the pores. */
    public static final double QUARTZ_DENSITY = 2650;

    private static final double[] TABLE = new double[MAX_C + 1];

    // 80 bisections a degree take milliseconds: the table is made when the world opens ({@link #load}), not inside a tick
    static {
        for (int t = 0; t <= MAX_C; t++) {
            double lo = 1e-3, hi = 5000;
            for (int i = 0; i < 80; i++) {
                double mid = 0.5 * (lo + hi);
                if (temperatureC(mid) < t) lo = mid;
                else hi = mid;
            }
            TABLE[t] = 0.5 * (lo + hi);
        }
    }

    /** Makes the table now, if it is not made yet: the engines call it when they are made, outside the ticks. */
    public static void load() {}

    /** The fit itself: the temperature (°C) at which water holding C mg/kg of silica is saturated in quartz. */
    public static double temperatureC(double mgPerKg) {
        double c = mgPerKg;
        return -42.198 + 0.28831 * c - 3.6686e-4 * c * c + 3.1665e-7 * c * c * c + 77.034 * Math.log10(c);
    }

    /** Silica (kg per kg of water) that water saturated in quartz holds at a temperature (°C). */
    public static double kgPerKg(double temperatureC) {
        if (!(temperatureC > 0)) return TABLE[0] * 1e-6;
        if (temperatureC >= MAX_C) return TABLE[MAX_C] * 1e-6;
        int i = (int) temperatureC;
        double f = temperatureC - i;
        return (TABLE[i] + f * (TABLE[i + 1] - TABLE[i])) * 1e-6;
    }

    /** Silica (kg per kg of water) water saturated at {@code fromC} drops when it is brought to {@code toC}; 0 if it warms. */
    public static double dropped(double fromC, double toC) {
        return Math.max(0, kgPerKg(fromC) - kgPerKg(toC));
    }
}
