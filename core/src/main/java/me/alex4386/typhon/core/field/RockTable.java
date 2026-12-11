package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.platform.BlockKind;

/**
 * Material properties by {@link BlockKind}, in SI units. Values are those of the hephaestus
 * {@code MaterialTable} where it has the row (basalt, andesite, rhyolite, obsidian, granite-like
 * rows, sediment, scoria, ash, gravel, soil, clay); the rows of the generic crust (ROCK, DENSE_ROCK)
 * and SAND are chosen here from their neighbours. The SiO2 and bound-H2O columns are chosen here
 * altogether. All of that is flagged in the design's table of chosen constants.
 *
 * <p>Void kinds (air, water, plants, ice, snow and anything unknown) insulate and carry no
 * groundwater: the fields skip them. Lava and molten crust read as basalt until magma cells give
 * them their own properties.
 */
public final class RockTable {
    private RockTable() {}

    private static final int N = BlockKind.values().length;
    private static final double[] DENSITY = new double[N], CONDUCTIVITY = new double[N], SPECIFIC_HEAT = new double[N],
            LOG10_K = new double[N], POROSITY = new double[N], SILICA = new double[N], WATER = new double[N],
            TENSILE_PA = new double[N];
    private static final boolean[] VOID = new boolean[N];

    private static void row(BlockKind kind, double density, double conductivity, double specificHeat, double log10K,
                            double porosity, double silica, double water, double tensileMPa) {
        int i = kind.ordinal();
        DENSITY[i] = density;
        CONDUCTIVITY[i] = conductivity;
        SPECIFIC_HEAT[i] = specificHeat;
        LOG10_K[i] = log10K;
        POROSITY[i] = porosity;
        SILICA[i] = silica;
        WATER[i] = water;
        TENSILE_PA[i] = tensileMPa * 1e6;
    }

