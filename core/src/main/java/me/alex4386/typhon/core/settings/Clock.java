package me.alex4386.typhon.core.settings;

/**
 * Server ticks to physical seconds. The time scale is LIVE, so it is read on every call and never
 * stored in a scale object.
 */
public final class Clock {
    /** Real seconds in one server tick: the value of {@code scale.time} for real time. */
    public static final double REAL_TIME_SECONDS_PER_TICK = 0.05;

    private Clock() {}

    /** Physical seconds that {@code ticks} server ticks stand for at this layer. */
    public static double seconds(SettingsLayer layer, long ticks) {
        return ticks * layer.get(Settings.SCALE_TIME);
    }

    /** The same, for a process with a speed multiplier ({@code speed.*}) on top of the time scale. */
    public static double seconds(SettingsLayer layer, long ticks, Setting speed) {
        return ticks * layer.get(Settings.SCALE_TIME) * layer.get(speed);
    }

    /** Server ticks that {@code seconds} of physical time take at this layer. */
    public static double ticks(SettingsLayer layer, double seconds) {
        return seconds / layer.get(Settings.SCALE_TIME);
    }
}
