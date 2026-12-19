package me.alex4386.typhon.core.physics;

import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.plumbing.MagmaBudget;

/**
 * The magma's free surface at the vent: the top of the column, open to the air over the conduit's opening, as a lava lake's
 * surface is. It loses heat to the air by radiation and convection, ε σ (T⁴ − T_a⁴) + h (T − T_a) (Keszthelyi 1994 eq. 4.1;
 * ε and h as {@code LavaField} cools a lava surface). The magma rising to it brings its heat above the solidus, ρ Q ΔH.
 *
 * <p>While the flow brings more than the surface loses, the surface stays molten and is carried off with what erupts. Once
 * it brings less, a crust grows over it (the onset of the growth {@code LavaField} gives a crust: what the surface loses
 * freezes melt onto it). The crust's surface cools as it ages, and loses less: its temperature follows Hon et al. 1994's
 * line for the crust of a pahoehoe lobe, T = ln(t / 145.79 h) / −0.01644 °C (as Harris &amp; Rowland 2001 give it; 800, 550
 * and 300 °C at 1 s, 1 min and 1 h; Harris et al. 1998 fig. 6 has the same line to 50 h). The vent freezes over once the
 * flow brings less heat than the crust of its age loses: A q(t) / (ρ ΔH), from the uncrusted surface's down to a crusted
 * one's (owner decision 12 of step pipe-end). A lava lake's measured losses, 3–8 kW/m² radiant over a crusted lake and
 * about 25 kW/m² over its fountains (Flynn 1992), lie between the two.
 *
 * <p>Not counted (thresholds table): lava standing over the vent (its surface is the lava field's), a surface under water,
 * and the exchange flow that keeps a lake with no net throughput hot (a lake is then a held conduit); the hot cracks of a
 * crust (Flynn 1992: under 12 % of a lake's power). A lobe's crust, not a lake's: Flynn 1992 measured lake crusts under
 * 30 min old at 80–350 °C, cooler than the line. A flow that comes back above the uncrusted surface's freezing flux
 * carries the crust off, and a new one starts from the magma's temperature.
 */
public final class VentSurface {
    private VentSurface() {}

    private static final double SIGMA = 5.670374e-8;

    /** Hon et al. 1994's crust surface line, T = ln(t / 145.79 h) / −0.01644 °C (Harris &amp; Rowland 2001). */
    static final double HON_T0_H = 145.79, HON_PER_C = 0.01644;

    /**
     * The surface temperature of a crust {@code crustAgeS} old over this magma (K): Hon et al. 1994's line, no hotter than the
     * magma and no colder than the air. The magma's own temperature for no crust (0 s).
     */
    public static double crustSurfaceK(Magma m, VentEnvironment env, double crustAgeS) {
        double t = m.temperatureK();
        if (!(crustAgeS > 0)) return t;
        double line = -Math.log(crustAgeS / 3600 / HON_T0_H) / HON_PER_C + 273.15;
        return Math.max(env.air().temperatureK(0), Math.min(t, line));
    }

    /**
     * The age from which a crust counts as one (s): the youngest age Hon et al. 1994's line is quoted at ({@link #LINE_FROM_S},
     * 800 °C), or later where the magma is cooler than the line is then, once the line is {@link #SKIN_K} below the magma's
     * temperature, 145.79 h · e^(−0.01644 (T − 1 K)). Before, there is a skin, not a crust that can freeze the vent over: the
     * line has no data there (cooling in the first minutes is faster than the line, Hon et al. 1993), and the skin's loss is
     * still about the open surface's.
     */
    public static double skinAgeS(Magma m) {
        return Math.max(LINE_FROM_S, 3600 * HON_T0_H * Math.exp(-HON_PER_C * (m.temperatureC() - SKIN_K)));
    }

    /** The youngest crust age Harris &amp; Rowland 2001 quote Hon et al. 1994's line at (s). Flag: chosen as where the line starts. */
    static final double LINE_FROM_S = 1;

