package me.alex4386.typhon.core.physics;

/**
 * Whether a fluid clot blown by a fast air stream freezes into a thread (Pele's hair) or breaks into drops (Pele's tears)
 * first (Villermaux 2012, C. R. Mécanique 340, read in full). The air stream breaks the melt into lumps of d₀ = σ / (ρₐ u²)
 * (eq. 1) and stretches each into a ligament at γ = (u / d₀) √(ρₐ / ρ) (eq. 3), its diameter d₀ / (1 + γ t) (eq. 4). The
 * ligament breaks on the capillary time √(ρ d₀³ / σ) or, where viscosity dominates, the viscous time η d₀ / σ (eqs. 19–21;
 * their ratio is the Ohnesorge number). It freezes when its core has cooled to the solidification temperature. A thread
 * forms where it freezes before it breaks.
 */
public final class Filament {
    private Filament() {}

    /**
     * Surface tension of a basaltic melt against its gas (N/m): the best estimate of Jones, Reynolds &amp; Boothroyd 2019
     * (Nat. Commun. 10:3828, read; Table 1, 0.07–0.25), from hydrous melts (Colucci et al. 2016, Gardner et al. 2013, not
     * read). Walker &amp; Mullins 1981 measured 0.35–0.37 N/m for dry melts (not read; as cited). One value for every melt
     * (flagged).
     */
    public static final double SURFACE_TENSION_N_PER_M = 0.16;

    /**
     * The time a ligament takes to freeze over the time it takes to break (below 1: a thread).
     * <p>
     * Freezing: on the stretched ligament heat diffuses in the time τ = κ ∫ dt / d(t)² (eq. 11), which with eq. 4 is
     * ((1 + γ t)³ − 1) / (3 Pe), Pe = γ d₀² / κ (eq. 8). The core is solid at τ = ln(θ₀ / θₛ) (eq. 17), the
     * temperatures taken above the air's. For Pe ≫ 1 this is the paper's γ tₛ ∼ (Pe ln(θ₀/θₛ))^⅓ (eq. 18) with the factor
     * 3^⅓ the integral gives; it also holds where Pe is not large. Breaking: the longer of the capillary and viscous
     * times, the one that sets the instability (sect. 5.1). Their order-one prefactors are taken as 1 (flagged): the
     * paper's own clinker case gives tₛ / t_cap ≈ 4 and tₛ / t_vis ≈ 0.4 by them.
     *
     * @param speedMPerS the air's speed against the melt (m/s)
     * @param airDensityKgPerM3 the air's density
     * @param meltDensityKgPerM3 the melt's density
     * @param viscosityPaS the melt's viscosity
     * @param diffusivityM2PerS the melt's thermal diffusivity
     * @param surfaceTensionNPerM the melt's surface tension
     * @param meltC the melt's temperature (°C)
     * @param solidC where it is solid (°C)
     * @param airC the air's temperature (°C)
     * @return tₛ / max(t_cap, t_vis); 0 where the melt is solid already, infinite with no air stream
     */
    public static double freezeOverBreak(double speedMPerS, double airDensityKgPerM3, double meltDensityKgPerM3, double viscosityPaS,
                                         double diffusivityM2PerS, double surfaceTensionNPerM, double meltC, double solidC, double airC) {
        double hot = meltC - airC, solid = solidC - airC;
        if (!(hot > solid) || !(solid > 0)) return 0;
        if (!(speedMPerS > 0 && airDensityKgPerM3 > 0 && meltDensityKgPerM3 > 0 && surfaceTensionNPerM > 0 && diffusivityM2PerS > 0)) {
            return Double.POSITIVE_INFINITY;
        }
        double d0 = surfaceTensionNPerM / (airDensityKgPerM3 * speedMPerS * speedMPerS);
        double gamma = speedMPerS / d0 * Math.sqrt(airDensityKgPerM3 / meltDensityKgPerM3);
        double peclet = gamma * d0 * d0 / diffusivityM2PerS;
        double freeze = (Math.cbrt(1 + 3 * peclet * Math.log(hot / solid)) - 1) / gamma;
        double capillary = Math.sqrt(meltDensityKgPerM3 * d0 * d0 * d0 / surfaceTensionNPerM);
        double viscous = Math.max(0, viscosityPaS) * d0 / surfaceTensionNPerM;
        return freeze / Math.max(capillary, viscous);
    }
}
