package me.alex4386.typhon.core.radiant;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.heat.SurfaceBalance;
import me.alex4386.typhon.core.lava.LavaConfig;

/**
 * Heat radiated by hot surfaces and what of it reaches a receiver: exitance, surface temperatures
 * from the state the engines hold, air transmissivity and view factors. Pure; SI units, kelvin
 * inside, metres for every length.
 *
 * <p>Received flux q = Σ F τ M_net over the sources in view (TNO Yellow Book eq. 112 as quoted by
 * HSE RR1196, 2023). Design: {@code docs/v1/products.md} P29.
 */
public final class Radiance {
    private Radiance() {}

    /** Stefan–Boltzmann constant (W/m²/K⁴), CODATA 2018; the value {@code LavaField} uses. */
    public static final double SIGMA = 5.670374e-8;
    static final double ZERO_C = 273.15;

    // ---- exitance ----

    /**
     * Gross exitance of a two-component surface (W/m²), with no ambient term:
     * σ [ε_c f_c T_c⁴ + ε_h (1 − f_c) T_h⁴] (Harris et al. 1998; Harris and Rowland 2001). Flynn's
     * (1992) Q/A values are this form.
     *
     * @param crustShare f_c, the share of the area at the crust temperature
     */
    public static double grossExitance(double crustEmissivity, double crustShare, double crustK, double hotEmissivity, double hotK) {
        return SIGMA * (crustEmissivity * crustShare * fourth(crustK) + hotEmissivity * (1 - crustShare) * fourth(hotK));
    }

    /** Gross exitance of a surface at one temperature (W/m²): ε σ T⁴. */
    public static double grossExitance(double emissivity, double surfaceK) {
        return emissivity * SIGMA * fourth(surfaceK);
    }

    /**
     * Net exitance (W/m²), what a receiver at the air temperature gains per unit view:
     * σ [ε_c f_c T_c⁴ + ε_h (1 − f_c) T_h⁴ − (ε_c f_c + ε_h (1 − f_c)) T_a⁴] (HSE RR1196 eq. 107, for two
     * components).
     */
    public static double netExitance(double crustEmissivity, double crustShare, double crustK, double hotEmissivity, double hotK,
            double airK) {
        double ambient = SIGMA * (crustEmissivity * crustShare + hotEmissivity * (1 - crustShare)) * fourth(airK);
        return grossExitance(crustEmissivity, crustShare, crustK, hotEmissivity, hotK) - ambient;
    }

    /** Net exitance of a surface at one temperature (W/m²): ε σ (T⁴ − T_a⁴). */
    public static double netExitance(double emissivity, double surfaceK, double airK) {
        return emissivity * SIGMA * (fourth(surfaceK) - fourth(airK));
    }

    private static double fourth(double k) {
        double squared = k * k;
        return squared * squared;
    }

    // ---- surface temperatures ----

    /**
     * Surface of a lava column (K) from its own state: where conduction through the crust equals
     * radiation plus convection, the solve {@code LavaField} cools the column with. No crust (or one
     * stirred down to nothing): the surface is the core. Dry columns only: under water a column does
     * not radiate.
     */
    public static double lavaSurfaceK(double coreC, double crustM, double airC, LavaConfig config) {
        double conductance = config.crustConductivityWPerMK / crustM;
        double core = coreC + ZERO_C;
        if (!(crustM > 0) || Double.isInfinite(conductance)) return core;
        return SurfaceBalance.surfaceK(conductance, core, airC + ZERO_C, config.emissivity * SIGMA, config.convectionWPerM2K);
    }

    /** Whether a deposit {@code slabM} thick still holds the heat a half-space would supply after {@code elapsedS}: √(π κ t) < slabM. */
    public static boolean halfSpace(double slabM, double elapsedS, double diffusivity) {
        return Math.sqrt(Math.PI * diffusivity * elapsedS) < slabM;
    }