    static {
        for (BlockKind kind : BlockKind.values()) {
            switch (kind) {
                // pillow lava keeps the basalt row (block palette); its interpillow voids are not in it
                case BASALT, LAVA, MOLTEN_CRUST, PILLOW -> row(kind, 2600, 1.7, 840, -5, 0.10, 50, 0.5, 15);
                case ANDESITE -> row(kind, 2600, 2.0, 840, -7, 0.08, 58, 0.5, 15);
                // Dacite and the medium-grained rocks between their fine and coarse neighbours, chosen here
                // (verify). Silica is the middle of each kind's range; a block does not keep its own.
                case DACITE -> row(kind, 2500, 2.2, 845, -7.5, 0.06, 66, 0.5, 15);
                case DOLERITE -> row(kind, 2900, 2.0, 840, -9, 0.02, 50, 0.4, 15);
                case MICRODIORITE -> row(kind, 2700, 2.3, 830, -9, 0.02, 60, 0.5, 15);
                case MICROGRANITE -> row(kind, 2600, 2.8, 800, -9, 0.02, 72, 0.5, 15);
                case GRANODIORITE -> row(kind, 2700, 2.8, 800, -10, 0.01, 66, 0.5, 15);
                case RHYOLITE -> row(kind, 2450, 2.5, 850, -8, 0.05, 72, 0.5, 15);
                case OBSIDIAN -> row(kind, 2400, 1.3, 840, -10, 0.01, 72, 0.3, 15);
                // silica NaN: the world's rock.crustSilica and rock.deepCrustSilica
                // ore at a mining grade is mostly the rock it sits in: the crust's row (flagged), as the world's own ore
                case ROCK, ORE, MAGNETITE_ORE, DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE,
                        DEEPSLATE_CHROMITE_ORE, COPPER_ORE, DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE ->
                        row(kind, 2650, 2.5, 800, -8, 0.03, Double.NaN, 1.0, 15);
                // massive ore: between massive pyrrhotite (about 4600 kg/m³) and magnetite (5150); conductivity and heat
                // capacity between the two minerals' (verify). Silica NaN reads as the crust's: the phase laws do not reach
                // a melt without silica (flagged; real massive ore has almost none).
                case MASSIVE_ORE -> row(kind, 4900, 4.0, 630, -10, 0.01, Double.NaN, 0, 15);
                case GRANITE -> row(kind, 2650, 3.0, 790, -10, 0.01, 72, 0.5, 15);
                case DIORITE -> row(kind, 2800, 2.5, 820, -10, 0.01, 58, 0.5, 15);
                case GABBRO -> row(kind, 3000, 2.2, 840, -10, 0.01, 50, 0.3, 15);
                case DENSE_ROCK -> row(kind, 2850, 2.5, 800, -10, 0.01, Double.NaN, 0.5, 15);
                case SEDIMENT -> row(kind, 2400, 2.5, 900, -6, 0.15, 66, 3.0, 5);
                case SCORIA -> row(kind, 1500, 0.5, 900, -3, 0.50, 50, 0.5, 1);
                case ASH -> row(kind, 1000, 0.3, 900, -4, 0.55, 60, 1.0, 0.5);
                // Tuff between non-welded (about 1400 kg/m³) and densely welded ignimbrite (about 2300); porosity
                // 1 − 2000/2550 from a glass and feldspar grain density of 2550. Conductivity, permeability, bound
                // water (glass hydration, zeolites) and strength of welded tuff (verify). Silica NaN: the tuff of the
                // world is of the world's crust; tuff a volcano writes gets its class from the palette entry.
                case TUFF -> row(kind, 2000, 1.2, 900, -7, 0.22, Double.NaN, 2.0, 3);
                // Hyaloclastite: sideromelane grains (about 2800 kg/m³) at a porosity of 0.30, Icelandic
                // hyaloclastite being 0.2–0.4 (verify), so 2800 × 0.7 ≈ 1950. An aquifer rock (verify). Heat capacity,
                // bound water and silica of fresh basalt glass, its commonest composition; the class of a written
                // block is its palette entry's. Loose as scoria.
                case HYALOCLASTITE -> row(kind, 1950, 0.8, 840, -5, 0.30, 50, 0.5, 1);
                // Contact rock (verify). Hornfels: dense, recrystallised, about the dense crust's row; silica NaN, as
                // it keeps the crust's composition (block palette). Quartzite: about 2650 kg/m³ at near zero porosity,
                // and quartz makes it the best conductor of common rocks, 5–6 W/m/K (Clauser and Huenges 1995, verify).
                // Its silica is the SAND row's: the quartz sand it was, as far as the phase laws reach (real quartzite
                // is 90–98 wt%; flag).
                case HORNFELS -> row(kind, 2750, 2.8, 800, -10, 0.01, Double.NaN, 0.5, 15);
                case QUARTZITE -> row(kind, 2650, 5.5, 750, -10, 0.01, 80, 0.2, 15);
                // Argillic rock: the clay row (Freeze & Cherry 1979: clay 1e-12 to 1e-9 m/s), as the ground acid turned to
                // kaolinite and alunite. Density, porosity and strength of clay; bound water of kaolinite, 14 wt%; silica
                // NaN, as it keeps the composition of the rock it was (the leached silica stays near as residual silica; flag).
                case ARGILLIC -> row(kind, 1800, 1.2, 1100, -9, 0.40, Double.NaN, 14.0, 0);
                case GRAVEL -> row(kind, 2000, 1.5, 900, -3.5, 0.30, 66, 1.0, 0);
                case SAND -> row(kind, 1800, 1.2, 900, -4, 0.35, 80, 0.5, 0);
                case SOIL -> row(kind, 1500, 0.8, 1200, -5, 0.45, 66, 5.0, 0);
                case CLAY -> row(kind, 1800, 1.2, 1100, -9, 0.40, 60, 8.0, 0);
                // hydrothermal minerals: thin at the surface, so only their being rock matters to the fields
                case SULFUR, POTENT_SULFUR -> row(kind, 2070, 0.27, 710, -4, 0.30, 66, 0, 1); // a friable, porous crust
                case CINNABAR -> row(kind, 8100, 2.0, 210, -8, 0.02, 66, 0, 5);
                // charred wood is a plant to the fields, as the wood it was
                case AIR, WATER, VEGETATION, OTHER, ICE, SNOW, SULFUR_SPIKE, CHARRED_WOOD -> {
                    VOID[kind.ordinal()] = true;
                    LOG10_K[kind.ordinal()] = Double.NEGATIVE_INFINITY;
                }
            }
        }
    }

