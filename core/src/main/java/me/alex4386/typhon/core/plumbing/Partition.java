package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;

/**
 * How the metals divide between a melt and the phases that leave it: silicate crystals (the
 * cumulate), sulfide liquid, magnetite and magmatic fluid. Each D is phase/melt by mass. The values
 * are literature ranges cited from memory (verify); the calibrations are flagged where they are given.
 */
public final class Partition {
    private Partition() {}

    // ---- silicate cumulate (olivine gabbro) ----

    /**
     * Bulk silicate-cumulate/melt D (verify): FeO 0.7 (oxides are a phase of their own, so this holds
     * after they saturate too), MgO 2, Cr 5, Cu and Au 0.15. Ni is olivine's ({@link #cumulateNiD}).
     * Pt + Pd go to a cumulate only through sulfide (palette note), so their silicate D is 0.
     */
    public static final double CUMULATE_FEO = 0.7, CUMULATE_MGO = 2, CUMULATE_CR = 5, CUMULATE_CU = 0.15, CUMULATE_AU = 0.15, CUMULATE_PGE = 0;
    /** Olivine in a basaltic cumulate (mass fraction; olivine gabbro, verify). */
    public static final double CUMULATE_OLIVINE = 0.2;
    /**
     * SiO2 (wt%) over which olivine leaves the crystallising assemblage: in full up to the TAS basalt
     * limit (52), gone at the basaltic andesite limit (57), where low-Ca pyroxene takes its place
     * (the olivine reaction relation). Linear in between: a flagged calibration.
     */
    public static final double OLIVINE_FULL_WT = 52, OLIVINE_OUT_WT = 57;

    /** Ni olivine/melt D with the melt's MgO in wt% (Hart &amp; Davis 1978, EPSL 40:203). */
    public static double olivineNiD(double meltMgoWt) {
        return 124 / Math.max(1, meltMgoWt) - 0.9;
    }

    /** Olivine's share of a cumulate crystallising from a melt of this silica. */
    public static double cumulateOlivine(double silicaWt) {
        return CUMULATE_OLIVINE * Math.clamp((OLIVINE_OUT_WT - silicaWt) / (OLIVINE_OUT_WT - OLIVINE_FULL_WT), 0, 1);
    }

    /** Bulk cumulate/melt D of Ni: olivine's share times its D. The pyroxenes' Ni is left out, so the melt keeps too much. */
    public static double cumulateNiD(double silicaWt, double meltMgoWt) {
        return cumulateOlivine(silicaWt) * olivineNiD(meltMgoWt);
    }

    /**
     * What a melt holds of a component, given its bulk concentration (melt plus suspended crystals),
     * the crystal fraction and the crystal/melt D: C_melt = C_bulk / (φ D + 1 − φ).
     */
    public static double melt(double bulk, double crystals, double d) {
        double phi = Math.clamp(crystals, 0, 1);
        return bulk / (phi * d + 1 - phi);
    }

    // ---- sulfide liquid ----

    /** Sulfide/silicate-melt D: Cu about 800 (Kiseeva &amp; Wood 2013), Ni about 500, Au about 1e4, Pt + Pd about 1e5 (Mungall &amp; Brenan 2014). Verify. */
    public static final double SULFIDE_CU = 800, SULFIDE_NI = 500, SULFIDE_AU = 1e4, SULFIDE_PGE = 1e5;
    /** S in a magmatic sulfide liquid (mass fraction): about 36 wt%, near FeS with some Ni and Cu (Naldrett 2004, verify). */
    public static final double SULFIDE_S = 0.36;
    /** Sulfide liquid density (kg/m³): 4000–4500 (palette note); the middle. */
    public static final double SULFIDE_DENSITY = 4250;

    // ---- magnetite ----

    /**
     * Fe3+/Fe2+ of Ti-magnetite over that of its melt: 3.7, a flagged calibration that makes the oxide of
     * a melt at FMQ half ulvöspinel, as the Ti-magnetite of tholeiitic basalt is (Buddington &amp;
     * Lindsley 1964, J. Petrol. 5:310; verify), and near-pure magnetite above about FMQ + 2.
     */
    public static final double SPINEL_FERRIC = 3.7;
    /** Cr magnetite/melt D: about 100 in basalt (verify; tens to hundreds in the literature). */
    public static final double MAGNETITE_CR = 100;
    /** Magnetite density (kg/m³): 5150 (palette note). */
    public static final double MAGNETITE_DENSITY = 5150;

    // ---- magmatic fluid ----

    /** Cl fluid/melt D at low Cl ({@link Magma#CL_FLUID_PARTITION}): the conduit degasses by the same value. */
    public static final double FLUID_CL = Magma.CL_FLUID_PARTITION;
    /** F fluid/melt D ({@link Magma#F_FLUID_PARTITION}): below 1, F stays in the melt. */
    public static final double FLUID_F = Magma.F_FLUID_PARTITION;
    /**
     * Cu fluid/melt D per mol/kg of Cl in the fluid: 9.1 (Candela &amp; Holland 1984, verify). Au is
     * given the same Cl dependence (flagged: Au also travels with S, which is left out).
     */
    public static final double FLUID_CU_PER_CL_MOLAL = 9.1;
    static final double CL_MOLAR_MASS = 0.03545;

    /** Cu (and Au) fluid/melt D at a fluid's Cl (mass fraction of the fluid). */
    public static double fluidCuD(double fluidCl) {
        double cl = Math.clamp(fluidCl, 0, 0.99);
        return FLUID_CU_PER_CL_MOLAL * cl / CL_MOLAR_MASS / (1 - cl);
    }

    // ---- molar masses (g/mol) ----

    static final double FEO = 71.844, FE2O3 = 159.69, FE = 55.845, MAGNETITE = 231.53, ULVOSPINEL = 223.59, S = 32.06;

    /** FeO (kg) that a mass of Fe (kg) is, as total iron. */
    static double feoOfFe(double feKg) {
        return feKg * FEO / FE;
    }

    /** The bulk-cumulate D of the five metals the cells keep, and MgO: in the order FeO, Ni, Cr, Cu, Au, MgO. */
    static double[] cumulate(Magma pool) {
        double mgoMelt = melt(pool.metals().mgoWt(), pool.crystalFraction(), CUMULATE_MGO);
        return new double[] {CUMULATE_FEO, cumulateNiD(pool.silicaWt(), mgoMelt), CUMULATE_CR, CUMULATE_CU, CUMULATE_AU, CUMULATE_MGO};
    }
}
