package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.settings.GeoScale;

import java.util.Arrays;

/**
 * The dense basal layer of a pyroclastic density current (products plan P11): depth-averaged mass and momentum
 * on a grid of cells over the ground, solved for one release phase. Pure: it reads only its {@link Input} and
 * returns a {@link Result}; no world, no settings, no randomness.
 *
 * <p>Model, after VolcFlow (Kelfoun &amp; Druitt 2005, as Ogburn &amp; Calder 2017 describe it, read):
 * <ul>
 * <li>thickness {@code h} normal to the ground, momentum {@code (hu, hv)} on the horizontal grid;</li>
 * <li>gravity along the ground's slope, {@code -g h sin α} in the steepest direction;</li>
 * <li>earth pressure coefficient 1: the pressure flux is {@code ½ g cos α h²};</li>
 * <li>a retarding stress against the motion, {@code T = T₀ + ζ ρ u²} (Kelfoun 2017 eq. 4, read; ζ is its a1 and
 *     VolcFlow's {@code coef_u2}, dimensionless);</li>
 * <li>plastic yield: a cell whose driving over a step does not beat the stress comes to rest, and a cell at rest
 *     stays at rest until it does. What rests when the flow has stopped is the deposit.</li>
 * </ul>
 * A uniform layer on an incline rests when it is no thicker than {@code T₀ / (ρ g sin θ)}.
 *
 * <p>The surge ({@link DiluteLayer}, products plan P12a) is stepped in the same loop on the same cells: it rises from
 * the moving dense layer ({@code φm}), settles back into it ({@code φs}, traced as the surge-derived thickness), runs
 * over the ground plus the dense layer, and lifts off where it is no denser than the air; its classes too coarse to rise
 * with the cloud fall out into the dense layer there. The dense layer carries the clasts' size classes as tracers, so that
 * what rises from it has the sizes it holds. The step's Courant number holds for the faster of the two layers' signals.
 *
 * <p>Numerics: first-order finite volumes with the Rusanov flux, explicit, unsplit, time step by
 * {@link #CFL}. Between two cells at rest no mass moves and only the mean pressure acts, so a deposit does not
 * creep by the scheme's diffusion. The stress is applied after the explicit step and never reverses the motion.
 * The loops run in a fixed order with no parallel sums: two runs are equal bit for bit.
 *
 * <p>Books (kg of the current's mass: the dense layer's bulk and the surge's {@code ρs hs}, Kelfoun 2017 eqs. 6, 12, 19):
 * in = deposited from the dense layer + deposited from the surge + under water + lofted + left the domain + still
 * flowing (either layer). Of these, the surge's carried mass ({@link DiluteLayer}: not clasts) is booked apart too; it is
 * in, lofted, left or flowing, never deposited.
 */
public final class DenseLayer {
    private DenseLayer() {}

    /** Gravity (m/s²). */
    public static final double G = 9.81;
    /** Blocks per cell edge: the plan's 4 × 4 (40 m at the default 10 m a block). Flagged choice. */
    public static final int BLOCKS_PER_CELL = 4;
    /**
     * Courant number on the fastest signal, |u| + √(g h cos α) of the dense layer or |v| + √(g′ hs cos α) of the surge;
     * 1/4 keeps the unsplit 2D Rusanov step positive.
     */
    public static final double CFL = 0.25;
    /** Below this thickness (m) a cell is dry: no velocity, at rest. Numerical. */
    public static final double MIN_FLOWING_M = 1e-3;
    /**
     * A cell counts as inundated (area, runout, arrival, peaks) where the flow was at least this thick (m):
     * the 10 cm filter of Charbonnier &amp; Gertisser 2009, which drops the scheme's thin fringe and less than 5 %
     * of the volume (Ogburn &amp; Calder 2017, read).
     */
    public static final double INUNDATED_M = 0.10;
    /**
     * Constant retarding stress T₀ (Pa) as the fits give it, for a flow of {@link #FITTED_DENSITY}: 5 kPa, the value
     * Kelfoun et al. 2009 fitted to Tungurahua's 2006 flows from a collapsing fountain, with a1 0 (confirmed as Kelfoun
     * et al. 2017 cite it, read; Kelfoun et al. 2009 itself not read). Also the T₀ of Kelfoun et al. 2017's fit to Merapi
     * 26 October 2010 that the surge's constants ({@link DiluteLayer}) come from. Published values run 2–54 kPa, larger
     * and thicker flows higher; it cannot be estimated from volume (Ogburn &amp; Calder 2017 Table 4, read). The default of
     * the volcano's {@code pdc.retardingStress}, which a phase takes as its steps said it; {@link #retardingStress} turns
     * it into the stress of the phase's own flow. Kept at 5 kPa after that turn to the flow's density (owner decision of
     * 2026-12-16), although flows of the default clasts now run farther.
     */
    public static final double RETARDING_STRESS_PA = 5_000;
    /**
     * The flow density (kg/m³) the fitted T₀ goes with: Kelfoun et al. 2017's ρd 1600, the measured density of the 2010
     * deposits (Komorowski et al. 2013, as they cite it), close to Charbonnier et al. 2013's 1500 (read in Kelfoun et al.
     * 2017, 5.1). Only T₀ / ρd acts on the flow, and a fit with a density twice the real one gives a T₀ twice the real
     * one (their words), so a fitted T₀ carries over to another flow only as T₀ / ρd (flag: the other fits' densities are
     * not printed, Ogburn &amp; Calder 2017).
     */
    public static final double FITTED_DENSITY = 1600;
    /**
     * Velocity term ζ of the stress (dimensionless; a1 of Kelfoun 2017 eq. 4, read): 0.01, as Charbonnier &amp;
    /**
     * Velocity term ζ of the stress (dimensionless; a1 of Kelfoun 2017 eq. 4, read): 0.01, as Charbonnier &amp;
     * Gertisser 2012 and Charbonnier et al. 2013 fitted for Merapi 2006 and 2010 and Kelfoun et al. 2017 used with the
     * surge's constants (one calibration). It acts at high mass flux and speed. Per unit mass it is ζ u² / h whatever
     * the flow's density, so it carries over as it is.
     */
    public static final double VELOCITY_COEFF = 0.01;

    /**
     * The retarding stress (Pa) of a flow of {@code bulkDensity} whose fitted T₀ is {@code fittedPa}: the same T₀ / ρd as
     * the fit, {@code fittedPa × bulkDensity / FITTED_DENSITY}. A flow of andesite clasts (1200 kg/m³) and one of pumice
     * (250 kg/m³) with the same fitted T₀ come to rest at the same thickness on a slope, T₀ / (1600 g sin α).
     */
    public static double retardingStress(double fittedPa, double bulkDensity) {
        return fittedPa * bulkDensity / FITTED_DENSITY;
    }

    /** Cell edge (m) at a volcano's scale. */
    public static double cellM(GeoScale scale) {
        return BLOCKS_PER_CELL * scale.metresPerBlock();
    }

    /** Speed (m/s) of a collapsing fountain landing from {@code collapseM}: √(2 g H). */
    public static double entrySpeed(double collapseM) {
        return Math.sqrt(2 * G * Math.max(0, collapseM));
    }

    /**
     * Radius (m) of the ring a collapse enters on: one cell, the ring of the vent cell's neighbours. Flagged: the
     * fountain's own landing radius is not modelled.
     */
    public static double ringRadiusM(double cellM) {
        return cellM;
    }