    /**
     * Numerical, not physics: for magma cooler than the line at {@link #LINE_FROM_S}, how far below the magma's temperature (K)
     * a crust's surface has to be before the crust is counted ({@link #skinAgeS}): its loss is then about 0.3 % below the open
     * surface's, clear of the margin a sub-step cut at the crust's onset leaves the flow at.
     */
    static final double SKIN_K = 1;

    /**
     * Heat the open surface loses (W/m²) at the magma's temperature, to the air at the vent; 0 under water (not modelled).
     */
    public static double lossWPerM2(Magma m, VentEnvironment env, ConduitConfig c) {
        return lossWPerM2(m, env, c, 0);
    }

    /**
     * Heat a crust {@code crustAgeS} old loses (W/m²) at its surface temperature ({@link #crustSurfaceK}), to the air at the
     * vent; the uncrusted surface's for 0 s; 0 under water (not modelled).
     */
    public static double lossWPerM2(Magma m, VentEnvironment env, ConduitConfig c, double crustAgeS) {
        if (env.waterDepthM() > 0) return 0;
        double t = crustSurfaceK(m, env, crustAgeS), air = env.air().temperatureK(0);
        return c.surfaceEmissivity * SIGMA * (t * t * t * t - air * air * air * air) + c.surfaceConvectionWPerM2K * Math.max(0, t - air);
    }

    /**
     * Heat the magma brings to the surface per kg above where it stands solid (J/kg): its sensible heat over the solidus of
     * the melt degassed at the vent's pressure, and the latent heat of what is still molten.
     */
    public static double heatAboveSolidusJPerKg(Magma m, VentEnvironment env) {
        double water = Math.min(m.waterWt(), Magma.waterSolubilityWt(env.air().pressurePa()));
        double superheat = Math.max(0, m.temperatureC() - PhaseModel.solidusC(m.silicaWt(), water));
        if (!(superheat > 0)) return 0;
        return MagmaBudget.MAGMA_SPECIFIC_HEAT * superheat + PhaseModel.LATENT_HEAT_J_PER_KG * (1 - Math.clamp(m.crystalFraction(), 0, 1));
    }

    /**
     * The dense-rock flux below which the uncrusted free surface starts to crust (m³/s): A q / (ρ ΔH), A the part of the conduit's
     * opening open to the air. 0 where no surface is modelled (under water, or all of it under standing lava); infinite for
     * magma at or below its solidus at the vent.
     */
    public static double freezingFluxM3PerS(ConduitInput in, Magma m, VentEnvironment env) {
        return freezingFluxM3PerS(in, m, env, 0);
    }

    /**
     * The dense-rock flux below which a crust {@code crustAgeS} old freezes the vent over (m³/s): A q(t) / (ρ ΔH), q the
     * crust's loss at that age ({@link #lossWPerM2(Magma, VentEnvironment, ConduitConfig, double)}). The uncrusted surface's
     * for 0 s, where the crust starts.
     */
    public static double freezingFluxM3PerS(ConduitInput in, Magma m, VentEnvironment env, double crustAgeS) {
        double area = openAreaM2(in, env);
        if (!(area > 0)) return 0;
        double loss = lossWPerM2(m, env, in.config(), crustAgeS);
        if (!(loss > 0)) return 0;
        double heat = heatAboveSolidusJPerKg(m, env);
        if (!(heat > 0)) return Double.POSITIVE_INFINITY;
        return area * loss / (m.density() * heat);
    }

    /**
     * The opening with a free surface to the air (m²): a pipe's whole opening, or none under lava standing over its vent; a
     * fissure's slots with no lava standing over them. Under standing lava the surface is the lava field's, not the
     * conduit's (not counted, thresholds table).
     */
    public static double openAreaM2(ConduitInput in, VentEnvironment env) {
        if (!in.slotted()) return env.pondDepthM() > 0 ? 0 : in.openingAreaM2();
        Fissure f = in.fissure();
        int n = f.size();
        double[] w = f.widthsAt(in.radiusM()), l = f.lengthsM();
        double sum = 0;
        for (int i = 0; i < n; i++) if (!(env.pondDepthM(i, n) > 0)) sum += l[i] * w[i];
        return sum;
    }
}
