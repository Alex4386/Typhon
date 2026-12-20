package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.Magma;

/**
 * The dilute layer (surge) of a pyroclastic density current (products plan P12a), stepped by {@link DenseLayer#solve}
 * on the dense layer's cells in the same time loop. Pure: no world, no settings, no randomness.
 *
 * <p>Model, after Kelfoun 2017 (eqs. 5–20, read) and Kelfoun et al. 2017 (Merapi 2010, read):
 * <ul>
 * <li>state per cell: thickness {@code hs}, mass per area {@code ρs hs} and momentum per area {@code ρs hs v};</li>
 * <li>pressure {@code ½ (ρs − ρa) g cos α hs²} and slope term {@code (ρs − ρa) g hs sin α}, α the slope of the ground
 *     plus the dense layer;</li>
 * <li>turbulent drag {@code R = a2 ρs |v| v} (eq. 9);</li>
 * <li>dense to surge {@code φm = a3 |u|³} (eq. 10): the surge thickens by {@code φm / ρm} and gains mass {@code φm}
 *     and momentum {@code φm u}; the dense layer thins by {@code φm / ρd}, its speed unchanged (eqs. 11–13);</li>
 * <li>surge to dense {@code φs = (ρs − ρg) w_sed} (eq. 17): the surge's density falls, not its thickness (Doyle et al.
 *     2010); the mass joins the dense layer with its momentum and is traced there;</li>
 * <li>lift-off: where {@code ρs ≤ ρa} the cell's surge leaves the system, booked as lofted with its place and time.</li>
 * </ul>
 *
 * <p>Grain sizes ({@link Grains}, owner decision of 2026-12-16): the clasts are held in size classes, each with its own
 * settling speed, in the surge and in the dense layer under it. A class's share of the excess density settles at its
 * speed, so {@code φs = Σ (ρs − ρg) (m_k / m_clasts) w_k}. The speed is the terminal velocity of the class's diameter at
 * the cell's gas ({@link #terminalSpeed}): Stokes for fine ash, Newton with the clasts' Cd and the gas's density under the
 * root (Doyle et al. 2010 eq. 1, read) for lapilli, the intermediate law between. Kelfoun's eq. 14 (Cd 32, ρs under the
 * root, one size) is not used: with it 0.25 mm settled at about 0.35 m/s, where the terminal velocity is about 2 m/s.
 * What rises from the dense layer takes its classes in the proportions they have there. At lift-off only the classes
 * finer than {@link #LOFT_CUT_M} rise with the cloud; the coarser ones fall out into the dense layer where it lifted.
 *
 * <p>Air and heat (Dellino et al. 2019, read): the surge takes in air at its top at the rate {@code E |v|} (m³ per m² and
 * second), {@code E = 0.21 Ri0^−1.1} (eq. 11), {@code Ri0 = g′ hs cos α / v²}, {@code g′ = g (ρs − ρa) / ρa} (eq. 3).
 * Ri0 is held within the range the law was verified over, 0.25–5.95, and E within the measured 0.67 (flag). The air
 * comes in at rest, so it takes
 * momentum from the surge. Clasts, the carried gas and the air share one temperature (thermal equilibrium, as Dellino et
 * al. 2021 eq. 11): each cell holds its heat, and the mixture's temperature is the heat over the heat capacity. The gas
 * expands or shrinks with the temperature at the air's pressure (ideal gas of air's molar mass, flag), so the air the
 * clasts heat swells the surge. The gas's density and viscosity for settling are the air's at the cell's temperature,
 * {@code ρg = ρa Ta / T}. Kelfoun's constants were fitted to an isothermal surge with no air taken in (flag).
 *
 * <p>Carried mass (products plan P12b): of a source's mass, the share that is not clasts (the collapsing column's magmatic
 * vapour, entrained air and liquid water) is traced as it moves, with the air taken in on the way. It never settles:
 * settling takes only clasts, so a cell keeps at least its carried mass. It leaves by lift-off, by the domain's edge, or is
 * still aloft when time runs out. The liquid water is carried, not settled or boiled (flag).
 *
 * <p>Numerics: the dense layer's first-order Rusanov scheme on {@code (hs, ρs hs, ρs hs v)}; the carried mass, the air
 * the heat and the classes move with the mass. In a cell's exchange the mixture risen from the dense layer joins first;
 * settling is then integrated exactly over the step at that state, so the density never falls below {@code ρg} and the
 * step's air does not dilute it (it once did, and slowed the settling); what settles leaves at the mixture's speed and
 * temperature after the air. The drag is implicit and never reverses the motion. The air is taken in at the step's start
 * state (explicit).
 */
