package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;

/** What degassed surface lava of a composition does at a temperature. Composition is SiO2 wt%, temperatures °C. */
public final class LavaRheology {
    private LavaRheology() {}

    /** H2O still dissolved at one atmosphere (wt%). */
    static final double SURFACE_WATER_WT = Magma.waterSolubilityWt(101325);

    /** Fully molten above this: the one phase diagram ({@link PhaseModel}) at the water lava still holds at one atmosphere. */
    public static double liquidusC(double silicaWt) {
        return PhaseModel.liquidusC(silicaWt, SURFACE_WATER_WT);
    }

    /** Solid rock below this. */
    public static double solidusC(double silicaWt) {
        return PhaseModel.solidusC(silicaWt, SURFACE_WATER_WT);
    }

    /** Share still molten: 1 at the liquidus, 0 at the solidus, by the melt curve of {@link PhaseModel}. */
    public static double meltFraction(double temperatureC, double silicaWt) {
        return PhaseModel.meltFraction(temperatureC, silicaWt, SURFACE_WATER_WT);
    }

    /**
     * Crystals in the lava (volume fraction): those it brought from the vent, or those it has grown by
     * cooling, 1 − {@link #meltFraction}, whichever is more. Growth is taken as instant (equilibrium at
     * the lava's temperature, flagged); its kinetics (microlites) are not modelled. Nothing caps it below
     * 1: the relative viscosity of Costa et al. 2009 ({@link Magma#relativeViscosity}) is finite there.
     *
     * @param carried crystals the lava brought from the vent (phenocrysts), 0..1
     */
    public static double crystalFraction(double temperatureC, double silicaWt, double carried) {
        return Math.max(carried, 1 - meltFraction(temperatureC, silicaWt));
    }

    /**
     * Bulk viscosity (Pa·s) from core's {@link Magma} model with the crystals of {@link #crystalFraction}.
     * The melt is taken at the lava's bulk silica, not that of the melt left between the crystals
     * (flagged: richer in silica, and stiffer, the more crystals there are).
     */
    public static double viscosityPaS(double temperatureC, double silicaWt, double carried) {
        return Magma.viscosity(silicaWt, temperatureC, crystalFraction(temperatureC, silicaWt, carried), SURFACE_WATER_WT);
    }

    /**
     * Yield strength of the crystal frame at φ/φ* = 1 − √2/2 (Pa): τ* of Heymann et al. 2002 (as given by
     * Mueller et al. 2010 eq. 4.1). Calibrated, flagged: the two active domes of Fink & Griffiths 1998
     * whose crystal content is known, Soufrière 1979 (45 % phenocrysts, 0.4–2.0e5 Pa) and Redoubt 1989–90
     * (42 %, 1.4–3.0e5 Pa), with φ* of {@link Magma#CRITICAL_CRYSTALS}. 1.25e4 gives 2.05e5 and 1.36e5.
     */
    public static final double CRYSTAL_YIELD_SCALE_PA = 1.25e4;
    /**
     * Most yield strength (Pa), numerical: what the crystal frame reaches at φ* and beyond, where the law
     * diverges. No driving stress in a lava field comes near it.
     */
    public static final double MAX_YIELD_PA = 1e8;

    /**
     * Bingham yield strength (Pa): the crystal frame of {@link #crystalYieldPa} plus undercooling
     * 0.01 (e^(0.08 (T_liquidus − T)) − 1) (Dragoni 1989), the sum FLOWGO uses (Harris & Rowland 2001);
     * φ by {@link #crystalFraction}.
     */
    public static double yieldStrengthPa(double temperatureC, double silicaWt, double carried) {
        double crystals = crystalYieldPa(crystalFraction(temperatureC, silicaWt, carried));
        double undercooling = 0.01 * Math.expm1(0.08 * Math.max(0, liquidusC(silicaWt) - temperatureC));
        return Math.min(MAX_YIELD_PA, crystals + undercooling);
    }

    /**
     * Yield strength of a crystal frame (Pa): τ0 = τ* ((1 − φ/φ*)^−2 − 1), Heymann et al. 2002 as given
     * by Mueller et al. 2010 eq. 4.1, with φ* the critical crystal fraction of the viscosity law
     * ({@link Magma#CRITICAL_CRYSTALS}, Costa et al. 2009) and τ* {@link #CRYSTAL_YIELD_SCALE_PA}. It
     * diverges at φ*: from there on it is {@link #MAX_YIELD_PA}.
     */
    public static double crystalYieldPa(double crystalFraction) {
        if (!(crystalFraction > 0)) return 0;
        double free = 1 - crystalFraction / Magma.CRITICAL_CRYSTALS;
        if (free <= 0) return MAX_YIELD_PA;
        return Math.min(MAX_YIELD_PA, CRYSTAL_YIELD_SCALE_PA * (1 / (free * free) - 1));
    }

