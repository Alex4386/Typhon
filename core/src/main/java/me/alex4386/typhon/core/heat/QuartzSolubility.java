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

    static {
        // Newton's steps from the last degree's root, kept inside a bisection bracket: the class is first used inside a tick,
        // and 80 bisections a degree stalled it for milliseconds
        double c = 1;
        for (int t = 0; t <= MAX_C; t++) {
            double lo = 1e-3, hi = 5000;
            for (int i = 0; i < 200; i++) {
                double f = temperatureC(c) - t;
                if (f < 0) lo = c;
                else hi = c;
                double next = c - f / slope(c);
                if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
                boolean done = Math.abs(next - c) <= 1e-14 * c;
                c = next;
                if (done) break;
            }
            TABLE[t] = c;
        }
    }

    /** dT/dC of the fit (°C per mg/kg). */
    private static double slope(double c) {
        return 0.28831 - 2 * 3.6686e-4 * c + 3 * 3.1665e-7 * c * c + 77.034 / (c * Math.log(10));
    }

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