public final class DiluteLayer {
    /**
     * Kelfoun et al. 2017's fit to Merapi 26 October 2010 (Table 1, read), one calibration (flag): turbulent drag a2,
     * entrainment a3 (kg s² m⁻⁵) and the density ρm of the mixture leaving the dense layer (kg/m³). Fitted with T₀ 5 kPa
     * at ρd 1600 and a1 0.01 ({@link DenseLayer#RETARDING_STRESS_PA}, {@link DenseLayer#FITTED_DENSITY},
     * {@link DenseLayer#VELOCITY_COEFF}), ρp 2400, ρg 0.64, dp 0.25 mm and their settling drag Cd 32 ({@link #SETTLING_DRAG}).
     * The 5 November fit (a2 0.3, a3 6.6e-4, Cd 25, ρm 8, T₀ 2.5 kPa) is the other; the paper knows no physical cause for the
     * difference.
     *
     * <p>They fitted a surge with no air taken in, isothermal, of one size settling at about 0.15 m/s. Here the surge takes in
     * air (Dellino et al. 2019), heats it, and settles size classes at their terminal speeds. What of the set still holds:
     * <ul>
     * <li>a3 sets a mass flux, kg per m² and s, whatever the densities: it holds as it is. It was fitted to the mass of the
     *     surge deposits, which then settled slowly and far; with terminal speeds the coarse classes settle sooner (flag).</li>
     * <li>ρm holds as the volume the risen mixture takes; air is taken in on top of it here, which Kelfoun's ρm stood for
     *     too (his gas "from the concentrated flow or from entrainment and heating of the atmosphere"), so part of the air
     *     is counted twice (flag).</li>
     * <li>a2 was fitted with no air; the air taken in at rest brakes the surge as well, so part of the braking is counted
     *     twice (flag).</li>
     * <li>Cd 32 does not hold: they say it may hide a density gradient, particle interactions or rising gas (thermal
     *     buoyancy, air ingestion and heating), which the solver now has in part; it settles each class at its terminal
     *     speed instead.</li>
     * </ul>
     * The three stay Kelfoun's 26 October values and are marked verify (owner decision of 2026-12-16): refitting them
     * with the air taken in needs the Merapi elevation model and its deposit maps.
     */
    public static final double SURGE_DRAG = 0.05, ENTRAINMENT = 7e-4, MIXTURE_DENSITY = 3;
    /**
     * Kelfoun et al. 2017's fitted settling drag for eq. 14 ({@link #settlingSpeed}): far above a grain's 0.47–2, it may hide
     * a density gradient, particle interactions or rising gas (their words). Kept only for that formula, which the reference
     * cases of the Merapi fit use; the solver settles each class at its terminal velocity ({@link #terminalSpeed}). In eq. 14
     * only dp / Cd acts (Kelfoun 2017, Table 1 caption: its dp are for Cd 1). So the Merapi pair, 0.25 mm with Cd 32, is
     * 7.8 µm at Cd 1, and the two-layer paper's synthetic runs (0.0625 mm at Cd 1) are 2 mm at Cd 32: a size and Cd taken
     * from one set go together.
     */
    public static final double SETTLING_DRAG = 32;
    /** The clasts' drag coefficient where none is given: the settings' default {@code clast.drag}. */
    public static final double DEFAULT_DRAG = new me.alex4386.typhon.core.physics.ConduitConfig().clastDragCoefficient;
    /**
     * Particle diameter (m) where no sizes are given: Kelfoun et al. 2017's 0.25 mm from the field (the mean median of the
     * 5 November surge deposits), one class (flag). A real size, so it settles at its terminal speed with the clasts' own
     * drag, not with the fit's Cd 32.
     */
    public static final double FITTED_DIAMETER_M = 0.25e-3;
    /**
     * Classes finer than this (m) rise with a cloud that lifts off; coarser ones fall out of it. 90 µm: co-PDC deposits
     * have medians of 3.5–6 φ (90–16 µm) and particles coarser than about 90 µm are not preferentially lofted (Engwell &amp;
     * Eychenne 2016, read); Neri et al. 2003 (read) find about 30 % of their 32 µm class in the phoenix column, 3–5 % of
     * 95 µm and none at 190 µm and above; Neri et al. 2002 (read) almost only 30 µm grains in it. Flagged chosen: the
     * field's cut, not a rise speed solved here. Kept so (owner decision of 2026-12-16); to revisit with a criterion on
     * the rising cloud's speed against each class's settling speed.
     */
    public static final double LOFT_CUT_M = 90e-6;
    /**
     * Air entrainment E = 0.21 Ri0^−1.1 (Dellino et al. 2019 eq. 11, read): a least-squares fit to 20 stations of six
     * large-scale runs of non-Boussinesq gas-particle currents (1.5–12.8 kg/m³, up to 11.9 m/s, Re above 1e5). Close to
     * Ancey 2004's law for powder-snow avalanches above Ri0 1 (E = 0.2 / Ri0).
     */
    public static final double AIR_ENTRAINMENT = 0.21, AIR_ENTRAINMENT_POWER = -1.1;
    /**
     * The overall Richardson number's range the law was verified over (Dellino et al. 2019): Ri0 is held within it (flag),
     * so the fit gives E within 0.030–0.96.
     */
    public static final double RI_MIN = 0.25, RI_MAX = 5.95;
    /**
     * The largest E measured (Dellino et al. 2019: 0.01–0.67): E is held at or below it (flag). The fit's 0.96 at Ri0 0.25
     * lies above every station; it is reached where the collapse enters thin and fast on the ring.
     */
    public static final double AIR_ENTRAINMENT_MAX = 0.67;

    /** The surge's constants: drag a2, entrainment a3 (kg s² m⁻⁵), mixture density ρm (kg/m³). */
    public record Params(double surgeDrag, double entrainment, double mixtureDensity) {
        public static final Params MERAPI_26_OCTOBER = new Params(SURGE_DRAG, ENTRAINMENT, MIXTURE_DENSITY);

        public Params {
            if (!(surgeDrag >= 0) || !(entrainment >= 0) || !(mixtureDensity > 0)) throw new IllegalArgumentException("bad surge constants");
        }
    }

    /**
     * The clasts' size classes, finest first: each class's diameter (m) and its share of the clasts (sums to 1), and the
     * clasts' drag coefficient for the Newton regime (the column's {@code clast.drag}). The same classes in the surge's
     * source and the dense layer's.
     */
    public record Grains(double[] diameterM, double[] share, double dragCoefficient) {
        public Grains {
            if (diameterM == null || share == null || diameterM.length < 1 || share.length != diameterM.length || !(dragCoefficient > 0))
                throw new IllegalArgumentException("bad grains");
            double sum = 0;
            for (int k = 0; k < diameterM.length; k++) {
                if (!(diameterM[k] > 0) || !(share[k] >= 0) || (k > 0 && !(diameterM[k] > diameterM[k - 1])))
                    throw new IllegalArgumentException("bad grains");
                sum += share[k];
            }
            if (Math.abs(sum - 1) > 1e-9) throw new IllegalArgumentException("grain shares sum to " + sum);
        }

        /** One class. */
        public static Grains one(double diameterM, double dragCoefficient) {
            return new Grains(new double[] {diameterM}, new double[] {1}, dragCoefficient);
        }

        public int count() {
            return diameterM.length;
        }

        /** Whether class {@code k} rises with a cloud that lifts off: finer than {@link #LOFT_CUT_M}. */
        public boolean lofts(int k) {
            return diameterM[k] < LOFT_CUT_M;
        }

        /** The share-weighted diameter (m) of the classes that loft; NaN where none does. */
        public double loftingDiameterM() {
            double s = 0, sd = 0;
            for (int k = 0; k < count(); k++) {
                if (!lofts(k)) continue;
                s += share[k];
                sd += share[k] * diameterM[k];
            }
            return s > 0 ? sd / s : Double.NaN;
        }
    }