    /** Whether the kind is no rock to the fields: it insulates, stores nothing and carries no groundwater. */
    public static boolean isVoid(BlockKind kind) {
        return VOID[kind.ordinal()];
    }

    public static boolean isVoid(int ordinal) {
        return VOID[ordinal];
    }

    /** kg/m³; 0 for a void kind (as every property below). */
    public static double density(BlockKind kind) {
        return DENSITY[kind.ordinal()];
    }

    /** W/m/K. */
    public static double conductivity(BlockKind kind) {
        return CONDUCTIVITY[kind.ordinal()];
    }

    /** J/kg/K. */
    public static double specificHeat(BlockKind kind) {
        return SPECIFIC_HEAT[kind.ordinal()];
    }

    /** log10 of the hydraulic conductivity (m/s) near the surface; −∞ for a void kind. */
    public static double log10HydraulicConductivity(BlockKind kind) {
        return LOG10_K[kind.ordinal()];
    }

    private static final double[] HYDRAULIC_K = new double[N];

    static {
        for (int i = 0; i < N; i++) HYDRAULIC_K[i] = VOID[i] ? 0 : Math.pow(10, LOG10_K[i]);
    }

    /** Hydraulic conductivity (m/s) of the kind near the surface; 0 for a void kind. Not scaled by any speed setting. */
    public static double hydraulicConductivity(BlockKind kind) {
        return HYDRAULIC_K[kind.ordinal()];
    }

    public static double hydraulicConductivity(int ordinal) {
        return HYDRAULIC_K[ordinal];
    }

    /** Hydraulic conductivity of water at 20 °C per m² of permeability (1/(m·s)): ρ g / μ. */
    public static final double CONDUCTIVITY_PER_PERMEABILITY = 1000 * 9.81 / 1.0e-3;

    /**
     * The most hydraulic conductivity (m/s) rock has at a depth: the permeability of the continental
     * crust, log10 k[m²] = −14 − 3.2 log10(z[km]) (Manning and Ingebritsen 1999), as a conductivity of
     * cold water. Unbounded towards the surface, where the kind of rock decides.
     */
    public static double conductivityAtDepth(double depthM) {
        if (!(depthM > 0)) return Double.POSITIVE_INFINITY;
        return 1e-14 * CONDUCTIVITY_PER_PERMEABILITY * Math.pow(depthM / 1000, -3.2);
    }

    /** Depth (m) below which {@link #conductivityAtDepth} is less than a conductivity: where the crust's curve takes over from the kind of rock. */
    public static double depthOfConductivity(double conductivity) {
        if (!(conductivity > 0)) return 0;
        return 1000 * Math.pow(conductivity / (1e-14 * CONDUCTIVITY_PER_PERMEABILITY), -1 / 3.2);
    }

    public static double porosity(int ordinal) {
        return POROSITY[ordinal];
    }

    public static double conductivity(int ordinal) {
        return CONDUCTIVITY[ordinal];
    }

    public static double porosity(BlockKind kind) {
        return POROSITY[kind.ordinal()];
    }

    /**
     * SiO2 (wt%). Kinds whose own composition is not known (ROCK, ORE, TUFF) take the crust's.
     *
     * @param crustSilica,deepCrustSilica the world's {@code rock.crustSilica} and {@code rock.deepCrustSilica}
     */
    public static double silicaWt(BlockKind kind, double crustSilica, double deepCrustSilica) {
        double own = SILICA[kind.ordinal()];
        // NaN: the crust's own rock (ROCK, ORE, TUFF), or the lower crust's (DENSE_ROCK)
        return !Double.isNaN(own) ? own : kind == BlockKind.DENSE_ROCK ? deepCrustSilica : crustSilica;
    }

    /** Bound H2O (wt%) that melting sets free. */
    public static double waterWt(BlockKind kind) {
        return WATER[kind.ordinal()];
    }

    public static double tensileStrengthPa(BlockKind kind) {
        return TENSILE_PA[kind.ordinal()];
    }
}
