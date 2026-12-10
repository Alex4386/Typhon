package me.alex4386.plugin.typhon.physics;

/**
 * What an observatory would measure.
 *
 * @param quakesPerDay volcano-tectonic quake rate; accelerates as the wall nears failure (Voight 1988)
 * @param tremorPowerW seismic power radiated by magma moving in the conduit
 * @param upliftM ground uplift above the chamber from a pressurised point source (Mogi 1958)
 * @param gasFluxKgPerS water vapour reaching the surface, erupting or not
 */
public record Unrest(double quakesPerDay, double tremorPowerW, double upliftM, double gasFluxKgPerS) {
    /** Quake rates, in multiples of the background rate, at which an observatory raises its alert level (naming only). */
    public static final double[] ALERT_QUAKE_RATIOS = {2, 5, 20};

    /** 0 (background) to 3 (failure imminent): how many alert thresholds the quake rate has passed. */
    public int alertLevel(double backgroundQuakesPerDay) {
        int level = 0;
        for (double ratio : ALERT_QUAKE_RATIOS) if (quakesPerDay >= ratio * backgroundQuakesPerDay) level++;
        return level;
    }
}
