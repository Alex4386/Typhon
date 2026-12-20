package me.alex4386.typhon.core.physics;

/**
 * A fountain's jet through lava standing over its vent (Wilson, Parfitt &amp; Head 1995, GJI 121, read in full). The jet
 * entrains pond lava at its edge and shares its momentum with it, so it leaves the pond slower and the fountain is
 * lower. Their eqs. 2–9, with the fixed point of their iteration solved in closed form. It reproduces their Tables 2 and
 * 3 within about 1 %.
 */
public final class FountainPond {
    private FountainPond() {}

    /**
     * The entrainment constant α of the jet's inflow (Morton, Taylor &amp; Turner 1956 as WPH cite it): "somewhat less
     * than 0.1"; they take the conservative 0.08 (flagged).
     */
    public static final double ENTRAINMENT = 0.08;
    /**
     * Density of the pond lava (kg/m³): WPH's 1000, the vesicular lava of the 1974 Kīlauea rootless flow (Heslop et al.
     * 1989, as they cite it). Their tables' value; a conduit gives the pond's own density, the one its weight loads the exit with
     * ({@link VentEnvironment#pondLoadPa}).
     */
    public static final double POND_DENSITY_KG_PER_M3 = 1000;

    /**
     * The jet's speed as it leaves the pond (m/s): their u_f. The jet's own speed at the pond's surface {@code u_a} (what
     * it would have with no pond) is taken down to the pond's base by the energy equation (eq. 5, wall friction left out,
     * the pressure that of the pond beside it, eq. 3); its radius from the mass flux (eq. 4). The inflow is
     * M_i = 2π r_m h ρ_p α u_m (ρ_m / ρ_p)^½ for a pipe (eq. 6) and 2 L h ρ_p α u_m (ρ_m / ρ_p)^½ for a fissure (eq. 9),
     * the means over the pond's depth; momentum (M + M_i) u_f = M u_a (eq. 7). WPH iterate u_m = (u + u_f) / 2 at fixed
     * r_m and ρ_m; the fixed point is a quadratic in u_f, solved here. Fragmentation is below the pond's base (their
     * assumption).
     *
     * @param surfaceSpeedMPerS u_a, the jet's speed with no pond
     * @param massKgPerS M, what the jet carries
     * @param gasShare n, the exsolved gas's mass fraction
     * @param gasRT Q T / m of the gas (J/kg)
     * @param liquidDensityKgPerM3 ρ_l, the bubble-free melt
     * @param ambientPa P_a, the pressure over the pond
     * @param pondDepthM h
     * @param slotLengthM L for a fissure's slot, 0 for a pipe
     */
    public static double speedMPerS(double surfaceSpeedMPerS, double massKgPerS, double gasShare, double gasRT, double liquidDensityKgPerM3,
                                    double ambientPa, double pondDepthM, double slotLengthM) {
        return speedMPerS(surfaceSpeedMPerS, massKgPerS, gasShare, gasRT, liquidDensityKgPerM3, ambientPa, pondDepthM, slotLengthM,
                POND_DENSITY_KG_PER_M3);
    }

    /** As {@link #speedMPerS(double, double, double, double, double, double, double, double)}, the pond lava {@code pondDensityKgPerM3} dense. */
    public static double speedMPerS(double surfaceSpeedMPerS, double massKgPerS, double gasShare, double gasRT, double liquidDensityKgPerM3,
                                    double ambientPa, double pondDepthM, double slotLengthM, double pondDensityKgPerM3) {
        double ua = surfaceSpeedMPerS, h = pondDepthM, m = massKgPerS;
        if (!(h > 0 && ua > 0 && m > 0 && ambientPa > 0 && pondDensityKgPerM3 > 0)) return ua;
        double n = Math.clamp(gasShare, 0, 1), g = Magma.GRAVITY, rp = pondDensityKgPerM3;
        double p = ambientPa + rp * g * h;
        double rhoA = density(n, gasRT, liquidDensityKgPerM3, ambientPa), rhoH = density(n, gasRT, liquidDensityKgPerM3, p);
        double uh2 = ua * ua + 2 * g * h - 2 * n * gasRT * Math.log(p / ambientPa) - 2 * (1 - n) / liquidDensityKgPerM3 * (p - ambientPa);
        double uh = Math.sqrt(Math.max(0, uh2));
        double rhoM = (rhoA + rhoH) / 2;
        double width;
        if (slotLengthM > 0) {
            width = 2 * slotLengthM;
        } else {
            double ra = Math.sqrt(m / (Math.PI * ua * rhoA));
            // a jet that would stall within the pond keeps its surface radius (flag: eq. 5 gives it no speed there)
            double rh = uh > 0 ? Math.sqrt(m / (Math.PI * uh * rhoH)) : ra;
            width = 2 * Math.PI * (ra + rh) / 2;
        }
        double k = width * h * rp * ENTRAINMENT * Math.sqrt(rhoM / rp);
        // (M + k (u_h + u_f) / 2) u_f = M u_a
        double a = k / 2, b = m + k * uh / 2;
        return 2 * m * ua / (b + Math.sqrt(b * b + 4 * a * m * ua));
    }

    /**
     * The jet's speed with no pond, u_a (m/s), from its speed at the pond's base u_h: eq. 5 the other way,
     * u_a² = u_h² − 2 g h + 2 n Q T / m ln(P / P_a) + 2 (1 − n) (P − P_a) / ρ_l, P the pond's pressure at its base. 0 where the
     * jet would not reach the pond's surface even with no pond to take in.
     */
    public static double surfaceSpeedMPerS(double baseSpeedMPerS, double gasShare, double gasRT, double liquidDensityKgPerM3, double ambientPa,
                                           double pondDepthM, double pondDensityKgPerM3) {
        double uh = Math.max(0, baseSpeedMPerS), h = pondDepthM;
        if (!(h > 0 && ambientPa > 0 && pondDensityKgPerM3 > 0)) return uh;
        double n = Math.clamp(gasShare, 0, 1), g = Magma.GRAVITY, p = ambientPa + pondDensityKgPerM3 * g * h;
        double ua2 = uh * uh - 2 * g * h + 2 * n * gasRT * Math.log(p / ambientPa) + 2 * (1 - n) / liquidDensityKgPerM3 * (p - ambientPa);
        return Math.sqrt(Math.max(0, ua2));
    }

    /** The jet's bulk density at a pressure (eq. 2): [n Q T / (m P) + (1 − n) / ρ_l]⁻¹. */
    static double density(double gasShare, double gasRT, double liquidDensityKgPerM3, double pressurePa) {
        return 1 / (gasShare * gasRT / pressurePa + (1 - gasShare) / liquidDensityKgPerM3);
    }

    /** Pond lava the jet takes in (kg/s), M_i = M (u_a / u_f − 1) by eq. 7: carried up and falling back on the pond. */
    public static double entrainedKgPerS(double massKgPerS, double surfaceSpeedMPerS, double pondSpeedMPerS) {
        return pondSpeedMPerS > 0 ? Math.max(0, massKgPerS * (surfaceSpeedMPerS / pondSpeedMPerS - 1)) : 0;
    }
}