    /**
     * Terminal velocity (m/s) of a clast of {@code diameterM} in gas of {@code gasDensity} and {@code gasViscosity}: the
     * slowest of Stokes's {@code (ρp − ρg) g d² / (18 μ)}, the intermediate law {@code d (4 g² (ρp − ρg)² / (225 μ ρg))^⅓}
     * (Bonadonna et al. 1998 eq. 3, as {@code TephraFall}) and Newton's {@code √(4 (ρp − ρg) g d / (3 Cd ρg))} (Doyle et al.
     * 2010 eq. 1, read; Cd 1 there after Woods &amp; Bursik 1991). Each law overestimates outside its regime, so the slowest
     * holds. Doyle et al. used the Newton law alone, a high-Reynolds speed; for 30 µm ash it is 40 times the Stokes speed.
     * 0 where the clasts are not denser than the gas.
     */
    public static double terminalSpeed(double particleDensity, double gasDensity, double gasViscosity, double diameterM, double cd) {
        double rel = particleDensity - gasDensity;
        if (!(rel > 0) || !(gasDensity > 0) || !(gasViscosity > 0)) return 0;
        return terminalSpeed(rel, gasDensity, gasViscosity, diameterM, cd, intermediateRoot(rel, gasDensity, gasViscosity));
    }

    /** The intermediate law's root (4 g² (ρp − ρg)² / (225 μ ρg))^⅓, the same for every size in one gas. */
    private static double intermediateRoot(double rel, double gasDensity, double gasViscosity) {
        double g = DenseLayer.G;
        return Math.cbrt(4 * g * g * rel * rel / (225 * gasViscosity * gasDensity));
    }

    /** {@link #terminalSpeed} with ρp − ρg {@code rel} &gt; 0 and the intermediate law's root worked out. */
    private static double terminalSpeed(double rel, double gasDensity, double gasViscosity, double diameterM, double cd, double root) {
        double g = DenseLayer.G;
        double stokes = rel * g * diameterM * diameterM / (18 * gasViscosity);
        double intermediate = diameterM * root;
        double newton = Math.sqrt(4 * rel * g * diameterM / (3 * cd * gasDensity));
        return Math.min(stokes, Math.min(intermediate, newton));
    }

    /** Dynamic viscosity (Pa s) of the surge's gas at a temperature (K): air's, by Sutherland's law (flag: the gas taken as air). */
    public static double gasViscosity(double temperatureK) {
        return me.alex4386.typhon.core.physics.TephraFall.airViscosity(temperatureK);
    }

    /** Mass flux from the dense layer into the surge, φm = a3 |u|³ (kg m⁻² s⁻¹; Kelfoun 2017 eq. 10). */
    public static double entrainmentFlux(double a3, double u) {
        double s = Math.abs(u);
        return a3 * s * s * s;
    }

    /**
     * Kelfoun 2017 eq. 14's settling speed w_sed = √(4 (ρp − ρs) g dp / (3 Cd ρs)) (m/s), with the surge's density under the
     * root; 0 where the grains are not denser. Not the solver's ({@link #terminalSpeed}): kept for the reference cases
     * worked with Kelfoun's fitted Cd.
     */
    public static double settlingSpeed(double particleDensity, double surgeDensity, double diameterM, double cd) {
        if (!(surgeDensity > 0) || !(particleDensity > surgeDensity)) return 0;
        return Math.sqrt(4 * (particleDensity - surgeDensity) * DenseLayer.G * diameterM / (3 * cd * surgeDensity));
    }

    /** Mass flux settling out of the surge, φs = (ρs − ρg) w_sed (kg m⁻² s⁻¹; Kelfoun 2017 eq. 17). */
    public static double settlingFlux(double surgeDensity, double gasDensity, double settlingSpeed) {
        return Math.max(0, surgeDensity - gasDensity) * settlingSpeed;
    }

    /**
     * Density of the surge's gas (kg/m³): air's molar mass at the current's temperature and the air's pressure (flag:
     * the column's mixture in thermal equilibrium, its gas taken as air; magmatic steam would make it lighter).
     */
    public static double gasDensity(double temperatureC, double pressurePa) {
        return pressurePa * GasSpecies.AIR_MOLAR_MASS / (Magma.GAS_CONSTANT * (temperatureC + 273.15));
    }

    /**
     * The overall Richardson number Ri0 = g′ hs cos α / v², g′ = g (ρs − ρa) / ρa (Dellino et al. 2019 eq. 3: the
     * reduced gravity over the air's density, not the mixture's); infinite where the surge does not move.
     */
    public static double richardson(double surgeDensity, double airDensity, double thicknessM, double cosA, double speed) {
        double v2 = speed * speed;
        double num = DenseLayer.G * (surgeDensity - airDensity) / airDensity * thicknessM * cosA;
        return v2 > 0 ? num / v2 : Double.POSITIVE_INFINITY;
    }

    /**
     * The entrainment coefficient E = 0.21 Ri0^−1.1, Ri0 held within 0.25–5.95 (Dellino et al. 2019 eq. 11), E at most the
     * measured 0.67.
     */
    public static double airEntrainment(double richardson) {
        return Math.min(AIR_ENTRAINMENT_MAX, AIR_ENTRAINMENT * Math.pow(Math.clamp(richardson, RI_MIN, RI_MAX), AIR_ENTRAINMENT_POWER));
    }

    /** Air density (kg/m³) of the ICAO standard atmosphere at each height (m above the datum). */
    public static float[] standardAir(float[] heightM) {
        return standard(heightM, 2);
    }

    /** Air temperature (K) of the ICAO standard atmosphere at each height (m above the datum). */
    public static float[] standardAirTemperature(float[] heightM) {
        return standard(heightM, 0);
    }

    private static float[] standard(float[] heightM, int at) {
        float[] v = new float[heightM.length];
        double[] out = new double[5];
        for (int c = 0; c < heightM.length; c++) {
            Column.Air.STANDARD.at(heightM[c], out);
            v[c] = (float) out[at];
        }
        return v;
    }

    /** Air pressure (Pa) of the ICAO standard atmosphere at a height (m above the datum). */
    public static double standardPressure(double heightM) {
        double[] out = new double[5];
        Column.Air.STANDARD.at(heightM, out);
        return out[1];
    }

