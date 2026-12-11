package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;

/** What degassed surface lava of a composition does at a temperature. Composition is SiO2 wt%, temperatures °C. */
public final class LavaRheology {
    private LavaRheology() {}

    /** Crystal fraction reached at the solidus; below {@link Magma#MAX_PACKING} so lava flows until it freezes. */
    static final double MAX_CRYSTALS = 0.55;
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
     * lava of any silica shatters to hyaloclastite where {@code fragmentation} is the larger share. The
     * coherent rest is glass if silicic, and the lava's rock if not (pillow lava, still placed as basalt).
     * The block's silica class is that of {@code silicaWt} ({@code Palette.SilicaClass.of}).
     *
     * @param fragmentation share of the quenched lava that shatters, 0..1; 0 on dry land
     */
    public static BlockKind rock(double silicaWt, boolean underWater, double fragmentation) {
        if (underWater && fragmentation >= 0.5) return BlockKind.HYALOCLASTITE;
        if (underWater && silicaWt >= 63) return BlockKind.OBSIDIAN;
        return silicaWt < 52 ? BlockKind.BASALT : silicaWt < 63 ? BlockKind.ANDESITE : BlockKind.RHYOLITE;
    }
}
