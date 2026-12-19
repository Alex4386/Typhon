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
 * freezes melt onto it), and at a waning flow's small excess pressure any crust stands as a roof: the vent freezes over.
 * That flow is the free surface's freezing flux, A q / (ρ ΔH). A lava lake's measured losses, 3–8 kW/m² radiant over a
 * crusted lake and about 25 kW/m² over its fountains (Flynn 1992), are below the uncrusted surface's: the open surface is
 * where the crust starts.
 *
 * <p>Not counted (thresholds table): lava standing over the vent (its surface is the lava field's), a surface under water,
 * and the exchange flow that keeps a lake with no net throughput hot (a lake is then a held conduit).
 */
public final class VentSurface {
    private VentSurface() {}

    private static final double SIGMA = 5.670374e-8;

    /**
     * Heat the open surface loses (W/m²) at the magma's temperature, to the air at the vent; 0 under water (not modelled).
     */
    public static double lossWPerM2(Magma m, VentEnvironment env, ConduitConfig c) {
        if (env.waterDepthM() > 0) return 0;
        double t = m.temperatureK(), air = env.air().temperatureK(0);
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
     * The dense-rock flux below which the free surface freezes over (m³/s): A q / (ρ ΔH), A the part of the conduit's
     * opening open to the air. 0 where no surface is modelled (under water, or all of it under standing lava); infinite for
     * magma at or below its solidus at the vent.
     */
    public static double freezingFluxM3PerS(ConduitInput in, Magma m, VentEnvironment env) {
        double area = openAreaM2(in, env);
        if (!(area > 0)) return 0;
        double loss = lossWPerM2(m, env, in.config());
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