    /**
     * The surge's inputs.
     *
     * @param airDensity air density over each cell (kg/m³)
     * @param airTemperatureK air temperature over each cell (K)
     * @param sourceKgPerS surge entering on the dense layer's ring over its phase (kg/s of the mixture)
     * @param sourceDensity its density (kg/m³)
     * @param entrySpeedMPerS its speed at entry, outward from the ring's centre
     * @param sourceC its temperature (°C)
     * @param particleDensity ρp (kg/m³)
     * @param grains the clasts' size classes, of the surge's source and of the dense layer's
     * @param particleHeat the clasts' specific heat (J/kg/K)
     * @param sourceCarriedShare share of the source's mass that is not clasts and never settles (0 to 1)
     * @param carriedHeat the carried mass's specific heat (J/kg/K)
     */
    public record Input(float[] airDensity, float[] airTemperatureK, double sourceKgPerS, double sourceDensity, double entrySpeedMPerS,
                        double sourceC, double particleDensity, Grains grains, double particleHeat, Params params,
                        double sourceCarriedShare, double carriedHeat) {
        public Input {
            if (airDensity == null || airTemperatureK == null || airTemperatureK.length != airDensity.length || !(sourceKgPerS >= 0)
                    || !(entrySpeedMPerS >= 0) || !(sourceC > -273.15) || !(particleDensity > 0) || grains == null
                    || !(particleHeat > 0) || params == null || (sourceKgPerS > 0 && !(sourceDensity > 0))
                    || !(sourceCarriedShare >= 0 && sourceCarriedShare <= 1) || !(carriedHeat > 0))
                throw new IllegalArgumentException("bad surge input");
        }

        /** Clasts of one size, {@code particleDiameterM} (m), with the settings' default drag coefficient. */
        public Input(float[] airDensity, float[] airTemperatureK, double sourceKgPerS, double sourceDensity, double entrySpeedMPerS,
                     double sourceC, double particleDensity, double particleDiameterM, double particleHeat, Params params,
                     double sourceCarriedShare, double carriedHeat) {
            this(airDensity, airTemperatureK, sourceKgPerS, sourceDensity, entrySpeedMPerS, sourceC, particleDensity,
                    Grains.one(particleDiameterM, DEFAULT_DRAG), particleHeat, params, sourceCarriedShare, carriedHeat);
        }

        /** The gas's density (kg/m³) over a cell at a temperature (K): the air's at that temperature, ρa Ta / T. */
        public double gasDensity(int cell, double temperatureK) {
            return airDensity[cell] * airTemperatureK[cell] / temperatureK;
        }
    }

    // ---- state, stepped by DenseLayer.solve ----

    final int nx, nz, n;
    final double dx;
    final Input in;
    /**
     * Thickness (m), mass per area ρs hs (kg/m²), momentum per area (kg m⁻¹ s⁻¹), carried mass per area (kg/m²), of it the
     * air taken in on the way (kg/m²), heat per area Σ m c T (J/m², T in K).
     */
    final double[] hs, m, px, pz, g, a, q;
    /**
     * Clasts per area (kg/m²) of each size class but the coarsest, by class; the coarsest holds the rest of the clasts
     * ({@code m − g} less these).
     */
    final double[][] sk;
    /**
     * The dense layer's thickness (m) of each size class but the coarsest, by class, as {@link #sk}: held here, where the
     * exchange takes and gives it; {@link DenseLayer#solve} moves it with the dense layer's flux.
     */
    final double[][] dk;
    /** The quantities that move at their share of the mass flux: g, a, q, then {@link #sk}; and their changes over a step. */
    private final double[][] traced, dTraced;
    private final double[] dhs, dm, dpx, dpz;
    /** Clasts settled per area (kg/m²) and their heat Σ m T (kg K / m²), per cell. */
    final double[] settledKg, settledKgK;
    /** Carried mass that left the domain (kg). */
    double carriedLeftKg;
    /** Air taken in (kg). */
    double entrainedKg;
    /** Slope of the ground plus the dense layer: sin α per axis, cos α of the steepest. */
    private final double[] sx, sz, cosA;
    /**
     * Each cell's {@link #pressure} and {@link #wave} (0 where it holds no surge), as {@link #maxSpeed} worked them out
     * for the step that follows: each face of the step reads them, rather than work them out four times a cell.
     */
    private final double[] pressureOf, waveOf;
    private final double a2, a3, rhoM, cd, rhoP, cpP, cpC, denseK, sourceK;
    /** Size classes: count, diameters (m), source shares, whether each lofts. */
    final int classes;
    private final double[] diam, shareOf;
    private final boolean[] loftsK;
    /** Each lane's scratch ({@link Lanes}): one thread works a lane at a time. */
    private final Lane[] lanes;

    /**
     * A lane's scratch: a face's two physical fluxes and its traced fluxes, per class what settles and what rises over a step
     * (kg/m²), a suspension's settling; and what the rows it works add up (the caller takes them row by row).
     */
    static final class Lane {
        final double[] fl = new double[4], fr = new double[4], tr, settling, rising, suspension = new double[2];
        /** Air taken in (kg) and carried mass that left the domain (kg), since the row began. */
        double entrained, carriedLeft;

        Lane(int traced, int classes) {
            tr = new double[traced];
            settling = new double[classes];
            rising = new double[classes];
        }
    }

    /** The surge over a grid; {@code denseC} is the dense layer's temperature (°C), that of what rises from it. One lane. */
    DiluteLayer(int nx, int nz, double dx, Input in, double denseC) {
        this(nx, nz, dx, in, denseC, 1);
    }

    /** As {@link #DiluteLayer(int, int, double, Input, double)}, with scratch for {@code lanes} lanes. */
    DiluteLayer(int nx, int nz, double dx, Input in, double denseC, int lanes) {
        this.nx = nx;
        this.nz = nz;
        this.n = nx * nz;
        this.dx = dx;
        this.in = in;
        if (in.airDensity.length != n) throw new IllegalArgumentException("air and grid disagree");
        hs = new double[n];
        m = new double[n];
        px = new double[n];
        pz = new double[n];
        g = new double[n];
        a = new double[n];
        q = new double[n];
        Grains gr = in.grains;
        classes = gr.count();
        diam = gr.diameterM().clone();
        shareOf = gr.share().clone();
        loftsK = new boolean[classes];
        for (int k = 0; k < classes; k++) loftsK[k] = gr.lofts(k);
        sk = new double[classes - 1][n];
        dk = new double[classes - 1][n];
        traced = new double[3 + classes - 1][];
        dTraced = new double[traced.length][];
        traced[0] = g;
        traced[1] = a;
        traced[2] = q;
        for (int k = 0; k < classes - 1; k++) traced[3 + k] = sk[k];
        for (int t = 0; t < traced.length; t++) dTraced[t] = new double[n];
        dhs = new double[n];
        dm = new double[n];
        dpx = new double[n];
        dpz = new double[n];
        settledKg = new double[n];
        settledKgK = new double[n];
        sx = new double[n];
        sz = new double[n];
        cosA = new double[n];
        pressureOf = new double[n];
        waveOf = new double[n];
        a2 = in.params.surgeDrag();
        a3 = in.params.entrainment();
        rhoM = in.params.mixtureDensity();
        cd = gr.dragCoefficient();
        rhoP = in.particleDensity;
        cpP = in.particleHeat;
        cpC = in.carriedHeat;
        denseK = denseC + 273.15;
        sourceK = in.sourceC + 273.15;
        this.lanes = new Lane[Math.max(1, lanes)];
        for (int l = 0; l < this.lanes.length; l++) this.lanes[l] = new Lane(traced.length, classes);
    }

