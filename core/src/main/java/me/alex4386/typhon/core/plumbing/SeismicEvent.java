package me.alex4386.typhon.core.plumbing;

/**
 * An earthquake: one failure of a cell of rock ({@code stress.Seismicity}), or one a user caused.
 *
 * @param x block of the hypocentre
 * @param magnitude moment magnitude, (2/3)(log10 M0 − 9.1) (Hanks &amp; Kanamori 1979)
 * @param momentNm scalar seismic moment M0 (N m)
 * @param strikeRad the plane, as {@code stress.Failure} gives it: strike from +x towards +z, the plane
 *     dipping to its right; NaN where nobody knows the plane (a quake a user caused)
 * @param dipRad dip from the horizontal
 * @param rakeRad slip of the hanging wall from the strike (Aki &amp; Richards), −π/2 normal, +π/2 reverse;
 *     NaN for an opening crack
 */
public record SeismicEvent(int x, int y, int z, double magnitude, double momentNm, double strikeRad, double dipRad, double rakeRad) {
    /** A quake of a magnitude and no known plane. */
    public SeismicEvent(int x, int y, int z, double magnitude) {
        this(x, y, z, magnitude, Math.pow(10, 1.5 * magnitude + 9.1), Double.NaN, Double.NaN, Double.NaN);
    }

    /** A quake of a moment on a plane. */
    public static SeismicEvent of(int x, int y, int z, double momentNm, double strikeRad, double dipRad, double rakeRad) {
        return new SeismicEvent(x, y, z, magnitude(momentNm), momentNm, strikeRad, dipRad, rakeRad);
    }

    public static double magnitude(double momentNm) {
        return momentNm > 0 ? 2.0 / 3 * (Math.log10(momentNm) - 9.1) : Double.NEGATIVE_INFINITY;
    }

    /** Felt amplitude at a distance (presentation heuristic of hephaestus, affects shaking only): 10^M (100 m / r)^1.5. */
    public double feltAt(double distanceM) {
        return Math.pow(10, magnitude) * Math.pow(100 / Math.max(100, distanceM), 1.5);
    }
}
