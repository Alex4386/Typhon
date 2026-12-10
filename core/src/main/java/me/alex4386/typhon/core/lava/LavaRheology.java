package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;

/** What degassed surface lava of a composition does at a temperature. Composition is SiO2 wt%, temperatures °C. */
public final class LavaRheology {
    private LavaRheology() {}

    /** Crystal fraction reached at the solidus; below {@link Magma#MAX_PACKING} so lava flows until it freezes. */
    static final double MAX_CRYSTALS = 0.55;
    /** H2O still dissolved at one atmosphere (wt%). */
    static final double SURFACE_WATER_WT = Magma.waterSolubilityWt(101325);

    private static double silica(double silicaWt) {
        return Math.clamp(silicaWt, 45, 77);
    }

    /** Fully molten above this: 1200 °C at 50 wt% SiO2 falling to ~960 °C at 72 wt% (typical values, linear). */
    public static double liquidusC(double silicaWt) {
        return 1200 - 11 * (silica(silicaWt) - 50);
    }

    /** Solid rock below this: 1000 °C at 50 wt% SiO2 falling to ~700 °C at 72 wt% (typical values, linear). */
    public static double solidusC(double silicaWt) {
        return 1000 - 13.6 * (silica(silicaWt) - 50);
    }

    /** Share still molten: 1 at the liquidus, 0 at the solidus, linear in between. */
    public static double meltFraction(double temperatureC, double silicaWt) {
        double solidus = solidusC(silicaWt);
        return Math.clamp((temperatureC - solidus) / (liquidusC(silicaWt) - solidus), 0, 1);
    }

    public static double crystalFraction(double temperatureC, double silicaWt) {
        return MAX_CRYSTALS * (1 - meltFraction(temperatureC, silicaWt));
    }

    /** Bulk viscosity (Pa·s) from core's {@link Magma} model, with the crystals grown by cooling. */
    public static double viscosityPaS(double temperatureC, double silicaWt) {
        return new Magma(silicaWt, temperatureC, SURFACE_WATER_WT, crystalFraction(temperatureC, silicaWt))
                .viscosity(SURFACE_WATER_WT);
    }

    /**
     * Bingham yield strength (Pa): crystal network 6500 φ^2.85 (Ryerson et al. 1988) plus undercooling
     * 0.01 (e^(0.08 (T_liquidus − T)) − 1) (Dragoni 1989), the sum FLOWGO uses (Harris & Rowland 2001).
     */
    public static double yieldStrengthPa(double temperatureC, double silicaWt) {
        double crystals = 6500 * Math.pow(crystalFraction(temperatureC, silicaWt), 2.85);
        double undercooling = 0.01 * Math.expm1(0.08 * Math.max(0, liquidusC(silicaWt) - temperatureC));
        return Math.min(1e8, crystals + undercooling);
    }

    /**
     * The rock a frozen block is, by the TAS silica boundaries (52 and 63 wt%). Quenched under water,
     * silicic lava is glass; mafic lava shatters to hyaloclastite (placed as ASH: palagonite tuff) where
     * {@code fragmentation} is the larger share, and stays coherent pillow lava where it is not.
     *
     * @param fragmentation share of the quenched lava that shatters, 0..1; 0 on dry land
     */
    public static BlockKind rock(double silicaWt, boolean underWater, double fragmentation) {
        if (underWater && silicaWt >= 63) return BlockKind.OBSIDIAN;
        if (underWater && fragmentation >= 0.5) return BlockKind.ASH;
        return silicaWt < 52 ? BlockKind.BASALT : silicaWt < 63 ? BlockKind.ANDESITE : BlockKind.RHYOLITE;
    }
}