    /** Lane {@code l}'s scratch. */
    Lane lane(int l) {
        return lanes[l];
    }

    /** Whether a cell holds anything of the surge, or of the dense layer's classes held here. */
    boolean holds(int c) {
        if (hs[c] != 0 || m[c] != 0 || px[c] != 0 || pz[c] != 0 || g[c] != 0 || a[c] != 0 || q[c] != 0) return true;
        for (int k = 0; k < classes - 1; k++) if (sk[k][c] != 0 || dk[k][c] != 0) return true;
        return false;
    }

    /** Clasts of class {@code k} in a cell (kg/m²); the coarsest class holds what the others do not. */
    double classKg(int c, int k) {
        if (k < classes - 1) return Math.max(0, sk[k][c]);
        double rest = m[c] - g[c];
        for (int j = 0; j < classes - 1; j++) rest -= sk[j][c];
        return Math.max(0, rest);
    }

    /** The dense layer's thickness (m) of class {@code k} in a cell of thickness {@code h}; the coarsest holds the rest. */
    private double denseClass(int c, int k, double h) {
        if (k < classes - 1) return Math.max(0, dk[k][c]);
        double rest = h;
        for (int j = 0; j < classes - 1; j++) rest -= dk[j][c];
        return Math.max(0, rest);
    }

    /** Heat capacity per area (J m⁻² K⁻¹): clasts, the carried mass, the air taken in. */
    private double capacity(int c) {
        return Math.max(0, m[c] - g[c]) * cpP + Math.max(0, g[c] - a[c]) * cpC + a[c] * Column.C_AIR;
    }

    /** The cell's temperature (K); the source's where it holds no heat. */
    double temperatureK(int c) {
        double cap = capacity(c);
        return cap > 0 && q[c] > 0 ? q[c] / cap : sourceK;
    }

    /** The mass-weighted temperature (K) of the clasts that settled in a cell; the source's where none did. */
    double settledK(int c) {
        return settledKg[c] > 0 ? settledKgK[c] / settledKg[c] : sourceK;
    }

    /**
     * The suspension's settling in a cell now: the clast-mass-weighted terminal velocity (m/s) and diameter (m) of its
     * classes at its gas, into {@code out[0]} and {@code out[1]}; 0 where it holds no clasts.
     */
    void suspension(int c, double[] out) {
        double tk = temperatureK(c), rhoG = in.gasDensity(c, tk), mu = gasViscosity(tk), kg = 0, w = 0, d = 0, rel = rhoP - rhoG;
        boolean falls = rel > 0 && rhoG > 0 && mu > 0;
        double root = falls ? intermediateRoot(rel, rhoG, mu) : 0;
        for (int k = 0; k < classes; k++) {
            double mk = classKg(c, k);
            if (!(mk > 0)) continue;
            kg += mk;
            w += mk * (falls ? terminalSpeed(rel, rhoG, mu, diam[k], cd, root) : 0);
            d += mk * diam[k];
        }
        out[0] = kg > 0 ? w / kg : 0;
        out[1] = kg > 0 ? d / kg : 0;
    }

    /** Fastest signal (m/s) over the whole grid, as {@link #maxSpeed(float[], double[], DenseLayer.Box)}. */
    double maxSpeed(float[] ground, double[] h) {
        DenseLayer.Box all = new DenseLayer.Box(nx, nz);
        all.include(0, 0);
        all.include(nx - 1, nz - 1);
        return maxSpeed(ground, h, all);
    }

    /** Fastest signal (m/s) in a box: |v| + √(g′ hs cos α), g′ = g (ρs − ρa) / ρs. Takes the surface slope there first. */
    double maxSpeed(float[] ground, double[] h, DenseLayer.Box b) {
        double s = 0;
        for (int k = b.k0; k <= b.k1; k++) s = Math.max(s, maxSpeedRow(ground, h, b, k));
        return s;
    }

    /** {@link #maxSpeed(float[], double[], DenseLayer.Box)} of row {@code k} of a box; writes only that row's cells. */
    double maxSpeedRow(float[] ground, double[] h, DenseLayer.Box b, int k) {
        surface(ground, h, b, k);
        double s = 0;
        for (int c = b.i0 + k * nx, end = b.i1 + k * nx; c <= end; c++) {
            pressureOf[c] = pressure(c);
            if (!(hs[c] > 0) || !(m[c] > 0)) {
                waveOf[c] = 0;
                continue;
            }
            waveOf[c] = wave(c);
            double v = hs[c] < DenseLayer.MIN_FLOWING_M ? 0 : Math.hypot(px[c], pz[c]) / m[c];
            s = Math.max(s, v + waveOf[c]);
        }
        return s;
    }

    /** √(g′ hs cos α) of a cell. */
    private double wave(int c) {
        double rho = m[c] / hs[c], excess = Math.max(0, rho - in.airDensity[c]);
        return Math.sqrt(DenseLayer.G * excess / rho * hs[c] * cosA[c]);
    }

