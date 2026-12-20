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

    /** Rhyolitic glass, kg/m³ (verify). The pumice row's porosity follows from it and the bed density below. */
    static final double PUMICE_GLASS_DENSITY = 2350;
    /** A pumice fall bed, kg/m³: the middle of the 400-1000 of block-palette.md (verify, flag). */
    static final double PUMICE_BED_DENSITY = 700;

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
                // the rock picks (reward.rockPicks) are a reward, not rock of their own: each takes the row of the rock it
                // stands in, so it heats, carries water and melts as that rock (flag)
                case RHYOLITE, AMETHYST, QUARTZ, QUARTZ_ORE -> row(kind, 2450, 2.5, 850, -8, 0.05, 72, 0.5, 15);
                case OBSIDIAN, CRYING_OBSIDIAN -> row(kind, 2400, 1.3, 840, -10, 0.01, 72, 0.3, 15);
                // silica NaN: the world's rock.crustSilica and rock.deepCrustSilica
                // ore at a mining grade is mostly the rock it sits in: the crust's row (flagged), as the world's own ore.
                // A built block keeps no material of its own (stone, brick, concrete, glass): the crust's row too (flag).
                // A geode's calcite and budding amethyst (reward.geodes): the crust's row, as both read before they had kinds (flag)
                case ROCK, BUILT, ORE, MAGNETITE_ORE, DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE,
                        DEEPSLATE_CHROMITE_ORE, COPPER_ORE, DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE, CALCITE, BUDDING_AMETHYST ->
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
                // red scoria is scoria whose iron oxidised while hot in air: the colour changes, the clasts do not (flag)
                case SCORIA, RED_SCORIA -> row(kind, 1500, 0.5, 900, -3, 0.50, 50, 0.5, 1);
                // Pumice: a fall bed of loose clasts and the ash between them, 400-1000 kg/m³ (block-palette.md, verify);
                // the middle, 700, is taken (flag). Its porosity is what the glass (2350 kg/m³, rhyolitic, verify) leaves:
                // 1 − 700/2350 ≈ 0.70, vesicles and the room between clasts together, mostly connected (Klug & Cashman
                // 1996, verify). Conductivity of a dry porous glass (verify), heat capacity and bound water of ash, a lapilli
                // bed's permeability as scoria's. Silica 70: dacitic to rhyolitic, the commonest pumice; the block keeps
                // no class (flag).
                case PUMICE -> row(kind, PUMICE_BED_DENSITY, 0.2, 900, -3, 1 - PUMICE_BED_DENSITY / PUMICE_GLASS_DENSITY, 70, 1.0, 0);
                // Debris-avalanche matrix: poorly sorted, from clay to blocks. Bulk about 2000 kg/m³ and porosity 0.25
                // (Glicken 1996, Mount St Helens, verify); a silty gravel's hydraulic conductivity, 1e-5 m/s (Freeze &
                // Cherry 1979, verify); loose. Silica NaN: of the flank it came from, which the block does not keep (flag).
                case DEBRIS -> row(kind, 2000, 1.5, 900, -5, 0.25, Double.NaN, 1.0, 0);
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

    // ---- strength of the rock mass ----

    private static final double[] MASS_TENSILE_PA = new double[N], MASS_COHESION_PA = new double[N], GSI = new double[N],
            SCI_PA = new double[N], MI = new double[N];

    /**
     * Intact strength σ_ci (MPa) and Hoek–Brown m_i of a kind, and the Geological Strength Index of its
     * rock mass in the ground. m_i from Hoek &amp; Brown (1997, table 3) and Marinos &amp; Hoek (2000);
     * σ_ci the middle of each rock's laboratory range (Hoek &amp; Brown 1997; Schultz 1995 for basalt);
     * GSI from the chart of Marinos &amp; Hoek (2000): lava flows and the shallow volcanic rocks "blocky",
     * jointed by cooling (del Potro &amp; Hürlimann 2008: 55–80 in the lava cores of Tenerife; verify),
     * intrusions and the crust "blocky" to "intact or massive", pyroclastic rock and breccia "very
     * blocky" to "disintegrated". All flagged in the design's table (2.12).
     */
    private static void mass(BlockKind kind, double sciMPa, double mi, double gsi) {
        double[] tc = hoekBrown(sciMPa * 1e6, mi, gsi);
        int i = kind.ordinal();
        MASS_TENSILE_PA[i] = tc[0];
        MASS_COHESION_PA[i] = tc[1];
        GSI[i] = gsi;
        SCI_PA[i] = sciMPa * 1e6;
        MI[i] = mi;
    }

    static {
        for (BlockKind kind : BlockKind.values()) {
            int i = kind.ordinal();
            // loose and soil-like kinds: Hoek–Brown is for rock (Hoek & Brown 1997); their own row is already
            // the deposit's, and Griffith's cohesion 2T is kept (flagged)
            MASS_TENSILE_PA[i] = TENSILE_PA[i];
            MASS_COHESION_PA[i] = 2 * TENSILE_PA[i];
            GSI[i] = Double.NaN;
            SCI_PA[i] = Double.NaN;
            MI[i] = Double.NaN;
            switch (kind) {
                case BASALT, LAVA, MOLTEN_CRUST, ANDESITE -> mass(kind, 150, 25, 70);
                // pillows: a pile of rounded lobes with glassy rinds and voids between, "very blocky" (verify)
                case PILLOW -> mass(kind, 150, 25, 50);
                case DACITE -> mass(kind, 130, 25, 70);
                case RHYOLITE -> mass(kind, 120, 25, 70);
                // glass breaks along close cooling joints and perlitic cracks
                case OBSIDIAN -> mass(kind, 100, 19, 60);
                case DOLERITE -> mass(kind, 200, 16, 75);
                case MICRODIORITE -> mass(kind, 180, 25, 75);
                case MICROGRANITE -> mass(kind, 180, 32, 75);
                case GRANODIORITE -> mass(kind, 170, 29, 75);
                case GRANITE -> mass(kind, 170, 32, 75);
                case DIORITE -> mass(kind, 170, 25, 75);
                case GABBRO, DENSE_ROCK -> mass(kind, 200, 27, 75);
                // the generic crust and the ore in it: gneiss (m_i 28); a built block as the crust (flag)
                case ROCK, BUILT, ORE, MAGNETITE_ORE, DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE,
                        DEEPSLATE_CHROMITE_ORE, COPPER_ORE, DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE -> mass(kind, 150, 28, 75);
                case MASSIVE_ORE -> mass(kind, 150, 25, 75);
                case HORNFELS -> mass(kind, 200, 19, 75);
                case QUARTZITE -> mass(kind, 200, 20, 75);
                case SEDIMENT -> mass(kind, 60, 17, 55);
                // welded tuff; hyaloclastite as volcanic breccia (m_i 19). Scoria is a fall deposit and keeps its row
                case TUFF -> mass(kind, 40, 13, 55);
                case HYALOCLASTITE -> mass(kind, 15, 19, 45);
                case CINNABAR -> mass(kind, 30, 10, 50);
                default -> {}
            }
        }
    }

    /**
     * The rock mass's tensile strength T and cohesion c (Pa) from the intact strength and GSI by the
     * generalised Hoek–Brown criterion (Hoek, Carranza-Torres &amp; Corkum 2002), undisturbed ground (D = 0):
     *
     * <ul>
     *   <li>m_b = m_i e^((GSI − 100)/28), s = e^((GSI − 100)/9), a = 1/2 + (e^(−GSI/15) − e^(−20/3))/6;</li>
     *   <li>σ_1 = σ_3 + σ_ci (m_b σ_3/σ_ci + s)^a, compression positive;</li>
     *   <li>T = s σ_ci / m_b (their eq. 4), where the envelope meets the tensile axis;</li>
     *   <li>c is the shear strength of the envelope where the normal stress on the plane is zero: the
     *   cohesion in its own sense, the intercept of the Mohr–Coulomb line {@code stress.friction} adds
     *   to. The envelope point of a σ_3 is Balmer's (1952): k = dσ_1/dσ_3, σ_n = (σ_1 + σ_3)/2 −
     *   (σ_1 − σ_3)/2 · (k − 1)/(k + 1), τ = (σ_1 − σ_3) √k/(k + 1); σ_3 where σ_n = 0 by bisection.</li>
     * </ul>
     *
     * @return {T, c}
     */
    public static double[] hoekBrown(double sciPa, double mi, double gsi) {
        double mb = mi * Math.exp((gsi - 100) / 28), s = Math.exp((gsi - 100) / 9);
        double a = 0.5 + (Math.exp(-gsi / 15) - Math.exp(-20.0 / 3)) / 6;
        double t = s * sciPa / mb;
        double lo = -t * (1 - 1e-12), hi = 0, tau = 0;
        for (int i = 0; i < 200; i++) {
            double s3 = (lo + hi) / 2, x = mb * s3 / sciPa + s, s1 = s3 + sciPa * Math.pow(x, a);
            double k = 1 + a * mb * Math.pow(x, a - 1);
            double sn = (s1 + s3) / 2 - (s1 - s3) / 2 * (k - 1) / (k + 1);
            tau = (s1 - s3) * Math.sqrt(k) / (k + 1);
            if (sn > 0) hi = s3;
            else lo = s3;
        }
        return new double[] {t, tau};
    }

    /**
     * Tensile strength (Pa) of the kind's rock mass in the ground: Hoek–Brown from the intact strength
     * and GSI ({@link #hoekBrown}), about 0.5–2 MPa for the hard rocks, the 0.5–6 MPa of hydraulic
     * fracturing in situ (Gudmundsson 2011, ch. 7; verify) at its low end. For what breaks over tens of metres:
     * the crust's failures and a hydrothermal cap. Dikes still use the intact value (flagged; docs/ai/s8-design.md).
     */
    public static double tensileStrengthPa(BlockKind kind) {
        return MASS_TENSILE_PA[kind.ordinal()];
    }

    /** Cohesion (Pa) of the kind's rock mass: Hoek–Brown's shear strength at no normal stress ({@link #hoekBrown}). */
    public static double cohesionPa(BlockKind kind) {
        return MASS_COHESION_PA[kind.ordinal()];
    }

    /** Standard gravity (m/s²), for the unit weight of a rock mass. */
    private static final double G = 9.80665;

    /**
     * Hoek–Brown disturbance factor D of a natural flank (Hoek, Carranza-Torres &amp; Corkum 2002, table 1: 0 for
     * undisturbed rock; 0.7–1 for blasted and unloaded open-pit slopes). A choice, flagged: broken ground on a flank is
     * the failed stress cells' residual strength instead (Reid et al. 2010).
     */
    public static final double FLANK_DISTURBANCE = 0;

    /**
     * The equivalent Mohr–Coulomb cohesion c' and friction angle φ' of a rock mass for a slope of height H, from the
     * generalised Hoek–Brown criterion (Hoek, Carranza-Torres &amp; Corkum 2002, read):
     *
     * <ul>
     *   <li>m_b = m_i e^((GSI − 100)/(28 − 14D)), s = e^((GSI − 100)/(9 − 3D)), a = 1/2 + (e^(−GSI/15) − e^(−20/3))/6
     *   (their eq. 3–5);</li>
     *   <li>the rock mass strength σ'_cm = σ_ci [m_b + 4s − a(m_b − 8s)] (m_b/4 + s)^(a−1) / (2(1 + a)(2 + a))
     *   (eq. 17);</li>
     *   <li>the top of the fitted stress range for slopes, σ'_3max = 0.72 σ'_cm (σ'_cm / (γH))^−0.91 (eq. 19, their fit
     *   to Bishop circular analyses), σ_3n = σ'_3max / σ_ci;</li>
     *   <li>φ' = asin[6a m_b (s + m_b σ_3n)^(a−1) / (2(1 + a)(2 + a) + 6a m_b (s + m_b σ_3n)^(a−1))] (eq. 12);</li>
     *   <li>c' = σ_ci [(1 + 2a)s + (1 − a) m_b σ_3n] (s + m_b σ_3n)^(a−1)
     *   / ((1 + a)(2 + a) √(1 + 6a m_b (s + m_b σ_3n)^(a−1) / ((1 + a)(2 + a)))) (eq. 13).</li>
     * </ul>
     * Their example (σ_ci 50 MPa, m_i 10, GSI 45, D 1, a 100 m slope) gives 27.61° and 0.35 MPa with γ 27 kN/m³ (the
     * paper does not give its γ).
     *
     * @param sciPa intact uniaxial compressive strength σ_ci (Pa)
     * @param unitWeight the rock mass's unit weight γ (N/m³)
     * @param heightM the slope height H (m): for a flank, the relief of the sliding mass
     * @return {c' (Pa), φ' (radians)}
     */
    public static double[] hoekBrownSlope(double sciPa, double mi, double gsi, double disturbance, double unitWeight,
                                          double heightM) {
        double mb = mi * Math.exp((gsi - 100) / (28 - 14 * disturbance)), s = Math.exp((gsi - 100) / (9 - 3 * disturbance));
        double a = 0.5 + (Math.exp(-gsi / 15) - Math.exp(-20.0 / 3)) / 6;
        double a12 = (1 + a) * (2 + a);
        double scm = sciPa * (mb + 4 * s - a * (mb - 8 * s)) * Math.pow(mb / 4 + s, a - 1) / (2 * a12);
        double s3n = 0.72 * scm * Math.pow(scm / (unitWeight * heightM), -0.91) / sciPa;
        double x = 6 * a * mb * Math.pow(s + mb * s3n, a - 1);
        double phi = Math.asin(x / (2 * a12 + x));
        double c = sciPa * ((1 + 2 * a) * s + (1 - a) * mb * s3n) * Math.pow(s + mb * s3n, a - 1) / (a12 * Math.sqrt(1 + x / a12));
        return new double[] {c, phi};
    }

    /**
     * The kind's rock mass as a flank of height H ({@link #hoekBrownSlope}, D = {@link #FLANK_DISTURBANCE}, γ from its
     * density): {c' (Pa), φ' (radians)}. Fresh basalt and andesite (σ_ci 150 MPa, m_i 25, GSI 70) give about 49° and
     * 9 MPa over a 1 km relief, stronger than the 40° and 500 kPa Reid et al. (2001) used for fresh edifice rock at
     * Mount Rainier. {NaN, NaN} for a loose or soil-like kind: Hoek–Brown is for rock.
     */
    public static double[] slopeStrength(BlockKind kind, double heightM) {
        int i = kind.ordinal();
        if (Double.isNaN(GSI[i])) return new double[] {Double.NaN, Double.NaN};
        return hoekBrownSlope(SCI_PA[i], MI[i], GSI[i], FLANK_DISTURBANCE, DENSITY[i] * G, heightM);
    }

    /** The kind's Geological Strength Index; NaN for a loose or soil-like kind, which keeps its own row. */
    public static double gsi(BlockKind kind) {
        return GSI[kind.ordinal()];
    }

    /**
     * Whether the kind's friction is velocity strengthening (a − b &gt; 0 in the rate- and state-dependent
     * friction law): its slip is stable and makes no earthquake (Scholz 1998, box 2). That is the loose and
     * soil-like kinds, the ones without a rock mass's GSI: unconsolidated sediment and gouge shear as a
     * dilating aggregate, and dilation is what makes them velocity strengthening, a − b about +0.002 to
     * +0.006 for thick quartz gouge (Marone &amp; Scholz 1988, fig. 1; Marone 1998, "unconsolidated fault
     * gouge or sediments ... velocity-strengthening", lithified rock velocity weakening). The rocks are
     * velocity weakening at the temperatures of the shallow crust (granite below about 300 °C, Scholz 1998
     * fig. 1). Flagged: clay and the argillic rows follow the loose kinds, not read for clay. A hot rock's
     * turn to velocity strengthening is {@link #plasticOnsetC}.
     */
    public static boolean velocityStrengthening(BlockKind kind) {
        return !VOID[kind.ordinal()] && Double.isNaN(GSI[kind.ordinal()]);
    }

    /** Onset of crystal plasticity of quartz (°C): Scholz (1998), granite's (a − b) turns positive at about 300 °C. */
    public static final double QUARTZ_PLASTIC_C = 300;
    /** Onset of crystal plasticity of feldspar (°C), the most ductile mineral of a rock without quartz: Scholz (1998), about 450 °C. */
    public static final double FELDSPAR_PLASTIC_C = 450;
    /**
     * Least SiO2 (wt%) of a rock taken to carry quartz of its own: the Pinatubo dacite, 64.5 wt%, has
     * quartz phenocrysts; its hybrid andesite (59–60 wt%) and basalt carry quartz only as grains taken from
     * the dacite (Pallister et al. 1996). Flagged: the boundary lies between those two in that source; the
     * dacite's silica is taken. The TAS boundary of andesite and dacite (63 wt%, Le Bas et al. 1986) is not
     * read (verify).
     */
    public static final double QUARTZ_BEARING_SILICA_WT = 64.5;

    /**
     * Temperature (°C) above which the rock's friction is velocity strengthening, so that it no longer
     * breaks in quakes but creeps: the onset of crystal plasticity in its most ductile major mineral (Scholz
     * 1998, fig. 1 and p. 39). A rock with quartz turns at about 300 °C (the quartz of granite, the
     * representative rock of the continental crust); a rock without it at about 450 °C, where feldspar turns
     * plastic (the basalt of the oceanic crust). NaN for a void kind.
     *
     * <p>Quartz-bearing is read from the rock's silica ({@link #silicaWt}): at or above
     * {@link #QUARTZ_BEARING_SILICA_WT}. So the crust's own rock (ROCK, ore, built blocks, hornfels, tuff)
     * follows {@code rock.crustSilica} and the lower crust {@code rock.deepCrustSilica}. Massive ore keeps
     * the feldspar row: its silica stands in for the phase laws, and the sulfides and oxides it is made of
     * carry no quartz. The loose kinds are velocity strengthening at any temperature
     * ({@link #velocityStrengthening}). Flagged in the design's table: obsidian (a glass) is sorted by its
     * silica, and the strain rate: the transition is for faults at geological rates, and a faster rate
     * raises it (Boettcher et al. 2007, abstract only: olivine 1000 °C in the laboratory, 600 °C in nature;
     * not read in full, not used).
     *
     * @param silicaWt the rock's SiO2 (wt%), as {@link #silicaWt} gives it for the world's settings
     */
    public static double plasticOnsetC(BlockKind kind, double silicaWt) {
        if (VOID[kind.ordinal()]) return Double.NaN;
        if (kind == BlockKind.MASSIVE_ORE) return FELDSPAR_PLASTIC_C;
        return silicaWt >= QUARTZ_BEARING_SILICA_WT ? QUARTZ_PLASTIC_C : FELDSPAR_PLASTIC_C;
    }

    /**
     * Tensile strength (Pa) of intact rock, as a laboratory sample: for what breaks over a block or two,
     * smaller than the spacing of the joints (a septum of a few blocks between a magma pocket and the air).
     */
    public static double intactTensileStrengthPa(BlockKind kind) {
        return TENSILE_PA[kind.ordinal()];
    }
}
