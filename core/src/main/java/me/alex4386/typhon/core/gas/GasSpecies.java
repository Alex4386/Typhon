package me.alex4386.typhon.core.gas;

/** The volcanic gases the simulation follows. */
public enum GasSpecies {
    /** Water vapour: kept in the budget only; what is seen of it is steam. */
    H2O(0.018015),
    /** Carbon dioxide: odourless, denser than air, pools in hollows. */
    CO2(0.04401),
    /** Sulfur dioxide: magmatic, acidic, dominant in hot gas; scrubbed by groundwater. */
    SO2(0.06407),
    /** Hydrogen sulfide: hydrothermal, dominant in cool gas. */
    H2S(0.03408);

    /** kg/mol. */
    public final double molarMass;

    GasSpecies(double molarMass) {
        this.molarMass = molarMass;
    }

    /** Mean molar mass of dry air (kg/mol), and the volume of a mole of gas at 15 °C and one atmosphere (m³). */
    public static final double AIR_MOLAR_MASS = 0.028964, MOLAR_VOLUME = 0.023645;
    /** Molar mass of sulfur (kg/mol): what of a scrubbed kilogram of SO2 stays in the ground. */
    public static final double SULFUR_MOLAR_MASS = 0.032065;

    /** Parts per million by volume of a concentration (kg/m³) in air at 15 °C and one atmosphere. */
    public double ppm(double kgPerM3) {
        return kgPerM3 / molarMass * MOLAR_VOLUME * 1e6;
    }

    /** Inverse of {@link #ppm}. */
    public double kgPerM3(double ppm) {
        return ppm * 1e-6 / MOLAR_VOLUME * molarMass;
    }
}
