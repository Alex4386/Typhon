package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;

/**
 * The mechanics of magma-filled cracks, as pure functions in SI units: what drives a dike, how wide
 * it opens, how fast it runs, when its tip stops, and the penny-shaped sill it feeds where it
 * stalls. Port of the hephaestus dike model without its random walk.
 */
public final class DikeMechanics {
    private DikeMechanics() {}

    private static final double[] GL_X = {-0.9602898564975363, -0.7966664774136267, -0.5255324099163290, -0.1834346424956498,
            0.1834346424956498, 0.5255324099163290, 0.7966664774136267, 0.9602898564975363};
    private static final double[] GL_W = {0.1012285362903763, 0.2223810344533745, 0.3137066458778873, 0.3626837833783620,
            0.3626837833783620, 0.3137066458778873, 0.2223810344533745, 0.1012285362903763};
    /** The shortest head a dike is given (m): the hephaestus {@code minCharacteristicHeight}. */
    public static final double MIN_HEAD_M = 200;
    /** Darcy friction factor of turbulent flow in a crack (Lister & Kerr 1991 use the Blasius form; a constant is taken here). */
    public static final double TURBULENT_FRICTION = 0.03;

    /**
     * Buoyancy of a magma column between two elevations (Pa): ∫ (ρ_rock − ρ_magma(P)) g dz, by
     * 8-point Gauss–Legendre, the magma with its bubbles at the lithostatic pressure of each point
     * (closed-system exsolution). Positive lifts.
     */
    public static double buoyancyPa(CrustColumn crust, Magma magma, double fromM, double toM) {
        double half = 0.5 * (toM - fromM), mid = 0.5 * (toM + fromM), sum = 0;
        for (int i = 0; i < 8; i++) {
            double z = mid + half * GL_X[i];
            double p = Math.max(101325, crust.pressurePa(z));
            sum += GL_W[i] * (crust.densityAt(z) - magma.bulkDensity(p));
        }
        return sum * half * CrustColumn.GRAVITY;
    }

    /**
     * Length of the buoyant head behind a dike tip (m): the buoyancy length (K_c / (|Δρ| g))^(2/3)
     * (Lister & Kerr 1991), never shorter than {@link #MIN_HEAD_M} nor longer than the dike is tall or broad.
     */
    public static double headLengthM(CrustColumn crust, Magma magma, double tipM, double heightM, double breadthM, double toughness) {
        double p = Math.max(101325, crust.pressurePa(tipM));
        double contrast = Math.abs(crust.densityAt(tipM - 1) - magma.bulkDensity(p));
        double buoyant = contrast > 0 ? Math.pow(toughness / (contrast * CrustColumn.GRAVITY), 2.0 / 3) : Double.POSITIVE_INFINITY;
        return Math.max(1, Math.min(Math.max(MIN_HEAD_M, buoyant), Math.min(heightM, breadthM)));
    }

    /**
     * Overpressure at a dike tip (Pa). While the dike is still open to the body it left, the static
     * column: that body's overpressure plus the buoyancy of the whole dike (Lister & Kerr 1991, the
     * connected dike). Once its tail has closed, the buoyancy of its head alone (Weertman 1971).
     */
    public static double tipOverpressurePa(CrustColumn crust, Magma magma, double baseM, double tipM, double breadthM,
                                           double feedOverpressurePa, boolean attached, double toughness) {
        if (attached) return buoyancyPa(crust, magma, baseM, tipM) + Math.max(0, feedOverpressurePa);
        double head = headLengthM(crust, magma, tipM, tipM - baseM, breadthM, toughness);
        return buoyancyPa(crust, magma, tipM - head, tipM);
    }

    /** Opening of a crack of breadth b under a mean overpressure (m): w = (1 − ν) P b / μ (Pollard 1987). */
    public static double openingM(double overpressurePa, double breadthM, double shearModulusPa, double poisson) {
        return Math.max(0, (1 - poisson) * overpressurePa * breadthM / shearModulusPa);
    }

