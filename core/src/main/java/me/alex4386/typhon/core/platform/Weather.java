package me.alex4386.typhon.core.platform;

/**
 * The weather of a world as its host has it: vanilla's rain and thunder, which are world-wide.
 *
 * @param raining whether it rains (snows where it is cold)
 * @param thundering whether there is a thunderstorm
 * @param rainLevel how far vanilla's rain has faded in, 0 to 1; NaN where the host does not tell
 */
public record Weather(boolean raining, boolean thundering, double rainLevel) {
    /** No rain and no thunder: the weather of a host that has none. */
    public static final Weather CLEAR = new Weather(false, false, 0);

    /** The rain level, 0 to 1: the host's level, or 1 while it rains where the host gives none. */
    public double level() {
        if (rainLevel == rainLevel) return Math.clamp(rainLevel, 0, 1);
        return raining ? 1 : 0;
    }
}
