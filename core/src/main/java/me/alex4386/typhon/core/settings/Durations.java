package me.alex4386.typhon.core.settings;

import java.util.Locale;

/**
 * Durations as users write and read them. A duration is time on the world's physical clock, which
 * advances {@code scale.time} seconds per world tick: {@code 90m}, {@code 6h}, {@code 3d}, {@code 2y}
 * (suffixes s, m, h, d, y), or world ticks with {@code t} ({@code 12000t}). At the default 3.6 s per
 * tick one physical day is 24 000 ticks, one Minecraft day.
 */
public final class Durations {
    private Durations() {}

    public static final double MINUTE_S = 60, HOUR_S = 3600, DAY_S = 86400, YEAR_S = 365.25 * DAY_S;
    /** Ticks in one Minecraft day. */
    public static final double TICKS_PER_GAME_DAY = 24000;

    /**
     * Seconds of the physical clock a text stands for.
     *
     * @param secondsPerTick {@code scale.time} where the duration is meant, for the {@code t} suffix
     * @return the seconds, or NaN when the text is not a duration (a number with one of the suffixes, above 0)
     */
    public static double parse(String text, double secondsPerTick) {
        if (text == null) return Double.NaN;
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.length() < 2) return Double.NaN;
        char unit = t.charAt(t.length() - 1);
        double value;
        try {
            value = Double.parseDouble(t.substring(0, t.length() - 1));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
        if (!(value > 0) || Double.isInfinite(value)) return Double.NaN;
        return switch (unit) {
            case 's' -> value;
            case 'm' -> value * MINUTE_S;
            case 'h' -> value * HOUR_S;
            case 'd' -> value * DAY_S;
            case 'y' -> value * YEAR_S;
            case 't' -> value * secondsPerTick;
            default -> Double.NaN;
        };
    }

    /** A physical duration in its largest fitting unit: {@code 45 s}, {@code 6.0 h}, {@code 3.2 d}, {@code 12 y}; "indefinite" when infinite. */
    public static String text(double seconds) {
        if (Double.isInfinite(seconds)) return "indefinite";
        if (!(seconds == seconds)) return "unknown";
        double s = Math.abs(seconds);
        if (s < MINUTE_S) return String.format(Locale.ROOT, "%.0f s", seconds);
        if (s < HOUR_S) return String.format(Locale.ROOT, "%.1f min", seconds / MINUTE_S);
        if (s < DAY_S) return String.format(Locale.ROOT, "%.1f h", seconds / HOUR_S);
        if (s < YEAR_S) return String.format(Locale.ROOT, "%.1f d", seconds / DAY_S);
        return String.format(Locale.ROOT, "%.3g y", seconds / YEAR_S);
    }

    /**
     * The duration as physical time, in-game days and world ticks at a time scale, for replies:
     * {@code 6.0 h (0.25 game days, 6000 ticks)}.
     */
    public static String describe(double seconds, double secondsPerTick) {
        if (!Double.isFinite(seconds)) return text(seconds);
        double ticks = seconds / secondsPerTick;
        String days = new java.math.BigDecimal(ticks / TICKS_PER_GAME_DAY).round(new java.math.MathContext(3)).stripTrailingZeros().toPlainString();
        return String.format(Locale.ROOT, "%s (%s game days, %.0f ticks)", text(seconds), days, ticks);
    }
}
