package me.alex4386.typhon.core.physics;

/**
 * A magma: what it is made of and how hot it is. Everything else (viscosity, density, how it
 * erupts) follows from these numbers.
 *
 * @param silicaWt SiO2 of the melt (wt%)
 * @param temperatureC temperature (°C)
 * @param waterWt H2O of the melt, dissolved plus bubbles (wt%)
 * @param co2Wt CO2, dissolved plus bubbles (wt%)
 * @param sulfurWt sulfur, in the melt plus in the gas (wt% S)
 * @param crystalFraction suspended crystals (volume fraction, 0..1)
 * @param metals the metals and redox state it carries: a tracer, no property above depends on it
 */
public record Magma(double silicaWt, double temperatureC, double waterWt, double co2Wt, double sulfurWt,
                    double crystalFraction, Metals metals) {
    public Magma {
        if (metals == null) metals = Metals.BASALT;
    }

    /** A magma with the metals of {@link Metals#BASALT}. */
    public Magma(double silicaWt, double temperatureC, double waterWt, double co2Wt, double sulfurWt, double crystalFraction) {
        this(silicaWt, temperatureC, waterWt, co2Wt, sulfurWt, crystalFraction, Metals.BASALT);
    }

    /** A magma without CO2 or sulfur: degassed lava, and tests of the water-driven conduit. */
    public Magma(double silicaWt, double temperatureC, double waterWt, double crystalFraction) {
        this(silicaWt, temperatureC, waterWt, 0, 0, crystalFraction);
    }

    /**
     * What a magma carries of the metals that make magmatic ore, and its redox state. Concentrations
     * are of the bulk magma (melt and crystals together). Mixing is by volume, as for silica: the
     * densities of mixing magmas are close.
     *
     * @param feoWt total iron as FeO (wt%)
     * @param mgoWt MgO (wt%)
     * @param niPpm Ni (ppm)
     * @param crPpm Cr (ppm)
     * @param cuPpm Cu (ppm)
     * @param auPpb Au (ppb)
     * @param pgePpb Pt + Pd (ppb)
     * @param clWt Cl (wt%)
     * @param fWt F (wt%)
     * @param fo2Dfmq oxygen fugacity, log units relative to the FMQ buffer
     */
    public record Metals(double feoWt, double mgoWt, double niPpm, double crPpm, double cuPpm, double auPpb, double pgePpb,
                         double clWt, double fWt, double fo2Dfmq) {
        /**
         * Mean mid-ocean ridge basalt, what a magma carries where nothing else is known. FeO, MgO,
         * Ni, Cr and Cu: Gale et al. 2013 (G-cubed 14:489, all-MORB mean); Au, Pt + Pd: about 1 ppb
         * each (Jenner et al. 2010 range); Cl: 0.01 wt% (uncontaminated MORB glass); F: 0.02 wt%,
         * inside the 100–300 ppm of MORB glass (Saal et al. 2002, Nature 419:451); fO2: FMQ + 0.1
         * (Cottrell & Kelley 2011, EPSL 305:270). Cited from memory: verify.
         */
        public static final Metals BASALT = new Metals(10.4, 7.6, 100, 250, 80, 1, 1, 0.01, 0.02, 0.1);

        /** {@code a} and {@code b} mixed in the proportions {@code fa} and {@code fb} (summing to 1). fO2 mixes linearly in log units: an approximation. */
        public static Metals mix(Metals a, double fa, Metals b, double fb) {
            if (a.equals(b)) return a;
            return new Metals(a.feoWt * fa + b.feoWt * fb, a.mgoWt * fa + b.mgoWt * fb, a.niPpm * fa + b.niPpm * fb,
                    a.crPpm * fa + b.crPpm * fb, a.cuPpm * fa + b.cuPpm * fb, a.auPpb * fa + b.auPpb * fb,
                    a.pgePpb * fa + b.pgePpb * fb, a.clWt * fa + b.clWt * fb, a.fWt * fa + b.fWt * fb, a.fo2Dfmq * fa + b.fo2Dfmq * fb);
        }

        /** With the five metals the cells keep per cell ({@code MagmaCells.Section}) replaced. */
        public Metals withCellMetals(double feoWt, double niPpm, double crPpm, double cuPpm, double auPpb) {
            return new Metals(feoWt, mgoWt, niPpm, crPpm, cuPpm, auPpb, pgePpb, clWt, fWt, fo2Dfmq);
        }

        public Metals withFo2(double fo2Dfmq) {
            return new Metals(feoWt, mgoWt, niPpm, crPpm, cuPpm, auPpb, pgePpb, clWt, fWt, fo2Dfmq);
        }

        /** With the halogens replaced: Cl and F (wt%). */
        public Metals withHalogens(double clWt, double fWt) {
            return new Metals(feoWt, mgoWt, niPpm, crPpm, cuPpm, auPpb, pgePpb, clWt, fWt, fo2Dfmq);
        }

        public boolean finite() {
            return Double.isFinite(feoWt) && Double.isFinite(mgoWt) && Double.isFinite(niPpm) && Double.isFinite(crPpm) && Double.isFinite(cuPpm)
                    && Double.isFinite(auPpb) && Double.isFinite(pgePpb) && Double.isFinite(clWt) && Double.isFinite(fWt) && Double.isFinite(fo2Dfmq);
        }
    }

    public static final double GAS_CONSTANT = 8.314; // J/mol/K
    private static final double WATER_MOLAR_MASS = 0.018015, CO2_MOLAR_MASS = 0.04401;
    /** Partial molar volume of H2O dissolved in a silicate melt (m³/mol) (Ochs & Lange 1999). */
    private static final double WATER_PARTIAL_MOLAR_VOLUME = 22.9e-6;
    public static final double GRAVITY = 9.81; // m/s²
    public static final double WATER_GAS_CONSTANT = 461.5; // J/kg/K
    /**
     * Crystal fraction of a settled crystal pile (cumulate), near the random loose packing of spheres.
     * Used by the plumbing's cumulates; the viscosity law has its own critical fraction
     * ({@link #CRITICAL_CRYSTALS}) and no divergence.
     */
    public static final double MAX_PACKING = 0.6;
    /**
     * Costa et al. (2009) relative viscosity, Table 1 row 7 (Caricchi et al. 2007, haplogranite melt with
     * quartz): critical crystal fraction φ*, γ, ξ, with δ = 13 − γ and the Einstein coefficient B = 2.5.
     * Constants at one strain rate: the paper's strain-rate form (its eqs. 6–7) needs Caricchi et al. 2007,
     * not read, and the paper is not consistent on which way γ moves with strain rate. Flagged.
     */
    public static final double CRITICAL_CRYSTALS = 0.592;
    private static final double COSTA_GAMMA = 7.462, COSTA_XI = 4.75e-4, COSTA_DELTA = 13 - COSTA_GAMMA, EINSTEIN_B = 2.5;
    /** Steps of the relative-viscosity table over φ 0..1: linear interpolation within 1e-4 of the law. */
    private static final int RELATIVE_STEPS = 4096;
    private static final double[] RELATIVE = new double[RELATIVE_STEPS + 1];
    static {
        for (int i = 0; i <= RELATIVE_STEPS; i++) RELATIVE[i] = costaRelativeViscosity((double) i / RELATIVE_STEPS);
    }
    private static final double SILICA_BASALT = 48, SILICA_RHYOLITE = 75; // wt%

    /** 0 for basalt, 1 for rhyolite. */
    public static double felsic(double silicaWt) {
        return Math.clamp((silicaWt - SILICA_BASALT) / (SILICA_RHYOLITE - SILICA_BASALT), 0, 1);
    }

    /** H2O the melt can hold at a pressure (wt%): 0.411 √P[MPa] (Wilson & Head 1981). */
    public static double waterSolubilityWt(double pressurePa) {
        return 0.411 * Math.sqrt(Math.max(0, pressurePa) / 1e6);
    }

    /** The pressure at which the melt holds {@code waterWt} dissolved (Pa): the inverse of {@link #waterSolubilityWt}. */
    public static double waterSaturationPa(double waterWt) {
        double r = Math.max(0, waterWt) / 0.411;
        return r * r * 1e6;
    }

    /**
     * Crystal-free melt viscosity (Pa·s) holding {@code dissolvedWaterWt}. VFT form
     * log10 η = A + B/(T − C) with the Giordano et al. (2008) high-temperature limit A = −4.55;
     * B and C are interpolated between basalt and rhyolite and lowered by water (simplified fit).
     */
    public double meltViscosity(double dissolvedWaterWt) {
        return meltViscosity(silicaWt, temperatureC, dissolvedWaterWt);
    }

    /** {@link #meltViscosity(double)} of a melt given by its silica and temperature, without a {@code Magma}. */
    public static double meltViscosity(double silicaWt, double temperatureC, double dissolvedWaterWt) {
        double b = vftB(silicaWt, dissolvedWaterWt), c = vftC(silicaWt, dissolvedWaterWt);
        double denominator = temperatureC + 273.15 - c;
        double log10 = denominator <= 1 ? 14 : Math.clamp(-4.55 + b / denominator, -1, 14);
        return Math.pow(10, log10);
    }

    private static double vftB(double silicaWt, double waterWt) {
        return (5718 + (12020 - 5718) * felsic(silicaWt)) * (1 - 0.12 * Math.log1p(Math.max(0, waterWt)));
    }

    private static double vftC(double silicaWt, double waterWt) {
        return (600 + (300 - 600) * felsic(silicaWt)) - 42 * Math.log1p(Math.max(0, waterWt));
    }

    /**
     * Glass transition (°C): where the melt viscosity of {@link #meltViscosity} reaches 1e12 Pa·s, the
     * usual definition of Tg (Giordano et al. 2008). About 670 °C for dry basalt, 750 °C for dry rhyolite.
     */
    public static double glassTransitionC(double silicaWt, double waterWt) {
        return vftC(silicaWt, waterWt) + vftB(silicaWt, waterWt) / (12 + 4.55) - 273.15;
    }

    /** Bulk viscosity (Pa·s) with crystals: η_melt times the relative viscosity of {@link #relativeViscosity}. */
    public double viscosity(double dissolvedWaterWt) {
        return viscosity(silicaWt, temperatureC, crystalFraction, dissolvedWaterWt);
    }

    /**
     * {@link #viscosity(double)} of a magma given by its silica, temperature and crystals, without a {@code Magma}: for
     * callers that ask it per cell and step (performance, not physics).
     */
    public static double viscosity(double silicaWt, double temperatureC, double crystalFraction, double dissolvedWaterWt) {
        return Math.min(1e14, meltViscosity(silicaWt, temperatureC, dissolvedWaterWt) * relativeViscosity(crystalFraction));
    }

    /**
     * Bulk over melt viscosity at a crystal fraction φ (Costa et al. 2009 eqs. 1–2), read from a table of
     * {@link #costaRelativeViscosity} by linear interpolation (the lava field asks it per cell and step).
     * Finite up to φ = 1: about 1.6e6 there (their eq. 11). NaN reads as no crystals.
     */
    public static double relativeViscosity(double crystalFraction) {
        if (!(crystalFraction > 0)) return 1;
        if (crystalFraction >= 1) return RELATIVE[RELATIVE_STEPS];
        double x = crystalFraction * RELATIVE_STEPS;
        int i = (int) x;
        return RELATIVE[i] + (RELATIVE[i + 1] - RELATIVE[i]) * (x - i);
    }

    /**
     * Costa et al. (2009) eqs. 1–2, exact: η_r = (1 + Φ^δ) / (1 − F)^(B φ*), with
     * F = (1 − ξ) erf[√π / (2 (1 − ξ)) Φ (1 + Φ^γ)] and Φ = φ/φ*. 1 − F is taken as ξ + (1 − ξ) erfc(…)
     * so it keeps its digits where erf is near 1. Tends to Einstein's 1 + Bφ as φ → 0 and to
     * Krieger–Dougherty (1 − φ/φ*)^(−Bφ*) below φ*; the authors call it a mathematical extrapolation
     * above the percolation threshold of the crystal frame.
     */
    public static double costaRelativeViscosity(double crystalFraction) {
        double phi = Math.clamp(crystalFraction, 0, 1) / CRITICAL_CRYSTALS;
        if (phi == 0) return 1;
        double z = Math.sqrt(Math.PI) / (2 * (1 - COSTA_XI)) * phi * (1 + Math.pow(phi, COSTA_GAMMA));
        double oneMinusF = COSTA_XI + (1 - COSTA_XI) * TephraFall.erfc(z);
        return (1 + Math.pow(phi, COSTA_DELTA)) * Math.pow(oneMinusF, -EINSTEIN_B * CRITICAL_CRYSTALS);
    }

    /** CO2 the melt can hold at a pressure (wt%): 5e-4 per MPa (Dixon 1997, linear range; to be checked against the paper). */
    public static double co2SolubilityWt(double pressurePa) {
        return 5e-4 * Math.max(0, pressurePa) / 1e6;
    }

    /** Gas/melt partition coefficient of sulfur by mass: 30 in mafic to 300 in silicic melt, log-interpolated (literature range, uncertain). */
    public static double sulfurPartition(double silicaWt) {
        return 30 * Math.pow(10, felsic(silicaWt));
    }

    /** Cl fluid/melt partition coefficient by mass at low Cl: about 10 (Webster 1992; Shinohara 1989, range 5–100; verify; flagged). */
    public static final double CL_FLUID_PARTITION = 10;
    /**
     * F fluid/melt partition coefficient by mass: below 1, so F stays in the melt while Cl leaves
     * (Carroll &amp; Webster 1994, Rev. Mineral. 30:231; Webster 1990: 0.1–1 in silicic melts; verify).
     * 0.3, inside that range, flagged until verified against the review of Aiuppa et al. 2009 (Chem. Geol. 263:1).
     */
    public static final double F_FLUID_PARTITION = 0.3;

    /**
     * Cl and F that are gas at a pressure (wt% of the magma each, into {@code out[0..1]}): each by its
     * fluid/melt partition into the H2O and CO2 that left, closed system. Both are incompatible: the
     * crystals hold none, so the share is between the gas and the melt alone ({@link #gasShare(double, double, double)}).
     * The crystal fraction is by volume and taken as by mass (crystals are about a tenth denser; flag).
     */
    public void exsolvedHalogens(double pressurePa, double[] out) {
        double h2o = Math.max(0, waterWt - waterSolubilityWt(pressurePa));
        double co2 = Math.max(0, co2Wt - co2SolubilityWt(pressurePa));
        double gas = Math.min(1, (h2o + co2) / 100);
        double crystals = Math.clamp(crystalFraction, 0, 1 - gas);
        out[0] = gasShare(gas, CL_FLUID_PARTITION, crystals) * metals.clWt();
        out[1] = gasShare(gas, F_FLUID_PARTITION, crystals) * metals.fWt();
    }

    /** {@link #gasShare(double, double, double)} in a magma without crystals. */
    public static double gasShare(double gas, double d) {
        return gasShare(gas, d, 0);
    }

    /**
     * Share of an incompatible element in a gas of mass fraction x at fluid/melt partition D, in a
     * magma whose crystals (mass fraction φ) hold none of it: the gas holds x D C and the melt
     * (1 − x − φ) C, so the share is x D / (x D + 1 − x − φ).
     */
    public static double gasShare(double gas, double d, double crystals) {
        return gas > 0 ? gas * d / (gas * d + 1 - gas - crystals) : 0;
    }

    /** Dry melt density (kg/m³): 2750 at 48 wt% SiO2 falling by 10 per wt%, within 2300..2800. */
    public static double anhydrousDensity(double silicaWt) {
        return Math.clamp(2750 - 10 * (silicaWt - 48), 2300, 2800);
    }

    /**
     * Bubble-free density (kg/m³): the dry melt with its water dissolved at the partial molar volume
     * of Ochs & Lange (1999), and crystals about 300 denser.
     */
    public double density() {
        double x = Math.max(0, waterWt) / 100;
        double melt = 1 / ((1 - x) / anhydrousDensity(silicaWt) + x * WATER_PARTIAL_MOLAR_VOLUME / WATER_MOLAR_MASS);
        return melt + 300 * Math.clamp(crystalFraction, 0, 1);
    }

    /** H2O, CO2 and sulfur that are gas at a pressure (wt% each, into {@code out[0..2]}); closed system. Returns the gas mass fraction. */
    public double exsolved(double pressurePa, double[] out) {
        double h2o = Math.max(0, waterWt - waterSolubilityWt(pressurePa));
        double co2 = Math.max(0, co2Wt - co2SolubilityWt(pressurePa));
        double gas = (h2o + co2) / 100, d = sulfurPartition(silicaWt);
        // S_melt = S_tot / (1 + x_gas (D − 1)); what the melt does not hold is in the gas
        double s = sulfurWt - sulfurWt / (1 + gas * (d - 1));
        if (out != null) {
            out[0] = h2o;
            out[1] = co2;
            out[2] = s;
        }
        return gas + s / 100;
    }

    /** Volume of the exsolved gas per kg of magma at a pressure (m³/kg): ideal gas per species. */
    public double gasVolumePerKg(double pressurePa) {
        double h2o = Math.max(0, waterWt - waterSolubilityWt(pressurePa)), co2 = Math.max(0, co2Wt - co2SolubilityWt(pressurePa));
        double moles = (h2o / WATER_MOLAR_MASS + co2 / CO2_MOLAR_MASS) / 100;
        return moles * GAS_CONSTANT * temperatureK() / pressurePa;
    }

    /** Density with its bubbles at a pressure (kg/m³). */
    public double bulkDensity(double pressurePa) {
        double rho = density();
        return rho / (1 + rho * gasVolumePerKg(pressurePa));
    }

    public Magma withTemperature(double temperatureC, double crystalFraction) {
        return new Magma(silicaWt, temperatureC, waterWt, co2Wt, sulfurWt, crystalFraction, metals);
    }

    public Magma withMetals(Metals metals) {
        return new Magma(silicaWt, temperatureC, waterWt, co2Wt, sulfurWt, crystalFraction, metals);
    }

    public double temperatureK() {
        return temperatureC + 273.15;
    }
}
