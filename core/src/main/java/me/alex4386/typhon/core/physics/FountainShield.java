package me.alex4386.typhon.core.physics;

/**
 * How far into a fountain's cloud of clots the outside can see (Wilson &amp; Head 1981, sec. V.E.5). Radiation from
 * a clot deeper in the cloud than the obscuring depth Λ cannot escape: such clots land at magmatic temperature,
 * whatever their size and flight time. Only the outer shell of depth Λ cools.
 *
 * <p>The cloud: clots of mean size d and density ρ thrown at {@code M} kg/s fly for τ = (2D/g)^½ and fill the
 * envelope of their trajectories, of radius the maximum range D = u²/g and height D/2. W&amp;H take its volume as
 * D³ for a central vent and (π/2) D² per unit length for a fissure; a vent of active length L is taken here as
 * both added, V = D³ + (π/2) D² L, which is their central vent for L → 0 and their fissure for L ≫ D (flag).
 * W&amp;H's own rule for the case in between: where the range is much greater than the active length, a fissure is a
 * central vent. With n = M τ / (m V) clots per unit volume (m the mass of one), the cloud hides all behind a depth
 * Λ = F/G × 1/(n π d²) (eq. 64; F = −ln δ = 10 the layers needed to leave a share δ of the background visible, G = 2
 * the larger area of a size spread of a factor 10 either way, both the authors' order-of-magnitude choices), which is
 * <pre>Λ = (5/6) d ρ V / (M τ).</pre>
 * For L = 0 this is their eq. 66, Λ_c = 5 d g^½ ρ D^2.5 / (6 √2 M); for L ≫ D their eq. 67 without the factor 6.9
 * printed on its left side (see {@link #obscuringDepthM}).
 *
 * <p>W&amp;H call the cloud optically thick where Λ is less than a tenth of the deposit's radius. Here no switch is
 * made: the share of the cloud deeper than Λ ({@link #coreShare}) lands hot, the rest cools by its own flight.
 */
public final class FountainShield {
    private FountainShield() {}

    /**
     * F/G of eq. 64 over π d² times the clot volume π d³/6: Λ = {@code DEPTH} d ρ V / (M τ). F = 10 and G = 2 are
     * Wilson &amp; Head's order-of-magnitude choices (flagged in the thresholds table).
     */
    public static final double DEPTH = 5.0 / 6;

    /** The cloud's maximum range D = u²/g (m): the range of clots leaving at the jet's speed at 45°, drag left out. */
    public static double rangeM(double jetSpeedMPerS) {
        return jetSpeedMPerS > 0 ? jetSpeedMPerS * jetSpeedMPerS / Magma.GRAVITY : 0;
    }

    /**
     * Obscuring depth Λ of a fountain's cloud (m); infinite where nothing is thrown.
     *
     * <p>Eq. 67 as printed reads 6.9 Λ_f = 5π d g^½ ρ D^1.5 / (12 √2 (M/L)). Fig. 17b, computed from it, puts the
     * thick/thin boundary (Λ_f = D/10) at M/L ≈ 44, 79 and 117 kg s⁻¹ m⁻¹ for D = 500, 1000 and 2000 m (d = 0.1 mm,
     * lunar g, ρ 3000 kg/m³ read off the page): a constant of about 0.5–0.7 in front of d g^½ ρ D^1.5 / (M/L). 5π/(12√2)
     * is 0.93; with the 6.9 it would be 0.13. Fig. 17a against eq. 66 is off by the same factor of about 0.7, so the
     * figure was drawn without the 6.9: it is taken as a misprint. Without it the fissure's volume per unit length is
     * (π/2) D², which is what {@code V} uses.
     *
     * @param kgPerS mass rate of the clots thrown (kg/s)
     * @param fissureLengthM active length of a fissure (m), 0 for a central vent
     * @param clotM mean clot size d (m)
     * @param clotDensity density of the clots ρ (kg/m³)
     * @param rangeM the cloud's maximum range D (m), {@link #rangeM}
     */
    public static double obscuringDepthM(double kgPerS, double fissureLengthM, double clotM, double clotDensity, double rangeM) {
        if (!(kgPerS > 0) || !(rangeM > 0)) return Double.POSITIVE_INFINITY;
        double flightS = Math.sqrt(2 * rangeM / Magma.GRAVITY);
        return DEPTH * clotM * clotDensity * volumeM3(rangeM, fissureLengthM) / (kgPerS * flightS);
    }

    /** The cloud's volume (m³): D³ for a central vent plus (π/2) D² per metre of active fissure. */
    static double volumeM3(double rangeM, double fissureLengthM) {
        return rangeM * rangeM * (rangeM + Math.PI / 2 * Math.max(0, fissureLengthM));
    }