    /**
     * The rock a frozen block is. Quenched under water, lava of any silica shatters to hyaloclastite
     * where {@code fragmentation} is the larger share; the coherent rest is pillow lava if mafic. A block
     * that cooled through its crystallisation range faster than the melt's critical rate is glass
     * (obsidian); otherwise it is the fine-grained rock of its silica ({@link IgneousRock#name}). The
     * block's silica class is that of {@code silicaWt} ({@code Palette.SilicaClass.of}).
     *
     * @param fragmentation share of the quenched lava that shatters, 0..1; 0 on dry land
     * @param coolingRateKPerS the slowest mean cooling rate from the liquidus to the glass transition
     *     anywhere in the block ({@link #blockCoolingRateKPerS}); 0 where it is not known
     */
    public static BlockKind rock(double silicaWt, boolean underWater, double fragmentation, double coolingRateKPerS) {
        if (underWater && fragmentation >= 0.5) return BlockKind.HYALOCLASTITE;
        if (underWater && silicaWt < IgneousRock.BASALT_MAX_WT) return BlockKind.PILLOW;
        if (coolingRateKPerS >= IgneousRock.criticalCoolingRateKPerS(silicaWt)) return BlockKind.OBSIDIAN;
        return IgneousRock.name(silicaWt, IgneousRock.Grain.FINE);
    }

    /** Glass transition of degassed surface lava (°C). */
    public static double glassTransitionC(double silicaWt) {
        return Magma.glassTransitionC(silicaWt, SURFACE_WATER_WT);
    }

    /**
     * Conductive cooling of a half-space from {@code startC} with its face held at {@code surfaceC}
     * (Carslaw and Jaeger): the point at a distance d passes {@code glassC} at t = d²/(4κη²), where
     * erf η = (T_g − T_s)/(T_0 − T_s). Returns the coefficient A of the mean rate from T_0 to T_g there,
     * A/d² = (T_0 − T_g)/t, so A = 4κη²(T_0 − T_g) (K·m²/s). 0 where the face never takes it below T_g.
     */
    static double glassRateCoefficient(double startC, double surfaceC, double glassC, double diffusivity) {
        if (!(startC > glassC) || !(glassC > surfaceC)) return 0;
        double target = (glassC - surfaceC) / (startC - surfaceC), lo = 0, hi = 6;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (LavaWorld.erf(mid) < target) lo = mid;
            else hi = mid;
        }
        double eta = 0.5 * (lo + hi);
        return 4 * diffusivity * eta * eta * (startC - glassC);
    }

    /**
     * The slowest mean cooling rate (K/s) from the liquidus to the glass transition anywhere in a block
     * of a frozen deposit: the rate the whole block has to pass for it to be glass. The deposit lies from
     * {@code baseM} to {@code topM} (heights, m) and cools at both faces, each as a half-space (the slab's
     * two-sided cooling is faster, so this is on the safe side); the block spans {@code loM} to {@code hiM}.
     * The lava starts at its liquidus; the top face is at {@code topC} (air or water), the base at the
     * contact temperature of two half-spaces, the mean of the lava's and the ground's {@code groundC}
     * (equal properties taken, flagged). 0 where the block holds none of the deposit.
     */
    public static double blockCoolingRateKPerS(double silicaWt, double baseM, double topM, double loM, double hiM,
                                               double topC, double groundC, double diffusivity) {
        double lo = Math.max(loM, baseM), hi = Math.min(hiM, topM);
        if (!(hi > lo)) return 0;
        double start = liquidusC(silicaWt), glass = glassTransitionC(silicaWt);
        double aTop = glassRateCoefficient(start, topC, glass, diffusivity);
        double aBase = glassRateCoefficient(start, 0.5 * (start + groundC), glass, diffusivity);
        if (aTop == 0 && aBase == 0) return 0;
        // A point is cooled by the nearer face, the faster; the slowest point is where the two rates meet,
        // (z − base)/(top − z) = √(A_base/A_top), or the end of the block nearest to it.
        double z;
        if (aTop == 0) z = hi;
        else if (aBase == 0) z = lo;
        else {
            double r = Math.sqrt(aBase / aTop);
            z = Math.clamp((baseM + r * topM) / (1 + r), lo, hi);
        }
        double fromTop = topM - z, fromBase = z - baseM;
        return Math.max(aTop > 0 ? aTop / (fromTop * fromTop) : 0, aBase > 0 ? aBase / (fromBase * fromBase) : 0);
    }
}