    /**
     * Surface of a hot deposit (K), from the ledger's column state: {@code slabM} thick, {@code frozenC}
     * when laid, {@code elapsedS} ago.
     *
     * <ul>
     *   <li>While √(π κ t) < slabM ({@link #halfSpace}): where the half-space conduction
     *       k (T₀ − T_s) / √(π κ t) equals radiation plus convection (Turcotte and Schubert 2002), with
     *       k = κ ρc. The half-space for a radiating boundary is chosen (flag).
     *   <li>After that: the ledger's slab temperature ({@link DepositLedger#slabTemperatureC}), but never
     *       above the half-space surface. The slab temperature is the deposit's base, its warmest part;
     *       taken alone it would make the surface jump up by about three quarters of the excess over the
     *       air at the switch. Both are upper bounds of the surface, so the lower one is kept.
     * </ul>
     *
     * @param diffusivity the ledger's one ground diffusivity κ (m²/s)
     * @param volumetricHeat ρc of the deposit's kind (J/m³/K); k = κ ρc mixes the two (flag)
     */
    public static double depositSurfaceK(double frozenC, double slabM, double elapsedS, double diffusivity, double volumetricHeat,
            double airC, double emissivity, double convection) {
        double frozen = frozenC + ZERO_C;
        if (!(elapsedS > 0)) return frozen;
        double depth = Math.sqrt(Math.PI * diffusivity * elapsedS);
        double conductance = diffusivity * volumetricHeat / depth;
        double halfSpace = SurfaceBalance.surfaceK(conductance, frozen, airC + ZERO_C, emissivity * SIGMA, convection);
        if (depth < slabM) return halfSpace;
        return Math.min(halfSpace, DepositLedger.slabTemperatureC(frozenC, slabM, elapsedS, diffusivity, airC) + ZERO_C);
    }

    /**
     * Net exitance under which a surface is left out of the source set (W/m²): a tenth of the no-harm
     * level 1.6 kW/m² (LaChance et al. 2009, p. 7). Chosen. A planar receiver gets at most the largest
     * exitance it sees, so what is left out costs at most this at any receiver.
     */
    public static final double Q_FLOOR = 160;

    /**
     * Seconds after it was laid that a deposit's net exitance falls under {@code floor}
     * ({@link #depositSurfaceK}, at {@code emissivity} into air at {@code airC}). 0 for a deposit under
     * the floor when laid; at most 1e13 s.
     *
     * <p>Solved in closed form, not by a search over t. The floor is reached at one surface
     * temperature, T* = (T_a⁴ + floor / εσ)^¼. Each branch of {@link #depositSurfaceK} only cools, so
     * each crosses T* once:
     * <ul>
     *   <li>the half-space at t_hs, when its conductance k / √(π κ t) carries floor + h (T* − T_a)
     *       across T₀ − T*;
     *   <li>the slab temperature at t_slab = slabM² / (4 κ x²), where erf(x) = (T* − T_a) / (T₀ − T_a)
     *       ({@link DepositLedger#erf} inverted);
     *   <li>the switch between them at t_sw = slabM² / (π κ).
     * </ul>
     * Before t_sw only the half-space counts; after it the lower of the two. So the expiry is
     * min(t_hs, max(t_sw, t_slab)). It matches a bisection on t over {@link #depositSurfaceK} to that
     * surface solve's precision (RadianceTest); the bisection cost about 60 surface solves a booking.
     */
    public static double depositExpiryS(double frozenC, double slabM, double diffusivity, double volumetricHeat, double airC,
            double emissivity, double convection, double floor) {
        double air = airC + ZERO_C, frozen = frozenC + ZERO_C;
        if (!(netExitance(emissivity, frozen, air) >= floor)) return 0;
        double atFloor = Math.sqrt(Math.sqrt(air * air * air * air + floor / (emissivity * SIGMA)));
        if (!(frozen > atFloor)) return 0;
        // the half-space: the conductance that carries the floor's loss across what is left of the excess
        double conductance = (floor + convection * (atFloor - air)) / (frozen - atFloor);
        double depth = diffusivity * volumetricHeat / conductance;
        double expiry = depth * depth / (Math.PI * diffusivity);
        double sw = slabM * slabM / (Math.PI * diffusivity);
        if (expiry > sw) {
            double x = inverseErf((atFloor - air) / (frozen - air));
            double slab = x > 0 ? slabM * slabM / (4 * diffusivity * x * x) : Double.POSITIVE_INFINITY;
            expiry = Math.min(expiry, Math.max(sw, slab));
        }
        return expiry < 1e13 ? expiry : 1e13;
    }

    /**
     * x with {@link DepositLedger#erf}(x) = {@code r}, for 0 < r < 1: Newton's steps, kept inside a
     * bracket that bisects where a step leaves it. {@code r} of erf(6) or more gives 6.
     */
    static double inverseErf(double r) {
        if (!(r > 0)) return 0;
        double lo = 0, hi = 6;
        if (!(DepositLedger.erf(hi) > r)) return hi;
        double x = 1;
        for (int i = 0; i < 100; i++) {
            double f = DepositLedger.erf(x) - r;
            if (f == 0) return x;
            if (f > 0) hi = x;
            else lo = x;
            double next = x - f / (2 / Math.sqrt(Math.PI) * Math.exp(-x * x));
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            if (Math.abs(next - x) <= 1e-14 * x) return next;
            x = next;
        }
        return x;
    }

    // ---- air ----

