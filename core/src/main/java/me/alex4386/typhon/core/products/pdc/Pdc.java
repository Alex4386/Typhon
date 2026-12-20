package me.alex4386.typhon.core.products.pdc;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.FieldView.Current;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.DenseCurrent;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.PdcListener;
import me.alex4386.typhon.core.plumbing.PlumbingEvent;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.TerrainView;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import me.alex4386.typhon.core.platform.Keys;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * Dense pyroclastic density currents in the world (products plan P11): a vent's collapse, in release phases, solved off
 * the tick by {@link DenseLayer} over the ground as the terrain model holds it, and booked into the deposit ledger and the
 * heat field at each cell's arrival.
 *
 * <p>Phases, like the tephra's ({@link Tephra}): each erupting step adds its collapse solids to the vent's open phase.
 * The column's collapse is {@code pdc − domeCollapse} with its gas taken out ({@link VentOutput#exitGasFraction}); the
 * dome-collapse shortcut ({@link VentOutput#domeCollapseKgPerS}) is taken as solids. A phase closes when the rate or the
 * collapse height moves by {@link Tephra#HEIGHT_CHANGE} from where it began, or after {@link Tephra#PHASE_S}.
 *
 * <p>A closed phase asks the terrain for its reach ({@link #reachBlocks}) and takes its snapshot in budgeted pieces
 * through {@link Solvers} (one in flight per vent): the heights averaged over each cell of
 * {@link DenseLayer#BLOCKS_PER_CELL}², the deposits the ledger owes and has not written yet, and the standing water.
 * Heights are the terrain's tiles where it holds them, else what {@link World#surfaceY} works out from the observed
 * surface; the phase does not wait for the terrain (flag: a round over a reach of a hundred tiles did not finish in
 * 6000 ticks of the tick guard, and only heights are read). Phases closed while one solves merge, past
 * {@link Tephra#MAX_WAITING}; none is dropped. A snapshot starts only once every phase closed before it is taken up
 * and every cell that may be booked before it is ({@link #groundSettled}), so that a flow runs over the same deposits
 * whatever the workers' speed and the budget (flag: deposits of other products and the glass booked meanwhile are not
 * held back).
 *
 * <p>Results are taken up in the order their phases closed. A cell's deposit is booked when the world's clock reaches
 * its arrival ({@code startS} of its phase + the solver's arrival), at once where that is past, and only once no phase
 * still open or unsolved could book before it: the ledger gets the same layers in the same order whatever the workers'
 * speed. Each block column of the cell takes the cell's thickness.
 *
 * <ul>
 * <li>Kind: {@code TUFF} where the current is hotter than {@link #WELDING_C} on land; else lapilli as {@code PUMICE}
 * lighter than water and {@code SCORIA} otherwise, and ash as {@code ASH} by silica, split by the share of the
 * conduit's sizes coarser than 2 mm. Under water nothing welds (flag): it is quenched. Lapilli entering water that float
 * at the gas they keep hot go to the rafts instead (products P15c, {@link me.alex4386.typhon.core.products.Rafts}).</li>
 * <li>Heat: on land the deposit's sensible heat above the air goes into {@code HeatField.addSurfaceHeat} as it is
 * booked. Under water it goes to the water (products plan P12d, {@link Littoral}): vesicular clasts boil a share of it
 * into steam (Dufek et al. 2007 eq. 6), let out as H₂O at the cell through {@link World#steam}; the rest heats the water
 * and is only counted ({@link #waterHeatJ}; flag: the water holds no heat).</li>
 * </ul>
 *
 * <p>Littoral blasts (products plan P12d): where the steam rate per area at a water cell passes Dufek et al.'s critical
 * rate (eq. 27) for the dense layer running in, a {@link PlumbingEvent.LittoralBlast} is raised once per phase and cluster
 * of such cells, when its first cell is booked. Its base surge and landforms are later steps (P13, P19).
 *
 * <p>Eruptions that ran inside a sprint (products plan P11c, for the edifice of P8): {@link #aged} takes a record's
 * collapse, and releases it as phases of {@link Tephra#PHASE_S} over the eruption's duration up to now, one at a time:
 * the next is closed once the last is taken up and its cells before the next's start are booked, so each flow runs over
 * the deposits of the one before. {@link #idle} tells the edifice when the next record may go.
 *
 * <p>Sources (products plan P12b): the column's collapse enters the surge ({@link DiluteLayer}) on the ring at √(2 g H),
 * as the collapsing core's mixture; the dense layer forms from it by sedimentation (Doyle et al. 2010). The dome-collapse
 * shortcut ({@link VentOutput#domeCollapseKgPerS}) enters the dense layer at rest (Kelfoun et al. 2017); it stays until
 * the classifier counts the domes' own collapses. A failing sector of a dome
 * ({@link me.alex4386.typhon.core.products.DomeCollapse}, products plan P17c) enters through {@link #collapse} as a phase
 * of its own, at its toe, with the speed of what is left of its fall. The air over each cell is the vent's
 * ({@link World#air}).
 * What settled from the surge, traced through the dense layer, is booked as {@code ASH} by silica, on land and under
 * water; the rest by the kinds below.
 *
 * <p>Books (kg of solids): collapsed = booked on land from the dense layer + booked on land from the surge + booked under
 * water + lofted by the surge (handed to the tephra as co-PDC plumes, P12c) + left the domain + still moving when the solver's
 * time ran out + failed + rounded + in phases and waiting cells ({@link #inFlightKg}). The surge's carried gas, air and
 * liquid water are not in them. Of an aged record, the whole record counts as collapsed when it is handed over; what is
 * not released yet is in its phases.
 *
 * <p>Passages (products plan P13a): as a cell is booked, its passage (each layer's arrival and end, its state at its
 * pressure peak) is published to the {@link FieldView} ({@link #view}), where the effects read it on any thread, and
 * handed to the {@link PdcDisplay} ({@link #display}, products plan P13d) with the co-PDC plumes.
 *
 * <p>Trees and wood (products plan P13b): as each block column of a cell with a published passage is booked, the
 * alterations of the passage are queued for the {@link BlockWriter#ALTER} class ({@link #writer}), on the block over the
 * floor: {@link Alteration#TOPPLE} (the host measures the tree there and asks {@link TreeFall}), then the heat's
 * ({@link TreeFall#heat}). Where the column's deposit on land is at least {@link TreeFall#CHARRING_C} hot,
 * {@link Alteration#CHAR} goes on each block it raised: the blocks it buries. Under water nothing chars (flag: quenched).
 * The ops wait in a queue of their own, one entry a column however many blocks char, and go to the writer within its
 * allowance, so the booking never waits for them; they are made in booking order whatever the workers' speed, a WRECK
 * (P13c) ahead of the columns' ops. A column holds one entry at most: a passage booked on a column whose entry still
 * waits joins it (the host reads the latest passage at TOPPLE; the hotter heat's op; the CHAR runs as one run from the
 * lowest to the highest block). So the queue is bounded by the columns the currents reached, not by how often they
 * passed. It is not saved (flag).
 *
 * <p>Glass, doors and walls (products plan P13): as each column with a published passage is booked, the glass, doors and
 * masonry players placed in it ({@link #windows}) are looked at. A block whose face looks into a layer's flow (the side
 * nearer the flow's vector, as {@link TreeFall#direction}) breaks where that layer's mean load over the face passes
 * {@link Walls#breakPa} of its class at the layer's temperature: {@link Alteration#WRECK}. The face's height is taken over
 * the floor of the column in front of it, a block being 1 m or the world's block length by {@code bombs.apparentHitArea}
 * (D6, {@link World#apparentHitArea}). Once the host has applied it ({@link #receipt}), its share of the block
 * ({@link Walls#share}) is booked into the deposit of its column as {@link BlockKind#DEBRIS} (flag), on the floor the
 * column was booked on: glass as glass, masonry rubble with the current's silica (flag: it takes the deposit's palette).
 *
 * <p>Snow and ice (products plan P26c): the snapshot reads the frozen blocks of each column ({@link World#frozen}); the
 * dense layer melts them as it moves and cools by it ({@link DenseLayer.Snow}). The land deposit is booked as cool as the
 * melt left it, so the melt's heat never reaches the heat field. Once a phase is booked its meltwater goes to the lahars
 * ({@link #lahars}) and the blocks it melted are queued as {@link Alteration#MELT_SNOW} ({@link #melted}).
 *
 * <p>Used on the world's thread only, but for {@link #compute}, which is pure.
 */
public final class Pdc implements PdcListener {
    /** What the phases read and write of the world. */
    public interface World {
        double clockS();

        /** Asks the terrain model for a rectangle of columns (inclusive). */
        void require(int x0, int z0, int x1, int z1);


        /** The terrain as it is now: immutable, read off the thread. */
        TerrainView terrain();

        /**
         * Whether what the surface model knows around a rectangle (inclusive) is still on disk: its read is started,
         * and asking for those columns now would wait for the disk.
         */
        boolean onDisk(int x0, int z0, int x1, int z1);

        /** Top of the ground at a column (blocks) where the terrain's view does not hold it. */
        double surfaceY(int x, int z);

        /** Whether water stands on a column, as last observed. */
        boolean wet(int x, int z);

        /** The best known floor of a column now: the world reads' where they hold it, else the terrain's; UNKNOWN where only estimated. */
        int floorY(int x, int z);

        /** Air temperature over a column (°C). */
        double airC(int x, int z);

        /** Heat arriving on the surface of a column (J). */
        void heat(int x, int z, double joules);

        /** {@code scale.ashDisplayThickness} (m). */
        double displayM();

        /**
         * Steam (kg) let out at a column's water surface, from a density current's clasts entering the water (products plan
         * P12d): {@code GasField.injectSurface} as H₂O.
         */
        default void steam(long uid, int x, int z, double kg) {}

        /** The air over a vent, as the column's ({@link Column.Air}); standard calm air where the world has no atmosphere. */
        default Column.Air air(int x, int ventY, int z, GeoScale scale) {
            return Column.Air.standard(scale.elevationM(ventY + 1));
        }

        /** Sea level as the host reports it (block y of the water's surface), or {@link HostWorld#UNKNOWN}. */
        default int seaLevelY() {
            return HostWorld.UNKNOWN;
        }

        /**
         * {@code bombs.apparentHitArea} (D6, products plan P13c): a player's block is 1 m high when the current loads its face;
         * off, the world's block length.
         */
        default boolean apparentHitArea() {
            return true;
        }

        /**
         * The snow and ice at the top of a column (products plan P26c): the SNOW and ICE blocks from its floor down, each
         * counted, as {@code ice << 8 | snow}; at most {@link #MAX_FROZEN_BLOCKS} in all. 0 where the floor is neither or
         * the column is not read.
         */
        default int frozen(int x, int z) {
            return 0;
        }
    }

    /** Most frozen blocks a column counts from its floor down (a work bound, flag). */
    public static final int MAX_FROZEN_BLOCKS = 8;
    /** Density of an ICE block (kg/m³): glacier ice (owner decision 11 of P26). */
    public static final double ICE_DENSITY = 917;
    /** Density of a SNOW block (kg/m³): firn, about the 560 kg/m³ Thouret et al. 2007 (read) measured at Nevado del Ruiz (owner decision 11 of P26, flag). */
    public static final double FIRN_DENSITY = 550;
    /** Latent heat of melting ice (J/kg), and the specific heat of ice (J/kg/K): standard values. */
    public static final double LATENT_FUSION = 3.34e5, ICE_HEAT = 2100;

    /** Frozen water a column holds (kg per m² of ground) by its {@link World#frozen} count, at {@code metresPerBlock}. */
    public static double frozenKgPerM2(int frozen, double metresPerBlock) {
        return ((frozen & 0xFF) * FIRN_DENSITY + ((frozen >>> 8) & 0xFF) * ICE_DENSITY) * metresPerBlock;
    }

    /** Heat a kg of snow or ice at the air's temperature (°C) takes to melt (J/kg): warmed to 0 °C, then melted. */
    public static double meltJPerKg(double airC) {
        return LATENT_FUSION + ICE_HEAT * Math.max(0, -airC);
    }

    /**
     * Temperature above which a dense current's deposit welds into tuff (°C): the middle of the 600–750 °C the plan
     * takes from Quane &amp; Russell 2005 (not read, <b>verify</b>). A flag: welding also needs load and time, and the
     * current's temperature here is its vent temperature, with no cooling by the air it took in.
     */
    public static final double WELDING_C = 675;
    /**
     * The reach is the energy line at this share of the ΔH/L of {@link DenseCurrent#heightOverLength} (flag): the regression is a mean (R² 0.61) and its
     * prediction band is not printed, so the square is made twice as long as the mean flow would run.
     */
    public static final double MOBILITY_MARGIN = 0.5;
    /** Most blocks a phase's square reaches from the vent on each side (a work and storage bound, flagged): 8 terrain tiles. */
    public static final int MAX_REACH_BLOCKS = 512;
    /** Fewest blocks it reaches: the entry ring and a few cells around it (numerical). */
    public static final int MIN_REACH_BLOCKS = 4 * DenseLayer.BLOCKS_PER_CELL;
    /** Longest the solver follows a phase's flow after its source stops (s; a work bound, flagged): what still moves then is booked unsettled. */
    public static final double MAX_FLOW_S = 3600;
    /** Water density (kg/m³): lapilli lighter than it are pumice, as {@code AshDeposits} has it. */
    static final double WATER_DENSITY = 1000;

    record VentKey(long uid, String vent) {}

    /**
     * Mass-weighted values of a phase, as sums of mass × value. Per kg of the phase's solids: the collapse height (its
     * column share, for the reach), temperature, clast density and heat capacity, silica, lapilli share; the share that
     * comes from the column and enters the surge ({@code W_COLUMN}); the surge's mixture mass and volume per kg of solids
     * ({@code W_SURGE_KG}, {@code W_SURGE_M3}); the column share times the collapse's temperature (°C) and height (m). The
     * clasts' size classes ({@link DiluteLayer.Grains}): the shares finer than {@link DiluteLayer#LOFT_CUT_M}
     * ({@code W_FINE}), from there to 2 mm ({@code W_ASH}) and coarser ({@code W_LAPILLI}), and each share times its
     * class's median diameter (m; {@code W_FINE_D}, {@code W_ASH_D}, {@code W_LAPILLI_D}; 0 where no sizes are known).
     * For the co-PDC plume (products plan P12c): the column share times the entrained air and
     * the liquid water in the collapsing core per kg of its solids ({@code W_SURGE_AIR}, {@code W_SURGE_LIQUID}; the rest of
     * what the surge carries is magmatic vapour), and the column's cross-wind entrainment β, the clasts' drag coefficient and
     * the umbrella's shape λ. The share of clasts with pores ({@code W_VESICULAR}: 1 where the output's porosity is above 0),
     * the ones that make steam in water (products plan P12d). The dense layer's fitted retarding stress T₀ (Pa) as the
     * volcano's {@code pdc.retardingStress} said at each step ({@code W_T0}; 0 where none was given:
     * {@link DenseLayer#RETARDING_STRESS_PA}); the solver gets it at the phase's own density ({@link DenseLayer#retardingStress}).
     */
    static final int W_HEIGHT = 0, W_TEMP = 1, W_DENSITY = 2, W_HEAT = 3, W_SILICA = 4, W_LAPILLI = 5, W_COLUMN = 6, W_SURGE_KG = 7,
            W_SURGE_M3 = 8, W_SURGE_C = 9, W_SURGE_H = 10, W_FINE = 11, W_SURGE_AIR = 12, W_SURGE_LIQUID = 13, W_BETA = 14, W_DRAG = 15,
            W_LAMBDA = 16, W_VESICULAR = 17, W_T0 = 18, W_FINE_D = 19, W_ASH = 20, W_ASH_D = 21, W_LAPILLI_D = 22, WEIGHTS = 23;
    /** The column's constants where a phase is given none (the tests' dense-only phases): the defaults. */
    private static final ConduitConfig DEFAULTS = new ConduitConfig();
    /** Clasts coarser than this are lapilli (m): 2 mm. */
    static final double LAPILLI_M = 2e-3;

    /**
     * A closed phase.
     *
     * @param seq the order phases closed in
     * @param massKg solids released
     * @param weighted sums of mass × value ({@code W_*})
     * @param air the air over the vent its column was solved under, or null (none solved: the world's is taken)
     */
    record Input(long seq, VentKey vent, int ventX, int ventY, int ventZ, GeoScale scale, double startS, double endS, double massKg,
                 double[] weighted, Column.Air air) {
        double w(int i) {
            return massKg > 0 ? weighted[i] / massKg : 0;
        }

        Input merge(Input b) {
            double[] w = new double[WEIGHTS];
            for (int i = 0; i < WEIGHTS; i++) w[i] = weighted[i] + b.weighted[i];
            return new Input(seq, vent, ventX, ventY, ventZ, scale, startS, b.endS, massKg + b.massKg, w, b.air != null ? b.air : air);
        }

        /** Solids that enter the dense layer at rest (kg): the dome shortcut and a column collapse with no core solved. */
        double denseKg() {
            return massKg * Math.clamp(1 - w(W_COLUMN), 0, 1);
        }

        /**
         * Height the dense layer's source falls from (m): the dome shortcut's 0 (it enters at rest, Kelfoun et al. 2017)
         * and a column collapse's own where it has no core solved and enters the dense layer, mass-weighted over both.
         */
        double denseFallM() {
            double dense = 1 - w(W_COLUMN);
            return dense > 1e-12 ? Math.max(0, w(W_HEIGHT) - w(W_SURGE_H)) / dense : 0;
        }

        /** Bulk density of the current (kg/m³). */
        double bulkDensity() {
            return DenseCurrent.bulkDensity(w(W_DENSITY));
        }
    }

    /** A vent's phase while steps add to it. */
    static final class Open {
        final VentKey key;
        final int ventX, ventY, ventZ;
        final GeoScale scale;
        final double startS, rateRef, heightRef;
        double endS, massKg;
        final double[] weighted = new double[WEIGHTS];
        /** The air of the last step's column, or null. */
        Column.Air air;

        Open(VentKey key, int ventX, int ventY, int ventZ, GeoScale scale, double startS, double rateRef, double heightRef) {
            this.key = key;
            this.ventX = ventX;
            this.ventY = ventY;
            this.ventZ = ventZ;
            this.scale = scale;
            this.startS = startS;
            this.rateRef = rateRef;
            this.heightRef = heightRef;
        }
    }

    /**
     * An aged eruption's collapse, released a phase of {@link Tephra#PHASE_S} at a time.
     *
     * @param perKg the {@code W_*} values per kg of solids
     */
    static final class Aged {
        final VentKey key;
        final int x, y, z;
        final GeoScale scale;
        final double startS, endS, massKg;
        final double[] perKg;
        /** Phases it is released in: {@link Tephra#PHASE_S} each, the last what is left of its duration. */
        final long count;
        /** Phases released, and their mass (kg). */
        long released;
        double releasedKg;

        Aged(VentKey key, int x, int y, int z, GeoScale scale, double startS, double endS, double massKg, double[] perKg) {
            this.key = key;
            this.x = x;
            this.y = y;
            this.z = z;
            this.scale = scale;
            this.startS = startS;
            this.endS = endS;
            this.massKg = massKg;
            this.perKg = perKg;
            this.count = Math.max(1, (long) Math.ceil((endS - startS) / Tephra.PHASE_S));
        }

        /** Start of the next phase (s). */
        double nextS() {
            return startS + released * Tephra.PHASE_S;
        }
    }

    /** A phase's square: its grid's corner block and its size in cells. */
    record Square(int originX, int originZ, int nx, int nz) {
        int x1() {
            return originX + nx * DenseLayer.BLOCKS_PER_CELL - 1;
        }

        int z1() {
            return originZ + nz * DenseLayer.BLOCKS_PER_CELL - 1;
        }
    }

    /**
     * What a phase's solver needs: the phase, its square, the terrain it was taken over, the heights (m above the datum; a
     * wet cell's is its water's surface), the standing water, the air's density, pressure (Pa) and temperature (K) over each
     * cell, the air over the vent the co-PDC plume rises through, and the water's temperature (°C).
     */
    record Snapshot(Input phase, Square square, TerrainView view, float[] ground, boolean[] water, float[] airDensity, float[] airPressurePa,
                    float[] airTemperatureK, Column.Air air, double waterC, float[] frozenKgPerM2) {
        /** A snapshot over ground with no snow or ice. */
        Snapshot(Input phase, Square square, TerrainView view, float[] ground, boolean[] water, float[] airDensity, float[] airPressurePa,
                 float[] airTemperatureK, Column.Air air, double waterC) {
            this(phase, square, view, ground, water, airDensity, airPressurePa, airTemperatureK, air, waterC, null);
        }
    }

    /** A phase's flow: the solver's result, its cells in booking order, and what the books need. */
    static final class Result implements ApplyQueue.Result {
        final Input input;
        final Square square;
        final TerrainView view;
        final DenseLayer.Result flow;
        /** Cells with something to book, by arrival then index. */
        final int[] order;
        /** Mass of the deposit fields as booked (kg): on land and under water, from the float fields. */
        final double landKg, waterKg;
        final boolean failed;
        /** What the surge lofted, for the tephra (products plan P12c); null where it lofted no clasts. */
        Tephra.Lofted plume;
        /** Steam per kg at the shore (products plan P12d); null where none. The water's temperature (°C). */
        Littoral.Shore shore;
        double waterC;
        /** The surge's inputs the solver ran with, for the published passages (products plan P13a); null where it failed. */
        DiluteLayer.Input surge;
        /** Littoral blasts by the cell whose booking raises them (products plan P12d). */
        Map<Integer, PlumbingEvent.LittoralBlast> blasts = Map.of();
        Pdc into;

        Result(Input input, Square square, TerrainView view, DenseLayer.Result flow, int[] order, double landKg, double waterKg, boolean failed) {
            this.input = input;
            this.square = square;
            this.view = view;
            this.flow = flow;
            this.order = order;
            this.landKg = landKg;
            this.waterKg = waterKg;
            this.failed = failed;
        }

        @Override
        public Object source() {
            return input.vent;
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            return new Batch(this, later);
        }

        @Override
        public boolean apply(StepBudget budget) {
            into.arrived.put(input.seq, this);
            budget.work(1);
            return true;
        }

        /** World time a cell is booked at (s): its arrival, or the solver's end for a deposit thinner than the inundation filter. */
        double atS(int cell) {
            float a = flow.arrivalS()[cell];
            return input.startS + (Float.isNaN(a) ? flow.endS() : a);
        }
    }

    /** Two results of a vent that waited in the apply queue together: handed over as they are. */
    record Batch(ApplyQueue.Result a, ApplyQueue.Result b) implements ApplyQueue.Result {
        @Override
        public Object source() {
            return a.source();
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            return new Batch(this, later);
        }

        @Override
        public boolean apply(StepBudget budget) {
            a.apply(budget);
            b.apply(budget);
            return true;
        }
    }

    /** A taken-up result whose cells are being booked. */
    static final class Booking {
        final Result r;
        int next, column;
        /** The passage of the cell being booked ({@link #current}), taken at its first column. */
        Current passage;

        Booking(Result r) {
            this.r = r;
        }

        double atS() {
            return r.atS(r.order[next]);
        }
    }

    private final Solvers solvers;
    private final DepositLedger ledger;
    private final World world;
    private Events events = (uid, e) -> {};
    /** Where the surge's lofted clasts go as co-PDC plumes (products plan P12c); null: they are only booked as lofted. */
    private Tephra tephra;
    private final LinkedHashMap<VentKey, Open> open = new LinkedHashMap<>();
    private final LinkedHashMap<VentKey, ArrayDeque<Input>> waiting = new LinkedHashMap<>();
    /** Closed phases not taken up yet, by seq: their start (s). */
    private final TreeMap<Long, Double> unsolved = new TreeMap<>();
    /** Closed phases not taken up yet, by vent. */
    private final HashMap<VentKey, Integer> unsolvedOf = new HashMap<>();
    /** Aged eruptions whose collapse is being released, by vent. */
    private final LinkedHashMap<VentKey, Aged> aged = new LinkedHashMap<>();
    /** Results come back, waiting their turn. */
    final HashMap<Long, Result> arrived = new HashMap<>();
    private final PriorityQueue<Booking> booking = new PriorityQueue<>(
            Comparator.<Booking>comparingDouble(Booking::atS).thenComparingLong(b -> b.r.input.seq));
    private long nextSeq;

    /**
     * Books since this was made (kg of solids): collapsed into phases; booked on land from the dense layer and from the
     * surge (what settled from it, as ash); under water; lofted by the surge (handed to the tephra as co-PDC plumes where one
     * is linked, {@link #tephra}: products plan P12c); left the domain; still moving at the solver's limit.
     */
    public double collapsedKg, bookedKg, surgeBookedKg, underWaterKg, loftedKg, leftKg, unsettledKg;
    /** Of what went under water, the lapilli that floated and were handed to the rafts (kg; products P15c). */
    public double raftedKg;
    /** The pumice rafts (products P15c), or null. */
    private me.alex4386.typhon.core.products.Rafts rafts;

    /** Sets the rafts: the lapilli of a current entering water that float go there. */
    public void rafts(me.alex4386.typhon.core.products.Rafts rafts) {
        this.rafts = rafts;
    }

    /** The lapilli's middle size (m): their class's median, else the smallest lapilli (flag). */
    static double lapilliM(Input in) {
        double share = in.w(W_LAPILLI), d = in.w(W_LAPILLI_D);
        return share > 0 && d > 0 ? d / share : LAPILLI_M;
    }
    /** Of the collapsed, what aged eruptions handed over (kg); the deposit booked on land and under water (m³ of bulk deposit). */
    public double agedKg, bookedM3;
    /** Phases whose solver failed (their mass), and the solvers' rounding of the deposit fields to floats (kg, either sign). */
    public double failedKg, roundedKg;
    /** In phases (open, waiting, solving, not taken up) and in cells not booked yet (kg). */
    public double phaseKg, pendingKg;
    /** Phases closed, merged while waiting, flows taken up, failures, cells booked, flows that started. */
    public long phases, phasesMerged, flows, failures, cellsBooked, started;
    /** Heat given to the ground (J). */
    public double heatJ;
    /**
     * At the shore (products plan P12d): steam let out (kg), heat left in the water (J; counted only), littoral blasts
     * raised.
     */
    public double steamKg, waterHeatJ;
    public long littoralBlasts;
    /** The most closed phases waiting at once. */
    public int peakWaiting;
    /** The last co-PDC plume taken up, or null. */
    private Tephra.Lofted lastPlume;
    /** Where each booked cell's passage is published (products plan P13a); null: nowhere. */
    private FieldView view;
    /** Where the alterations of the passages go (products plan P13b); null: none are made. */
    private BlockWriter writer;
    /**
     * The alterations of the booked columns waiting for the writer's allowance, one entry a column in booking order: x, the
     * block over the floor, z, the heat's op ordinal + 1 (0: none), and the blocks the deposit raised that char, as
     * {@code from << 16 | to} over that block's floor (0: none). An entry is handed over as TOPPLE, the heat's op, then
     * a CHAR a block ({@link #headStage}), so that a column takes the same five ints however thick its deposit.
     */
    private int[] alterations = new int[ENTRY * MIN_ENTRIES];
    /** Sequence numbers of the first entry in {@link #alterations} and of the next to come; entry s sits at slot s mod the capacity. */
    private long alterHead, alterTail;
    /** The waiting entry of each column, by its sequence number. */
    private final Long2LongOpenHashMap alterOf = new Long2LongOpenHashMap();
    /** Entries {@link #alterations} has room for when nothing waits (a power of two). */
    private static final int MIN_ENTRIES = 1024;
    /** Of the head entry of {@link #alterations}: the ops already handed over. */
    private int headStage;
    /** WRECK waiting for the writer's allowance: x, y, z; handed over before the columns' ops (a player's block, not a no-op). */
    private final IntArrayFIFOQueue wrecks = new IntArrayFIFOQueue();
    /** Ops in {@link #alterations} and {@link #wrecks} not handed over yet. */
    private long pendingOps;
    /** Ints a column's entry takes in {@link #alterations}. */
    private static final int ENTRY = 5;
    /** Alterations queued for the writer since this was made (products plan P13b), by {@link Alteration} ordinal. */
    public final long[] altered = new long[Alteration.values().length];
    /** The glass, doors and masonry players placed (products plan P13); null: none is broken. */
    private Windows windows;

    /** A block a passage broke, waiting for the host to apply it and then to be booked into its column. */
    private record Wreck(int x, int y, int z, int floor, double share, double density, double silica, double metresPerBlock, double tempC, double atS) {}

    private record Spot(int x, int y, int z) {}

    /** WRECK queued and not applied yet, by block. */
    private final Map<Spot, Wreck> wrecking = new HashMap<>();
    /** WRECK applied, waiting for their column's region to be booked into, in the order they were applied. */
    private final ArrayDeque<Wreck> wrecked = new ArrayDeque<>();
    /**
     * Melt of snow and ice (products plan P26c): water melted (kg), the heat it took (J), of that the heat the land deposits
     * lost (J: not given to the heat field), meltwater handed to the lahars (m³), frozen blocks queued to melt.
     */
    public double meltKg, meltJ, meltDepositJ, meltHandedM3;
    public long meltBlocks;
    /** Where meltwater goes as lahars (products plan P26c); null: it is only counted. */
    private me.alex4386.typhon.core.products.lahar.Lahars lahars;
    /** MELT_SNOW waiting for the writer's allowance: x, y, z (products plan P26c). */
    private final IntArrayFIFOQueue melts = new IntArrayFIFOQueue();

    /** Hands the meltwater of each phase to {@code lahars} once the phase is booked (products plan P26c). */
    public void lahars(me.alex4386.typhon.core.products.lahar.Lahars lahars) {
        this.lahars = lahars;
    }

    /** Glass broken (WRECK queued; products plan P13c), doors and masonry broken (WRECK queued), and what of them was booked into the deposits (kg, m³ solid). */
    public long windowsBroken, wallsBroken;
    public double wreckedKg, wreckedM3;

    public Pdc(Solvers solvers, DepositLedger ledger, World world) {
        this.solvers = solvers;
        this.ledger = ledger;
        this.world = world;
    }

    /** Where each booked cell's passage and each co-PDC plume is drawn (products plan P13d); null: nowhere. */
    private PdcDisplay display;

    /** Draws each booked cell's passage and each co-PDC plume with {@code display} (products plan P13d). */
    public void display(PdcDisplay display) {
        this.display = display;
    }

    /** Publishes each booked cell's passage to {@code view} (products plan P13a), for the effects on any thread. */
    public void view(FieldView view) {
        this.view = view;
    }

    /** Queues the alterations of the passages for {@code writer}'s {@link BlockWriter#ALTER} class (products plan P13b). */
    public void writer(BlockWriter writer) {
        this.writer = writer;
    }

    /** Alterations booked and not handed to the writer yet. */
    public int pendingAlterations() {
        return (int) Math.min(Integer.MAX_VALUE, pendingOps);
    }

    /** Looks at the glass, doors and masonry players placed as the passages are booked, and breaks them (products plan P13). Needs {@link #writer}. */
    public void windows(Windows windows) {
        this.windows = windows;
    }

    /** WRECK queued, or applied and not booked yet. */
    public int pendingWrecks() {
        return wrecking.size() + wrecked.size();
    }

    /**
     * The receipt of the {@link BlockWriter#ALTER} class: a WRECK applied is booked in a step; one refused (the block was
     * closed or protected) leaves the block where it is, for a later passage.
     */
    public void receipt(int x, int y, int z, int op, byte mode, boolean done) {
        if (mode != BlockWriter.MODE_ALTER || op != Alteration.WRECK.ordinal()) return;
        Wreck w = wrecking.remove(new Spot(x, y, z));
        if (w != null && done) wrecked.add(w);
    }

    @Override
    public void events(Events events) {
        this.events = events == null ? (uid, e) -> {} : events;
    }

    /**
     * Hands what the surges loft to {@code tephra} as co-PDC plumes (products plan P12c), and holds its landing back while a
     * phase that may still loft is unsolved ({@link #loftGate}), so that its raster does not depend on the workers' speed.
     */
    public void tephra(Tephra tephra) {
        this.tephra = tephra;
        if (tephra != null) tephra.upstream(this::loftGate);
    }

    /**
     * No co-PDC plume handed on later can start before this (s): the earliest start of a phase still open, unsolved or not
     * released. A phase's plume starts when its first surge lofts, at or after the phase's start.
     */
    public double loftGate() {
        return gate();
    }

    /** The last co-PDC plume taken up (products plan P12c), or null. */
    public Tephra.Lofted lastPlume() {
        return lastPlume;
    }

    /** Collapse not booked yet (kg): in phases and in cells waiting for their time. */
    public double inFlightKg() {
        return phaseKg + pendingKg;
    }

    /** Closed phases waiting for a solver now. */
    public int waiting() {
        int n = 0;
        for (ArrayDeque<Input> q : waiting.values()) n += q.size();
        return n;
    }

    /** Whether anything is still to be solved or booked. */
    public boolean busy() {
        return !open.isEmpty() || !unsolved.isEmpty() || !booking.isEmpty() || !aged.isEmpty();
    }

    /**
     * Whether a vent has nothing to release, solve or book: the next eruption of a sprint may go, and runs over all this
     * one laid.
     */
    public boolean idle(long uid, String vent) {
        VentKey key = new VentKey(uid, vent);
        if (aged.containsKey(key) || open.containsKey(key) || unsolvedOf.getOrDefault(key, 0) > 0) return false;
        for (Booking b : booking) if (b.r.input.vent.equals(key)) return false;
        return true;
    }

    // ---- steps of the vents ----

    @Override
    public void step(long uid, ConduitState c, VentOutput out, ConduitConfig config, double dtS, GeoScale scale) {
        if (!(dtS > 0)) return;
        // the submarine fountain's share is laid on the floor by the launcher (BombField, products P15b), not run as currents
        double rate = out.currentSolidsKgPerS();
        double[] w = perKg(out, config, c.magma().silicaWt(), rate);
        if (w == null) return;
        add(uid, c.vent, c.ventX, c.ventY, c.ventZ, scale, dtS, rate, w, out.column != null ? out.column.air() : null);
    }

    @Override
    public double[] summary(VentOutput out, ConduitConfig config, double silicaWt) {
        return perKg(out, config, silicaWt, out.pdcSolidsKgPerS());
    }

    /**
     * An output's collapse per kg of its solids ({@link VentOutput#pdcSolidsKgPerS}): the {@code W_*} values; null where
     * nothing collapses. The column's collapse falls from where the jet stalls; the dome shortcut slumps from the vent
     * (flag), so the height is the column's share of it.
     *
     * <p>Products plan P12b: the column's collapse enters the surge, as the collapsing core's mixture at the stall
     * ({@link Column.Result#collapseDensity}, its temperature and its solids' share); the dense layer forms from it by
     * sedimentation (Doyle et al. 2010). A column collapse with no core solved (no column, or a total collapse whose top
     * was not reached) goes to the dense layer with the dome shortcut (flag).
     */
    static double[] perKg(VentOutput out, ConduitConfig config, double silicaWt) {
        return perKg(out, config, silicaWt, out.pdcSolidsKgPerS());
    }

    /** {@link #perKg(VentOutput, ConduitConfig, double)} of {@code rate} kg/s of the collapse's solids. */
    static double[] perKg(VentOutput out, ConduitConfig config, double silicaWt, double rate) {
        if (!(rate > 0)) return null;
        double columnSolids = Math.max(0, rate - Math.max(0, out.domeCollapseKgPerS));
        Column.Result col = out.column;
        double[] w = new double[WEIGHTS];
        double collapseM = col != null ? Math.max(0, col.collapseM()) : 0;
        w[W_HEIGHT] = collapseM * columnSolids / rate;
        double tempK = out.columnTemperatureK > 0 ? out.columnTemperatureK : out.exitTemperatureK;
        w[W_TEMP] = tempK - 273.15;
        w[W_DENSITY] = config.clastDensityKgPerM3;
        w[W_HEAT] = config.clastHeatCapacityJPerKgK;
        w[W_SILICA] = silicaWt;
        double median = out.columnGrainMedianM > 0 ? out.columnGrainMedianM : out.grainMedianM;
        w[W_LAPILLI] = lapilliShare(median, out.grainSigmaPhi);
        double[] cls = sizeClasses(median, out.grainSigmaPhi);
        if (cls != null) {
            w[W_FINE] = cls[0];
            w[W_FINE_D] = cls[0] * cls[1];
            w[W_ASH] = cls[2];
            w[W_ASH_D] = cls[2] * cls[3];
            w[W_LAPILLI_D] = cls[4] * cls[5];
        }
        w[W_BETA] = config.columnWindEntrainment;
        w[W_DRAG] = config.clastDragCoefficient;
        w[W_LAMBDA] = config.umbrellaShape;
        w[W_T0] = config.pdcRetardingStressPa;
        w[W_VESICULAR] = out.porosity > 0 ? 1 : 0;
        if (col != null && columnSolids > 0 && col.collapseDensity() > 0 && col.collapseSolidsShare() > 0 && col.collapseTemperatureK() > 0) {
            double share = columnSolids / rate, solids = Math.min(1, col.collapseSolidsShare());
            w[W_COLUMN] = share;
            w[W_SURGE_KG] = share / solids;
            w[W_SURGE_M3] = share / (solids * col.collapseDensity());
            w[W_SURGE_C] = share * (col.collapseTemperatureK() - 273.15);
            w[W_SURGE_H] = share * collapseM;
            // what the core carries per kg of its clasts: the magma's volatiles in the source's ratio (the vent's liquid water
            // stays liquid in the column), the rest the air it took in
            Column.Source src = col.source();
            double perSolid = src.solidsKgPerS() > 0 ? 1 / src.solidsKgPerS() : 0;
            double volatiles = (src.gasKgPerS() + src.waterKgPerS()) * perSolid, liquid = src.waterKgPerS() * Math.clamp(col.liquidShare(), 0, 1) * perSolid;
            double carried = Math.max(0, 1 / solids - 1);
            w[W_SURGE_AIR] = share * Math.max(0, carried - volatiles);
            w[W_SURGE_LIQUID] = share * Math.min(liquid, carried);
        }
        return w;
    }

    /**
     * The three size classes of a log-normal distribution (median {@code medianM}, sorting {@code sigmaPhi} in φ): finer
     * than {@link DiluteLayer#LOFT_CUT_M}, from there to 2 mm, and coarser. Each class's mass share and its median diameter
     * (m), the size at the middle of its part of the distribution: {share, d} of the fine, the ash and the lapilli. A
     * class with no share has d 0. Null where no sizes are known; with no sorting, all of it in the median's class.
     */
    static double[] sizeClasses(double medianM, double sigmaPhi) {
        if (!(medianM > 0)) return null;
        double[] out = new double[6];
        double phi50 = -Math.log(medianM * 1e3) / Math.log(2);
        double cut = -Math.log(DiluteLayer.LOFT_CUT_M * 1e3) / Math.log(2), lap = -Math.log(LAPILLI_M * 1e3) / Math.log(2);
        if (!(sigmaPhi > 0)) {
            int at = medianM < DiluteLayer.LOFT_CUT_M ? 0 : medianM <= LAPILLI_M ? 2 : 4;
            out[at] = 1;
            out[at + 1] = medianM;
            return out;
        }
        // cumulative mass from the coarse end, in φ: Φ((φ − φ50) / σ)
        double pLap = normalCdf((lap - phi50) / sigmaPhi), pCut = normalCdf((cut - phi50) / sigmaPhi);
        double[] lo = {pCut, pLap, 0}, hi = {1, pCut, pLap};
        for (int k = 0; k < 3; k++) {
            double share = Math.max(0, hi[k] - lo[k]);
            if (!(share > 1e-12)) continue;
            double phi = phi50 + sigmaPhi * me.alex4386.typhon.core.products.BombField.inverseCdf(0.5 * (lo[k] + hi[k]));
            out[2 * k] = share;
            out[2 * k + 1] = 1e-3 * Math.pow(2, -phi);
        }
        return out;
    }

    /** Standard normal cumulative distribution. */
    private static double normalCdf(double z) {
        return Math.clamp(0.5 * (1 + DepositLedger.erf(z / Math.sqrt(2))), 0, 1);
    }

    /**
     * A phase's size classes for the surge and the dense layer ({@link DiluteLayer.Grains}): the classes its sizes give, finest
     * first, their shares over the part of the phase whose sizes are known; the clasts' drag coefficient. Where no sizes
     * are known, one class of {@link DiluteLayer#FITTED_DIAMETER_M} (flag).
     */
    static DiluteLayer.Grains grains(Input in) {
        double cd = in.w(W_DRAG) > 0 ? in.w(W_DRAG) : DEFAULTS.clastDragCoefficient;
        double[] share = {in.w(W_FINE), in.w(W_ASH), in.w(W_LAPILLI)}, sd = {in.w(W_FINE_D), in.w(W_ASH_D), in.w(W_LAPILLI_D)};
        double total = 0;
        int count = 0;
        for (int k = 0; k < 3; k++) {
            if (share[k] > 0 && sd[k] > 0) {
                total += share[k];
                count++;
            }
        }
        if (count == 0 || !(total > 0)) return DiluteLayer.Grains.one(DiluteLayer.FITTED_DIAMETER_M, cd);
        double[] d = new double[count], s = new double[count];
        int i = 0;
        double sum = 0;
        for (int k = 0; k < 3; k++) {
            if (!(share[k] > 0 && sd[k] > 0)) continue;
            d[i] = sd[k] / share[k];
            s[i] = share[k] / total;
            sum += s[i];
            i++;
        }
        s[count - 1] += 1 - sum; // rounding
        // classes merged over steps keep their order: fine below the cut, ash to 2 mm, lapilli above
        return new DiluteLayer.Grains(d, s, cd);
    }

    /**
     * The collapse of an eruption that ran inside a sprint (products plan P11c): {@code massKg} of solids, weighed as
     * {@code perKg} ({@link #summary}) says, over the eruption's {@code durationS} up to now. Released as phases of
     * {@link Tephra#PHASE_S} at its mean rate, one at a time (the edifice hands a vent's next record over once it is
     * {@link #idle}). A phase open at the vent is closed first.
     */
    public void aged(long uid, String vent, int x, int y, int z, GeoScale scale, double durationS, double massKg, double[] perKg) {
        if (!(massKg > 0) || perKg == null || perKg.length != WEIGHTS) return;
        VentKey key = new VentKey(uid, vent);
        Open o = open.get(key);
        if (o != null) close(o);
        double now = world.clockS();
        Aged a = new Aged(key, x, y, z, scale, now - Math.max(durationS, 0), now, massKg, perKg.clone());
        collapsedKg += massKg;
        agedKg += massKg;
        phaseKg += massKg;
        aged.put(key, a);
        release(a);
    }

    /** Closes an aged eruption's next phase; the last takes what is left of its mass, so none is lost to rounding. */
    private void release(Aged a) {
        boolean last = a.released + 1 >= a.count;
        double s0 = a.nextS(), s1 = last ? a.endS : s0 + Tephra.PHASE_S;
        double mass = last ? a.massKg - a.releasedKg : a.massKg * (Tephra.PHASE_S / (a.endS - a.startS));
        a.released++;
        a.releasedKg += mass;
        if (last) aged.remove(a.key);
        double[] w = new double[WEIGHTS];
        for (int i = 0; i < WEIGHTS; i++) w[i] = a.perKg[i] * mass;
        // the phase's mass is already in phaseKg: queued as a closed phase, past the open ones
        queue(new Input(nextSeq++, a.key, a.x, a.y, a.z, a.scale, s0, s1, mass, w, null));
    }

    /**
     * Adds a step's collapse that all goes to the dense layer, with no surge source (tests). A dome's collapse comes
     * through {@link #collapse} instead.
     *
     * @param rateKgPerS solids collapsing
     * @param heightM height they fall from (the phase's reach)
     */
    void add(long uid, String vent, int x, int y, int z, GeoScale scale, double dtS, double rateKgPerS, double heightM, double tempC,
             double clastDensity, double heatCapacity, double silicaWt, double lapilli) {
        double[] w = new double[WEIGHTS];
        w[W_HEIGHT] = heightM;
        w[W_TEMP] = tempC;
        w[W_DENSITY] = clastDensity;
        w[W_HEAT] = heatCapacity;
        w[W_SILICA] = silicaWt;
        w[W_LAPILLI] = lapilli;
        w[W_BETA] = DEFAULTS.columnWindEntrainment;
        w[W_DRAG] = DEFAULTS.clastDragCoefficient;
        w[W_LAMBDA] = DEFAULTS.umbrellaShape;
        w[W_T0] = DEFAULTS.pdcRetardingStressPa;
        // the clasts have pores, as the defaults' fragmentation porosity (flag)
        w[W_VESICULAR] = 1;
        add(uid, vent, x, y, z, scale, dtS, rateKgPerS, w, null);
    }

    /**
     * One collapse of a sector of a dome (products plan P17c, {@code DomeCollapse}): {@code massKg} of its hot core, broken
     * up, entering the dense layer at the sector's toe (x, z; y the ground's block there) from now over {@code durationS}.
     * A closed phase of its own: it is not merged into the vent's open phase. It enters with the speed of a fall from
     * {@code fallM} ({@link DenseLayer#entrySpeed}), 0 at rest (Kelfoun et al. 2017). No sizes are known: all of it
     * lapilli (flag, as {@link #lapilliShare}).
     *
     * @param tempC the core's temperature
     * @param clastDensity the dome rock's density with its vesicles (kg/m³)
     * @param vesicular whether its clasts have pores
     */
    public void collapse(long uid, String vent, int x, int y, int z, GeoScale scale, double massKg, double durationS, double fallM, double tempC,
                         double clastDensity, double heatCapacity, double silicaWt, boolean vesicular) {
        if (!(massKg > 0) || !(durationS > 0)) return;
        double[] w = new double[WEIGHTS];
        w[W_HEIGHT] = Math.max(0, fallM) * massKg;
        w[W_TEMP] = tempC * massKg;
        w[W_DENSITY] = clastDensity * massKg;
        w[W_HEAT] = heatCapacity * massKg;
        w[W_SILICA] = silicaWt * massKg;
        w[W_LAPILLI] = massKg;
        w[W_BETA] = DEFAULTS.columnWindEntrainment * massKg;
        w[W_DRAG] = DEFAULTS.clastDragCoefficient * massKg;
        w[W_LAMBDA] = DEFAULTS.umbrellaShape * massKg;
        w[W_T0] = DEFAULTS.pdcRetardingStressPa * massKg;
        w[W_VESICULAR] = vesicular ? massKg : 0;
        double now = world.clockS();
        collapsedKg += massKg;
        phaseKg += massKg;
        domeKg += massKg;
        queue(new Input(nextSeq++, new VentKey(uid, vent), x, y, z, scale, now, now + durationS, massKg, w, null));
    }

    /** Solids handed over by dome collapses ({@link #collapse}), kg: part of {@link #collapsedKg}. */
    public double domeKg;

    /**
     * Adds a step's collapse to its vent's open phase, closing the phase first where the rate or the height moved too far.
     *
     * @param rateKgPerS solids collapsing
     * @param perKg its {@code W_*} values per kg of solids
     * @param air the air its column was solved under, or null
     */
    void add(long uid, String vent, int x, int y, int z, GeoScale scale, double dtS, double rateKgPerS, double[] perKg, Column.Air air) {
        double heightM = perKg[W_HEIGHT];
        double now = world.clockS(), mass = rateKgPerS * dtS;
        VentKey key = new VentKey(uid, vent);
        Open o = open.get(key);
        if (o != null && (Math.abs(rateKgPerS - o.rateRef) > Tephra.HEIGHT_CHANGE * o.rateRef
                || Math.abs(heightM - o.heightRef) > Tephra.HEIGHT_CHANGE * o.heightRef || o.ventX != x || o.ventZ != z || !o.scale.equals(scale))) {
            close(o);
            o = null;
        }
        if (o == null) {
            o = new Open(key, x, y, z, scale, now - dtS, rateKgPerS, heightM);
            open.put(key, o);
        }
        o.endS = now;
        o.massKg += mass;
        collapsedKg += mass;
        phaseKg += mass;
        for (int i = 0; i < WEIGHTS; i++) o.weighted[i] += mass * perKg[i];
        if (air != null) o.air = air;
    }

    /** Closes every open phase now (tests). */
    void flush() {
        for (Open o : new ArrayList<>(open.values())) close(o);
    }

    /**
     * Mass share of a log-normal size distribution (median {@code medianM}, sorting {@code sigmaPhi} in φ) coarser than
     * 2 mm (φ ≤ −1): Φ((−1 − φ₅₀) / σ). Where no sizes are known, all of it lapilli (flag: the coarse end).
     */
    static double lapilliShare(double medianM, double sigmaPhi) {
        if (!(medianM > 0)) return 1;
        double phi50 = -Math.log(medianM * 1e3) / Math.log(2);
        if (!(sigmaPhi > 0)) return phi50 <= -1 ? 1 : 0;
        double z = (-1 - phi50) / sigmaPhi;
        return Math.clamp(0.5 * (1 + DepositLedger.erf(z / Math.sqrt(2))), 0, 1);
    }

    private void close(Open o) {
        open.remove(o.key);
        if (!(o.massKg > 0)) return;
        queue(new Input(nextSeq++, o.key, o.ventX, o.ventY, o.ventZ, o.scale, o.startS, o.endS, o.massKg, o.weighted.clone(), o.air));
    }

    /** A closed phase waits for its vent's solver. */
    private void queue(Input in) {
        waiting.computeIfAbsent(in.vent, k -> new ArrayDeque<>()).addLast(in);
        unsolved.put(in.seq, in.startS);
        unsolvedOf.merge(in.vent, 1, Integer::sum);
        require(in);
        phases++;
        peakWaiting = Math.max(peakWaiting, waiting());
    }

    /**
     * Blocks a phase's square reaches from the vent: the energy line from the collapse height, L = (H_c + H_v) / μ, μ the
     * ΔH/L of its volume ({@link DenseCurrent#heightOverLength}) times {@link #MOBILITY_MARGIN}; H_v the vent's height above the datum,
     * the most the ground can drop before the sea (flag). Between {@link #MIN_REACH_BLOCKS} and {@link #MAX_REACH_BLOCKS}.
     */
    static int reachBlocks(Input in) {
        double mu = MOBILITY_MARGIN * DenseCurrent.heightOverLength(in.massKg / in.bulkDensity());
        double drop = in.w(W_HEIGHT) + Math.max(0, in.scale.elevationM(in.ventY + 1));
        double reachM = drop / mu;
        double blocks = Math.ceil(reachM / in.scale.metresPerBlock());
        return (int) Math.clamp(blocks, MIN_REACH_BLOCKS, MAX_REACH_BLOCKS);
    }

    /** A phase's square: the reach around the vent, on the global lattice of cells. */
    static Square square(Input in) {
        int reach = reachBlocks(in), b = DenseLayer.BLOCKS_PER_CELL;
        int x0 = Math.floorDiv(in.ventX - reach, b) * b, z0 = Math.floorDiv(in.ventZ - reach, b) * b;
        int x1 = Math.floorDiv(in.ventX + reach, b) * b + b - 1, z1 = Math.floorDiv(in.ventZ + reach, b) * b + b - 1;
        return new Square(x0, z0, (x1 - x0 + 1) / b, (z1 - z0 + 1) / b);
    }

    private void require(Input in) {
        Square s = square(in);
        world.require(s.originX, s.originZ, s.x1(), s.z1());
    }

    // ---- the engine's step ----

    /** Closes phases that ran their time, starts solvers, takes up flows and books the cells that are due, within the budget. */
    public void step(double clockS, StepBudget budget) {
        for (Open o : new ArrayList<>(open.values())) if (clockS - o.startS >= Tephra.PHASE_S) close(o);
        for (Map.Entry<VentKey, ArrayDeque<Input>> e : waiting.entrySet()) {
            ArrayDeque<Input> q = e.getValue();
            while (q.size() > Tephra.MAX_WAITING) {
                Input a = q.pollFirst(), b = q.pollFirst();
                unsolved.remove(b.seq);
                unsolvedOf.merge(b.vent, -1, Integer::sum);
                Input m = a.merge(b);
                q.addFirst(m);
                require(m);
                phasesMerged++;
            }
            if (q.isEmpty() || solvers.busy(e.getKey()) || !groundSettled(q.peekFirst())) continue;
            Input in = q.pollFirst();
            solvers.submit(e.getKey(), snapshot(in), s -> {
                Result r = compute(s);
                r.into = this;
                return r;
            });
            budget.work(1);
        }
        waiting.values().removeIf(ArrayDeque::isEmpty);
        // flows are taken up in the order their phases closed
        for (Map.Entry<Long, Double> first; (first = unsolved.firstEntry()) != null && arrived.containsKey(first.getKey()); ) {
            unsolved.pollFirstEntry();
            takeUp(arrived.remove(first.getKey()));
            budget.work(1);
        }
        book(clockS, budget);
        // an aged eruption's next phase, once the last is taken up and booked up to the next one's start
        for (Aged a : new ArrayList<>(aged.values())) {
            if (unsolvedOf.getOrDefault(a.key, 0) > 0) continue;
            Booking head = booking.peek();
            if (head != null && head.atS() < a.nextS()) continue;
            release(a);
            budget.work(1);
        }
        alter(budget);
        bookWrecks(budget);
    }

    /**
     * Books what of the applied WRECK joins the deposit ({@link Walls#share}; a door nothing) into its column, on the
     * column's floor now (where the ledger's entry is once the deposit's blocks are written; the floor it was booked on where
     * none is known): its solid volume as {@link BlockKind#DEBRIS}, glass of {@link Glass#SILICA_WT} and rubble of the
     * current's silica, at the phase's temperature (flag: shards and rubble are not packed, and what broke high in a wall
     * lies on the column's floor).
     */
    private void bookWrecks(StepBudget budget) {
        while (!wrecked.isEmpty() && !budget.spent()) {
            Wreck w = wrecked.peek();
            budget.work(1);
            if (w.share() <= 0) {
                wrecked.poll(); // a door: nothing of it joins the deposit
                continue;
            }
            int floor = world.floorY(w.x(), w.z());
            if (floor == HostWorld.UNKNOWN) floor = w.floor();
            if (!ledger.ready(w.x(), floor, w.z())) return; // its region is being read: taken in a later step
            wrecked.poll();
            double m = w.share() * w.metresPerBlock();
            ledger.book(w.x(), w.z(), floor, m, w.metresPerBlock(), BlockKind.DEBRIS, DepositGround.Source.PDC, w.silica(), w.tempC(), w.atS(),
                    false, world.displayM());
            double m3 = m * w.metresPerBlock() * w.metresPerBlock();
            wreckedM3 += m3;
            wreckedKg += m3 * w.density();
        }
    }

    /** Hands the waiting alterations to the writer, as many as the {@link BlockWriter#ALTER} class may queue this tick. */
    private void alter(StepBudget budget) {
        if (writer == null || pendingOps == 0) return;
        int room = writer.allowance(BlockWriter.ALTER);
        while (room > 0 && !wrecks.isEmpty() && !budget.spent()) {
            int x = wrecks.dequeueInt(), y = wrecks.dequeueInt(), z = wrecks.dequeueInt();
            handOver(x, y, z, Alteration.WRECK.ordinal());
            room--;
            budget.work(1);
        }
        while (room > 0 && !melts.isEmpty() && !budget.spent()) {
            int x = melts.dequeueInt(), y = melts.dequeueInt(), z = melts.dequeueInt();
            handOver(x, y, z, Alteration.MELT_SNOW.ordinal());
            room--;
            budget.work(1);
        }
        while (room > 0 && !budget.spent()) {
            if (!hasHead) {
                if (alterHead == alterTail) break;
                int at = slot(alterHead);
                System.arraycopy(alterations, at, head, 0, ENTRY);
                alterOf.remove(Keys.column(head[0], head[2]), alterHead);
                alterHead++;
                if (alterHead == alterTail && alterations.length > ENTRY * MIN_ENTRIES) {
                    alterations = new int[ENTRY * MIN_ENTRIES];
                    alterOf.trim();
                }
                hasHead = true;
                headStage = 0;
            }
            int x = head[0], y = head[1], z = head[2], heat = head[3] - 1, range = head[4], from = range >>> 16, to = range & 0xFFFF;
            int stages = 2 + (range != 0 ? to - from + 1 : 0), stage = headStage++;
            if (headStage >= stages) hasHead = false;
            int op;
            if (stage == 0) op = Alteration.TOPPLE.ordinal();
            else if (stage == 1) op = heat; // -1: the passage's heat does nothing
            else op = Alteration.CHAR.ordinal();
            if (op < 0) continue;
            handOver(x, stage >= 2 ? y - 1 + from + stage - 2 : y, z, op);
            room--;
            budget.work(1);
        }
        if (pendingOps > 0) writer.unmet(BlockWriter.ALTER, pendingAlterations());
    }

    /** The column entry being handed over, taken off {@link #alterations}. */
    private final int[] head = new int[ENTRY];
    private boolean hasHead;

    private void handOver(int x, int y, int z, int op) {
        writer.alter(BlockWriter.ALTER, x, y, z, op);
        altered[op]++;
        pendingOps--;
    }

    /**
     * Queues a booked column's alterations: TOPPLE on the block over its floor, the heat's op there (null: none), and
     * CHAR on the blocks {@code charFrom..charTo} over the floor (none where {@code charFrom > charTo}).
     */
    private void queueColumn(int x, int floor, int z, Alteration heat, int charFrom, int charTo) {
        boolean chars = charFrom >= 1 && charFrom <= charTo;
        int y = floor + 1, heatOp = heat != null ? heat.ordinal() + 1 : 0;
        // the blocks that char, absolute
        int lo = chars ? floor + charFrom : Integer.MAX_VALUE, hi = chars ? floor + charTo : Integer.MIN_VALUE;
        long key = Keys.column(x, z), seq = alterOf.getOrDefault(key, -1);
        if (seq >= alterHead) {
            // the column's entry still waits: the passage joins it
            int at = slot(seq), range = alterations[at + 4];
            pendingOps -= ops(alterations[at + 3], range);
            int y0 = alterations[at + 1];
            if (range != 0) {
                lo = Math.min(lo, y0 - 1 + (range >>> 16));
                hi = Math.max(hi, y0 - 1 + (range & 0xFFFF));
            }
            y = Math.min(y, y0);
            heatOp = hotter(heatOp, alterations[at + 3]);
            alterations[at + 1] = y;
            alterations[at + 3] = heatOp;
            alterations[at + 4] = lo <= hi ? Math.min(lo - (y - 1), 0xFFFF) << 16 | Math.min(hi - (y - 1), 0xFFFF) : 0;
            pendingOps += ops(heatOp, alterations[at + 4]);
            return;
        }
        if (alterTail - alterHead == alterations.length / ENTRY) grow();
        int at = slot(alterTail);
        alterations[at] = x;
        alterations[at + 1] = y;
        alterations[at + 2] = z;
        alterations[at + 3] = heatOp;
        alterations[at + 4] = chars ? Math.min(charFrom, 0xFFFF) << 16 | Math.min(charTo, 0xFFFF) : 0;
        alterOf.put(key, alterTail);
        alterTail++;
        pendingOps += ops(heatOp, alterations[at + 4]);
    }

    /** The ops an entry hands over: TOPPLE, the heat's, a CHAR a block of its run. */
    private static int ops(int heatOp, int range) {
        return 1 + (heatOp != 0 ? 1 : 0) + (range != 0 ? (range & 0xFFFF) - (range >>> 16) + 1 : 0);
    }

    /** Of two heat ops (ordinal + 1, 0: none), the hotter: BURN_TREE over KILL_TREE over none. */
    private static int hotter(int a, int b) {
        int burn = Alteration.BURN_TREE.ordinal() + 1;
        if (a == burn || b == burn) return burn;
        return a != 0 ? a : b;
    }

    /** Where entry {@code seq} starts in {@link #alterations}. */
    private int slot(long seq) {
        return (int) (seq & (alterations.length / ENTRY - 1)) * ENTRY;
    }

    private void grow() {
        int[] old = alterations;
        int oldMask = old.length / ENTRY - 1;
        alterations = new int[old.length * 2];
        for (long s = alterHead; s < alterTail; s++) System.arraycopy(old, (int) (s & oldMask) * ENTRY, alterations, slot(s), ENTRY);
    }

    /**
     * Whether a phase's snapshot may start: every phase that closed before it is taken up, and every cell that may be booked
     * before the {@link #gate} is (none is booked past it while the phase is unsolved). The ground it runs over is then the
     * same whatever the workers' speed and the budget the snapshot and the booking get: the deposits of the cells that
     * arrived before the earliest phase still open or unsolved, its own start at the latest.
     */
    private boolean groundSettled(Input in) {
        Map.Entry<Long, Double> first = unsolved.firstEntry();
        if (first != null && first.getKey() < in.seq) return false;
        Booking next = booking.peek();
        return next == null || next.atS() >= gate();
    }

    /** No cell may be booked at or after this time (s): a phase still open or unsolved may book something then. */
    private double gate() {
        double g = Double.POSITIVE_INFINITY;
        for (Open o : open.values()) g = Math.min(g, o.startS);
        for (double s : unsolved.values()) g = Math.min(g, s);
        for (Aged a : aged.values()) g = Math.min(g, a.nextS());
        return g;
    }

    private void takeUp(Result r) {
        flows++;
        Input in = r.input;
        unsolvedOf.merge(in.vent, -1, Integer::sum);
        unsolvedOf.remove(in.vent, 0);
        phaseKg -= in.massKg;
        if (r.failed) {
            failures++;
            failedKg += in.massKg;
            return;
        }
        // the books are of solids: the surge's carried gas, air and liquid water are taken out
        DenseLayer.Books b = r.flow.books();
        double lofted = b.loftedKg() - b.carriedLoftedKg(), left = b.leftKg() - b.carriedLeftKg(), flowing = b.flowingKg() - b.carriedFlowingKg();
        loftedKg += lofted;
        // the lofted clasts rise as a co-PDC plume and fall as tephra (products plan P12c): its own key per vent, so the vent's
        // live phase stays open
        if (r.plume != null) lastPlume = r.plume;
        if (tephra != null && r.plume != null) tephra.lofted(in.vent.uid(), in.vent.vent(), r.plume);
        if (display != null && r.plume != null)
            display.plume(r.plume, world.surfaceY((int) Math.floor(r.plume.x()), (int) Math.floor(r.plume.z())), world.clockS());
        leftKg += left;
        unsettledKg += flowing;
        pendingKg += r.landKg + r.waterKg;
        roundedKg += in.massKg - (lofted + left + flowing + r.landKg + r.waterKg);
        DenseLayer.Event ev = r.flow.event();
        if (ev.areaM2() > 0 || ev.surgeAreaM2() > 0) {
            started++;
            events.event(in.vent.uid(), new PlumbingEvent.PdcStarted(in.vent.vent(), in.ventX, in.ventY, in.ventZ, in.massKg, ev.runoutM(),
                    ev.dropM(), ev.areaM2(), ev.surgeAreaM2(), lofted));
        }
        DenseLayer.Melt melt = r.flow.melt();
        if (melt != null) {
            meltKg += melt.meltKg();
            meltJ += melt.meltJ();
        }
        if (r.order.length > 0) booking.add(new Booking(r));
        else melted(r);
    }

    /**
     * A phase's melt, once every cell of it is booked (products plan P26c): its meltwater goes to the lahars as inflows at the
     * cells and times it formed, and the frozen blocks it melted are queued for MELT_SNOW. A column melts its top blocks, as
     * many as the melt per area over the mean of its blocks, rounded to the nearest (flag), and none where the ledger has
     * deposits on it (flag: what lies on the snow keeps its floor).
     */
    private void melted(Result r) {
        DenseLayer.Melt melt = r.flow.melt();
        if (melt == null || !(melt.meltKg() > 0)) return;
        Input in = r.input;
        int b = DenseLayer.BLOCKS_PER_CELL, nx = r.square.nx;
        double mpb = in.scale.metresPerBlock(), cellM = b * mpb;
        float[] water = melt.waterKgPerM2();
        int count = 0;
        for (float w : water) if (w > 0) count++;
        int[] xs = new int[count], zs = new int[count];
        double[] m3 = new double[count], from = new double[count], to = new double[count];
        for (int c = 0, i = 0; c < water.length; c++) {
            if (!(water[c] > 0)) continue;
            int x0 = r.square.originX + (c % nx) * b, z0 = r.square.originZ + (c / nx) * b;
            xs[i] = x0;
            zs[i] = z0;
            m3[i] = water[c] * cellM * cellM / WATER_DENSITY;
            from[i] = in.startS + melt.startS()[c];
            to[i] = in.startS + melt.endS()[c];
            meltHandedM3 += m3[i];
            i++;
            if (writer == null) continue;
            for (int k = 0; k < b * b; k++) {
                int x = x0 + k % b, z = z0 + k / b;
                int f = world.frozen(x, z), blocks = (f & 0xFF) + ((f >>> 8) & 0xFF);
                if (blocks == 0) continue;
                int floor = world.floorY(x, z);
                if (floor == HostWorld.UNKNOWN) continue;
                DepositGround.Column g = ledger.storedIfLoaded(x, floor, z);
                if (g != null && g.layers() > 0) continue;
                double perBlock = frozenKgPerM2(f, mpb) / blocks;
                int gone = (int) Math.min(blocks, Math.round(water[c] / perBlock));
                for (int y = floor; y > floor - gone; y--) {
                    melts.enqueue(x);
                    melts.enqueue(y);
                    melts.enqueue(z);
                    pendingOps++;
                    meltBlocks++;
                }
            }
        }
        if (lahars != null) lahars.melt(new me.alex4386.typhon.core.products.lahar.Lahars.Melt(in.scale, xs, zs, m3, from, to));
    }

    /** Books the cells whose time has come, in time order, within the budget; a column whose ledger region is still being read waits. */
    private void book(double clockS, StepBudget budget) {
        double gate = gate();
        while (!budget.spent()) {
            Booking head = booking.peek();
            if (head == null) return;
            double at = head.atS();
            if (at > clockS || at >= gate) return;
            if (!bookCell(head, at, budget)) return;
            publish(head.r, head.r.order[head.next], head.passage);
            PlumbingEvent.LittoralBlast blast = head.r.blasts.get(head.r.order[head.next]);
            if (blast != null) {
                littoralBlasts++;
                events.event(head.r.input.vent.uid(), blast);
            }
            booking.poll();
            head.next++;
            head.column = 0;
            head.passage = null;
            cellsBooked++;
            if (head.next < head.r.order.length) booking.add(head);
            else melted(head.r);
        }
    }

    /** Books a cell's columns from where it stopped; true once all are booked. */
    private boolean bookCell(Booking k, double atS, StepBudget budget) {
        Result r = k.r;
        Input in = r.input;
        int cell = r.order[k.next], b = DenseLayer.BLOCKS_PER_CELL, nx = r.square.nx;
        int x0 = r.square.originX + (cell % nx) * b, z0 = r.square.originZ + (cell / nx) * b;
        // the part that settled from the surge is ash; the rest as P11 books it
        double landAll = r.flow.depositM()[cell], waterAll = r.flow.underWaterM()[cell];
        double landSurge = Math.clamp(r.flow.surgeDepositM()[cell], 0, Math.max(0, landAll));
        double waterSurge = Math.clamp(r.flow.underWaterSurgeM()[cell], 0, Math.max(0, waterAll));
        double land = landAll - landSurge, water = waterAll - waterSurge;
        double mpb = in.scale.metresPerBlock(), area = mpb * mpb, rho = in.bulkDensity();
        double phaseC = in.w(W_TEMP), silica = in.w(W_SILICA), lapilli = Math.clamp(in.w(W_LAPILLI), 0, 1);
        // the deposit on land is as cool as the melt left it, the part settled from the surge with it (products plan P26c);
        // a water cell has none
        DenseLayer.Melt melt = r.flow.melt();
        double cooling = melt != null ? melt.coolingK()[cell] : 0;
        double tempC = phaseC - cooling;
        BlockKind lapKind = in.w(W_DENSITY) < WATER_DENSITY ? BlockKind.PUMICE : BlockKind.SCORIA;
        double display = world.displayM();
        if (k.column == 0) k.passage = current(r, cell);
        // what the passage does to trees: the same for every column of the cell (products plan P13b)
        boolean ops = writer != null && k.passage != null;
        Alteration heatOp = ops ? TreeFall.heat(k.passage) : null;
        // the surge's sediment is at the temperature it settled at there, after the air the surge took in
        float settledC = r.flow.surgeDepositC()[cell];
        double surgeTempC = (settledC == settledC ? settledC : surgeC(in)) - cooling;
        boolean chars = ops && tempC >= TreeFall.CHARRING_C, surgeChars = ops && surgeTempC >= TreeFall.CHARRING_C;
        while (k.column < b * b) {
            if (budget.spent()) return false;
            int x = x0 + k.column % b, z = z0 + k.column / b;
            int floor = world.floorY(x, z);
            if (floor == HostWorld.UNKNOWN) {
                double y = r.view.heldY(x, z);
                if (!(y == y)) y = world.surfaceY(x, z);
                floor = (int) Math.floor(y) - 1;
            }
            if (!ledger.ready(x, floor, z)) {
                budget.work(1);
                return false; // the region is being read off the thread
            }
            int raisedLand = 0, raisedSurge = 0;
            if (land > 0) {
                if (tempC >= WELDING_C) {
                    raisedLand += ledger.book(x, z, floor, land, mpb, BlockKind.TUFF, DepositGround.Source.PDC, silica, tempC, atS, false, display);
                } else {
                    if (lapilli > 0)
                        raisedLand += ledger.book(x, z, floor, land * lapilli, mpb, lapKind, DepositGround.Source.PDC, silica, tempC, atS, false, display);
                    if (lapilli < 1) raisedLand += ledger.book(x, z, floor, land * (1 - lapilli), mpb, BlockKind.ASH, DepositGround.Source.PDC, silica, tempC,
                            atS, false, display);
                }
                double kg = land * area * rho;
                bookedKg += kg;
                bookedM3 += land * area;
                pendingKg -= kg;
                double joules = kg * in.w(W_HEAT) * (tempC - world.airC(x, z));
                if (joules > 0) {
                    world.heat(x, z, joules);
                    heatJ += joules;
                }
                meltDepositJ += kg * in.w(W_HEAT) * cooling;
            }
            if (water > 0) {
                // lapilli that float at the gas they keep, hot (products P15c), go to the rafts; the rest settles to the floor
                double rafted = lapilli > 0 && rafts != null ? rafts.offer(in.vent.uid(), in.vent.vent(), x + 0.5, z + 0.5, lapilliM(in),
                        water * lapilli * area * rho, in.w(W_DENSITY), me.alex4386.typhon.core.physics.Magma.anhydrousDensity(silica), tempC, silica, mpb, budget) : 0;
                raftedKg += rafted;
                if (lapilli > 0 && !(rafted > 0))
                    ledger.book(x, z, floor, water * lapilli, mpb, lapKind, DepositGround.Source.PDC, silica, tempC, atS, true, display);
                if (lapilli < 1) ledger.book(x, z, floor, water * (1 - lapilli), mpb, BlockKind.ASH, DepositGround.Source.PDC, silica, tempC, atS, true,
                        display);
                double kg = water * area * rho;
                underWaterKg += kg;
                bookedM3 += water * area;
                pendingKg -= kg;
                quench(r, x, z, kg, tempC, r.shore != null ? r.shore.steamPerKg() : 0);
            }
            if (landSurge > 0) {
                raisedSurge = ledger.book(x, z, floor, landSurge, mpb, BlockKind.ASH, DepositGround.Source.PDC, silica, surgeTempC, atS, false, display);
                double kg = landSurge * area * rho;
                surgeBookedKg += kg;
                bookedM3 += landSurge * area;
                pendingKg -= kg;
                double joules = kg * in.w(W_HEAT) * (surgeTempC - world.airC(x, z));
                if (joules > 0) {
                    world.heat(x, z, joules);
                    heatJ += joules;
                }
                meltDepositJ += kg * in.w(W_HEAT) * cooling;
            }
            if (waterSurge > 0) {
                ledger.book(x, z, floor, waterSurge, mpb, BlockKind.ASH, DepositGround.Source.PDC, silica, surgeTempC, atS, true, display);
                double kg = waterSurge * area * rho;
                underWaterKg += kg;
                bookedM3 += waterSurge * area;
                pendingKg -= kg;
                quench(r, x, z, kg, surgeTempC, r.shore != null ? r.shore.tracedSteamPerKg(surgeTempC) : 0);
            }
            if (ops) {
                int charFrom = 1, charTo = 0;
                if ((chars && raisedLand > 0 || surgeChars && raisedSurge > 0) && !(water > 0 || waterSurge > 0)) {
                    // the blocks this booking raised are the top ones the column owes over its floor: the dense layer's, then
                    // the surge's sediment over them; each chars where its own deposit is hot enough (one run of blocks)
                    DepositGround.Column g = ledger.stored(x, floor, z);
                    int top = g != null && g.topY == floor ? g.owed : raisedLand + raisedSurge;
                    int denseTop = top - raisedSurge;
                    charFrom = Math.max(1, chars && raisedLand > 0 ? denseTop - raisedLand + 1 : denseTop + 1);
                    charTo = surgeChars && raisedSurge > 0 ? top : denseTop;
                }
                queueColumn(x, floor, z, heatOp, charFrom, charTo);
                // a passage hot enough to kill plants: their succession starts now, deposit or not (P25)
                if (heatOp != null) ledger.disturbed(x, z, floor, me.alex4386.typhon.core.succession.SuccessionConstants.ALL, atS, mpb);
                if (windows != null) wreck(r, k.passage, x, z, floor, mpb, tempC, atS, silica);
            }
            k.column++;
            budget.work(4);
        }
        return true;
    }

    /** The glass, doors and masonry of a column a passage breaks get WRECK, once (products plan P13). */
    private void wreck(Result r, Current c, int x, int z, int floor, double mpb, double tempC, double atS, double silica) {
        int[] blocks = windows.at(x, z);
        if (blocks == null) return;
        Impact.Profile dense = TreeFall.dense(c), surge = TreeFall.surge(c);
        TreeFall.Fall denseTo = dense != null ? TreeFall.direction(c.denseX(), c.denseZ()) : null;
        TreeFall.Fall surgeTo = surge != null ? TreeFall.direction(c.surgeX(), c.surgeZ()) : null;
        double blockM = world.apparentHitArea() ? 1 : mpb;
        for (int e : blocks) {
            int y = Windows.y(e), faces = Windows.faces(e), kind = Windows.kind(e);
            if (!breaks(r, dense, denseTo, c.denseC(), x, y, z, faces, kind, blockM)
                    && !breaks(r, surge, surgeTo, c.surgeC(), x, y, z, faces, kind, blockM)) continue;
            Spot at = new Spot(x, y, z);
            if (wrecking.containsKey(at)) continue;
            wrecking.put(at, new Wreck(x, y, z, floor, Walls.share(kind), Walls.density(kind), Walls.glass(kind) ? Glass.SILICA_WT : silica, mpb, tempC, atS));
            wrecks.enqueue(x);
            wrecks.enqueue(y);
            wrecks.enqueue(z);
            pendingOps++;
            if (Walls.glass(kind)) windowsBroken++;
            else wallsBroken++;
        }
    }

    /**
     * Whether a layer flowing toward {@code to} breaks the block of class {@code kind} at (x, y, z): its face that looks into
     * the flow is shown, stands over the floor of the column in front, and the layer's mean load over the face passes
     * {@link Walls#breakPa}.
     */
    private boolean breaks(Result r, Impact.Profile p, TreeFall.Fall to, double tempC, int x, int y, int z, int faces, int kind, double blockM) {
        if (p == null || to == null) return false;
        if ((faces & Windows.face(-to.stepX(), -to.stepZ())) == 0) return false;
        int ground = floorAt(r, x - to.stepX(), z - to.stepZ());
        if (y <= ground) return false; // buried in front: the current does not reach it
        double h0 = (y - ground - 1) * blockM;
        return Walls.breaks(kind, p.loadPa(h0, h0 + blockM), tempC);
    }

    /** The floor of a column as {@link #bookCell} takes it: the world's best known, else the solver's ground, else the terrain's. */
    private int floorAt(Result r, int x, int z) {
        int floor = world.floorY(x, z);
        if (floor != HostWorld.UNKNOWN) return floor;
        double y = r.view.heldY(x, z);
        if (!(y == y)) y = world.surfaceY(x, z);
        return (int) Math.floor(y) - 1;
    }

    /**
     * Publishes a booked cell's passage to the view (products plan P13a): each layer's arrival and end on the world clock,
     * its state at its pressure peak, and what {@link Impact} needs of the surge. A cell where neither layer was ever
     * {@link DenseLayer#INUNDATED_M} thick (the scheme's fringe, booked at the solver's end) is not published.
     */
    private void publish(Result r, int cell, Current c) {
        if (c == null) return;
        int b = DenseLayer.BLOCKS_PER_CELL, nx = r.square.nx;
        int x = r.square.originX + (cell % nx) * b, z = r.square.originZ + (cell / nx) * b;
        if (view != null) view.passage(x, z, c);
        if (display != null) display.passage(r.input.startS, x, z, floorAt(r, x + b / 2, z + b / 2), r.input.scale.metresPerBlock(), c, world.clockS());
    }

    /** A cell's passage as published ({@link #publish}), or null where neither layer reached it. */
    static Current current(Result r, int cell) {
        DenseLayer.Result f = r.flow;
        Input in = r.input;
        float da = f.arrivalS()[cell], sa = f.surgeArrivalS()[cell];
        if (Float.isNaN(da) && Float.isNaN(sa)) return null;
        double start = in.startS;
        DiluteLayer.Input s = r.surge;
        float rhoS = f.surgePeakDensity()[cell], dp = f.surgeDiameterM()[cell];
        double rhoP = in.w(W_DENSITY);
        // the surge's temperature and gas at its pressure peak, where it cooled by the air it took in
        float peakC = f.surgePeakC()[cell];
        double surgeC = peakC == peakC ? peakC : surgeC(in);
        double rhoG = s != null ? s.gasDensity(cell, surgeC + 273.15) : 0;
        float sx = f.surgeX()[cell], sz = f.surgeZ()[cell], dx = f.flowX()[cell], dz = f.flowZ()[cell];
        boolean surged = !Float.isNaN(sa);
        return new Current(start + da, start + f.passageEndS()[cell], (float) Math.hypot(dx, dz), f.peakThicknessM()[cell], (float) in.bulkDensity(), dx, dz,
                (float) in.w(W_TEMP), start + sa, start + f.surgePassageEndS()[cell], surged ? rhoS : 0, surged ? (float) Math.hypot(sx, sz) : 0,
                surged ? f.surgePeakThicknessM()[cell] : 0, sx, sz, surged ? f.surgeSettlingMPerS()[cell] : 0, (float) rhoG,
                (float) rhoP, (float) surgeC, dp);
    }

    /**
     * Clasts entering the water at a column (products plan P12d): their heat above the water, a share boiled into steam and
     * let out as H₂O there (Dufek et al. 2007 eq. 6), the rest left in the water.
     */
    private void quench(Result r, int x, int z, double kg, double clastC, double steamPerKg) {
        double heat = kg * Littoral.heatPerKg(r.input.w(W_HEAT), clastC, r.waterC);
        double steam = kg * steamPerKg;
        if (steam > 0) {
            world.steam(r.input.vent.uid(), x, z, steam);
            steamKg += steam;
        }
        waterHeatJ += Math.max(0, heat - steam * (Littoral.C_WATER * (Littoral.BOILING_C - Math.min(r.waterC, Littoral.BOILING_C)) + Littoral.LATENT));
    }

    // ---- the snapshot, on the world's thread ----

    /**
     * Takes a phase's snapshot a cell at a time: heights over the terrain's view, the ledger's owed deposits, standing
     * water, and the air over the vent at each cell's height: the air the phase's column was solved under, or
     * {@link World#air} where none was. A wet cell's height is the larger of its
     * floor and the world's sea level (flag: the surface model holds no water level), the surface the surge runs over.
     */
    private ResumableJob<Snapshot> snapshot(Input in) {
        Square s = square(in);
        TerrainView view = world.terrain();
        int n = s.nx * s.nz, b = DenseLayer.BLOCKS_PER_CELL;
        float[] ground = new float[n], airDensity = new float[n], airPressure = new float[n], airTemperature = new float[n];
        float[] frozen = new float[n];
        boolean[] water = new boolean[n];
        // the column's own air where it was solved (no table to build here), else the world's
        Column.Air air = in.air != null ? in.air : world.air(in.ventX, in.ventY, in.ventZ, in.scale);
        int seaY = world.seaLevelY();
        double seaM = seaY == HostWorld.UNKNOWN ? Double.NEGATIVE_INFINITY : in.scale.elevationM(seaY);
        // the water's temperature: the air's over the vent, liquid (flag: the water holds no temperature of its own)
        double waterC = Math.clamp(world.airC(in.ventX, in.ventZ), 0, Littoral.BOILING_C);
        double[] sample = new double[5];
        return new ResumableJob<>() {
            int next;
            boolean anyFrozen;

            @Override
            public boolean step(StepBudget budget) {
                while (next < n) {
                    if (budget.spent()) return false;
                    int x0 = s.originX + (next % s.nx) * b, z0 = s.originZ + (next / s.nx) * b;
                    if (world.onDisk(x0, z0, x0 + b - 1, z0 + b - 1)) {
                        budget.work(1);
                        return false; // the read is started; the snapshot goes on when it is in
                    }
                    double sum = 0, ice = 0;
                    int wet = 0;
                    for (int dz = 0; dz < b; dz++) {
                        for (int dx = 0; dx < b; dx++) {
                            int x = x0 + dx, z = z0 + dz;
                            double y = view.heldY(x, z);
                            if (!(y == y)) y = world.surfaceY(x, z);
                            int floor = (int) Math.floor(y) - 1;
                            double m = in.scale.elevationM(y);
                            // what the ledger owes over that floor and has not written: not in the terrain yet
                            DepositGround.Column g = ledger.storedIfLoaded(x, floor, z);
                            if (g != null && g.topY == floor && g.blockM > 0) m += (g.owed + Math.max(0, g.residualM) / g.blockM) * in.scale.metresPerBlock();
                            sum += m;
                            if (world.wet(x, z)) wet++;
                            else ice += frozenKgPerM2(world.frozen(x, z), in.scale.metresPerBlock());
                        }
                    }
                    double h = sum / (b * b);
                    frozen[next] = (float) (ice / (b * b));
                    if (frozen[next] > 0) anyFrozen = true;
                    water[next] = 2 * wet > b * b;
                    if (water[next]) h = Math.max(h, seaM);
                    ground[next] = (float) h;
                    air.extended(ground[next] - air.ventM, sample);
                    airDensity[next] = (float) sample[2];
                    airPressure[next] = (float) sample[1];
                    airTemperature[next] = (float) sample[0];
                    next++;
                    budget.work(b * b);
                }
                return true;
            }

            @Override
            public Snapshot result() {
                return new Snapshot(in, s, view, ground, water, airDensity, airPressure, airTemperature, air, waterC, anyFrozen ? frozen : null);
            }
        };
    }

    // ---- the flow, on a worker ----

    /**
     * A phase's surge (products plan P12b): its column collapse enters on the dense layer's ring at √(2 g H) from the
     * collapse height (flag: the fountain's landing is not modelled, as P11's ring), as the collapsing core's mixture at its
     * temperature, its gas, air and liquid water carried ({@link DiluteLayer}). The gas over each cell is air at the
     * surge's temperature there and the air's pressure (flag: thermal equilibrium, as Doyle et al. 2010 and Dellino et al.
     * 2021). Particles: the clasts' density and specific heat, the phase's size classes ({@link #grains}). The carried mass's
     * specific heat: its air, vapour and liquid water in the core's ratio ({@link #carriedHeat}).
     */
    static DiluteLayer.Input surge(Snapshot s, double durationS) {
        Input in = s.phase;
        double column = in.w(W_COLUMN), kg = in.w(W_SURGE_KG), m3 = in.w(W_SURGE_M3);
        boolean on = column > 0 && kg > 0 && m3 > 0;
        double rate = on ? in.massKg * kg / durationS : 0, density = on ? kg / m3 : 0;
        double speed = on ? DenseLayer.entrySpeed(in.w(W_SURGE_H) / column) : 0;
        double carried = on ? Math.clamp(1 - column / kg, 0, 1) : 0;
        return new DiluteLayer.Input(s.airDensity, s.airTemperatureK, rate, density, speed, surgeC(in), in.w(W_DENSITY), grains(in), in.w(W_HEAT),
                DiluteLayer.Params.MERAPI_26_OCTOBER, carried, carriedHeat(in));
    }

    /**
     * The specific heat (J/kg/K) of what the surge carries from its source: the collapsing core's air, magmatic vapour and
     * liquid water in their ratio ({@code W_SURGE_AIR}, {@code W_SURGE_LIQUID}); air where it carries none. The liquid is
     * counted as liquid (flag: it is not boiled in the surge).
     */
    static double carriedHeat(Input in) {
        double carriedPerKg = in.w(W_SURGE_KG) - in.w(W_COLUMN);
        if (!(carriedPerKg > 0)) return Column.C_AIR;
        double air = Math.clamp(in.w(W_SURGE_AIR) / carriedPerKg, 0, 1), liquid = Math.clamp(in.w(W_SURGE_LIQUID) / carriedPerKg, 0, 1 - air);
        return air * Column.C_AIR + liquid * Column.C_WATER + (1 - air - liquid) * Column.C_VAPOUR;
    }

    /** The surge's temperature where it enters (°C): the collapsing core's where the column feeds it, else the phase's. */
    static double surgeC(Input in) {
        double column = in.w(W_COLUMN);
        boolean on = column > 0 && in.w(W_SURGE_KG) > 0 && in.w(W_SURGE_M3) > 0;
        return on ? in.w(W_SURGE_C) / column : in.w(W_TEMP);
    }

    /**
     * A phase's co-PDC plume (products plan P12c): what its surge lofted, as a {@link Column} source over the cells it left
     * from. Its clasts, the air it took in on the way, and the air, magmatic vapour and liquid water it carried from the
     * collapsing core in the core's ratio, each at its mean rate over the span it lofted in; the temperature of what lofted
     * (its heat over its heat capacity); one size, the share-weighted diameter of the classes that loft; the speed the
     * lofted volume's flux over the footprint's area (flag), so that the source's radius is about the footprint's. The air
     * is the vent's, the plume's base taken at the vent (flag). Null where no clasts lofted. The plume is solved here, on the
     * worker; where it cannot be (a trace below {@link Column#MIN_SOURCE_KG_PER_S}), the tephra releases it at the ground.
     */
    static Tephra.Lofted coPlume(Snapshot s, DenseLayer.Lofting l) {
        Input in = s.phase;
        double solids = l.solidsKg();
        if (!(solids > 0) || !(l.areaM2() > 0)) return null;
        double span = Math.max(l.endS() - l.startS(), 1e-9), mpb = in.scale.metresPerBlock();
        double carriedPerKg = in.w(W_SURGE_KG) - in.w(W_COLUMN);
        double airShare = carriedPerKg > 0 ? Math.clamp(in.w(W_SURGE_AIR) / carriedPerKg, 0, 1) : 0;
        double liquidShare = carriedPerKg > 0 ? Math.clamp(in.w(W_SURGE_LIQUID) / carriedPerKg, 0, 1 - airShare) : 0;
        double taken = Math.clamp(l.airKg(), 0, Math.max(0, l.carriedKg())), carried = Math.max(0, l.carriedKg()) - taken;
        double liquid = carried * liquidShare / span, vapour = Math.max(0, carried * (1 - airShare - liquidShare) / span);
        double air = (carried * airShare + taken) / span;
        double speed = l.volumeM3() / span / l.areaM2();
        double dp = grains(in).loftingDiameterM();
        if (!(dp > 0)) return null;
        double tempK = l.temperatureK() > 0 ? l.temperatureK() : surgeC(in) + 273.15;
        Column.Source source = new Column.Source(solids / span, vapour, liquid, speed, tempK, in.w(W_HEAT), in.w(W_DENSITY), in.w(W_BETA), dp, 0,
                Double.POSITIVE_INFINITY, in.w(W_DRAG) > 0 ? in.w(W_DRAG) : DEFAULTS.clastDragCoefficient, air);
        Column.Result col = s.air != null && speed > 0 ? Column.solve(source, s.air) : null;
        double x = s.square.originX + l.centreXM() / mpb, z = s.square.originZ + l.centreZM() / mpb;
        return new Tephra.Lofted(x, z, mpb, in.startS + l.startS(), in.startS + l.endS(), solids, col, vapour, liquid, in.w(W_DENSITY), in.w(W_SILICA),
                dp, Math.sqrt(l.areaM2() / Math.PI), in.w(W_LAMBDA) > 0 ? in.w(W_LAMBDA) : DEFAULTS.umbrellaShape, s.air);
    }

    /**
     * Steam at a phase's shore (products plan P12d): per kg of clasts entering water, v_e of their heat above the water boils
     * it ({@link Littoral#steamPerKg}), weighed by the share of the phase's clasts that have pores (dense glass made almost
     * none in Dufek et al. 2007's experiments: flag, none here). The dense layer's own part at the phase's temperature, the
     * part that settled from the surge at the temperature it settled at (per cell). The critical rate's flow: the dense layer's bulk density, clast
     * density and solids fraction at the phase's temperature, its gas air (flag).
     */
    static Littoral.Shore shore(Snapshot s) {
        Input in = s.phase;
        double vesicular = Math.clamp(in.w(W_VESICULAR), 0, 1), cp = in.w(W_HEAT);
        return new Littoral.Shore(vesicular * Littoral.steamPerKg(cp, in.w(W_TEMP), s.waterC), vesicular * Littoral.Shore.steamPerKgK(cp, s.waterC), s.waterC,
                in.w(W_TEMP) + 273.15, in.bulkDensity(), DenseCurrent.SOLIDS_FRACTION, in.w(W_DENSITY), s.airPressurePa);
    }

    /**
     * A phase's littoral blasts (products plan P12d): one per cluster of water cells (side by side) where the steam rate
     * passed the critical rate, keyed by its first cell (earliest, then lowest index) and raised when that cell is booked.
     * Its steam rate is the cluster's cells' peaks summed (flag: an upper bound, the peaks need not coincide); its critical
     * rate and thickness are the first cell's when it passed.
     */
    static Map<Integer, PlumbingEvent.LittoralBlast> blasts(Snapshot s, DenseLayer.Result flow) {
        DenseLayer.Steam st = flow.steam();
        if (st == null) return Map.of();
        Input in = s.phase;
        int nx = s.square.nx, nz = s.square.nz, n = nx * nz, b = DenseLayer.BLOCKS_PER_CELL;
        double cellM = b * in.scale.metresPerBlock(), area = cellM * cellM;
        float[] at = st.blastS();
        boolean[] seen = new boolean[n];
        int[] stack = new int[n];
        LinkedHashMap<Integer, PlumbingEvent.LittoralBlast> out = new LinkedHashMap<>();
        for (int c0 = 0; c0 < n; c0++) {
            if (seen[c0] || Float.isNaN(at[c0])) continue;
            int top = 0, first = c0, cells = 0;
            double steam = 0;
            stack[top++] = c0;
            seen[c0] = true;
            while (top > 0) {
                int c = stack[--top];
                cells++;
                steam += st.peakKgPerM2S()[c] * area;
                if (at[c] < at[first] || (at[c] == at[first] && c < first)) first = c;
                int i = c % nx, k = c / nx;
                int[] next = {i > 0 ? c - 1 : -1, i < nx - 1 ? c + 1 : -1, k > 0 ? c - nx : -1, k < nz - 1 ? c + nx : -1};
                for (int m : next) {
                    if (m < 0 || seen[m] || Float.isNaN(at[m])) continue;
                    seen[m] = true;
                    stack[top++] = m;
                }
            }
            int x = s.square.originX + (first % nx) * b + b / 2, z = s.square.originZ + (first / nx) * b + b / 2;
            int y = (int) Math.floor(in.scale.yAtElevation(s.ground[first]));
            out.put(first, new PlumbingEvent.LittoralBlast(in.vent.vent(), x, y, z, steam, st.blastCriticalKgPerM2S()[first], st.blastThicknessM()[first],
                    cells * area));
        }
        return out;
    }

    /**
     * The snow and ice under a phase (products plan P26c), or null where its square has none: the frozen water per cell, the
     * heat a kg takes at the air's temperature over the cell ({@link #meltJPerKg}), the clasts' specific heat, and the contact
     * rate ({@link DenseLayer#CONTACT_MELT_KG_PER_M2S}).
     */
    static DenseLayer.Snow snow(Snapshot s) {
        if (s.frozenKgPerM2 == null) return null;
        int n = s.frozenKgPerM2.length;
        float[] perKg = new float[n];
        for (int c = 0; c < n; c++) perKg[c] = (float) meltJPerKg(s.airTemperatureK[c] - 273.15);
        double cp = s.phase.w(W_HEAT) > 0 ? s.phase.w(W_HEAT) : DEFAULTS.clastHeatCapacityJPerKgK;
        return new DenseLayer.Snow(s.frozenKgPerM2, perKg, cp, DenseLayer.CONTACT_MELT_KG_PER_M2S);
    }

    /** A phase's flow: pure, reads only the snapshot. A solver that fails books its phase as failed rather than hold every later one back. */
    static Result compute(Snapshot s) {
        Input in = s.phase;
        try {
            double cellM = DenseLayer.BLOCKS_PER_CELL * in.scale.metresPerBlock();
            double duration = Math.max(in.endS - in.startS, 1e-9);
            double cx = (in.ventX + 0.5 - s.square.originX) * in.scale.metresPerBlock(), cz = (in.ventZ + 0.5 - s.square.originZ) * in.scale.metresPerBlock();
            DenseLayer.Input din = new DenseLayer.Input(s.square.nx, s.square.nz, cellM, s.square.originX, s.square.originZ, s.ground, s.water,
                    in.denseKg() / duration, duration, cx, cz, DenseLayer.ringRadiusM(cellM), DenseLayer.entrySpeed(in.denseFallM()), in.bulkDensity(),
                    in.w(W_TEMP), in.w(W_DENSITY),
                    in.w(W_SILICA), DenseLayer.retardingStress(in.w(W_T0) > 0 ? in.w(W_T0) : DenseLayer.RETARDING_STRESS_PA, in.bulkDensity()),
                    DenseLayer.VELOCITY_COEFF, duration + MAX_FLOW_S, surge(s, duration), shore(s), snow(s));
            DenseLayer.Result flow = DenseLayer.solve(din);
            float[] dep = flow.depositM(), under = flow.underWaterM();
            double cellArea = cellM * cellM, rho = in.bulkDensity(), land = 0, water = 0;
            int count = 0;
            for (int c = 0; c < dep.length; c++) {
                if (dep[c] > 0 || under[c] > 0) count++;
                if (dep[c] > 0) land += dep[c] * cellArea * rho;
                if (under[c] > 0) water += under[c] * cellArea * rho;
            }
            int[] order = new int[count];
            for (int c = 0, i = 0; c < dep.length; c++) if (dep[c] > 0 || under[c] > 0) order[i++] = c;
            Result shell = new Result(in, s.square, s.view, flow, order, land, water, false);
            shell.plume = coPlume(s, flow.lofting());
            shell.shore = din.shore();
            shell.surge = din.surge();
            shell.waterC = s.waterC;
            shell.blasts = blasts(s, flow);
            // by arrival, then index: a stable order whatever the sort
            long[] keys = new long[count];
            for (int i = 0; i < count; i++) {
                double t = shell.atS(order[i]) - in.startS;
                keys[i] = ((long) Float.floatToIntBits((float) t) << 32) | order[i];
            }
            java.util.Arrays.sort(keys);
            for (int i = 0; i < count; i++) order[i] = (int) keys[i];
            return shell;
        } catch (RuntimeException failure) {
            return new Result(in, s.square, s.view, null, new int[0], 0, 0, true);
        }
    }
}
