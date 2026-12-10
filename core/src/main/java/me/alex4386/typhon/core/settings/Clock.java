package me.alex4386.typhon.core.settings;

/**
 * Server ticks to physical seconds. The time scale is LIVE, so it is read on every call and never
 * stored in a scale object. There is one physical clock per world ({@code WorldRuntime.clockS}):
 * {@code speed.*} multipliers scale transport coefficients, never elapsed time.
 */
public final class Clock {
    /** Real seconds in one server tick: the value of {@code scale.time} for real time. */
    public static final double REAL_TIME_SECONDS_PER_TICK = 0.05;

    private Clock() {}

    /** Physical seconds that {@code ticks} server ticks stand for at this layer. */
    public static double seconds(SettingsLayer layer, long ticks) {
        return ticks * layer.get(Settings.SCALE_TIME);
    }

    /** Server ticks that {@code seconds} of physical time take at this layer. */
    public static double ticks(SettingsLayer layer, double seconds) {
        return seconds / layer.get(Settings.SCALE_TIME);
    }
}