    /** Mode-I stress intensity at the tip of a blade of breadth b: ΔP √(π b / 2). */
    public static double stressIntensity(double overpressurePa, double breadthM) {
        return overpressurePa * Math.sqrt(Math.PI * breadthM / 2);
    }

    /** Mean speed in a crack of opening w under a pressure gradient (m/s): the slower of laminar (πw/4)² G / (12 η) and turbulent flow. */
    public static double speedMPerS(double openingM, double gradientPaPerM, double viscosityPaS, double densityKgPerM3) {
        if (!(gradientPaPerM > 0 && openingM > 0)) return 0;
        double a = Math.PI * openingM / 4;
        double laminar = a * a * gradientPaPerM / (12 * viscosityPaS);
        double turbulent = Math.sqrt(2 * gradientPaPerM * openingM / (TURBULENT_FRICTION * densityKgPerM3));
        return Math.min(laminar, turbulent);
    }

    /**
     * λ of the Stefan problem of a dike freezing against its walls (Turcotte & Schubert eq. 4.18 form):
     * exp(−λ²) / (λ (1 + erf λ)) = L √π / (c (T_m − T_wall)). Infinite cooling time (λ → 0) as the wall
     * approaches the freezing temperature.
     */
    public static double stefanLambda(double specificHeat, double undercoolingK) {
        if (!(undercoolingK > 0)) return 0;
        double target = PhaseModel.LATENT_HEAT_J_PER_KG * Math.sqrt(Math.PI) / (specificHeat * undercoolingK);
        double lo = 1e-9, hi = 5;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (Math.exp(-mid * mid) / (mid * (1 + erf(mid))) > target) lo = mid;
            else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** Time a sheet of thickness w takes to freeze through against walls at {@code wallC} (s); infinite where the wall is at the freezing temperature. */
    public static double solidificationS(double thicknessM, double diffusivityM2PerS, double specificHeat, double freezingC, double wallC) {
        double lambda = stefanLambda(specificHeat, freezingC - wallC);
        if (!(lambda > 1e-8)) return Double.POSITIVE_INFINITY;
        double half = thicknessM / 2;
        return half * half / (4 * diffusivityM2PerS * lambda * lambda);
    }

    // ---- sills: a penny crack at the arrest level (standard LEFM) ----

    /** Volume a penny crack of radius R holds per Pa of overpressure (m³/Pa): 8 (1 − ν) R³ / (3 μ). */
    public static double sillCompliance(double radiusM, double shearModulusPa, double poisson) {
        return 8 * (1 - poisson) * radiusM * radiusM * radiusM / (3 * shearModulusPa);
    }

    /**
     * What roof bending adds once the sill is as wide as it is deep (a laccolith): the clamped
     * circular plate w = ΔP R⁴ / (64 D), D = E d³ / (12 (1 − ν²)), integrated over the disc
     * (π R⁶ / (192 D)) (Pollard & Johnson 1973; to be checked against the paper).
     */
    public static double roofCompliance(double radiusM, double depthM, double shearModulusPa, double poisson) {
        double young = 2 * shearModulusPa * (1 + poisson);
        double rigidity = young * depthM * depthM * depthM / (12 * (1 - poisson * poisson));
        return Math.PI * Math.pow(radiusM, 6) / (192 * rigidity);
    }

    /** Stress intensity at the rim of a penny crack: 2 ΔP √(R / π). */
    public static double sillStressIntensity(double overpressurePa, double radiusM) {
        return 2 * overpressurePa * Math.sqrt(radiusM / Math.PI);
    }

    /** Central opening of a penny crack (m): 4 (1 − ν) ΔP R / (π μ). */
    public static double sillOpeningM(double overpressurePa, double radiusM, double shearModulusPa, double poisson) {
        return 4 * (1 - poisson) * overpressurePa * radiusM / (Math.PI * shearModulusPa);
    }

    /** Abramowitz & Stegun 7.1.26, |error| < 1.5e-7. */
    public static double erf(double x) {
        double t = 1 / (1 + 0.3275911 * Math.abs(x));
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }
}