    /**
     * Slope of ground + dense thickness in row {@code k} of a box, central differences (one-sided at the edges), as the
     * dense layer's ground slope.
     */
    private void surface(float[] ground, double[] h, DenseLayer.Box b, int k) {
        for (int i = b.i0; i <= b.i1; i++) {
            int c = i + k * nx;
            int e = i < nx - 1 ? c + 1 : c, w = i > 0 ? c - 1 : c, s = k < nz - 1 ? c + nx : c, nn = k > 0 ? c - nx : c;
            double gx = nx == 1 ? 0 : ((ground[e] + h[e]) - (ground[w] + h[w])) / (dx * ((i < nx - 1 ? 1 : 0) + (i > 0 ? 1 : 0)));
            double gz = nz == 1 ? 0 : ((ground[s] + h[s]) - (ground[nn] + h[nn])) / (dx * ((k < nz - 1 ? 1 : 0) + (k > 0 ? 1 : 0)));
            double norm = Math.sqrt(1 + gx * gx + gz * gz);
            sx[c] = gx / norm;
            sz[c] = gz / norm;
            cosA[c] = 1 / norm;
        }
    }

    /*
     * One explicit Rusanov step of the surge over dt in a box (DenseLayer.Box: all the surge is inside it, a cell from its
     * edges) with the slopes, pressures and waves maxSpeed took, in four parts that DenseLayer.solve runs in order, each
     * over rows or columns on several threads: clearRow and facesX per row, facesZ per column, then updateRow per row.
     * A face of a row changes only that row's cells, a face of a column only that column's; so each cell takes its
     * changes in the same order whatever thread works it.
     */

    /** Zeroes row {@code k}'s changes in a box, before its faces. */
    void clearRow(DenseLayer.Box b, int k) {
        int from = b.i0 + k * nx, to = b.i1 + 1 + k * nx;
        java.util.Arrays.fill(dhs, from, to, 0);
        java.util.Arrays.fill(dm, from, to, 0);
        java.util.Arrays.fill(dpx, from, to, 0);
        java.util.Arrays.fill(dpz, from, to, 0);
        for (double[] d : dTraced) java.util.Arrays.fill(d, from, to, 0);
    }

    /** The x faces of row {@code k}, west edge to east edge; returns the mass that left the domain by them (kg). */
    double facesX(DenseLayer.Box b, int k, double dt, Lane l) {
        double left = 0;
        int row = k * nx;
        for (int f = b.faceX0(), fEnd = b.faceX1(); f <= fEnd; f++) {
            int lc = f > 0 ? row + f - 1 : -1, rc = f < nx ? row + f : -1;
            left += face(lc, rc, px, pz, dpx, dpz, dt, l);
        }
        return left;
    }

    /** The z faces of column {@code i}, north edge to south edge (the normal is z, the tangent x); as {@link #facesX}. */
    double facesZ(DenseLayer.Box b, int i, double dt, Lane l) {
        double left = 0;
        for (int f = b.faceZ0(), fEnd = b.faceZ1(); f <= fEnd; f++) {
            int lc = f > 0 ? i + (f - 1) * nx : -1, rc = f < nz ? i + f * nx : -1;
            left += face(lc, rc, pz, px, dpz, dpx, dt, l);
        }
        return left;
    }

    /** Row {@code k}'s slope term (ρs − ρa) g hs sin α, from the old state, then its update over {@code dt}. */
    void updateRow(DenseLayer.Box b, int k, double dt) {
        int from = b.i0 + k * nx, end = b.i1 + k * nx;
        for (int c = from; c <= end; c++) {
            if (!(hs[c] > 0) || !(m[c] > 0)) continue;
            double excess = Math.max(0, m[c] - in.airDensity[c] * hs[c]); // (ρs − ρa) hs
            dpx[c] -= dx * DenseLayer.G * excess * sx[c];
            dpz[c] -= dx * DenseLayer.G * excess * sz[c];
        }
        double r = dt / dx;
        for (int c = from; c <= end; c++) {
            hs[c] += r * dhs[c];
            m[c] += r * dm[c];
            px[c] += r * dpx[c];
            pz[c] += r * dpz[c];
        }
        for (int t = 0; t < traced.length; t++) {
            double[] v = traced[t], d = dTraced[t];
            for (int c = from; c <= end; c++) v[c] += r * d[c];
        }
    }

    /**
     * One face's Rusanov flux along the normal {@code pn} (tangent {@code pt}); returns the mass that left by it (kg). The
     * carried mass, the air, the heat and the classes move with the mass flux, each at its share of its cell's mass
     * (the lane's {@code tr} holds their fluxes); the carried mass that left goes to the lane's {@link Lane#carriedLeft}.
     */
    private double face(int lc, int rc, double[] pn, double[] pt, double[] dpn, double[] dpt, double dt, Lane l) {
        double[] fl = l.fl, fr = l.fr, tr = l.tr;
        double fh, fm, fn, ft, left = 0;
        int nt = traced.length;
        if (lc >= 0 && rc >= 0) {
            boolean le = hs[lc] == 0 && m[lc] == 0, re = hs[rc] == 0 && m[rc] == 0;
            if (le && re) return 0;
            flux(lc, pn[lc], pt[lc], fl);
            flux(rc, pn[rc], pt[rc], fr);
            double s = Math.max(speed(lc, pn[lc]), speed(rc, pn[rc]));
            fh = 0.5 * (fl[0] + fr[0]) - 0.5 * s * (hs[rc] - hs[lc]);
            fm = 0.5 * (fl[1] + fr[1]) - 0.5 * s * (m[rc] - m[lc]);
            fn = 0.5 * (fl[2] + fr[2]) - 0.5 * s * (pn[rc] - pn[lc]);
            ft = 0.5 * (fl[3] + fr[3]) - 0.5 * s * (pt[rc] - pt[lc]);
            for (int t = 0; t < nt; t++) {
                double[] v = traced[t];
                tr[t] = 0.5 * (fl[1] * share(v, lc) + fr[1] * share(v, rc)) - 0.5 * s * (v[rc] - v[lc]);
            }
        } else {
            int c = lc >= 0 ? lc : rc;
            if (hs[c] == 0 && m[c] == 0) return 0;
            double out = lc >= 0 ? pn[c] : -pn[c]; // outward normal momentum
            flux(c, pn[c], pt[c], fl);
            if (out > 0 && fl[1] != 0) {
                fh = fl[0];
                fm = fl[1];
                fn = fl[2];
                ft = fl[3];
                for (int t = 0; t < nt; t++) tr[t] = fm * share(traced[t], c);
                left = Math.abs(fm) * dt * dx;
                l.carriedLeft += Math.abs(tr[0]) * dt * dx;
            } else {
                fh = 0;
                fm = 0;
                fn = pressureOf[c]; // a wall: the pressure only
                ft = 0;
                for (int t = 0; t < nt; t++) tr[t] = 0;
            }
        }
        if (lc >= 0) {
            dhs[lc] -= fh;
            dm[lc] -= fm;
            dpn[lc] -= fn;
            dpt[lc] -= ft;
            for (int t = 0; t < nt; t++) dTraced[t][lc] -= tr[t];
        }
        if (rc >= 0) {
            dhs[rc] += fh;
            dm[rc] += fm;
            dpn[rc] += fn;
            dpt[rc] += ft;
            for (int t = 0; t < nt; t++) dTraced[t][rc] += tr[t];
        }
        return left;
    }