    /** Fit range of Wayne's transmissivity in air temperature (K) (Johnson 1992); outside it the air is clamped (chosen). */
    public static final double AIR_MIN_K = 253, AIR_MAX_K = 313;
    /** Path lengths (m) of Wayne's fit: τ = 1 below, the 1000 m value beyond (Johnson 1992). */
    public static final double PATH_MIN_M = 10, PATH_MAX_M = 1000;
    /** mm Hg per hPa (100 Pa / 133.322 Pa). */
    static final double MMHG_PER_HPA = 0.750062;

    /**
     * Atmospheric transmissivity over a path of {@code pathM} real metres (Wayne 1991, as quoted by HSE
     * RR1196 eqs. 104–106): X(CO2) = 273 L / T, X(H2O) = 288.651 RH L S_mm / T, and
     * τ = 1.006 − 0.01171 lg X(H2O) − 0.02368 (lg X(H2O))² − 0.03188 lg X(CO2) + 0.001164 (lg X(CO2))².
     * RH = 0 sets X(H2O) = 1. Wayne assumes a source near 1500 K; for cooler sources this τ is an upper
     * bound (verify).
     *
     * @param relativeHumidity fractional, clamped to 0–1
     */
    public static double transmissivity(double pathM, double airC, double relativeHumidity) {
        if (!(pathM >= PATH_MIN_M)) return 1;
        double length = Math.min(pathM, PATH_MAX_M);
        double air = Math.clamp(airC + ZERO_C, AIR_MIN_K, AIR_MAX_K);
        double humidity = Math.clamp(relativeHumidity, 0, 1);
        double co2 = Math.log10(273 * length / air);
        double h2o = humidity > 0 ? Math.log10(288.651 * humidity * length * saturationVapourMmHg(air - ZERO_C) / air) : 0;
        return 1.006 - 0.01171 * h2o - 0.02368 * h2o * h2o - 0.03188 * co2 + 0.001164 * co2 * co2;
    }

    /**
     * Saturation vapour pressure over water (mm Hg): the Magnus formula 6.112 exp(17.62 t / (243.12 + t))
     * hPa (WMO-No. 8 form; verify), converted to mm Hg for Wayne's S_mm.
     */
    public static double saturationVapourMmHg(double airC) {
        return 6.112 * Math.exp(17.62 * airC / (243.12 + airC)) * MMHG_PER_HPA;
    }

    // ---- view factors (Howell, A Catalog of Radiation Heat Transfer Configuration Factors) ----

    /** Near means within this many patch sides of the receiver; beyond, a patch is a far-field source (estimate). */
    public static final double NEAR_SIDES = 3;

    /** Whether a patch of side {@code sideM} at {@code distanceM} is near ({@link #NEAR_SIDES}). */
    public static boolean near(double distanceM, double sideM) {
        return distanceM < NEAR_SIDES * sideM;
    }

    /**
     * B-3: from a planar element to a parallel rectangle a × b at distance c, the element's normal
     * through one corner.
     */
    public static double parallelCorner(double a, double b, double c) {
        if (!(a > 0) || !(b > 0) || !(c > 0)) return 0;
        double ax = a / c, bx = b / c, sa = Math.sqrt(1 + ax * ax), sb = Math.sqrt(1 + bx * bx);
        return (ax / sa * Math.atan(bx / sa) + bx / sb * Math.atan(ax / sb)) / (2 * Math.PI);
    }

    /**
     * B-4: from a planar element to a rectangle in a plane at 90° to the element's, with one edge (b
     * long) in the element's plane; the rectangle reaches a from that edge along the element's normal,
     * and the element lies c from the rectangle's plane, its foot at a corner of that edge.
     */
    public static double perpendicularCorner(double a, double b, double c) {
        if (!(a > 0) || !(b > 0) || !(c > 0)) return 0;
        double cx = c / b, y = Math.sqrt(a * a + c * c) / b;
        return (Math.atan(1 / cx) - cx / y * Math.atan(1 / y)) / (2 * Math.PI);
    }

