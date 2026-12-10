package me.alex4386.typhon.core.plumbing;

/**
 * An earthquake the plumbing caused.
 *
 * @param x block of the hypocentre
 * @param magnitude moment magnitude: (2/3)(log10 M0 − 9.1), M0 = μ w ΔA
 */
public record SeismicEvent(int x, int y, int z, double magnitude) {
    public static double magnitude(double momentNm) {
        return momentNm > 0 ? 2.0 / 3 * (Math.log10(momentNm) - 9.1) : Double.NEGATIVE_INFINITY;
    }

    /** Felt amplitude at a distance (presentation heuristic of hephaestus, affects shaking only): 10^M (100 m / r)^1.5. */
    public double feltAt(double distanceM) {
        return Math.pow(10, magnitude) * Math.pow(100 / Math.max(100, distanceM), 1.5);
    }
}