    /** A traced quantity's share of a cell's mass, for its flux. */
    private double share(double[] of, int c) {
        return m[c] > 0 ? of[c] / m[c] : 0;
    }

    /** Physical flux along a face's normal: thickness, mass, normal momentum (with the pressure), tangential momentum. */
    private void flux(int c, double qn, double qt, double[] out) {
        double h = hs[c], mass = m[c], pressure = pressureOf[c];
        if (h < DenseLayer.MIN_FLOWING_M || !(mass > 0)) {
            out[0] = 0;
            out[1] = 0;
            out[2] = pressure;
            out[3] = 0;
            return;
        }
        double vn = qn / mass;
        out[0] = h * vn;
        out[1] = qn;
        out[2] = qn * vn + pressure;
        out[3] = qt * vn;
    }

    /** ½ (ρs − ρa) g cos α hs² of a cell. */
    private double pressure(int c) {
        double h = hs[c];
        return h > 0 ? 0.5 * DenseLayer.G * cosA[c] * Math.max(0, m[c] - in.airDensity[c] * h) * h : 0;
    }

    /** Largest signal speed along a face's normal. */
    private double speed(int c, double qn) {
        if (!(hs[c] > 0) || !(m[c] > 0)) return 0;
        return (hs[c] < DenseLayer.MIN_FLOWING_M ? 0 : Math.abs(qn / m[c])) + waveOf[c];
    }

    /**
     * Adds a source over {@code dt}: mass {@code kgPerM2} per area at {@code density}, moving at (vx, vz), {@code carried}
     * of it no clasts, the clasts in the source's classes, at the source's temperature.
     */
    void add(int c, double kgPerM2, double density, double vx, double vz, double carried) {
        hs[c] += kgPerM2 / density;
        m[c] += kgPerM2;
        g[c] += kgPerM2 * carried;
        for (int k = 0; k < classes - 1; k++) sk[k][c] += kgPerM2 * (1 - carried) * shareOf[k];
        px[c] += kgPerM2 * vx;
        pz[c] += kgPerM2 * vz;
        q[c] += kgPerM2 * ((1 - carried) * cpP + carried * cpC) * sourceK;
    }

    /** Adds the dense layer's source of thickness {@code add} (m) in a cell to its classes, in the source's shares. */
    void addDense(int c, double add) {
        for (int k = 0; k < classes - 1; k++) dk[k][c] += add * shareOf[k];
    }

    /**
     * Trades mass with the dense layer in cell {@code c} over {@code dt} and takes in air. First φm rises from a moving dense
     * layer (thickness {@code h}, momentum {@code q}, traced surge part {@code tr}, density {@code rhoD}) at the dense layer's
     * temperature, in the classes it has there. Then what settles is worked out, before this step's air comes in: each
     * class's share of the excess density {@code ρs − ρg} falls at its terminal velocity through the thickness, exactly over
     * the step. Then E |v| of air, from the step's start state, comes in at the air's temperature and mixes to one
     * temperature, the gas's volume following it. Last what settles leaves with the mixture's momentum and temperature.
     * Arrays of the dense layer, and {@link #dk}, are changed in place. Lane 0's scratch.
     */
    void exchange(int c, double dt, double[] h, double[] qx, double[] qz, double[] tr, double rhoD) {
        Lane l = lanes[0];
        l.entrained = 0;
        exchange(c, dt, h, qx, qz, tr, rhoD, l);
        entrainedKg += l.entrained;
    }

    /** {@link #exchange(int, double, double[], double[], double[], double[], double)} with a lane's scratch; the air taken in goes to {@link Lane#entrained}. */
    void exchange(int c, double dt, double[] h, double[] qx, double[] qz, double[] tr, double rhoD, Lane l) {
        exchange(c, dt, h, qx, qz, tr, null, rhoD, l);
    }

    /**
     * {@link #exchange(int, double, double[], double[], double[], double[], double, Lane)}, with the dense layer's cooling by
     * melt ({@code cool}, products plan P26c; null: none) traced as {@code tr} is: what rises takes its share.
     */
    void exchange(int c, double dt, double[] h, double[] qx, double[] qz, double[] tr, double[] cool, double rhoD, Lane l) {
        double[] rising = l.rising, settling = l.settling;
        double hs0 = hs[c], m0 = m[c];
        // air at the top: E |v| over the step at the step's start state, where the surge moves and is denser than the air
        double airM3 = 0;
        if (hs0 >= DenseLayer.MIN_FLOWING_M && m0 > 0) {
            double rho = m0 / hs0, rhoA = in.airDensity[c];
            double v = Math.hypot(px[c], pz[c]) / m0;
            if (rho > rhoA && v > 0) airM3 = airEntrainment(richardson(rho, rhoA, hs0, cosA[c], v)) * v * dt;
        }
        // what rises from a moving dense layer: its clasts, and a gas volume to the mixture density ρm, at its temperature
        double hc = h[c];
        if (a3 > 0 && hc >= DenseLayer.MIN_FLOWING_M && (qx[c] != 0 || qz[c] != 0)) {
            double riseUx = qx[c] / hc, riseUz = qz[c] / hc;
            double riseKg = Math.min(entrainmentFlux(a3, Math.hypot(riseUx, riseUz)) * dt, rhoD * hc);
            double keep = 1 - riseKg / (rhoD * hc);
            for (int k = 0; k < classes - 1; k++) {
                rising[k] = riseKg * denseClass(c, k, hc) / hc;
                dk[k][c] *= keep;
            }
            h[c] = hc * keep;
            qx[c] *= keep;
            qz[c] *= keep;
            tr[c] *= keep;
            if (cool != null) cool[c] *= keep;
            if (riseKg > 0) {
                double risenGas = Math.max(0, riseKg / rhoM - riseKg / rhoP);
                mix(c, riseKg, 0, riseKg * cpP * denseK, risenGas, denseK);
                for (int k = 0; k < classes - 1; k++) sk[k][c] += rising[k];
                px[c] += riseKg * riseUx;
                pz[c] += riseKg * riseUz;
            }
        }
        // settling, over the suspension before this step's air dilutes it
        double settleKg = 0;
        double hs1 = hs[c], m1 = m[c], clasts = m1 - g[c];
        java.util.Arrays.fill(settling, 0);
        if (hs1 > 0 && clasts > 0) {
            double tk = temperatureK(c), rhoG = in.gasDensity(c, tk), excess = m1 - rhoG * hs1;
            if (excess > 0) {
                double mu = gasViscosity(tk), rel = rhoP - rhoG;
                boolean falls = rel > 0 && rhoG > 0 && mu > 0;
                double root = falls ? intermediateRoot(rel, rhoG, mu) : 0;
                for (int k = 0; k < classes; k++) {
                    double mk = classKg(c, k);
                    if (!(mk > 0)) continue;
                    double w = falls ? terminalSpeed(rel, rhoG, mu, diam[k], cd, root) : 0;
                    // d(excess_k)/dt = −excess_k w_k / hs over the step; only clasts settle, never more than the class holds
                    settling[k] = Math.min(excess * (mk / clasts) * -Math.expm1(-w * dt / hs1), mk);
                    settleKg += settling[k];
                }
            }
        }
        if (airM3 > 0) {
            double airK = in.airTemperatureK[c], airKg = in.airDensity[c] * airM3;
            mix(c, airKg, airKg, airKg * Column.C_AIR * airK, airM3, airK);
            a[c] += airKg;
            l.entrained += airKg * dx * dx;
        }
        if (settleKg > 0) toDense(c, settling, settleKg, h, qx, qz, tr, rhoD);
    }