    /**
     * From a receiving element at the origin, unit normal n, to a flat polygon: the contour form
     * F = |Σ θ_i n · ĝ_i| / 2π. Edge i runs from v_i to v_{i+1}; θ_i is the angle it spans as seen from
     * the element, and ĝ_i the unit normal of the plane through the element and the edge (the textbook
     * contour-integral form, not taken from a paper read here; checked against B-3 and B-4 in the tests).
     * The part of the polygon behind the element's plane is clipped off first: it is not seen.
     *
     * @param v       the corners relative to the element, x y z interleaved, in order around the polygon
     * @param n       corners in {@code v}
     * @param scratch at least 3 (n + 1) doubles, overwritten
     */
    public static double polygon(double[] v, int n, double nx, double ny, double nz, double[] scratch) {
        // clip to n · p ≥ 0: a convex cut adds at most one corner
        int m = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double ax = v[3 * i], ay = v[3 * i + 1], az = v[3 * i + 2], bx = v[3 * j], by = v[3 * j + 1], bz = v[3 * j + 2];
            double sa = nx * ax + ny * ay + nz * az, sb = nx * bx + ny * by + nz * bz;
            if (sa >= 0) {
                scratch[3 * m] = ax;
                scratch[3 * m + 1] = ay;
                scratch[3 * m + 2] = az;
                m++;
            }
            if ((sa >= 0) != (sb >= 0)) {
                double t = sa / (sa - sb);
                scratch[3 * m] = ax + t * (bx - ax);
                scratch[3 * m + 1] = ay + t * (by - ay);
                scratch[3 * m + 2] = az + t * (bz - az);
                m++;
            }
        }
        if (m < 3) return 0;
        double sum = 0;
        for (int i = 0; i < m; i++) {
            int j = (i + 1) % m;
            double ax = scratch[3 * i], ay = scratch[3 * i + 1], az = scratch[3 * i + 2];
            double bx = scratch[3 * j], by = scratch[3 * j + 1], bz = scratch[3 * j + 2];
            double cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
            double c = Math.sqrt(cx * cx + cy * cy + cz * cz);
            if (!(c > 0)) continue;
            sum += Math.atan2(c, ax * bx + ay * by + az * bz) * (nx * cx + ny * cy + nz * cz) / c;
        }
        return Math.min(1, Math.abs(sum) / (2 * Math.PI));
    }

    /** B-12: from an element to a coaxial parallel disc of radius r at distance h: r² / (h² + r²). */
    public static double coaxialDisc(double h, double r) {
        return r * r / (h * h + r * r);
    }

    /**
     * From a receiving element to the top of a lava column, a horizontal rectangle radiating upward.
     * The rectangle spans x0–x1 and z0–z1 measured from the receiver's foot, {@code heightM} below it.
     * The receiver's normal is one of the six axes:
     *
     * <ul>
     *   <li>down (0, −1, 0), facing the top: B-3, by corner superposition;
     *   <li>horizontal: B-4, by corner superposition, over the part of the rectangle in front of the face;
     *   <li>up, or any face at or below the top: 0 (it points away, or sees only the top's back).
     * </ul>
     */
    public static double toTop(int nx, int ny, int nz, double x0, double x1, double z0, double z1, double heightM) {
        if (!(heightM > 0) || ny > 0) return 0;
        if (ny < 0) {
            return corners(x1, z1, heightM, false) - corners(x0, z1, heightM, false) - corners(x1, z0, heightM, false)
                    + corners(x0, z0, heightM, false);
        }
        // along the normal (u, only what lies in front) and across it (v)
        double u0, u1, v0, v1;
        if (nx != 0) {
            u0 = nx > 0 ? x0 : -x1;
            u1 = nx > 0 ? x1 : -x0;
            v0 = z0;
            v1 = z1;
        } else if (nz != 0) {
            u0 = nz > 0 ? z0 : -z1;
            u1 = nz > 0 ? z1 : -z0;
            v0 = x0;
            v1 = x1;
        } else {
            throw new IllegalArgumentException("not an axis: " + nx + ", " + ny + ", " + nz);
        }
        u0 = Math.max(0, u0);
        if (!(u1 > u0)) return 0;
        return corners(u1, v1, heightM, true) - corners(u0, v1, heightM, true) - corners(u1, v0, heightM, true)
                + corners(u0, v0, heightM, true);
    }

    /** The corner rectangle from the foot to (u, v), signed by quadrant: B-4 when {@code perpendicular} (u ≥ 0), else B-3. */
    private static double corners(double u, double v, double c, boolean perpendicular) {
        double f = perpendicular ? perpendicularCorner(u, Math.abs(v), c) : parallelCorner(Math.abs(u), Math.abs(v), c);
        return Math.signum(u) * Math.signum(v) * f;
    }

    /**
     * Far form, a small source of area A seen from an element: A cos θ_s cos θ_r / (π d²) (the limit of
     * B-12 for d ≫ r; our algebra). (dx, dy, dz) runs from the source's centre to the receiver; s is
     * the source's normal, n the receiver's, both unit. 0 when either faces away.
     */
    public static double farField(double areaM2, double dx, double dy, double dz, double sx, double sy, double sz, double nx,
            double ny, double nz) {
        double d2 = dx * dx + dy * dy + dz * dz;
        if (!(d2 > 0)) return 0;
        double d = Math.sqrt(d2);
        double cosSource = (sx * dx + sy * dy + sz * dz) / d, cosReceiver = -(nx * dx + ny * dy + nz * dz) / d;
        if (!(cosSource > 0) || !(cosReceiver > 0)) return 0;
        return areaM2 * cosSource * cosReceiver / (Math.PI * d2);
    }
}
