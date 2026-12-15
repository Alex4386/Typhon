package me.alex4386.typhon.core.heat;

/**
 * The temperature of a surface fed from below by conduction and losing heat to the air by radiation
 * and convection. Shared by the lava field's crust and the radiance of hot deposits. Pure.
 */
public final class SurfaceBalance {
    private SurfaceBalance() {}

    /**
     * The surface temperature (K) where conduction from the hot side equals radiation plus convection:
     * conductance (core − s) = radiation (s⁴ − air⁴) + h (s − air). Six Newton steps from the core side;
     * they converge from above, the balance being concave in s.
     *
     * @param conductance of the layer between the core and the surface (W/m²/K), finite
     * @param coreK temperature on the hot side (K)
     * @param airK air temperature (K)
     * @param radiation emissivity times the Stefan–Boltzmann constant (W/m²/K⁴)
     * @param h convective heat transfer to the air (W/m²/K)
     */
    public static double surfaceK(double conductance, double coreK, double airK, double radiation, double h) {
        double air4 = airK * airK * airK * airK;
        double surface = coreK;
        for (int i = 0; i < 6; i++) {
            double cubed = surface * surface * surface;
            double balance = conductance * (coreK - surface) - radiation * (cubed * surface - air4)
                    - h * (surface - airK);
            surface += balance / (conductance + 4 * radiation * cubed + h);
        }
        return surface;
    }
}