    /**
     * Share of the cloud deeper than Λ from its outside (0 to 1): its clots land at magmatic temperature. The
     * cloud's envelope of radius D and height D/2 shrunk by Λ on every side, by volume: (1 − Λ/D)²(1 − 2Λ/D) for the
     * central part, (1 − Λ/D)(1 − 2Λ/D) for the fissure's cross-section (its ends left out), weighted as in
     * {@link #volumeM3}. Uniform in the cloud, as W&amp;H take it (flag: the deposit is thickest near the vent and at
     * the range).
     */
    public static double coreShare(double lambdaM, double rangeM, double fissureLengthM) {
        if (!(rangeM > 0) || !(lambdaM < rangeM / 2)) return 0;
        double a = 1 - lambdaM / rangeM, b = 1 - 2 * lambdaM / rangeM;
        double centre = rangeM * rangeM * rangeM, line = Math.PI / 2 * rangeM * rangeM * Math.max(0, fissureLengthM);
        return (centre * a * a * b + line * a * b) / (centre + line);
    }

    /**
     * Least vertical depth under the cloud's envelope of a clast's path (m): a drag-free parabola from the vent at
     * {@code speed} and {@code elevationRad} over the horizontal, against the envelope y = D/2 − x²/(2D) of clots
     * thrown at the jet's speed. 0 where it reaches the envelope. Flags: drag left out (a real path lies lower, so
     * deeper); a fissure's clots are taken as flying across its strike.
     */
    public static double depthUnderEnvelopeM(double speedMPerS, double elevationRad, double rangeM) {
        if (!(rangeM > 0)) return 0;
        double top = rangeM / 2;
        if (!(speedMPerS > 0)) return top;
        double own = speedMPerS * speedMPerS / Magma.GRAVITY; // the clast's own range at 45°
        double cos = Math.cos(elevationRad), sin = Math.sin(elevationRad);
        if (cos < 1e-9) return Math.max(0, top - own / 2); // straight up: its apex under the envelope's top
        double k = 1 / (own * cos * cos) - 1 / rangeM; // curvature of the gap, gap(x) = D/2 − x tan α + k x²/2
        if (!(k > 0)) return 0;
        double land = 2 * own * sin * cos; // where it comes down on flat ground
        double x = Math.clamp(sin / cos / k, 0, Math.max(0, land));
        double gap = top - x * sin / cos + k * x * x / 2;
        return Math.max(0, gap);
    }

    /**
     * F = −ln δ of eq. 60, the layers {@link #DEPTH} folds into Λ. A depth z into the cloud leaves the share
     * e^{−F z / Λ} = e^{−G π d² z / S³} of the outside visible (eqs. 59–60), so F cancels out of what a clot sees.
     */
    public static final double LAYERS = 10;

    /** Points along a path at which its exposure is taken (numerical: the midpoints of equal parts of its flight). */
    static final int PATH_POINTS = 16;

    /**
     * The share of its flight a clot is open to the outside, by time (0 to 1): the mean over a drag-free parabola from the
     * vent to the vent's level of e^{−F z / Λ}, z its vertical depth under the cloud's envelope ({@link #depthUnderEnvelopeM})
     * and Λ the obscuring depth. Wilson &amp; Head's attenuation (eqs. 59–60): each layer of clots hides the share q of
     * what lies behind it, so a depth z leaves e^{−F z / Λ} visible. A clot deep in a thick cloud sees only hot clots and
     * loses nearly nothing; one in a thin cloud or its outer shell sees the outside. 1 where nothing shields (Λ infinite).
     * Flags: drag left out, as in {@link #depthUnderEnvelopeM}; the vertical depth stands for the shortest way out; the gas
     * inside the cloud is taken as hot as its clots, so the share scales all the clot's surface loss, not only its radiation.
     */
    public static double exposedShare(double speedMPerS, double elevationRad, double rangeM, double lambdaM) {
        if (!(lambdaM < Double.POSITIVE_INFINITY) || !(rangeM > 0)) return 1;
        double top = rangeM / 2, per = LAYERS / lambdaM;
        double sin = Math.sin(elevationRad), cos = Math.cos(elevationRad);
        if (!(speedMPerS > 0) || !(sin > 0)) return Math.exp(-per * top);
        double vx = speedMPerS * cos, vy = speedMPerS * sin, flight = 2 * vy / Magma.GRAVITY, sum = 0;
        for (int i = 0; i < PATH_POINTS; i++) {
            double t = (i + 0.5) / PATH_POINTS * flight, x = vx * t, y = vy * t - Magma.GRAVITY * t * t / 2;
            double z = Math.max(0, top - x * x / (2 * rangeM) - y);
            sum += Math.exp(-per * z);
        }
        return sum / PATH_POINTS;
    }
}