    /**
     * One release phase. Cell {@code (i, k)} is index {@code i + k * nx}; its centre lies {@code (i + ½, k + ½)}
     * cell lengths from the grid's corner, which is block {@code (originX, originZ)}.
     *
     * @param ground ground height of each cell (m, any datum)
     * @param water standing water on a cell: what enters it is booked under water
     * @param solidsKgPerS solids entering, constant over the phase
     * @param durationS length of the phase (s)
     * @param centreXM entry ring centre, metres from the grid's corner along x
     * @param centreZM the same along z
     * @param ringRadiusM radius of the entry ring (m)
     * @param entrySpeedMPerS speed at entry, outward from the centre
     * @param bulkDensity the current's bulk density (kg/m³)
     * @param temperatureC the current's temperature
     * @param retardingStressPa T₀
     * @param velocityCoeff ζ
     * @param maxS longest the solver runs (s after the phase began); what still moves then is booked flowing
     * @param surge the surge's air, gas, source, particles and constants
     * @param shore steam where the dense layer enters water and its critical rate (products plan P12d), or null: none
     * @param snow snow and ice on the ground that the moving layer melts (products plan P26c), or null: none
     */
    public record Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water,
                        double solidsKgPerS, double durationS, double centreXM, double centreZM, double ringRadiusM,
                        double entrySpeedMPerS, double bulkDensity, double temperatureC, double clastDensity,
                        double silica, double retardingStressPa, double velocityCoeff, double maxS, DiluteLayer.Input surge,
                        Littoral.Shore shore, Snow snow) {
        public Input {
            if (nx < 1 || nz < 1 || ground.length != nx * nz || water.length != nx * nz)
                throw new IllegalArgumentException("grid and arrays disagree");
            if (!(cellM > 0) || !(bulkDensity > 0) || !(solidsKgPerS >= 0) || !(durationS >= 0) || !(maxS >= durationS)
                    || !(retardingStressPa >= 0) || !(velocityCoeff >= 0) || !(entrySpeedMPerS >= 0) || !(ringRadiusM >= 0)
                    || surge == null || surge.airDensity().length != nx * nz || (shore != null && shore.pressurePa().length != nx * nz)
                    || (snow != null && (snow.frozenKgPerM2().length != nx * nz || snow.meltJPerKg().length != nx * nz)))
                throw new IllegalArgumentException("bad dense-layer input");
        }

        /** A phase over ground with no snow or ice. */
        public Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water,
                     double solidsKgPerS, double durationS, double centreXM, double centreZM, double ringRadiusM,
                     double entrySpeedMPerS, double bulkDensity, double temperatureC, double clastDensity,
                     double silica, double retardingStressPa, double velocityCoeff, double maxS, DiluteLayer.Input surge,
                     Littoral.Shore shore) {
            this(nx, nz, cellM, originX, originZ, ground, water, solidsKgPerS, durationS, centreXM, centreZM, ringRadiusM, entrySpeedMPerS,
                    bulkDensity, temperatureC, clastDensity, silica, retardingStressPa, velocityCoeff, maxS, surge, shore, null);
        }

        /** A phase with no steam at the shore. */
        public Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water,
                     double solidsKgPerS, double durationS, double centreXM, double centreZM, double ringRadiusM,
                     double entrySpeedMPerS, double bulkDensity, double temperatureC, double clastDensity,
                     double silica, double retardingStressPa, double velocityCoeff, double maxS, DiluteLayer.Input surge) {
            this(nx, nz, cellM, originX, originZ, ground, water, solidsKgPerS, durationS, centreXM, centreZM, ringRadiusM, entrySpeedMPerS,
                    bulkDensity, temperatureC, clastDensity, silica, retardingStressPa, velocityCoeff, maxS, surge, null);
        }

        /**
         * A phase with no surge source (P11's callers until P12b): the ICAO standard air over each cell's ground (ground
         * taken as metres above the datum), the gas at the current's temperature and the standard pressure at the ring's
         * centre, particles of the clast density in one class of {@link DiluteLayer#FITTED_DIAMETER_M}, and the Merapi
         * constants (flag).
         */
        public Input(int nx, int nz, double cellM, int originX, int originZ, float[] ground, boolean[] water,
                     double solidsKgPerS, double durationS, double centreXM, double centreZM, double ringRadiusM,
                     double entrySpeedMPerS, double bulkDensity, double temperatureC, double clastDensity,
                     double silica, double retardingStressPa, double velocityCoeff, double maxS) {
            this(nx, nz, cellM, originX, originZ, ground, water, solidsKgPerS, durationS, centreXM, centreZM, ringRadiusM, entrySpeedMPerS,
                    bulkDensity, temperatureC, clastDensity, silica, retardingStressPa, velocityCoeff, maxS,
                    standardSurge(nx, nz, cellM, ground, centreXM, centreZM, temperatureC, clastDensity));
        }
    }

    /**
     * The surge's inputs of a phase with no surge source over standard air (see {@link Input}'s short constructor): the
     * clasts' specific heat the settings' default, the carried mass air.
     */
    public static DiluteLayer.Input standardSurge(int nx, int nz, double cellM, float[] ground, double centreXM, double centreZM,
                                                  double temperatureC, double clastDensity) {
        return new DiluteLayer.Input(DiluteLayer.standardAir(ground), DiluteLayer.standardAirTemperature(ground), 0, 0, 0, temperatureC,
                clastDensity, DiluteLayer.FITTED_DIAMETER_M, STANDARD_CLAST_HEAT, DiluteLayer.Params.MERAPI_26_OCTOBER, 0,
                me.alex4386.typhon.core.physics.Column.C_AIR);
    }

    /** The clasts' specific heat (J/kg/K) of {@link #standardSurge}: the settings' default. */
    static final double STANDARD_CLAST_HEAT = new me.alex4386.typhon.core.physics.ConduitConfig().clastHeatCapacityJPerKgK;

    /**
     * One flow's record: deposited volume (m³), runout L and drop H (m) from the ring's centre, H/L, inundated area (m²) of
     * the dense layer on land; the area (m²) the surge covered at least {@link #INUNDATED_M} deep, over water too.
     */
    public record Event(double volumeM3, double runoutM, double dropM, double hOverL, double areaM2, double surgeAreaM2) {}

    /**
     * Mass books (kg): in; deposited from the dense layer and from the surge (the traced part of what rests); under
     * water; lofted; left the domain; still flowing in either layer when time ran out. The surge's carried mass (no clasts)
     * apart: in, lofted, left, and still aloft; each is also in the matching total. The air the surge took in
     * ({@code entrainedKg}) is carried mass that came in on the way, not in {@code inKg} or {@code carriedInKg}.
     */
    public record Books(double inKg, double depositedKg, double surgeDepositedKg, double underWaterKg, double loftedKg, double leftKg,
                        double flowingKg, double carriedInKg, double carriedLoftedKg, double carriedLeftKg, double carriedFlowingKg,
                        double entrainedKg) {
        /** in + air taken in − (deposited + surge-deposited + under water + lofted + left + flowing). */
        public double imbalanceKg() {
            return inKg + entrainedKg - (depositedKg + surgeDepositedKg + underWaterKg + loftedKg + leftKg + flowingKg);
        }
    }

    /**
     * What the surge lofted, as one source for a co-PDC plume (products plan P12c): the clasts (kg) and the carried mass
     * (kg) that lifted off, the volume they filled (m³, the surge's thickness over the cell when it lifted), the clasts'
     * mass-weighted centre (m from the grid's corner, as {@link Input#centreXM}), the area of the cells that lofted (m²),
     * and the span over which they did (s after the phase began: from the start of the first step that lofted to the end
     * of the last; NaN where nothing lofted). Of the carried mass, the air the surge took in on the way (kg); the
     * temperature of all that lofted (K: its heat over its heat capacity; NaN where nothing lofted).
     */
    public record Lofting(double solidsKg, double carriedKg, double volumeM3, double centreXM, double centreZM, double areaM2, double startS,
                          double endS, double airKg, double temperatureK) {}

    /**
     * Per cell, by index: deposit thickness (m) and its temperature (NaN where none); peak dynamic pressure ½ ρ u²
     * (Pa), peak temperature (NaN where never inundated), flow vector (m/s) at the peak, arrival time (s after
     * the phase began, NaN where never inundated); on a water cell, the thickness at the current's bulk density of
     * what entered it ({@code underWaterM}), of that the part that settled from the surge ({@code underWaterSurgeM}), and
     * its arrival is when the first of it did. Water cells count for
     * neither the peaks nor the {@link Event}.
     *
     * <p>The surge, per cell where it was at least {@link #INUNDATED_M} thick: peak dynamic pressure ½ ρs v² (Pa), its
     * vector (m/s) at that peak, peak density (kg/m³), peak thickness (m) and arrival (s; NaN where never). Lofted mass
     * (kg) and its mass-weighted time (s; NaN where none). {@code surgeDepositM}: the part of {@code depositM} that
     * settled from the surge.
     *
     * <p>Passage and the state at the peak (products plan P13a), per cell:
     * <ul>
     * <li>{@code passageEndS}: the last solver time the dense layer was at least {@link #INUNDATED_M} thick and moving,
     *     or its arrival where it came to rest at once (NaN where never inundated). A layer at rest is a deposit, not a
     *     current, so it does not extend the passage (flag). On a water cell, the last time any of it entered.</li>
     * <li>{@code peakThicknessM}: the dense layer's thickness at its pressure peak, the step its vector was taken.</li>
     * <li>{@code surgePassageEndS}: the last solver time the surge was at least {@link #INUNDATED_M} thick (NaN where
     *     never).</li>
     * <li>{@code surgePeakDensity}, {@code surgePeakThicknessM}: ρs and hs at the surge's pressure peak, the same step
     *     as its vector. {@code surgeDensity} and {@code surgeThicknessM} stay the separate peaks.</li>
     * </ul>
     *
     * <p>The surge's heat (air entrainment, Dellino et al. 2019), per cell: {@code surgePeakC}, its temperature (°C) at its
     * pressure peak, the same step as its vector (NaN where never {@link #INUNDATED_M} thick); {@code surgeDepositC}, the
     * mass-weighted temperature (°C) of the clasts that settled from it there (NaN where none did).
     *
     * <p>The surge's suspension at its pressure peak, the same step as its vector (0 where never {@link #INUNDATED_M} thick):
     * {@code surgeSettlingMPerS}, the clast-mass-weighted terminal velocity of its classes at its gas, and
     * {@code surgeDiameterM}, their clast-mass-weighted diameter.
     *
     * @param endS when the solver stopped (s)
     * @param substeps time steps taken
     */
    public record Result(float[] depositM, float[] depositC, float[] peakPressurePa, float[] peakC, float[] flowX,
                         float[] flowZ, float[] arrivalS, float[] underWaterM, float[] surgeDepositM, float[] surgePressurePa,
                         float[] surgeX, float[] surgeZ, float[] surgeDensity, float[] surgeThicknessM, float[] surgeArrivalS,
                         float[] loftedKg, float[] loftedS, float[] underWaterSurgeM, float[] passageEndS, float[] peakThicknessM,
                         float[] surgePassageEndS, float[] surgePeakDensity, float[] surgePeakThicknessM, float[] surgePeakC,
                         float[] surgeDepositC, float[] surgeSettlingMPerS, float[] surgeDiameterM, Event event, Books books, Lofting lofting,
                         Steam steam, Melt melt, double endS, long substeps) {}

    /**
     * Snow and ice under a phase (products plan P26c), per cell: the frozen water on the ground ({@code frozenKgPerM2}, kg m⁻²;
     * 0 where none) and the heat a kg of it takes to melt from where it lies ({@code meltJPerKg}: the latent heat and the warming
     * to 0 °C). The clasts' specific heat ({@code clastHeat}, J/kg/K), and the most a moving layer melts
     * ({@code contactKgPerM2S}, kg m⁻² s⁻¹: {@link #CONTACT_MELT_KG_PER_M2S}).
     */
    public record Snow(float[] frozenKgPerM2, float[] meltJPerKg, double clastHeat, double contactKgPerM2S) {
        public Snow {
            if (!(clastHeat > 0) || !(contactKgPerM2S >= 0)) throw new IllegalArgumentException("bad snow");
        }
    }

    /**
     * Melt by a moving current (kg m⁻² s⁻¹ of water): 1.0 mm/s, within the 0.5–1.6 mm/s Thouret et al. 2007 (read) worked out
     * for the pyroclastic flows and surges over the Nevado del Ruiz ice cap in 1985 (the meltwater over the 18 km² most
     * affected and the 20–90 min it took), and near the top of the 0.3–0.9 mm/s of turbulent hot water on a melting bed in
     * their lab analogue. A flag: the paper does not say whether its rate is of water or of snow; taken as water, as its sums
     * fit. Heat transfer by scour (Walder 2000, not read) depends on the flow's temperature, thickness and grain size; one
     * rate stands for it here.
     */
    public static final double CONTACT_MELT_KG_PER_M2S = 1.0;

    /**
     * What a phase melted (products plan P26c), per cell: the water (kg m⁻²), the first and last solver time it melted (s;
     * NaN where none), and the deposit's cooling (K below the phase's temperature; 0 where none rests or none was cooled).
     *
     * <p>Books (J): the heat the melt took, {@code meltJ}, is the cooling of the layer. It ends in the deposits on land
     * ({@code depositJ}), went under water ({@code underWaterJ}), left the domain ({@code leftJ}), still flows
     * ({@code flowingJ}), or rose into the surge ({@code risenJ}: the surge rises at the phase's temperature, so this much heat
     * is counted twice; flag). {@code meltKg} is the water.
     */
    public record Melt(float[] waterKgPerM2, float[] startS, float[] endS, float[] coolingK, double meltKg, double meltJ, double depositJ,
                       double underWaterJ, double leftJ, double flowingJ, double risenJ) {
        /** meltJ − (depositJ + underWaterJ + leftJ + flowingJ + risenJ). */
        public double imbalanceJ() {
            return meltJ - (depositJ + underWaterJ + leftJ + flowingJ + risenJ);
        }
    }

    /**
     * Steam at the shore (products plan P12d), per water cell, from the solver steps in which the dense layer entered it: the
     * peak steam rate (kg m⁻² s⁻¹), the peak of that rate over the critical rate ({@link Littoral}, eq. 27), and where the
     * rate first passed it, the time (s after the phase began; NaN where never), the rate and the critical rate then and the
     * dense layer's thickness it was taken for. Null where the phase has no {@link Littoral.Shore}.
     *
     * <p>A step's rate is the steam per kg times the mass that entered the cell over the step, per area and second
     * (Dufek et al. 2007: the steam is governed by the rate the clasts reach the water). The thickness is the thickest dense
     * layer on a neighbouring land cell (flag: the layer that runs into the water), and a step counts only where that is at
     * least {@link #INUNDATED_M} (the scheme's thin fringe left out).
     */
    public record Steam(float[] peakKgPerM2S, float[] peakRatio, float[] blastS, float[] blastKgPerM2S, float[] blastCriticalKgPerM2S,
                        float[] blastThicknessM) {}

    /**
     * How many cells of the dense layer alone one cell counts for, for {@link Lanes#MIN_CELLS}, in a step part where the
     * surge works too: a cell of the surge costs about 10 to 100 times one of the dense layer alone (terminal speeds,
     * air, heat). Chosen with {@link Lanes#MIN_CELLS}: 16 and 64 ran alike, 1 left the surge on one thread.
     */
    static final long SURGE_WORK = 16;

    /**
     * Solves one phase until the flow has stopped or {@link Input#maxS} has passed. A large flow's steps are worked over
     * rows and columns on the density currents' own threads ({@link Lanes#shared}); the result is the same bit for bit as on
     * one thread.
     */
    public static Result solve(Input in) {
        return solve(in, Lanes.shared());
    }

    /** {@link #solve(Input)} on the given lanes. */
    static Result solve(Input in, Lanes lanes) {
        final int nx = in.nx, nz = in.nz, n = nx * nz;
        final double dx = in.cellM, area = dx * dx, rho = in.bulkDensity;
        final double t0 = in.retardingStressPa / rho, zeta = in.velocityCoeff;
        final DiluteLayer.Input sin = in.surge;
        final DiluteLayer surge = new DiluteLayer(nx, nz, dx, sin, in.temperatureC, lanes.lanes);

        // ground slope: sin α per axis and cos α of the steepest slope, central differences (one-sided at edges)
        double[] sx = new double[n], sz = new double[n], cosA = new double[n];
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                double gx = (in.ground[i < nx - 1 ? c + 1 : c] - in.ground[i > 0 ? c - 1 : c])
                        / (dx * ((i < nx - 1 ? 1 : 0) + (i > 0 ? 1 : 0)));
                double gz = (in.ground[k < nz - 1 ? c + nx : c] - in.ground[k > 0 ? c - nx : c])
                        / (dx * ((k < nz - 1 ? 1 : 0) + (k > 0 ? 1 : 0)));
                if (nx == 1) gx = 0;
                if (nz == 1) gz = 0;
                double norm = Math.sqrt(1 + gx * gx + gz * gz);
                sx[c] = gx / norm;
                sz[c] = gz / norm;
                cosA[c] = 1 / norm;
            }

        // entry ring: cells whose centre lies within half a cell of the ring; the nearest cell if none
        int ringCount = 0;
        int[] ring = new int[n];
        int nearest = 0;
        double nearestD = Double.POSITIVE_INFINITY;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                double d = Math.hypot((i + 0.5) * dx - in.centreXM, (k + 0.5) * dx - in.centreZM);
                if (Math.abs(d - in.ringRadiusM) <= 0.5 * dx) ring[ringCount++] = i + k * nx;
                if (d < nearestD) {
                    nearestD = d;
                    nearest = i + k * nx;
                }
            }
        if (ringCount == 0) ring[ringCount++] = nearest;
        ring = Arrays.copyOf(ring, ringCount);
        double[] ringEx = new double[ringCount], ringEz = new double[ringCount];
        for (int r = 0; r < ringCount; r++) {
            int c = ring[r];
            double ex = (c % nx + 0.5) * dx - in.centreXM, ez = (c / nx + 0.5) * dx - in.centreZM, d = Math.hypot(ex, ez);
            if (d > 0) {
                ringEx[r] = ex / d;
                ringEz[r] = ez / d;
            }
        }
        // thickness rate per ring cell (m/s); the surge's mass rate per ring cell (kg m⁻² s⁻¹)
        final double ringRate = in.solidsKgPerS / (rho * area * ringCount);
        final double surgeRate = sin.sourceKgPerS() / (area * ringCount);
        final boolean anySource = in.solidsKgPerS > 0 || sin.sourceKgPerS() > 0;
        // the cells a step works on (see Box), and the box of the cells either layer held after the last step
        final Box ringBox = new Box(nx, nz), held = new Box(nx, nz), box = new Box(nx, nz);
        for (int c : ring) ringBox.include(c % nx, c / nx);

        // the dense layer, and the part of its thickness that settled from the surge
        double[] h = new double[n], qx = new double[n], qz = new double[n], tr = new double[n];
        double[] dh = new double[n], dqx = new double[n], dqz = new double[n], dtr = new double[n];
        // the dense layer's size classes but the coarsest (thickness per class, held by the surge, which trades them)
        final double[][] dk = surge.dk;
        final int nk = dk.length;
        final double[][] ddk = new double[nk][n];
        boolean[] rest = new boolean[n];
        float[] peakP = new float[n], peakC = new float[n], flowX = new float[n], flowZ = new float[n], arrival = new float[n];
        float[] sPeakP = new float[n], sX = new float[n], sZ = new float[n], sRho = new float[n], sH = new float[n], sArrival = new float[n];
        double[] under = new double[n], underSurge = new double[n], lofted = new double[n], loftedT = new double[n], loftedSolids = new double[n];
        double loftedM3 = 0, loftStartS = Double.NaN, loftEndS = Double.NaN;
        float[] passEnd = new float[n], peakH = new float[n], sPassEnd = new float[n], sRhoAt = new float[n], sHAt = new float[n], sCAt = new float[n];
        float[] sWAt = new float[n], sDAt = new float[n];
        Arrays.fill(sCAt, Float.NaN);
        Arrays.fill(peakC, Float.NaN);
        Arrays.fill(arrival, Float.NaN);
        Arrays.fill(sArrival, Float.NaN);
        Arrays.fill(passEnd, Float.NaN);
        Arrays.fill(sPassEnd, Float.NaN);
        final Littoral.Shore shore = in.shore != null && in.shore.steams() ? in.shore : null;
        float[] stPeak = null, stRatio = null, blastS = null, blastRate = null, blastCrit = null, blastH = null;
        if (shore != null) {
            stPeak = new float[n];
            stRatio = new float[n];
            blastS = new float[n];
            blastRate = new float[n];
            blastCrit = new float[n];
            blastH = new float[n];
            Arrays.fill(blastS, Float.NaN);
        }
        double inKg = 0, underKg = 0, leftKg = 0, loftedKg = 0, carriedInKg = 0, carriedLoftedKg = 0, airLoftedKg = 0, loftedHeat = 0, loftedCap = 0;
        double t = 0;
        long steps = 0;
        // a step never outruns a layer as deep as a cell is long (numerical bound for a still, filling source)
        final double dtMax = CFL * Math.sqrt(dx / G);

        // what each row (or column) of a step adds up, summed in order after the step's part: the same sums whatever thread
        // works a row (see Lanes)
        final int span = Math.max(nx, nz);
        final double[] rowSpeed = new double[span], rowLeft = new double[span], rowSurgeLeft = new double[span], rowCarriedLeft = new double[span];
        final double[] colLeft = new double[span], colSurgeLeft = new double[span], colCarriedLeft = new double[span];
        final boolean[] rowMoving = new boolean[span], rowAloft = new boolean[span], rowLifted = new boolean[span];
        // per row of the exchange: air taken in, carried lofted, air lofted, heat and heat capacity lofted, volume and mass lofted
        final int sumsOf = 7;
        final double[][] rowSums = new double[sumsOf][span];
        final double[] rowUnder = new double[span];
        final int[] rowHeldLo = new int[span], rowHeldHi = new int[span];
        // snow and ice under the phase (products plan P26c): the frozen water left, what melted and when, and the layer's
        // cooling by it as thickness × kelvin, traced with the mass as tr is
        final Snow snow = in.snow;
        final double[] cool = snow != null ? new double[n] : null, dcool = snow != null ? new double[n] : null;
        final double[] frozen = snow != null ? new double[n] : null, melted = snow != null ? new double[n] : null;
        final float[] meltFrom = snow != null ? new float[n] : null, meltTo = snow != null ? new float[n] : null;
        if (snow != null) {
            for (int c = 0; c < n; c++) frozen[c] = Math.max(0, snow.frozenKgPerM2()[c]);
            Arrays.fill(meltFrom, Float.NaN);
            Arrays.fill(meltTo, Float.NaN);
        }
        final double heatAboveZero = snow != null ? Math.max(0, in.temperatureC) : 0;
        final double heatPerCool = snow != null ? rho * snow.clastHeat() : 0;
        // per row or column of a step part, summed in order after it: cooling (m³ K) that left, rose, went under water; melt (kg, J)
        final double[] rowCoolLeft = new double[span], colCoolLeft = new double[span], rowRisen = new double[span], rowCoolUnder = new double[span];
        final double[] rowMeltKg = new double[span], rowMeltJ = new double[span];
        double coolLeft = 0, coolRisen = 0, coolUnder = 0, meltKgSum = 0, meltJSum = 0;
        final int laneCount = lanes.lanes;
        final double[][] flOf = new double[laneCount][3], frOf = new double[laneCount][3];

        while (true) {
            final boolean sourceOn = t < in.durationS && anySource;
            double smax = sourceOn ? Math.max(in.solidsKgPerS > 0 ? in.entrySpeedMPerS : 0, sin.sourceKgPerS() > 0 ? sin.entrySpeedMPerS() : 0) : 0;
            box.around(held, sourceOn ? ringBox : null);
            final long cells = box.i0 > box.i1 ? 0 : (long) (box.i1 - box.i0 + 1) * (box.k1 - box.k0 + 1);
            lanes.each(box.k0, box.k1, cells, (k, l) -> {
                double s = 0;
                boolean mv = false, al = false;
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    rest[c] = qx[c] == 0 && qz[c] == 0;
                    if (!rest[c]) {
                        mv = true;
                        double u = Math.hypot(qx[c], qz[c]) / h[c];
                        s = Math.max(s, u + Math.sqrt(G * Math.max(0, h[c]) * cosA[c]));
                    }
                    if (surge.hs[c] != 0 || surge.m[c] != 0) al = true;
                }
                rowSpeed[k] = s;
                rowMoving[k] = mv;
                rowAloft[k] = al;
            });
            boolean moving = false, anyAloft = false;
            for (int k = box.k0; k <= box.k1; k++) {
                smax = Math.max(smax, rowSpeed[k]);
                moving |= rowMoving[k];
                anyAloft |= rowAloft[k];
            }
            final boolean aloft = anyAloft;
            final long work = aloft ? cells * SURGE_WORK : cells;
            if (!sourceOn && !moving && !aloft) break;
            if (t >= in.maxS) break;
            if (aloft) {
                lanes.each(box.k0, box.k1, work, (k, l) -> rowSpeed[k] = surge.maxSpeedRow(in.ground, h, box, k));
                for (int k = box.k0; k <= box.k1; k++) smax = Math.max(smax, rowSpeed[k]);
            }
            double dt = smax > 0 ? Math.min(dtMax, CFL * dx / smax) : dtMax;
            if (sourceOn && t + dt > in.durationS) dt = in.durationS - t;
            if (t + dt > in.maxS) dt = in.maxS - t;
            final double stepS = dt, r = dt / dx;

            // x faces, west edge to east edge, row by row: a row's faces change only its cells
            lanes.each(box.k0, box.k1, work, (k, l) -> {
                int row = k * nx, from = box.i0 + row, to = box.i1 + 1 + row;
                Arrays.fill(dh, from, to, 0);
                Arrays.fill(dqx, from, to, 0);
                Arrays.fill(dqz, from, to, 0);
                Arrays.fill(dtr, from, to, 0);
                if (dcool != null) Arrays.fill(dcool, from, to, 0);
                for (double[] d : ddk) Arrays.fill(d, from, to, 0);
                double[] fl = flOf[l], frr = frOf[l];
                double left = 0, leftCool = 0;
                for (int f = box.faceX0(), fEnd = box.faceX1(); f <= fEnd; f++) {
                    int lc = f > 0 ? row + f - 1 : -1, rc = f < nx ? row + f : -1;
                    double fh, fn, ft, fr, fc = 0;
                    if (lc >= 0 && rc >= 0) {
                        if (rest[lc] && rest[rc]) {
                            if (h[lc] <= 0 && h[rc] <= 0) continue;
                            fh = 0;
                            fn = 0.25 * G * (cosA[lc] * h[lc] * h[lc] + cosA[rc] * h[rc] * h[rc]);
                            ft = 0;
                            fr = 0;
                        } else {
                            flux(h[lc], qx[lc], qz[lc], cosA[lc], fl);
                            flux(h[rc], qx[rc], qz[rc], cosA[rc], frr);
                            double a = Math.max(speed(h[lc], qx[lc], cosA[lc]), speed(h[rc], qx[rc], cosA[rc]));
                            fh = 0.5 * (fl[0] + frr[0]) - 0.5 * a * (h[rc] - h[lc]);
                            fn = 0.5 * (fl[1] + frr[1]) - 0.5 * a * (qx[rc] - qx[lc]);
                            ft = 0.5 * (fl[2] + frr[2]) - 0.5 * a * (qz[rc] - qz[lc]);
                            fr = 0.5 * (fl[0] * share(tr[lc], h[lc]) + frr[0] * share(tr[rc], h[rc])) - 0.5 * a * (tr[rc] - tr[lc]);
                            if (cool != null)
                                fc = 0.5 * (fl[0] * share(cool[lc], h[lc]) + frr[0] * share(cool[rc], h[rc])) - 0.5 * a * (cool[rc] - cool[lc]);
                            for (int j = 0; j < nk; j++) {
                                double[] v = dk[j];
                                double fk = 0.5 * (fl[0] * share(v[lc], h[lc]) + frr[0] * share(v[rc], h[rc])) - 0.5 * a * (v[rc] - v[lc]);
                                ddk[j][lc] -= fk;
                                ddk[j][rc] += fk;
                            }
                        }
                    } else {
                        int c = lc >= 0 ? lc : rc;
                        double out = lc >= 0 ? qx[c] : -qx[c]; // outward normal momentum
                        if (out > 0 && !rest[c]) {
                            flux(h[c], qx[c], qz[c], cosA[c], fl);
                            fh = fl[0];
                            fn = fl[1];
                            ft = fl[2];
                            fr = fh * share(tr[c], h[c]);
                            for (int j = 0; j < nk; j++) ddk[j][c] += (lc >= 0 ? -1 : 1) * fh * share(dk[j][c], h[c]);
                            left += rho * Math.abs(fh) * stepS * dx;
                            if (cool != null) {
                                fc = fh * share(cool[c], h[c]);
                                leftCool += Math.abs(fc) * stepS * dx;
                            }
                        } else {
                            if (h[c] <= 0) continue;
                            fh = 0;
                            fn = 0.5 * G * cosA[c] * h[c] * h[c];
                            ft = 0;
                            fr = 0;
                        }
                    }
                    if (lc >= 0) {
                        dh[lc] -= fh;
                        dqx[lc] -= fn;
                        dqz[lc] -= ft;
                        dtr[lc] -= fr;
                        if (dcool != null) dcool[lc] -= fc;
                    }
                    if (rc >= 0) {
                        dh[rc] += fh;
                        dqx[rc] += fn;
                        dqz[rc] += ft;
                        dtr[rc] += fr;
                        if (dcool != null) dcool[rc] += fc;
                    }
                }
                rowLeft[k] = left;
                rowCoolLeft[k] = leftCool;
                if (aloft) {
                    DiluteLayer.Lane sl = surge.lane(l);
                    surge.clearRow(box, k);
                    sl.carriedLeft = 0;
                    rowSurgeLeft[k] = surge.facesX(box, k, stepS, sl);
                    rowCarriedLeft[k] = sl.carriedLeft;
                }
            });
            // z faces, north edge to south edge, column by column; the normal is z, the tangent x
            lanes.each(box.i0, box.i1, work, (i, l) -> {
                double[] fl = flOf[l], frr = frOf[l];
                double left = 0, leftCool = 0;
                for (int f = box.faceZ0(), fEnd = box.faceZ1(); f <= fEnd; f++) {
                    int lc = f > 0 ? i + (f - 1) * nx : -1, rc = f < nz ? i + f * nx : -1;
                    double fh, fn, ft, fr, fc = 0;
                    if (lc >= 0 && rc >= 0) {
                        if (rest[lc] && rest[rc]) {
                            if (h[lc] <= 0 && h[rc] <= 0) continue;
                            fh = 0;
                            fn = 0.25 * G * (cosA[lc] * h[lc] * h[lc] + cosA[rc] * h[rc] * h[rc]);
                            ft = 0;
                            fr = 0;
                        } else {
                            flux(h[lc], qz[lc], qx[lc], cosA[lc], fl);
                            flux(h[rc], qz[rc], qx[rc], cosA[rc], frr);
                            double a = Math.max(speed(h[lc], qz[lc], cosA[lc]), speed(h[rc], qz[rc], cosA[rc]));
                            fh = 0.5 * (fl[0] + frr[0]) - 0.5 * a * (h[rc] - h[lc]);
                            fn = 0.5 * (fl[1] + frr[1]) - 0.5 * a * (qz[rc] - qz[lc]);
                            ft = 0.5 * (fl[2] + frr[2]) - 0.5 * a * (qx[rc] - qx[lc]);
                            fr = 0.5 * (fl[0] * share(tr[lc], h[lc]) + frr[0] * share(tr[rc], h[rc])) - 0.5 * a * (tr[rc] - tr[lc]);
                            if (cool != null)
                                fc = 0.5 * (fl[0] * share(cool[lc], h[lc]) + frr[0] * share(cool[rc], h[rc])) - 0.5 * a * (cool[rc] - cool[lc]);
                            for (int j = 0; j < nk; j++) {
                                double[] v = dk[j];
                                double fk = 0.5 * (fl[0] * share(v[lc], h[lc]) + frr[0] * share(v[rc], h[rc])) - 0.5 * a * (v[rc] - v[lc]);
                                ddk[j][lc] -= fk;
                                ddk[j][rc] += fk;
                            }
                        }
                    } else {
                        int c = lc >= 0 ? lc : rc;
                        double out = lc >= 0 ? qz[c] : -qz[c];
                        if (out > 0 && !rest[c]) {
                            flux(h[c], qz[c], qx[c], cosA[c], fl);
                            fh = fl[0];
                            fn = fl[1];
                            ft = fl[2];
                            fr = fh * share(tr[c], h[c]);
                            for (int j = 0; j < nk; j++) ddk[j][c] += (lc >= 0 ? -1 : 1) * fh * share(dk[j][c], h[c]);
                            left += rho * Math.abs(fh) * stepS * dx;
                            if (cool != null) {
                                fc = fh * share(cool[c], h[c]);
                                leftCool += Math.abs(fc) * stepS * dx;
                            }
                        } else {
                            if (h[c] <= 0) continue;
                            fh = 0;
                            fn = 0.5 * G * cosA[c] * h[c] * h[c];
                            ft = 0;
                            fr = 0;
                        }
                    }
                    if (lc >= 0) {
                        dh[lc] -= fh;
                        dqz[lc] -= fn;
                        dqx[lc] -= ft;
                        dtr[lc] -= fr;
                        if (dcool != null) dcool[lc] -= fc;
                    }
                    if (rc >= 0) {
                        dh[rc] += fh;
                        dqz[rc] += fn;
                        dqx[rc] += ft;
                        dtr[rc] += fr;
                        if (dcool != null) dcool[rc] += fc;
                    }
                }
                colLeft[i] = left;
                colCoolLeft[i] = leftCool;
                if (aloft) {
                    DiluteLayer.Lane sl = surge.lane(l);
                    sl.carriedLeft = 0;
                    colSurgeLeft[i] = surge.facesZ(box, i, stepS, sl);
                    colCarriedLeft[i] = sl.carriedLeft;
                }
            });
            // gravity along the ground, from the old thickness; the surge's slope and update, over the old state of both
            // layers; then the dense layer's update
            lanes.each(box.k0, box.k1, work, (k, l) -> {
                int from = box.i0 + k * nx, end = box.i1 + k * nx;
                for (int c = from; c <= end; c++) {
                    if (h[c] <= 0) continue;
                    dqx[c] -= dx * G * h[c] * sx[c];
                    dqz[c] -= dx * G * h[c] * sz[c];
                }
                if (aloft) surge.updateRow(box, k, stepS);
                for (int c = from; c <= end; c++) {
                    h[c] += r * dh[c];
                    qx[c] += r * dqx[c];
                    qz[c] += r * dqz[c];
                    tr[c] += r * dtr[c];
                }
                if (cool != null) for (int c = from; c <= end; c++) cool[c] += r * dcool[c];
                for (int j = 0; j < nk; j++) {
                    double[] v = dk[j], d = ddk[j];
                    for (int c = from; c <= end; c++) v[c] += r * d[c];
                }
            });
            for (int k = box.k0; k <= box.k1; k++) leftKg += rowLeft[k];
            for (int i = box.i0; i <= box.i1; i++) leftKg += colLeft[i];
            if (cool != null) {
                for (int k = box.k0; k <= box.k1; k++) coolLeft += rowCoolLeft[k];
                for (int i = box.i0; i <= box.i1; i++) coolLeft += colCoolLeft[i];
            }
            if (aloft) {
                double surgeLeft = 0, carriedLeft = 0;
                for (int k = box.k0; k <= box.k1; k++) {
                    surgeLeft += rowSurgeLeft[k];
                    carriedLeft += rowCarriedLeft[k];
                }
                for (int i = box.i0; i <= box.i1; i++) {
                    surgeLeft += colSurgeLeft[i];
                    carriedLeft += colCarriedLeft[i];
                }
                leftKg += surgeLeft;
                surge.carriedLeftKg += carriedLeft;
            }
            // sources
            if (sourceOn) {
                double add = ringRate * dt, kg = surgeRate * dt;
                for (int s = 0; s < ringCount; s++) {
                    int c = ring[s];
                    if (add > 0) {
                        h[c] += add;
                        surge.addDense(c, add);
                        qx[c] += add * in.entrySpeedMPerS * ringEx[s];
                        qz[c] += add * in.entrySpeedMPerS * ringEz[s];
                        inKg += rho * area * add;
                    }
                    if (kg > 0) {
                        surge.add(c, kg, sin.sourceDensity(), sin.entrySpeedMPerS() * ringEx[s], sin.entrySpeedMPerS() * ringEz[s],
                                sin.sourceCarriedShare());
                        inKg += area * kg;
                        carriedInKg += area * kg * sin.sourceCarriedShare();
                    }
                }
            }
            t += dt;
            steps++;
            final double now = t;
            // the layers trade mass; the surge's drag and lift-off; its peaks
            lanes.each(box.k0, box.k1, work, (k, l) -> {
                DiluteLayer.Lane sl = surge.lane(l);
                sl.entrained = 0;
                double carriedL = 0, airL = 0, heatL = 0, capL = 0, m3L = 0, kgL = 0;
                boolean lifted = false;
                double risen = 0;
                for (int c = box.i0 + k * nx, end = box.i1 + k * nx; c <= end; c++) {
                    if (cool != null) {
                        double before = cool[c];
                        surge.exchange(c, stepS, h, qx, qz, tr, cool, rho, sl);
                        risen += before - cool[c];
                    } else {
                        surge.exchange(c, stepS, h, qx, qz, tr, rho, sl);
                    }
                    if (surge.hs[c] == 0 && surge.m[c] == 0) continue;
                    surge.drag(c, stepS);
                    if (surge.lifts(c)) {
                        // the classes too coarse to rise with the cloud fall out where it lifts
                        surge.fallOut(c, h, qx, qz, tr, rho, sl);
                        double carried = surge.g[c] * area;
                        carriedL += carried;
                        airL += surge.a[c] * area;
                        heatL += surge.q[c] * area;
                        capL += surge.capacityOf(c) * area;
                        m3L += Math.max(0, surge.hs[c]) * area;
                        double kg = surge.remove(c) * area;
                        lofted[c] += kg;
                        loftedT[c] += kg * now;
                        kgL += kg;
                        loftedSolids[c] += kg - carried;
                        lifted = true;
                        continue;
                    }
                    double hsc = surge.hs[c];
                    if (hsc >= INUNDATED_M) {
                        double ms = surge.m[c], rs = ms / hsc;
                        boolean first = Float.isNaN(sArrival[c]);
                        if (first) sArrival[c] = (float) now;
                        sPassEnd[c] = (float) now;
                        if (rs > sRho[c]) sRho[c] = (float) rs;
                        if (hsc > sH[c]) sH[c] = (float) hsc;
                        double vx = surge.px[c] / ms, vz = surge.pz[c] / ms;
                        double p = 0.5 * rs * (vx * vx + vz * vz);
                        if (p > sPeakP[c] || first) {
                            sPeakP[c] = (float) p;
                            sX[c] = (float) vx;
                            sZ[c] = (float) vz;
                            sRhoAt[c] = (float) rs;
                            sHAt[c] = (float) hsc;
                            sCAt[c] = (float) (surge.temperatureK(c) - 273.15);
                            surge.suspension(c, sl.suspension);
                            sWAt[c] = (float) sl.suspension[0];
                            sDAt[c] = (float) sl.suspension[1];
                        }
                    }
                }
                rowSums[0][k] = sl.entrained;
                rowSums[1][k] = carriedL;
                rowSums[2][k] = airL;
                rowSums[3][k] = heatL;
                rowSums[4][k] = capL;
                rowSums[5][k] = m3L;
                rowSums[6][k] = kgL;
                rowLifted[k] = lifted;
                rowRisen[k] = risen;
            });
            if (cool != null) for (int k = box.k0; k <= box.k1; k++) coolRisen += rowRisen[k];
            boolean lifted = false;
            for (int k = box.k0; k <= box.k1; k++) {
                surge.entrainedKg += rowSums[0][k];
                carriedLoftedKg += rowSums[1][k];
                airLoftedKg += rowSums[2][k];
                loftedHeat += rowSums[3][k];
                loftedCap += rowSums[4][k];
                loftedM3 += rowSums[5][k];
                loftedKg += rowSums[6][k];
                lifted |= rowLifted[k];
            }
            if (lifted) {
                if (Double.isNaN(loftStartS)) loftStartS = t - dt;
                loftEndS = t;
            }
            // retarding stress, plastic yield; water; peaks; then the cells either layer holds now, all inside the box the
            // step worked on. A water cell reads the dense layer on its land neighbours, which this part does not change.
            final float[] stPeakF = stPeak, stRatioF = stRatio, blastSF = blastS, blastRateF = blastRate, blastCritF = blastCrit, blastHF = blastH;
            lanes.each(box.k0, box.k1, cells, (kb, l) -> {
                double underRow = 0, coolUnderRow = 0, meltKgRow = 0, meltJRow = 0;
                int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
                for (int c = box.i0 + kb * nx, end = box.i1 + kb * nx; c <= end; c++) {
                    double hc = h[c];
                    peak:
                    {
                        if (in.water[c]) {
                            if (shore != null && hc > 0) {
                                // the steam of what entered over this step, against the critical rate under the layer running in
                                int i = c % nx, k = c / nx;
                                double hIn = 0;
                                if (i > 0 && !in.water[c - 1]) hIn = Math.max(hIn, h[c - 1]);
                                if (i < nx - 1 && !in.water[c + 1]) hIn = Math.max(hIn, h[c + 1]);
                                if (k > 0 && !in.water[c - nx]) hIn = Math.max(hIn, h[c - nx]);
                                if (k < nz - 1 && !in.water[c + nx]) hIn = Math.max(hIn, h[c + nx]);
                                double traced = Math.clamp(tr[c], 0, hc);
                                double rate = rho * ((hc - traced) * shore.steamPerKg() + traced * shore.tracedSteamPerKg(surge.settledK(c) - 273.15)) / stepS;
                                if (rate > stPeakF[c]) stPeakF[c] = (float) rate;
                                if (hIn >= INUNDATED_M) {
                                    double crit = shore.critical(c, hIn), ratio = rate / crit;
                                    if (ratio > stRatioF[c]) stRatioF[c] = (float) ratio;
                                    if (ratio >= 1 && Float.isNaN(blastSF[c])) {
                                        blastSF[c] = (float) now;
                                        blastRateF[c] = (float) rate;
                                        blastCritF[c] = (float) crit;
                                        blastHF[c] = (float) hIn;
                                    }
                                }
                            }
                            if (hc != 0) {
                                underRow += rho * area * hc;
                                under[c] += hc;
                                underSurge[c] += tr[c];
                                if (Float.isNaN(arrival[c])) arrival[c] = (float) now;
                                passEnd[c] = (float) now;
                                h[c] = 0;
                            }
                            qx[c] = 0;
                            qz[c] = 0;
                            tr[c] = 0;
                            if (cool != null) {
                                coolUnderRow += cool[c];
                                cool[c] = 0;
                            }
                            for (double[] v : dk) v[c] = 0;
                            break peak;
                        }
                        if (hc < MIN_FLOWING_M) {
                            qx[c] = 0;
                            qz[c] = 0;
                            break peak;
                        }
                        // a layer that moved over the step melts the snow and ice under it at the contact rate, as far as
                        // its heat above 0 °C goes; the heat comes out of the layer (products plan P26c)
                        if (cool != null && !rest[c] && frozen[c] > 0 && heatAboveZero > 0) {
                            double perKg = snow.meltJPerKg()[c];
                            double want = Math.min(snow.contactKgPerM2S() * stepS, frozen[c]);
                            double availJ = heatPerCool * Math.max(0, hc * heatAboveZero - cool[c]);
                            if (perKg > 0 && want * perKg > availJ) want = availJ / perKg;
                            if (perKg > 0 && want > 0) {
                                frozen[c] -= want;
                                melted[c] += want;
                                cool[c] += want * perKg / heatPerCool;
                                if (Float.isNaN(meltFrom[c])) meltFrom[c] = (float) (now - stepS);
                                meltTo[c] = (float) now;
                                meltKgRow += want * area;
                                meltJRow += want * perKg * area;
                            }
                        }
                        double q = Math.hypot(qx[c], qz[c]);
                        if (q > 0) {
                            double u = q / hc;
                            double stop = stepS * (t0 + zeta * u * u);
                            if (q <= stop) {
                                qx[c] = 0;
                                qz[c] = 0;
                            } else {
                                double keep = 1 - stop / q;
                                qx[c] *= keep;
                                qz[c] *= keep;
                            }
                        }
                        if (hc >= INUNDATED_M) {
                            if (Float.isNaN(arrival[c])) {
                                arrival[c] = (float) now;
                                peakC[c] = (float) in.temperatureC;
                                passEnd[c] = (float) now;
                                peakH[c] = (float) hc;
                            }
                            if (qx[c] != 0 || qz[c] != 0) passEnd[c] = (float) now;
                            double ux = qx[c] / hc, uz = qz[c] / hc;
                            double p = 0.5 * rho * (ux * ux + uz * uz);
                            if (p > peakP[c]) {
                                peakP[c] = (float) p;
                                flowX[c] = (float) ux;
                                flowZ[c] = (float) uz;
                                peakH[c] = (float) hc;
                            }
                        }
                    }
                    if (h[c] != 0 || qx[c] != 0 || qz[c] != 0 || tr[c] != 0 || surge.holds(c)) {
                        int i = c - kb * nx;
                        if (i < lo) lo = i;
                        if (i > hi) hi = i;
                    }
                }
                rowUnder[kb] = underRow;
                rowCoolUnder[kb] = coolUnderRow;
                rowMeltKg[kb] = meltKgRow;
                rowMeltJ[kb] = meltJRow;
                rowHeldLo[kb] = lo;
                rowHeldHi[kb] = hi;
            });
            held.clear();
            if (cool != null) {
                for (int k = box.k0; k <= box.k1; k++) {
                    coolUnder += rowCoolUnder[k];
                    meltKgSum += rowMeltKg[k];
                    meltJSum += rowMeltJ[k];
                }
            }
            for (int k = box.k0; k <= box.k1; k++) {
                underKg += rowUnder[k];
                if (rowHeldLo[k] <= rowHeldHi[k]) {
                    held.include(rowHeldLo[k], k);
                    held.include(rowHeldHi[k], k);
                }
            }
        }

        // what rests is deposit, its traced part from the surge; what still moves when time ran out is flowing
        float[] depM = new float[n], depC = new float[n], surgeM = new float[n], loftKg = new float[n], loftS = new float[n];
        Arrays.fill(depC, Float.NaN);
        Arrays.fill(loftS, Float.NaN);
        double depKg = 0, surgeDepKg = 0, flowKg = 0, depVol = 0, carriedFlowKg = 0;
        float[] underM = new float[n], underSurgeM = new float[n], sDepC = new float[n];
        Arrays.fill(sDepC, Float.NaN);
        float[] coolingK = cool != null ? new float[n] : null;
        double coolDeposit = 0, coolFlowing = 0;
        for (int c = 0; c < n; c++) {
            if (surge.settledKg[c] > 0) sDepC[c] = (float) (surge.settledK(c) - 273.15);
            underM[c] = (float) under[c];
            underSurgeM[c] = (float) underSurge[c];
            carriedFlowKg += surge.g[c] * area;
            if (lofted[c] != 0) {
                loftKg[c] = (float) lofted[c];
                loftS[c] = (float) (loftedT[c] / lofted[c]);
            }
            flowKg += surge.m[c] * area;
            if (cool != null) {
                if (h[c] > 0 && qx[c] == 0 && qz[c] == 0) {
                    coolDeposit += cool[c];
                    coolingK[c] = (float) (cool[c] / h[c]);
                } else {
                    // cooling where nothing rests is still flowing (a cell emptied to 0 keeps the rounding of its share)
                    coolFlowing += cool[c];
                }
            }
            if (h[c] == 0) continue;
            if (qx[c] != 0 || qz[c] != 0) {
                flowKg += rho * area * h[c];
                continue;
            }
            depKg += rho * area * (h[c] - tr[c]);
            surgeDepKg += rho * area * tr[c];
            depVol += area * h[c];
            if (h[c] > 0) {
                depM[c] = (float) h[c];
                depC[c] = (float) in.temperatureC;
                surgeM[c] = (float) tr[c];
            }
        }

        // event: runout to the farthest inundated cell, drop from the ground at the ring's centre
        int ci = Math.min(nx - 1, Math.max(0, (int) Math.floor(in.centreXM / dx)));
        int ck = Math.min(nz - 1, Math.max(0, (int) Math.floor(in.centreZM / dx)));
        double zc = in.ground[ci + ck * nx];
        double runout = 0, drop = 0;
        int wet = 0, surged = 0;
        for (int c = 0; c < n; c++) if (!Float.isNaN(sArrival[c])) surged++;
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                if (Float.isNaN(arrival[c]) || in.water[c]) continue;
                wet++;
                double d = Math.hypot((i + 0.5) * dx - in.centreXM, (k + 0.5) * dx - in.centreZM);
                if (d > runout) {
                    runout = d;
                    drop = zc - in.ground[c];
                }
            }
        Event event = new Event(depVol, runout, drop, runout > 0 ? drop / runout : Double.NaN, wet * area, surged * area);
        // the lofted clasts' centre and the cells they left from, for the co-PDC plume
        double loftSolidsKg = 0, loftX = 0, loftZ = 0, loftAll = 0, loftAllX = 0, loftAllZ = 0;
        int loftCells = 0;
        for (int k = 0; k < nz; k++) {
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                if (!(lofted[c] > 0)) continue;
                loftCells++;
                double sKg = Math.max(0, loftedSolids[c]), cx = (i + 0.5) * dx, cz = (k + 0.5) * dx;
                loftSolidsKg += sKg;
                loftX += sKg * cx;
                loftZ += sKg * cz;
                loftAll += lofted[c];
                loftAllX += lofted[c] * cx;
                loftAllZ += lofted[c] * cz;
            }
        }
        // weighted by the clasts; by the whole mixture where it carried none
        Lofting lofting = new Lofting(loftedKg - carriedLoftedKg, carriedLoftedKg, loftedM3,
                loftSolidsKg > 0 ? loftX / loftSolidsKg : loftAll > 0 ? loftAllX / loftAll : Double.NaN,
                loftSolidsKg > 0 ? loftZ / loftSolidsKg : loftAll > 0 ? loftAllZ / loftAll : Double.NaN, loftCells * area, loftStartS, loftEndS,
                airLoftedKg, loftedCap > 0 ? loftedHeat / loftedCap : Double.NaN);
        return new Result(depM, depC, peakP, peakC, flowX, flowZ, arrival, underM, surgeM, sPeakP, sX, sZ, sRho, sH, sArrival, loftKg, loftS,
                underSurgeM, passEnd, peakH, sPassEnd, sRhoAt, sHAt, sCAt, sDepC, sWAt, sDAt, event, new Books(inKg, depKg, surgeDepKg, underKg, loftedKg, leftKg, flowKg,
                carriedInKg, carriedLoftedKg, surge.carriedLeftKg, carriedFlowKg, surge.entrainedKg), lofting,
                shore != null ? new Steam(stPeak, stRatio, blastS, blastRate, blastCrit, blastH) : null,
                cool != null ? melt(melted, meltFrom, meltTo, coolingK, meltKgSum, meltJSum, heatPerCool * area, coolDeposit, coolUnder,
                        coolLeft / area, coolFlowing, coolRisen) : null, t, steps);
    }

    /**
     * The phase's {@link Melt}: cooling sums (m K a cell, or m³ K / area for what left) turned into joules by
     * {@code joulesPerCool} (ρ c_p × a cell's area).
     */
    private static Melt melt(double[] melted, float[] from, float[] to, float[] coolingK, double meltKg, double meltJ, double joulesPerCool,
                             double deposit, double under, double left, double flowing, double risen) {
        float[] water = new float[melted.length];
        for (int c = 0; c < melted.length; c++) water[c] = (float) melted[c];
        return new Melt(water, from, to, coolingK, meltKg, meltJ, deposit * joulesPerCool, under * joulesPerCool, left * joulesPerCool,
                flowing * joulesPerCool, risen * joulesPerCool);
    }

    /**
     * A box of cells, rows {@code k0..k1} and columns {@code i0..i1}, empty when {@code i0 > i1}. A step works only on
     * the box around the cells either layer holds (and the entry ring while it feeds), one cell wider on each side: a
     * step moves nothing farther than one cell, and a face between two empty cells moves nothing. So the step does the
     * same sums in the same order as over the whole grid, and the result is the same bit for bit.
     */
    static final class Box {
        final int nx, nz;
        int i0, i1, k0, k1;

        Box(int nx, int nz) {
            this.nx = nx;
            this.nz = nz;
            clear();
        }

        /** Makes the box empty. */
        void clear() {
            i0 = k0 = Integer.MAX_VALUE;
            i1 = k1 = Integer.MIN_VALUE;
        }

        /** Grows the box to take in cell {@code (i, k)}. */
        void include(int i, int k) {
            if (i < i0) i0 = i;
            if (i > i1) i1 = i;
            if (k < k0) k0 = k;
            if (k > k1) k1 = k;
        }

        /** Sets the box to {@code a} and {@code b} (either may be null or empty) and one cell around, within the grid. */
        void around(Box a, Box b) {
            clear();
            take(a);
            take(b);
            if (i0 > i1) return;
            i0 = Math.max(0, i0 - 1);
            k0 = Math.max(0, k0 - 1);
            i1 = Math.min(nx - 1, i1 + 1);
            k1 = Math.min(nz - 1, k1 + 1);
        }

        private void take(Box o) {
            if (o == null || o.i0 > o.i1) return;
            include(o.i0, o.k0);
            include(o.i1, o.k1);
        }

        /**
         * The first and last x faces to work in a row: face {@code f} lies between cells {@code f − 1} and {@code f}. The
         * faces at the box's own edges lie between two empty cells and are left out, unless they are the grid's edges.
         */
        int faceX0() {
            return i0 == 0 ? 0 : i0 + 1;
        }

        int faceX1() {
            return i1 == nx - 1 ? nx : i1;
        }

        /** As {@link #faceX0}, along z. */
        int faceZ0() {
            return k0 == 0 ? 0 : k0 + 1;
        }

        int faceZ1() {
            return k1 == nz - 1 ? nz : k1;
        }
    }

    /** The traced share of a cell's thickness, for the flux of the trace. */
    private static double share(double tr, double h) {
        return h > 0 ? tr / h : 0;
    }

    /** Physical flux along a face's normal into {@code out}: mass, normal momentum (with pressure), tangential momentum. */
    private static void flux(double h, double qn, double qt, double cosA, double[] out) {
        if (h < MIN_FLOWING_M) {
            out[0] = 0;
            out[1] = 0.5 * G * cosA * Math.max(0, h) * h;
            out[2] = 0;
            return;
        }
        double un = qn / h;
        out[0] = qn;
        out[1] = qn * un + 0.5 * G * cosA * h * h;
        out[2] = qt * un;
    }

    /** Largest signal speed along a face's normal. */
    private static double speed(double h, double qn, double cosA) {
        if (h <= 0) return 0;
        return (h < MIN_FLOWING_M ? 0 : Math.abs(qn / h)) + Math.sqrt(G * h * cosA);
    }
}