    /**
     * Mixes {@code kg} (kg/m²) into a cell at rest, {@code carried} of it carried mass, bringing {@code heat} (J/m²) and a gas
     * volume {@code gasM3} (m³/m²) at {@code gasK}: one temperature after, the gas at the air's pressure, so each part's
     * volume scales with the mixture's temperature over its own.
     */
    private void mix(int c, double kg, double carried, double heat, double gasM3, double gasK) {
        double h0 = hs[c], m0 = m[c];
        boolean empty = !(m0 > 0) || !(capacity(c) > 0);
        double before = temperatureK(c);
        if (!empty && !(q[c] > 0)) q[c] = capacity(c) * before; // a cell given mass without heat is at the source's
        double gas = empty ? 0 : Math.max(0, h0 - Math.max(0, m0 - g[c]) / rhoP);
        q[c] += heat;
        m[c] += kg;
        g[c] += carried;
        double after = temperatureK(c);
        hs[c] = Math.max(0, m[c] - g[c]) / rhoP + (empty ? 0 : gas * after / before) + gasM3 * after / gasK;
    }

    /**
     * Moves {@code kgK[k]} (kg/m²) of each class, {@code kg} in all, from the surge into the dense layer of cell {@code c},
     * at the surge's speed and temperature: the surge's density falls, not its thickness; the dense layer thickens, traced.
     */
    private void toDense(int c, double[] kgK, double kg, double[] h, double[] qx, double[] qz, double[] tr, double rhoD) {
        double mc = m[c], tk = temperatureK(c);
        double vx = px[c] / mc, vz = pz[c] / mc;
        m[c] = mc - kg;
        px[c] -= kg * vx;
        pz[c] -= kg * vz;
        q[c] = Math.max(0, q[c] - kg * cpP * tk);
        for (int k = 0; k < classes - 1; k++) {
            sk[k][c] = Math.max(0, sk[k][c] - kgK[k]);
            dk[k][c] += kgK[k] / rhoD;
        }
        settledKg[c] += kg;
        settledKgK[c] += kg * tk;
        double add = kg / rhoD;
        h[c] += add;
        tr[c] += add;
        qx[c] += add * vx;
        qz[c] += add * vz;
    }

    /**
     * A cell that lifts off: its classes coarser than {@link #LOFT_CUT_M} fall out of the rising cloud into the dense layer
     * there, as {@link #toDense}. Returns what fell (kg/m²).
     */
    double fallOut(int c, double[] h, double[] qx, double[] qz, double[] tr, double rhoD, Lane l) {
        double[] settling = l.settling;
        double kg = 0;
        for (int k = 0; k < classes; k++) {
            settling[k] = loftsK[k] ? 0 : classKg(c, k);
            kg += settling[k];
        }
        if (kg > 0 && m[c] > 0) toDense(c, settling, kg, h, qx, qz, tr, rhoD);
        return kg;
    }

    /** Implicit turbulent drag over {@code dt}: dp/dt = −a2 ρs |v| v = −a2 |p| p / (m hs); a thin surge has no velocity. */
    void drag(int c, double dt) {
        if (hs[c] < DenseLayer.MIN_FLOWING_M || !(m[c] > 0)) {
            px[c] = 0;
            pz[c] = 0;
            return;
        }
        double p = Math.hypot(px[c], pz[c]);
        if (p == 0) return;
        double keep = 1 / (1 + dt * a2 * p / (m[c] * hs[c]));
        px[c] *= keep;
        pz[c] *= keep;
    }

    /**
     * Whether the cell's surge lifts off: it is no denser than the air, or has no thickness left, or holds no clasts. A cell
     * of gas alone is no current: it is the collapse's gas and the air it took in, at or above the air's temperature. Its
     * density can stay above the air's only because the scheme moves thickness and mass apart (numerical diffusion), or
     * by liquid water it carries (flag).
     */
    boolean lifts(int c) {
        double h = hs[c], mass = m[c];
        if (h == 0 && mass == 0) return false;
        return !(h > 0) || mass <= in.airDensity[c] * h || !(mass - g[c] > 0);
    }

    /** Removes the cell's surge; returns its mass (kg per m²). */
    double remove(int c) {
        double mass = m[c];
        hs[c] = 0;
        m[c] = 0;
        px[c] = 0;
        pz[c] = 0;
        g[c] = 0;
        a[c] = 0;
        q[c] = 0;
        for (int k = 0; k < classes - 1; k++) sk[k][c] = 0;
        return mass;
    }

    /** The cell's heat capacity per area (J m⁻² K⁻¹), for what lofts. */
    double capacityOf(int c) {
        return capacity(c);
    }
}
