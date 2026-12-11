package me.alex4386.typhon.core.physics;

/**
 * What an observatory would measure.
 *
 * @param quakesPerDay failures of rock under the volcano ({@code stress.Seismicity}), as an
 *     exponential average over one day of volcano time
 * @param meanQuakesPerDay the same rate averaged over one year: the volcano's own background
 * @param tremorPowerW seismic power radiated by magma moving in the conduit
 * @param upliftM ground uplift over the vent ({@code plumbing.Deformation})
 * @param gasFluxKgPerS water vapour reaching the surface, erupting or not
 */
public record Unrest(double quakesPerDay, double meanQuakesPerDay, double tremorPowerW, double upliftM, double gasFluxKgPerS) {
    /** Quake rates, in multiples of the volcano's own one-year mean, at which an observatory raises its alert level (naming only). */
    public static final double[] ALERT_QUAKE_RATIOS = {2, 5, 20};
    /**
     * The smallest background the day's count is compared with: one quake a day, the resolution of a
     * one-day count. A volcano that was silent for a year is compared with that, not with zero, so a
     * single quake does not raise the alert.
     */
    public static final double LEAST_MEAN_PER_DAY = 1;

    public static final Unrest QUIET = new Unrest(0, 0, 0, 0, 0);

    /** 0 (background) to 3 (failure imminent): how many alert thresholds the day's rate has passed against the year's. */
    public int alertLevel() {
        double background = Math.max(LEAST_MEAN_PER_DAY, meanQuakesPerDay);
        int level = 0;
        for (double ratio : ALERT_QUAKE_RATIOS) if (quakesPerDay >= ratio * background) level++;
        return level;
    }
}
