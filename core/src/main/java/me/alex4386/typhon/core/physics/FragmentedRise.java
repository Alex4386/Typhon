package me.alex4386.typhon.core.physics;

/**
 * The gas and clasts' rise from the fragmentation level to the vent (Wilson &amp; Head 1981, JGR 86, read in full): their
 * energy equation (eq. 1) for the mixture, u du = −dP / ρ − g dz − f u² dz / (4r), with the bulk density of eq. 8,
 * ρ = [n Q T / (m P) + (1 − n) / ρ_l]⁻¹, and the friction factor f = A / Re + K of eq. 3 (A = 64 for a pipe, 24 for a
 * fissure, K about 0.01; Re = 2 r u ρ / η on the gas's viscosity, which the mixture has once it is disrupted, their
 * sect. II.C.2).
 *
 * <p>The flow's width is the one its mass flux needs at each level, r = (M / (π ρ u))^½ for a pipe and M / (2 ρ u L) for a
 * fissure's slot (their eqs. 4 and 6): as in their main-phase solutions, the vent takes the shape the flow needs (flag:
 * the lumped conduit has no profile; the walls are those of the jet, whatever they are made of). A fissure's Reynolds
 * number is then (M / L) / η, whatever the speed.
 *
 * <p>Friction is what makes a fissure's fountain lower at a lower rate per metre for the same gas (their fig. 7b, and
 * Wilson, Parfitt &amp; Head 1995 Table 3 with no pond: 130 m at 100 kg s⁻¹ m⁻¹ and 600 m at 10⁶ for 0.3 wt%). Below some
 * hundreds of kg s⁻¹ m⁻¹ the jet is centimetres wide near the vent, and the wall takes much of what the gas gives.
 *
 * <p>The pressure over the fragmentation level is lithostatic, as in their main-phase solutions ("an adequate
 * approximation to the final vertical eruption velocity", sect. III.C): the jet's weight and the liquid's share of the
 * work then nearly cancel, and the gas's expansion drives it. Flag: the conduit puts the fragmentation level deeper, under
 * the foam's own weight ({@code Conduit.through}); this rise does not use that depth.
 */
public final class FragmentedRise {
    private FragmentedRise() {}

    /** K of eq. 3: the turbulent friction factor, "about 0.01 under most circumstances" (their value, flagged). */
    public static final double TURBULENT_FRICTION = 0.01;
    /** A of eq. 3 for a circular conduit and for a long fissure (laminar flow, Schlichting as they cite him). */
    public static final double LAMINAR_PIPE = 64, LAMINAR_FISSURE = 24;
    /** Steps of the integration, even in ln P (the density goes as 1 / P). */
    static final int STEPS = 64;
    /**
     * Newton's method for a step's end (numerical): at most this many iterations, done at this relative change, the
     * derivative by this relative step, and no iteration below this share of the energy before it.
     */
    static final int NEWTON_STEPS = 30;
    static final double NEWTON_TOLERANCE = 1e-10, DERIVATIVE_STEP = 1e-6, NEWTON_FLOOR = 0.5;

    /**
     * The mixture's speed at the vent (m/s).
     *
     * @param startMPerS the mixture's speed at the fragmentation level
     * @param massKgPerS M, what goes up through this cross-section (a slot's own)
     * @param gasShare n, the exsolved gas's mass fraction
     * @param gasRT Q T / m of the gas (J/kg)
     * @param liquidDensityKgPerM3 ρ_l, the bubble-free melt
     * @param fragmentationPa the pressure at the fragmentation level
     * @param ambientPa the pressure at the vent
     * @param crustDensityKgPerM3 the rock's density, whose weight the pressure over the fragmentation level follows
     * @param slotLengthM L for a fissure's slot, 0 for a pipe
     * @param gasViscosityPaS η of the gas
     */
    public static double ventSpeedMPerS(double startMPerS, double massKgPerS, double gasShare, double gasRT, double liquidDensityKgPerM3,
                                        double fragmentationPa, double ambientPa, double crustDensityKgPerM3, double slotLengthM,
                                        double gasViscosityPaS) {
        double u0 = Math.max(0, startMPerS);
        if (!(fragmentationPa > ambientPa && ambientPa > 0 && crustDensityKgPerM3 > 0 && massKgPerS > 0)) return u0;
        double n = Math.clamp(gasShare, 0, 1), g = Magma.GRAVITY, nrt = n * gasRT, liquid = (1 - n) / liquidDensityKgPerM3;
        double metresPerPa = 1 / (crustDensityKgPerM3 * g);
        boolean slot = slotLengthM > 0;
        double e = u0 * u0 / 2;
        double ratio = Math.pow(ambientPa / fragmentationPa, 1.0 / STEPS), p0 = fragmentationPa;
        for (int i = 0; i < STEPS; i++) {
            double p1 = i == STEPS - 1 ? ambientPa : p0 * ratio;
            double dz = (p0 - p1) * metresPerPa;
            double pm = Math.sqrt(p0 * p1);
            double rho = 1 / (nrt / pm + liquid);
            // what the gas gives over the step less the lift (eq. 1 without the wall)
            double drive = nrt * Math.log(p0 / p1) + liquid * (p0 - p1) - g * dz;
            double eOld = e;
            p0 = p1;
            // a step whose lift outweighs what the gas gives and the speed carried leaves the mixture at rest there
            if (eOld + drive <= 0) {
                e = 0;
                continue;
            }
            // the wall's share at the step's end, so that the narrow jet's friction, steep in u, cannot overshoot: solved by
            // Newton's method from the frictionless end, an upper bound, on a convex residual
            double en = eOld + drive;
            for (int k = 0; k < NEWTON_STEPS; k++) {
                double u = Math.sqrt(2 * en);
                double loss = friction(u, rho, massKgPerS, slotLengthM, slot, gasViscosityPaS);
                double h = en - eOld - drive + dz * loss;
                // d(loss)/de by a relative step: the factor goes as u^2.5 to u^3
                double d = DERIVATIVE_STEP * en;
                double dh = 1 + dz * (loss - friction(Math.sqrt(2 * (en - d)), rho, massKgPerS, slotLengthM, slot, gasViscosityPaS)) / d;
                double next = Math.max(en - h / dh, NEWTON_FLOOR * en);
                if (Math.abs(next - en) <= NEWTON_TOLERANCE * en) {
                    en = next;
                    break;
                }
                en = next;
            }
            e = en;
        }
        return Math.sqrt(2 * e);
    }

    /** f u² / (4r) per unit mass and height, the width from the mass flux. */
    private static double friction(double u, double rho, double m, double slotLengthM, boolean slot, double eta) {
        if (!(u > 0)) return 0;
        double r = slot ? m / (2 * rho * u * slotLengthM) : Math.sqrt(m / (Math.PI * rho * u));
        double re = 2 * r * u * rho / eta;
        double f = (slot ? LAMINAR_FISSURE : LAMINAR_PIPE) / re + TURBULENT_FRICTION;
        return f * u * u / (4 * r);
    }
}
