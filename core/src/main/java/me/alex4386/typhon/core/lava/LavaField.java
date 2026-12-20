package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.job.StepBudget;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.heat.SurfaceBalance;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.reward.RockPicks;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.visual.VentVisual;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * The lava of one vent (or fissure): a sparse field of columns, one per block column, each holding a
 * lava thickness, a core temperature, a crust and a composition. Everything is SI; blocks appear only
 * where the terrain is read and the result is written, through {@link GeoScale}. A field belongs to a
 * {@link LavaWorld}, which holds what the fields of a world share.
 *
 * <ul>
 *   <li><b>Flow</b>: Bingham cellular automaton after MAGFLOW (Del Negro et al. 2008), on eight
 *       neighbours. Melt moves to a lower neighbour (by surface height, terrain plus lava) only where the
 *       driving stress ρ g h Δz/L exceeds the yield strength, at the Bingham sheet flux
 *       ρ g Δz h³/(3 η L) · (1 − 1.5/a + 0.5/a³), a = stress / yield strength, L the distance between
 *       the two centres (Δx, or √2 Δx on a diagonal). The flux crosses an effective width of 2/3 Δx to a
 *       cardinal and √2/6 Δx to a diagonal neighbour: the weights of the isotropic nine-point Laplacian
 *       (conductances 4 : 1, and 2/3 + √2·√2/6 = 1, so the continuum limit is that of the four-neighbour
 *       scheme), which is what makes a flow on a plane round instead of a diamond or a square. A
 *       diagonal move is refused where both columns it would pass between are walls. Viscosity and
 *       yield strength follow the cell's temperature and composition ({@link LavaRheology}). Under
 *       water gravity is reduced by buoyancy.
 *   <li><b>Cooling</b>: the surface loses heat by radiation and convection (boiling under water), the
 *       base by conduction into ground that warms as √t and may still be warm from lava that froze there
 *       before. The surface loss freezes melt onto a crust (Stefan problem, so a still pond's crust grows
 *       as √t, Hon et al. 1994) and is throttled by conduction through that crust. Moving melt stirs a
 *       crust back in at its shear rate u/h, which cools the core, unless the crust is strong enough to
 *       stand against the flow's drag; then melt runs insulated beneath a roof and arrives hot (tube-like
 *       transport, not scripted). Melt that moves under such a crust gives its underside heat by forced
 *       convection ({@link TubeRoof#streamWPerM2}): the crust grows by what its top loses less that, or
 *       melts back, so a tube settles to the roof whose loss its lava pays (Keszthelyi 1994, thesis ch. 5).
 *   <li><b>Tubes</b>: when the melt under such a crust drops, the crust stays where it was if it also
 *       spans its tube as a beam ({@link TubeRoof}): a roof over headspace. Under it the flow is driven by
 *       the melt's own surface; a tube that fills again is full, and its crust rides on the melt, so the
 *       crust's weight counts in the head (inflation). A roof that no longer spans its tube falls in: a
 *       skylight. A tube that drains or freezes under its roof freezes hollow: the melt left lines its floor,
 *       the void stays, and the roof's rock stands over it. The deposit ledger keeps the void; a void lower
 *       than a block is drawn as a one-block passage where {@code display.tubePassages} says so (D9). Melt that runs
 *       with a free surface under a roof cuts the tube's floor ({@link TubeRoof#cutM}, 10 cm/day): the eroded rock
 *       joins the melt ({@link Stats#erodedM3}), and a tube that cuts through its floor block moves down onto the
 *       block under it. A full tube does not cut; it inflates. Lava that comes onto a void the ledger keeps loads its
 *       roof; a roof that no longer carries it falls in ({@link DepositLedger#roofUnderLava}), and the lava's floor
 *       drops by the void's height.
 *   <li><b>Stopping</b>: a cell is rock once its core is at the solidus or its crust has reached the
 *       floor. Nothing else stops lava: no timers, no dice.
 *   <li><b>Deposit</b>: by real volume. Frozen lava raises the column by the whole blocks it makes
 *       together with what earlier flows left there; the rest stays with the column in metres
 *       ({@code deposit.ground}). Lava thinner than a block only turns the surface block into lava rock.
 *   <li><b>Display</b>: molten lava thinner than {@code scale.lavaDisplayThickness} is drawn
 *       exaggerated, up to one block; from one block of real thickness on it is true to scale.
 * </ul>
 *
 * A host calls {@link #source} when the supply changes and {@link #step} every tick (or every few).
 * The physics runs in fixed internal steps of one cell length at {@link LavaConfig#courantSpeedMPerS},
 * so the result does not depend on how often {@link #step} is called.
 *
 * <p><b>Work</b> follows the part of the field that moves. A cell that moved nothing in its update, was
 * not fed and is not waiting for a terrain read goes to sleep: it leaves the list swept every internal
 * step and is only cooled, over the time since its last turn, when its next turn is due. That is when
 * its crust, the melt under it or its margin over the solidus would have changed by a tenth, and never
 * sooner than {@value #MIN_REST_STEPS} internal steps: a crust grows as √t, so the turns of a cell
 * grow apart as it ages and a lake that stands for days costs a handful of updates per step, whatever
 * its size and however many internal steps a tick holds. It wakes when it receives lava, when a
 * neighbour's surface drops below its own or a neighbour freezes, and when the terrain beside it changed.
 * Time the work budget could not pay for stays owed up to {@link LavaConfig#maxLagS}; beyond that it is
 * given up ({@link Stats#skippedSeconds}) and the field runs in slow motion instead of falling behind for ever.
 *
 * <p>Simplifications: cells are updated in place, in order, so volume can cross more than one cell in
 * an internal step along that order; the terrain under a cell is read once, when lava first reaches
 * it; a crust never leaves its cell; under a roof the melt that freezes is booked to the roof's underside, so
 * a tube that freezes keeps its headspace and only what is left of the melt lines the floor; the stream's
 * heat to a crust has the laminar Nusselt number of a fully developed duct whatever the speed, and
 * none where the melt did not move in its last update (flagged until Kerr 2001); there is no viscous
 * heating; a tube cuts its floor at a fixed rate whatever its heat (Kerr 2001's thermal erosion not read), the eroded
 * rock joins the melt at the solidus, and the ground's heat books and the deposit ledger's layers under the floor are
 * not told of what it cut; a roof stands by a clamped-beam check with a hot jointed crust's strength over a 4 m
 * sub-grid tube (a closure, not a published relation); a roof that fails falls in whole, its rubble not bulked, and a
 * column keeps one void; molten lava over a failing roof takes the void's room only within its own floor block and
 * does not pour on into the voids under its neighbours (P19); an inflating tube never breaks out or opens clefts
 * (Rossi and Gudmundsson 1996 not read); the whole core of a column has one temperature, so the
 * ground chills it as a whole instead of freezing a basal layer; heat mixes by temperature, not
 * enthalpy, when lava moves; a sleeping cell does not notice a neighbour of another field freezing
 * until that rock is written.
 *
 * <p>Lengths are {@link GeoScale#metresPerBlock} in every direction, so the flow sees the slopes the
 * blocks show. {@link GeoScale#volumeScale} only says how much erupted volume a block of lava stands
 * for: exaggerating it makes the same eruption a smaller flow, it does not tilt the ground.
 *
 * <p>A column holds the lava of one field at a time. shortcut: lava of two fields does not merge, the
 * second ponds against the first until that has frozen; give the vents one field if merging flows matter.
 */
public final class LavaField {
    /** Neighbours in opposite pairs (E, W, S, N, SE, NW, SW, NE): the opposite of k is k ^ 1. */
    static final int[] DX = {1, -1, 0, 0, 1, -1, -1, 1}, DZ = {0, 0, 1, -1, 1, -1, 1, -1};
    /** The two cardinal neighbours a diagonal move passes between. */
    private static final int[] SIDE_A = {0, 0, 0, 0, 0, 1, 1, 0}, SIDE_B = {0, 0, 0, 0, 2, 3, 2, 3};
    private static final double ROOT2 = Math.sqrt(2);
    /** Centre distance, effective width of the shared face, and share of a head difference, in cell lengths. */
    private static final double[] LENGTH = {1, 1, 1, 1, ROOT2, ROOT2, ROOT2, ROOT2},
            WIDTH = {2.0 / 3, 2.0 / 3, 2.0 / 3, 2.0 / 3, ROOT2 / 6, ROOT2 / 6, ROOT2 / 6, ROOT2 / 6},
            CAP = {2.0 / 3, 2.0 / 3, 2.0 / 3, 2.0 / 3, 1.0 / 6, 1.0 / 6, 1.0 / 6, 1.0 / 6};
    /** A sleeping cell is cooled again after this many internal steps at the soonest, and at the latest. */
    static final int MIN_REST_STEPS = 16, MAX_REST_STEPS = 1 << 14;
    /** Share of its crust, melt or margin over the solidus a sleeping cell may change by between two turns. */
    private static final double REST_SHARE = 0.1;
    /** {@link #step} calls between two tries to write the cells whose column was closed. */
    private static final int UNPARK_CALLS = 64;
    private static final double STEFAN_BOLTZMANN = 5.670374e-8, WATER_DENSITY = 1000;
    /** Heat that turns a kilogram of sea water into steam, apart from warming it to the boil (J/kg). */
    private static final double WATER_HEAT_CAPACITY = 4186, VAPORISATION_J_PER_KG = 2.26e6;
    private static final int OPEN = 0, WALL = 1, UNREAD = 2;
    public static final int FORMAT = 4;

    static final class Cell {
        final int x, z;
        /**
         * Y of the floor block the lava stands on, and the blocks of water that stood on it. A tube that cuts through its
         * floor block moves down onto the one under it ({@link TubeRoof#cutM}).
         */
        int base, water;
        /**
         * Frozen lava on the floor block that no block shows (m): the real ground is this much higher. Below 0 where a tube
         * has cut into its floor block, down to −1 block, when the cell moves down.
         */
        double veneer;
        LavaField field;
        /**
         * Lava in the column, crust included (m); core temperature (°C); crust (m); SiO2 (wt%); seconds lava
         * has been heating this ground (once frozen: had been, when it froze).
         */
        double h, t, crust, silica, age;
        /**
         * Height of the crust's underside over the ground the lava stands on (m), where the crust stands
         * as a tube roof over headspace ({@link TubeRoof}); 0 where it rides on the melt (a full tube,
         * or no tube). While it is above 0 the melt is below it: {@code h - crust < roof}.
         */
        double roof;
        /**
         * The melt under the roof had headspace when the cell's update began: it runs with a free surface, and cuts its
         * floor ({@link TubeRoof#cutM}). A full tube's crust that lets melt go for an instant, until the cell is fed
         * again within the same sweep, does not count.
         */
        boolean freeSurface;
        /**
         * How far the ground under the cell stands over the lowest ground its melt went to in its last update (m); 0 where
         * the melt went nowhere lower. A tube cuts its floor only where its stream runs down its bed, and no deeper than
         * the bed it runs out onto ({@link TubeRoof#cutM}).
         */
        double fall;
        /** The ground the lava stands on: its temperature when the lava arrived (°C) and the warm rock's thickness (m). */
        double groundC, groundSlabM;
        /**
         * The load (Pa) the roof of a void under the column carries beyond what lay on it when the lava came (products P18e,
         * {@link DepositLedger#roofSparePa}); +∞ where there is none, or once it was checked under the lava's full weight.
         * Lava heavier than this breaks it ({@link LavaField#roofGives}).
         */
        double voidRoofPa = Double.POSITIVE_INFINITY;
        /**
         * Volume fractions of the crystals the lava brought from its vent and of its vesicles, mixed by
         * volume as the silica is. The crystals it grows by cooling are not in here: {@link
         * LavaRheology#crystalFraction} takes the larger of the two. The porosity is only carried (for
         * the dome plug, P17): it changes neither density nor viscosity here (flagged).
         */
        float crystals, porosity;
        /** Air temperature over the column (°C); NaN until first asked of the world's lava. */
        double airC = Double.NaN;
        /** Heat this lava gave to the ground under it that the world's heat field has not been handed yet (J), and whether the cell is listed for that. */
        double groundJ;
        boolean owes;
        /**
         * The field's clock up to which the cell was cooled, and the rates of that cooling: the crust's
         * growth (m/s) and the core's cooling (K/s).
         */
        double cooledAt, growth, cooling;
        /** Read from disk and not taken up yet: the time it had not been cooled over when it was saved (s). */
        double uncooled;
        /** Blocks the world shows for this cell now, and as what. */
        int shown;
        BlockKind shownKind = BlockKind.LAVA;
        /** Driving stress (Pa) and shear rate (1/s) of the last flow out of this cell. */
        double drive, shear;
        /** Blocks of rock this cell froze to; -1 while it is still part of the field. */
        int rock = -1;
        /** Once frozen: what the column keeps ({@link Column}), and the order it froze in. */
        double residual, frozenC, slabM, frozenAt;
        long seq;
        /**
         * Once frozen hollow (a drained tube): the blocks over the floor block its void is drawn as, lowest and highest
         * (0: the floor block itself, carved as a passage under a one-block roof); −1 where none is drawn.
         */
        int voidLo = -1, voidHi = -1;
        /** Position in the active list, or in the heap of sleeping cells. */
        int index;
        /** Sleeping: out of the sweep, in the heap, until the internal step {@link #due}. */
        boolean asleep;
        long due;
        /** Fed since its last update; in the write queue; lava of a vent reached it; it met a column that is not read yet. */
        boolean fed, queued, vent, asked;
        /** The frozen cell this one stands on, if that was not written yet. */
        Cell below;
        /** The last {@link #pile} walk that reached this cell. */
        int walked;
        final Cell[] neighbours = new Cell[8];
        LavaCells.Region region;
        int slot;

        Cell(int x, int z, int base, int water, double veneer) {
            this.x = x;
            this.z = z;
            this.base = base;
            this.water = water;
            this.veneer = veneer;
        }

        /** Lava and the frozen lava under it, above the floor block (m). */
        double above() {
            return veneer + h;
        }

        /** The top of the lava over the frozen lava under it (m): over a roof with headspace, the roof's top; otherwise {@link #h}. */
        double topM() {
            return roof > 0 ? roof + crust : h;
        }

        /** The top of the lava over the floor block (m): {@link #topM} on the frozen lava under it. */
        double extent() {
            return veneer + topM();
        }

        /**
         * The surface that drives the flow, over the floor block (m): under a roof with headspace the
         * melt's own surface (the walls carry the roof); otherwise the lava's top, crust included, so a
         * riding crust's weight counts (inflation).
         */
        double surface() {
            return roof > 0 ? veneer + h - crust : veneer + h;
        }
    }

    private static final class Source {
        int x, z;
        double m3PerS, temperatureC, silica, crystals, porosity, pendingM3;
        /** Time over which the pending volume was supplied (s): it is let out at that rate, however long it waited. */
        double owedS;
        /** Set by {@link #source}: a vent, whose lava counts for the flow length. */
        boolean vent;
    }

    /**
     * Where the volume is and how far the lava got.
     * {@code eruptedM3 + erodedM3 = pendingM3 + fieldM3 + solidifiedM3 + droppedM3 + removedM3}, and
     * {@code solidifiedM3 = placedBlocks × m³ per block + residualM3}.
     *
     * @param eruptedM3 everything handed to the field so far
     * @param pendingM3 of that, not yet let out of the vents (the field lags, or a vent column is closed);
     *     it comes out at the rate it was supplied, not at once
     * @param fieldM3 standing in the field, molten
     * @param solidifiedM3 turned to rock
     * @param residualM3 of that, not standing as blocks: what this field left on its columns thinner than
     *     a block, less what it found there and built into blocks (so it can be negative)
     * @param droppedM3 lava that was saved and that the blocks no longer showed when it was read back
     * @param removedM3 molten lava taken off the field as another product ({@link #remove}): a dome's collapse
     * @param placedBlocks blocks of rock the frozen lava made
     * @param waitingBlocks of those blocks, not yet written to the world (block budget, or their column is closed)
     * @param waitingCells columns whose frozen lava is not written yet; the blocks they showed as lava are
     *     still in the world. A field is done with the world only when this is 0 (lava thinner than a
     *     block waits without a block of rock)
     * @param cells columns holding molten lava
     * @param activeCells of those, updated every internal step
     * @param sleepingCells of those, only cooled in turns
     * @param lengthM farthest lava of a vent has reached from the field's origin; splashes do not count
     * @param areaM2 ground under lava now
     * @param lagSeconds physical time the field still has to catch up (grows while the work budget
     *     binds, up to {@link LavaConfig#maxLagS} plus one call's time)
     * @param steamKgPerS water boiled off by lava in water over the last internal step
     * @param skippedSeconds physical time given up because the field could not keep up: it is this far
     *     behind the world for good (0 for a field the budget never held back for long)
     * @param erodedM3 rock that tubes cut from their floors and took into their melt (products P18d)
     */
    public record Stats(double eruptedM3, double pendingM3, double fieldM3, double solidifiedM3, double residualM3,
            double droppedM3, long placedBlocks, long waitingBlocks, int waitingCells, int cells, int activeCells,
            int sleepingCells,
            double lengthM, double areaM2, double seconds, double lagSeconds, double steamKgPerS,
            int cellUpdatesLastStep, int blocksLastStep, double skippedSeconds, double drainedM3, double removedM3,
            double erodedM3) {}

    /**
     * The pile of molten lava standing over a column, as an observer would measure a dome: the lava's thickness at the
     * column, crust included (m); the farthest a column of the pile lies from it (m, centre to centre); and the volume of
     * the pile (m³). The pile is the column and the columns joined to it through columns at least a block thick (where
     * the thickness falls under a block, the pile ends). Frozen lava is ground, not pile.
     */
    public record Pile(double heightM, double radiusM, double volumeM3) {
        public static final Pile NONE = new Pile(0, 0, 0);
    }

    public final LavaWorld lava;
    /** Uid of the volcano and the field's name in it: what region files call this field. */
    public final long volcano;
    public final String id;
    public final LavaConfig config;
    public final GeoScale scale;
    private final SettingsLayer settings;
    private final int originX, originZ;
    /**
     * Edge of a block, which is also the distance between columns (m); erupted volume a metre of lava in
     * a column stands for (m³ per m: the column's real area unless volumes are exaggerated); the internal step (s).
     */
    private final double block, area, dt;
    /** {@code scale.lavaDisplayThickness} as it was at the last step (m). */
    private double displayM;

    private final ArrayList<Cell> active = new ArrayList<>();
    /** The sleeping cells, a binary heap by {@link Cell#due}. */
    private Cell[] heap = new Cell[64];
    private int heapSize;
    private final ArrayDeque<Cell> dirty = new ArrayDeque<>();
    /**
     * Queued cells whose column was closed when their turn to be written came, by chunk, in the order
     * they were queued; and those columns. They go back to the front of the queue when their chunk
     * loads, and every {@value #UNPARK_CALLS} calls (chunk by chunk, within the engine's budget).
     */
    private final Long2ObjectOpenHashMap<ArrayList<Cell>> parked = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet parkedColumns = new LongOpenHashSet();
    private final ArrayList<Source> sources = new ArrayList<>();
    /** {@link #sources} by column: a fountain's splashes add many, one lookup each. */
    private final Long2ObjectOpenHashMap<Source> sourceIndex = new Long2ObjectOpenHashMap<>();

    private double seconds, debt, skippedS, eruptedM3, solidifiedM3, residualM3, droppedM3, lengthM, steamJ, steamKgPerS;
    /** Lava that drained back into its vent ({@link #drain}), m³: taken off {@link #eruptedM3} as it goes. */
    private double drainedM3;
    /** Molten lava taken off as another product ({@link #remove}), m³: it erupted, so it stays in {@link #eruptedM3}. */
    private double removedM3;
    /** Rock a tube cut from its floor and took into its melt ({@link TubeRoof#cutM}), m³: volume that did not erupt. */
    private double erodedM3;
    /** Changes to the cells outside a step ({@link #drain}, {@link #remove}): with the step count, when a {@link #pile} is stale. */
    private long edits;
    /** The last {@link #pile} read, where, at which step and edit, and the walk's own count and queue (reused). */
    private Pile pile = Pile.NONE;
    private long pileKey = Long.MIN_VALUE, pileSteps = -1, pileEdits = -1;
    private int walks;
    private final ArrayDeque<Cell> walk = new ArrayDeque<>();
    /** Heat this field's lava has given to the ground since the field was made (J): what the world's heat field receives. */
    private double groundLossJ;
    /** Heat this field's lava has lost from the tops of its columns since the field was made or read (J); not saved. */
    private double surfaceLossJ;
    /** Sum of the thickness of every molten cell (m). */
    private double standingM;
    private long placedBlocks, waitingBlocks, steps, calls;
    private int liveCells, waitingCells, cursor, sleepCount, ceiling = Integer.MAX_VALUE, updates, written;
    /** The lowest block of the world, as {@link #ceiling} is the highest lava may show in; {@code Integer.MIN_VALUE} for none. */
    private int bottom = Integer.MIN_VALUE;
    private boolean inSweep;
    /** Cooling sub-steps since the field was made: a cell update is one, the turn of a sleeping cell may be several. */
    long coolCalls;
    /** The field's clock when the running {@link #step} began: with the world's clock it dates what freezes. */
    private double stepStart;
    /** Cells of this field that were read from disk and wait for their section: thickness, count and rock. */
    private double expectedM;
    private int expectedCells, expectedFrozen;
    private long expectedBlocks;

    private final double[] out = new double[8];
    /** Answers of {@link #look}. */
    private double lookGroundM, lookVeneer, lookGroundC, lookSlabM, lookAge, lookVoidPa;
    private int lookBase, lookWater;
    private Cell lookBelow;
    private int[] wx = new int[256], wy = new int[256], wz = new int[256];
    private BlockKind[] wk = new BlockKind[256];
    private byte[] wm = new byte[256], wa = new byte[256];

    LavaField(LavaWorld lava, long volcano, String id, LavaConfig config, GeoScale scale, SettingsLayer settings,
            int originX, int originZ) {
        this.lava = lava;
        this.volcano = volcano;
        this.id = id;
        this.config = config;
        this.scale = scale;
        this.settings = settings;
        this.originX = originX;
        this.originZ = originZ;
        block = scale.metresPerBlock();
        area = scale.columnAreaM2();
        dt = block / config.courantSpeedMPerS;
        displayM = settings.get(Settings.SCALE_LAVA_DISPLAY_THICKNESS);
    }

    // --- supply ---

    /**
     * Sets what erupts from the column (x, z) from now on; 0 m³/s ends it. One call per vent block. The
     * lava has the magma's temperature, silica and crystals, and {@code porosity} as its vesicles (the
     * vent's, {@code VentOutput.porosity}).
     */
    public void source(int x, int z, double m3PerS, Magma magma, double porosity) {
        Source source = sourceAt(x, z);
        source.m3PerS = Math.max(0, m3PerS);
        set(source, magma, porosity);
        source.vent = true;
    }

    /** {@link #source(int, int, double, Magma, double)} of lava without vesicles: degassed lava, a poured bucket. */
    public void source(int x, int z, double m3PerS, Magma magma) {
        source(x, z, m3PerS, magma, 0);
    }

    private static void set(Source source, Magma magma, double porosity) {
        source.temperatureC = magma.temperatureC();
        source.silica = magma.silicaWt();
        source.crystals = fraction(magma.crystalFraction());
        source.porosity = fraction(porosity);
    }

    /** A volume fraction as a cell stores it: NaN and below 0 are 0, and it stays under 1 as a float. */
    private static double fraction(double f) {
        return f > 0 ? Math.min(f, Math.nextDown(1f)) : 0;
    }

    /** Ends every supply; volume still waiting at a vent comes out yet. For a host that lost track of its sources (a restart). */
    public void endSupply() {
        for (Source source : sources) source.m3PerS = 0;
    }

    /**
     * Drops a volume of lava on the column (x, z) at once: a bomb's splash, a poured bucket. It comes
     * without vesicles: a splash's clots coalesce as they land (porosity 0, flagged).
     */
    public void add(int x, int z, double volumeM3, Magma magma) {
        Source source = sourceAt(x, z);
        if (source.m3PerS == 0) set(source, magma, 0);
        source.pendingM3 += volumeM3;
        eruptedM3 += volumeM3;
    }

    private Source sourceAt(int x, int z) {
        long key = Keys.column(x, z);
        Source source = sourceIndex.get(key);
        if (source != null) return source;
        source = new Source();
        source.x = x;
        source.z = z;
        sources.add(source);
        sourceIndex.put(key, source);
        return source;
    }

    // --- stepping ---

    /**
     * Advances the field by {@code elapsed} physical seconds ({@code Clock.seconds} of the host's ticks)
     * and writes what changed to the world, within the budgets of {@link LavaConfig}. Work that does not
     * fit stays owed: see {@link Stats#lagSeconds}.
     *
     * @param world where the blocks are written; the terrain is read through the world's {@link LavaWorld#reads}
     */
    public void step(HostWorld world, double elapsed) {
        if (lava.writer != null)
            throw new IllegalStateException("this field's world steps its lava itself (the lava engine of its runtime)");
        run(world, elapsed);
    }

    /**
     * The same step for a field of a world's runtime, called by its lava engine: nothing here touches
     * the world. Terrain is read from the cached reads (a column not cached yet is asked for and is
     * there after the world was next served), and blocks are queued in the world's {@code BlockWriter}
     * within the lava class's allowance.
     */
    public void advance(double elapsed) {
        advance(elapsed, null);
    }

    /**
     * {@link #advance(double)} within the engine's budget as well as the field's own limit of updates:
     * the sweep stops where the budget ends and goes on there in the next call, and the time not
     * stepped is owed ({@link Stats#lagSeconds}).
     */
    public void advance(double elapsed, StepBudget budget) {
        if (lava.writer == null) throw new IllegalStateException("a field outside a runtime is stepped with step(world, seconds)");
        stepBudget = budget;
        try {
            run(null, elapsed);
        } finally {
            stepBudget = null;
        }
    }

    /** The engine's budget while {@link #advance} runs; null otherwise. */
    private StepBudget stepBudget;

    private boolean spent() {
        return stepBudget != null && stepBudget.spent();
    }

    /** Chunks with a parked cell whose column was not cached: read by the next step, and tried again then. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet recheck = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** Columns asked for ahead of a flow front per missing neighbour, while reads are deferred: a tick holds this many sweeps. */
    private int ahead;

    private void run(HostWorld world, double elapsed) {
        HostWorld host = world != null ? world : lava.reads.world();
        int top = host.maxY(), low = host.minY();
        ceiling = top == HostWorld.UNKNOWN ? Integer.MAX_VALUE : top - 1;
        bottom = low == HostWorld.UNKNOWN ? Integer.MIN_VALUE : low;
        stepStart = seconds;
        ahead = world == null ? (int) Math.clamp(Math.ceil(elapsed / dt), 1, 4) : 0;
        if (world != null) {
            lava.adopt(world);
            lava.refreshTerrain(stepBudget);
        }
        if (!recheck.isEmpty()) {
            // columns that were not cached when their cells were to be written have been read since
            for (long chunk : recheck) unpark(Keys.columnX(chunk), Keys.columnZ(chunk));
            recheck.clear();
        }
        if (++calls % UNPARK_CALLS == 0 && unparkKeys == null && !parked.isEmpty()) {
            unparkKeys = parked.keySet().toLongArray();
            unparkAt = 0;
        }
        if (unparkKeys != null) unparkSome();
        double display = settings.get(Settings.SCALE_LAVA_DISPLAY_THICKNESS);
        if (display != displayM) {
            displayM = display;
            // every live cell is looked at again in the new display, a budget's worth each call
            reshow = new Cell[active.size() + heapSize];
            for (int i = 0; i < active.size(); i++) reshow[i] = active.get(i);
            System.arraycopy(heap, 0, reshow, active.size(), heapSize);
            reshowAt = 0;
        }
        if (reshow != null) reshowSome();
        for (Source source : sources) {
            if (source.m3PerS <= 0) continue;
            source.pendingM3 += source.m3PerS * elapsed;
            source.owedS += elapsed;
            eruptedM3 += source.m3PerS * elapsed;
        }
        // what earlier calls could not pay for is owed up to a limit; the rest is given up
        if (debt > config.maxLagS) {
            skippedS += debt - config.maxLagS;
            debt = config.maxLagS;
        }
        debt += elapsed;
        updates = 0;
        int budget = config.maxCellUpdatesPerStep;
        while (true) {
            if (spent()) break; // the engine's budget is spent: the time is owed
            if (!inSweep) {
                sources.removeIf(source -> {
                    if (source.m3PerS != 0 || source.pendingM3 > 0) return false;
                    sourceIndex.remove(Keys.column(source.x, source.z), source);
                    return true;
                });
                if (liveCells == 0 && sources.isEmpty()) {
                    debt = 0; // nothing to simulate: no time is owed
                    break;
                }
                if (debt < dt * (1 - 1e-9)) break;
                beginSweep();
                inSweep = true;
                cursor = 0;
            }
            // the sleeping cells whose turn is due: each leaves the top of the heap for a later step, or freezes
            while (heapSize > 0 && heap[0].due <= steps && updates < budget && !spent()) {
                rest(heap[0]);
                updates++;
                if (stepBudget != null) stepBudget.work(1);
            }
            if (heapSize > 0 && heap[0].due <= steps) break; // out of budget: the sweep goes on next step, where it stopped
            while (cursor < active.size() && updates < budget && !spent()) {
                update(active.get(cursor++));
                updates++;
                if (stepBudget != null) stepBudget.work(1);
            }
            if (cursor < active.size()) break;
            inSweep = false;
            debt -= dt;
            seconds += dt;
            steps++;
            steamKgPerS = steamJ / dt
                    / (WATER_HEAT_CAPACITY * Math.max(0, 100 - config.waterC) + VAPORISATION_J_PER_KG);
            steamJ = 0;
        }
        if (world != null) {
            sync(world, config.maxBlocksPerStep);
        } else {
            sync(null, lava.writer.allowance(BlockWriter.LAVA));
            if (!dirty.isEmpty()) lava.writer.unmet(BlockWriter.LAVA, dirty.size());
        }
    }

    /** Cell updates of the last step: what the lava engine counts as its work. */
    public int lastUpdates() {
        return updates;
    }

    /** Reads the columns the last sweep ran into, in one call, and lets the vents' lava out. */
    private void beginSweep() {
        lava.reads.flush();
        for (Source source : sources) {
            if (source.pendingM3 <= 0) continue;
            Cell cell = cellAt(source.x, source.z, HostWorld.UNKNOWN);
            if (cell == null) continue; // not read yet, or closed: the volume waits at the vent
            // at the rate it was supplied: a backlog (the field lagged, the column was closed) is not dumped at once
            double volume = source.pendingM3 * Math.min(1, dt / source.owedS);
            standingM += volume / area;
            receive(cell, volume / area, source.temperatureC, source.silica, source.crystals, source.porosity, source.vent);
            source.pendingM3 -= volume;
            source.owedS = Math.max(0, source.owedS - dt);
        }
    }

    /** One internal step of a cell in the sweep. */
    private void update(Cell cell) {
        cell.drive = cell.shear = cell.fall = 0;
        cell.asked = false;
        cell.freeSurface = cell.roof > 0;
        boolean moved = false;
        if (!solid(cell)) {
            moved = flow(cell);
            coolTo(cell, seconds + dt);
        }
        if (solid(cell)) {
            freeze(cell);
            return;
        }
        if (skylight(cell)) moved = true; // its surface rose by the roof that fell in: it may flow again
        if (cell.h * config.densityKgPerM3 * Magma.GRAVITY > cell.voidRoofPa && roofGives(cell)) moved = true;
        boolean fed = cell.fed;
        cell.fed = false;
        if (!cell.region.dirty) lava.touch(cell.region);
        show(cell);
        if (config.sleep && !moved && !fed && !cell.asked) sleep(cell);
    }

    /** The turn of a sleeping cell: it only cools, over the time since its last turn, and says when its next is. */
    private void rest(Cell cell) {
        coolTo(cell, seconds + dt);
        if (solid(cell)) {
            freeze(cell);
            return;
        }
        if (!cell.region.dirty) lava.touch(cell.region);
        if (skylight(cell)) {
            show(cell);
            wake(cell); // its surface rose by the roof that fell in: it may flow again
            return;
        }
        show(cell);
        cell.due = steps + restSteps(cell);
        siftDown(cell.index);
    }

    /**
     * Internal steps until a sleeping cell is cooled again: the time in which, at the rates of its last
     * cooling, its crust or the melt under it changes by {@link #REST_SHARE} or its core comes that share
     * nearer to the solidus. So it is looked at again well before it freezes, however long that takes.
     */
    private long restSteps(Cell cell) {
        double interval = MAX_REST_STEPS * dt;
        if (cell.growth > 0) interval = Math.min(interval, REST_SHARE * Math.min(cell.crust, cell.h - cell.crust) / cell.growth);
        if (cell.cooling > 0)
            interval = Math.min(interval, REST_SHARE * (cell.t - LavaRheology.solidusC(cell.silica)) / cell.cooling);
        return Math.max(MIN_REST_STEPS, (long) (interval / dt));
    }

    /** Queues the cell for writing if the world does not show it as it is now. */
    private void show(Cell cell) {
        if (shownBlocks(cell) != cell.shown || shownKind(cell) != cell.shownKind) queue(cell);
    }

    /**
     * Takes a solid cell out of the field as rock. With what earlier flows left on the column it makes
     * {@code floor((veneer + h) / block)} blocks; the rest stays with the column as its new veneer
     * ({@link Column#residualM}), written with the blocks.
     */
    private void freeze(Cell cell) {
        // A tube with headspace freezes hollow: the melt left lines its floor, the void stays, the roof stands over it.
        double total = cell.extent();
        long whole = (long) Math.floor(total / block + 1e-9); // ten flows of a tenth of a block are one block
        cell.rock = (int) Math.clamp(whole, 0, Math.max(0, (long) ceiling - cell.base));
        cell.voidLo = cell.voidHi = -1;
        double voidM = voidM(cell);
        if (voidM > 0) hollow(cell, cell.veneer + Math.max(0, cell.h - cell.crust), voidM);
        // a roof raised to a block over a carved passage stands ahead of the rock: the residual is what it lacks
        double residual = total - cell.rock * block;
        cell.residual = cell.voidLo == 0 ? residual : Math.max(0, residual);
        int placed = rockBlocks(cell);
        // the rock starts at the solidus at most, as one slab with what is still warm beneath it
        double frozen = Math.min(cell.t, LavaRheology.solidusC(cell.silica));
        cell.slabM = cell.h + cell.groundSlabM;
        cell.frozenC = cell.slabM > 0 ? (frozen * cell.h + cell.groundC * cell.groundSlabM) / cell.slabM : frozen;
        cell.frozenAt = now();
        cell.seq = lava.sequence++;
        // The slab becomes rock of the heat field's cell: what it holds above that cell's temperature is
        // handed over once. From here on the erf profile of the ground entry is only the read-out of
        // where that heat sits within the cell, not a second way for it to leave.
        double sensible = config.densityKgPerM3 * config.specificHeatJPerKgK * cell.h * area
                * Math.max(0, frozen - lava.rockCellC(cell.x, cell.base, cell.z));
        groundLossJ += sensible;
        lava.owe(cell, sensible);

        solidifiedM3 += cell.h * area;
        residualM3 += (cell.h - placed * block) * area;
        standingM -= cell.h;
        placedBlocks += placed;
        waitingBlocks += placed;
        waitingCells++;

        // it stays the top of its column until its rock is written: the column is taken throughout
        for (int k = 0; k < 8; k++) {
            Cell other = cell.neighbours[k];
            if (other == null) continue;
            other.neighbours[k ^ 1] = null;
            cell.neighbours[k] = null;
            if (other.asleep) wake(other);
        }
        if (cell.asleep) removeSleeping(cell);
        else removeActive(cell);
        liveCells--;
        if (liveCells == 0) standingM = 0;
        lava.touch(cell.region);
        queue(cell);
    }

    /** The void of a cell's tube (m): from the melt's surface up to the roof's underside; 0 without headspace. */
    static double voidM(Cell cell) {
        return cell.roof > 0 ? cell.roof - Math.max(0, cell.h - cell.crust) : 0;
    }

    /** Blocks of rock a frozen cell writes: its column less the void drawn inside it. */
    static int rockBlocks(Cell cell) {
        return cell.rock - (cell.voidLo >= 1 ? cell.voidHi - cell.voidLo + 1 : 0);
    }

    /**
     * Where a freezing tube's void of {@code voidM} over a lining {@code liningM} thick (over the floor block, m) is drawn
     * ({@link Cell#voidLo}). The blocks whose centres lie in the void are air, under at least the top block of the
     * column, which is the roof. A void with no such block, at least {@code display.tubePassageMin} high, is drawn as
     * one block where {@code display.tubePassages} is on (D9): inside the rock where the column stands two blocks or
     * more, else in the floor block under a one-block roof, so the column keeps the height its lava showed (owner
     * question 1, pending review). The floor block is carved only where it is natural ground when the rock is written
     * ({@link #carvable}): never a player's block (G6).
     */
    private void hollow(Cell cell, double liningM, double voidM) {
        double top = liningM + voidM;
        int roof = cell.rock - 1;
        long lo = Math.max(1, (long) Math.ceil(liningM / block + 0.5)), hi = Math.min(roof, (long) Math.floor(top / block + 0.5));
        if (lo <= hi) {
            cell.voidLo = (int) lo;
            cell.voidHi = (int) hi;
            return;
        }
        if (!settings.enabled(Settings.DISPLAY_TUBE_PASSAGES) || voidM < settings.get(Settings.DISPLAY_TUBE_PASSAGE_MIN)) return;
        if (cell.rock >= 2) {
            cell.voidLo = cell.voidHi = (int) Math.clamp((long) Math.floor((liningM + top) / 2 / block) + 1, 1, roof);
        } else if ((long) cell.base + 1 <= ceiling) {
            cell.rock = 1;
            cell.voidLo = cell.voidHi = 0;
        }
    }

    /**
     * Whether the floor block under a frozen cell may be carved as a passage now: natural ground that no player placed,
     * asked of the world where the caller owns it, else as the cached reads know the column (ground a player built reads
     * as {@link BlockKind#BUILT} there). The host's convert also leaves block entities and unbreakable blocks.
     */
    private boolean carvable(HostWorld world, Cell cell) {
        BlockKind floor;
        if (world != null) {
            if (world.built(cell.x, cell.base, cell.z)) return false;
            floor = world.kind(cell.x, cell.base, cell.z);
        } else {
            if (!lava.reads.cached(cell.x, cell.z) || lava.reads.floorY(cell.x, cell.z, HostWorld.UNKNOWN) != cell.base) return false;
            floor = lava.reads.surfaceKind(cell.x, cell.z);
        }
        return floor != null && HostWorld.ground(floor) && floor != BlockKind.BUILT;
    }

    /**
     * Rock all the way down: the crust has reached the floor, or the core is at the solidus. A film left
     * behind that nothing feeds any more counts as frozen too.
     */
    private boolean solid(Cell cell) {
        return cell.h - cell.crust <= (cell.fed ? 0 : config.minFilmM) || cell.t <= LavaRheology.solidusC(cell.silica);
    }

    private boolean underWater(Cell cell) {
        return cell.water > 0 && cell.extent() < cell.water * block;
    }

    /** Moves melt to lower neighbours. Returns whether any moved. */
    private boolean flow(Cell cell) {
        double melt = cell.h - cell.crust;
        double density = config.densityKgPerM3;
        double gravity = Magma.GRAVITY * (underWater(cell) ? 1 - WATER_DENSITY / density : 1);
        double viscosity = LavaRheology.viscosityPaS(cell.t, cell.silica, cell.crystals);
        double yield = LavaRheology.yieldStrengthPa(cell.t, cell.silica, cell.crystals);
        double head = cell.base * block + cell.surface();
        double sum = 0;
        int walls = 0; // cardinal neighbours lava cannot pass: a diagonal move does not squeeze between two of them
        for (int k = 0; k < 8; k++) {
            out[k] = 0;
            if (k >= 4 && (walls >> SIDE_A[k] & 1) != 0 && (walls >> SIDE_B[k] & 1) != 0) continue;
            Cell to = cell.neighbours[k];
            double toGround, toHead;
            if (to != null) {
                toGround = to.base * block + to.veneer;
                toHead = toGround + (to.roof > 0 ? to.h - to.crust : to.h); // under a roof with headspace, its melt's surface
            } else {
                int found = look(cell.x + DX[k], cell.z + DZ[k], hint(cell));
                if (found != OPEN) {
                    if (found == UNREAD) cell.asked = true;
                    walls |= 1 << k;
                    continue;
                }
                toGround = toHead = lookGroundM;
            }
            if (toGround >= head) walls |= 1 << k;
            double drop = head - toHead;
            if (drop <= 0) continue;
            double length = block * LENGTH[k];
            double stress = density * gravity * melt * drop / length;
            if (stress <= yield) continue;
            double a = stress / yield; // infinite without yield strength: the Newtonian sheet
            double flux = density * gravity * drop * melt * melt * melt / (3 * viscosity * length)
                    * (1 - 1.5 / a + 0.5 / (a * a * a));
            out[k] = Math.min(flux * WIDTH[k] * dt / block, config.relaxation * drop * CAP[k]);
            sum += out[k];
            cell.drive = Math.max(cell.drive, stress);
        }
        if (sum <= 0) return false;
        double share = Math.min(1, melt / sum), moved = 0;
        for (int k = 0; k < 8; k++) {
            if (out[k] <= 0) continue;
            Cell to = cell.neighbours[k];
            if (to == null) to = cellAt(cell.x + DX[k], cell.z + DZ[k], hint(cell));
            if (to == null) {
                // the answer comes a tick later, which holds several sweeps: the columns beyond are asked for with it
                for (int a = 2; a <= ahead + 1 && !lava.reads.cached(cell.x + DX[k], cell.z + DZ[k]); a++)
                    lava.reads.request(cell.x + a * DX[k], cell.z + a * DZ[k], hint(cell));
                continue;
            }
            receive(to, out[k] * share, cell.t, cell.silica, cell.crystals, cell.porosity, cell.vent);
            moved += out[k] * share;
            cell.fall = Math.max(cell.fall, cell.base * block + cell.veneer - (to.base * block + to.veneer));
        }
        if (moved <= 0) return false;
        cell.h -= moved;
        cell.shear = moved * block / dt / (melt * melt); // mean speed over depth
        // A riding crust that stands against the drag and spans the tube stays where it was: a roof over headspace.
        if (cell.roof == 0 && cell.crust > 0
                && TubeRoof.holdsAgainstDrag(cell.crust, cell.drive, block, config.crustTensileStrengthPa)
                && roofStands(cell)) {
            cell.roof = melt; // its underside stays where the melt's surface was
            wakeRoofs(cell);
            head -= cell.crust; // the roof's weight is off the melt
        }
        // its surface dropped: a sleeping neighbour that now stands higher may start to flow into it
        head -= moved;
        for (int k = 0; k < 8; k++) {
            Cell other = cell.neighbours[k];
            if (other != null && other.asleep && other.base * block + other.surface() > head) wake(other);
        }
        return true;
    }

    private void receive(Cell cell, double thickness, double temperatureC, double silica, double crystals, double porosity,
            boolean vent) {
        if (vent && !cell.vent) {
            cell.vent = true;
            lengthM = Math.max(lengthM, Math.hypot(cell.x - originX, cell.z - originZ) * block);
        }
        double melt = Math.max(0, cell.h - cell.crust);
        cell.t = (cell.t * melt + temperatureC * thickness) / (melt + thickness);
        double total = cell.h + thickness;
        cell.silica = (cell.silica * cell.h + silica * thickness) / total;
        cell.crystals = (float) ((cell.crystals * cell.h + crystals * thickness) / total);
        cell.porosity = (float) ((cell.porosity * cell.h + porosity * thickness) / total);
        cell.h += thickness;
        if (cell.roof > 0 && cell.h - cell.crust >= cell.roof) cell.roof = 0; // the tube is full: the crust rides on the melt again
        cell.fed = true;
        if (cell.asleep) wake(cell);
    }

    /**
     * Cools a cell up to {@code until} on the field's clock. A cell in the sweep is one internal step
     * behind, and gets exactly that; one that slept is taken there in sub-steps in which the crust grows
     * by at most a tenth of itself (and none shorter than the internal step). Over such a long sub-step
     * the crust grows by the mean of the rates at its start and at its end, not at the rate it began with.
     */
    private void coolTo(Cell cell, double until) {
        double remaining = until - cell.cooledAt;
        cell.cooledAt = until;
        if (remaining <= 0) return;
        if (Math.abs(remaining - dt) <= 1e-9 * dt) remaining = dt;
        while (remaining > 0) {
            double step = remaining;
            if (step > dt) step = Math.min(remaining, Math.max(dt, cell.growth > 0 ? 0.1 * cell.crust / cell.growth : remaining));
            cool(cell, step);
            remaining -= step;
        }
    }

    /** One cooling sub-step of a cell over {@code step} seconds. Package-private for the tests of its heat books. */
    void cool(Cell cell, double step) {
        coolCalls++;
        double since = cell.age, before = cell.t;
        cell.age += step;
        cell.growth = cell.cooling = 0;
        double melt = cell.h - cell.crust;
        if (melt <= 0) return;
        double density = config.densityKgPerM3, heatCapacity = config.specificHeatJPerKgK;
        double liquidus = LavaRheology.liquidusC(cell.silica), solidus = LavaRheology.solidusC(cell.silica);
        boolean wet = underWater(cell);
        if (cell.airC != cell.airC) cell.airC = lava.ambientC(cell.x, cell.z);
        double airC = cell.airC;

        // What the surface loses freezes melt onto the crust. Where the melt moves under a crust that stands (a
        // tube, full or with headspace), it also gives the crust's underside heat by forced convection, which the
        // core pays: the crust grows by the difference, or melts back where the stream gives more. So a tube
        // settles to the roof whose loss its lava pays (Keszthelyi 1994, thesis ch. 5). Elsewhere the core keeps
        // its heat under the crust (the Stefan problem of a still pond).
        double loss = surfaceLoss(cell.t, cell.crust, wet, airC);
        double enthalpy = enthalpy(cell.t, liquidus, solidus);
        double stream = 0; // W/m², over this step: at most what the core holds over the solidus
        if (TubeRoof.streamsUnder(cell, block, config.crustTensileStrengthPa)) {
            double held = density * melt * (enthalpy - heatCapacity * solidus); // J/m²
            double rate = TubeRoof.streamWPerM2(cell.t, solidus, melt, config.streamNusselt, config.meltConductivityWPerMK);
            if (held > 0 && rate > 0) {
                stream = held * -Math.expm1(-rate * step / held) / step;
                enthalpy -= stream * step / (density * melt);
            }
        }
        // melt frozen onto the crust per W/m² over this step, or melted off it (m)
        double latent = density * (enthalpy - heatCapacity * solidus);
        double perLoss = step / latent;
        // A long step of a sleeping cell: the loss falls as the crust thickens, and the rate it began with
        // would overshoot. The mean of the loss now and under the crust that rate would give (Heun) is
        // within a thousandth of the exact growth where the crust conducts all of it (c² rising evenly).
        if (step > dt) loss = 0.5 * (loss + surfaceLoss(cell.t, cell.crust + grown(cell.crust, melt, loss, stream, perLoss), wet, airC));
        if (wet) steamJ += loss * step * block * block;
        surfaceLossJ += loss * step * area;
        double grown = grown(cell.crust, melt, loss, stream, perLoss);
        // what the stream gives beyond melting the whole crust back warms the melt (J/m²)
        double spare = stream > 0 && stream > loss ? Math.max(0, (stream - loss) * step - cell.crust * latent) : 0;
        cell.crust += grown;
        cell.growth = grown / step;
        melt -= grown;
        if (spare > 0) enthalpy += spare / (density * melt);
        // Under a roof the crust's underside moves with what freezes onto it or melts off it: the headspace stays, also
        // where the last of the melt froze (the tube then freezes hollow).
        if (cell.roof > 0) cell.roof = cell.crust > 0 && cell.roof - grown > Math.max(0, melt) ? cell.roof - grown : 0;
        if (melt <= 0) return;

        // A crust too weak to stand against the drag of the melt is carried along and stirred back in.
        double strength = config.crustTensileStrengthPa;
        if (cell.roof == 0 && cell.shear > 0 && cell.crust > 0 && !TubeRoof.holdsAgainstDrag(cell.crust, cell.drive, block, strength)) {
            double stirred = cell.crust * -Math.expm1(-cell.shear * step);
            enthalpy = (enthalpy * melt + heatCapacity * solidus * stirred) / (melt + stirred);
            melt += stirred;
            cell.crust -= stirred;
        }

        // Melt that runs with a free surface under a roof cuts the tube's floor (Kauahikaua et al. 2003). The eroded rock
        // joins the melt at the solidus, as a stirred crust does: the floor drops, the melt deepens by as much, and its
        // surface and the roof stay where they were. Through the whole floor block, the cell moves down when it is written.
        double cut = TubeRoof.cutM(cell, config.tubeDowncutMPerS, step, block, config.tubeWidthM);
        if (cut > 0) {
            enthalpy = (enthalpy * melt + heatCapacity * solidus * cut) / (melt + cut);
            melt += cut;
            cell.h += cut;
            cell.roof += cut;
            cell.veneer -= cut;
            cell.fall -= cut;
            standingM += cut;
            erodedM3 += cut * area;
        }
        // through the whole floor block: asked again until it may move down (a frozen cell under it waits to be written)
        if (TubeRoof.cuts(cell) && cell.veneer <= -block * (1 - 1e-9)) queue(cell);

        // Conduction into ground that has been warming for as long as lava has stood on it (this lava, and
        // what froze there shortly before): the half-space flux k ΔT / √(π κ t), integrated over this step.
        // Rock still warm from a flow that froze there takes less.
        double diffusivity = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K;
        double toGround = config.groundConductivityWPerMK * Math.max(0, cell.t - cell.groundC) * 2
                * (Math.sqrt(cell.age) - Math.sqrt(since)) / Math.sqrt(Math.PI * diffusivity);
        enthalpy -= toGround / (density * melt);
        // This is the only model of the ground's cooling of lava. The joules it takes are handed to the
        // world's heat field, which warms the rock under the column by exactly as much.
        if (toGround > 0) {
            double joules = toGround * area;
            groundLossJ += joules;
            lava.owe(cell, joules);
        }
        cell.t = Math.max(wet ? config.waterC : airC, temperature(enthalpy, liquidus, solidus));
        cell.cooling = (before - cell.t) / step;
    }

    /**
     * Melt frozen onto a crust over one cooling step (m), or melted off it where negative: the surface's loss less the
     * stream's heat (W/m²), {@code perLoss} metres per W/m². Never more than the melt, nor more off than the crust. A
     * stream that took the core's heat down to the solidus leaves no heat to freeze or melt by: the larger flux wins.
     */
    private static double grown(double crust, double melt, double loss, double stream, double perLoss) {
        if (!(stream > 0)) return Math.min(melt, loss * perLoss);
        if (!(perLoss > 0 && perLoss < Double.POSITIVE_INFINITY)) return loss > stream ? melt : -crust;
        return Math.clamp((loss - stream) * perLoss, -crust, melt);
    }

    /** Whether the cell's crust spans its tube as a roof over headspace, with no load on it ({@link TubeRoof#stands}). */
    private boolean roofStands(Cell cell) {
        return TubeRoof.stands(cell.crust, TubeRoof.spanM(cell, block, config.tubeWidthM), 0, config.densityKgPerM3,
                config.crustTensileStrengthPa);
    }

    /**
     * A roof over headspace that no longer stands falls into the melt under it: a skylight. The crust joins the
     * melt at the solidus, with that enthalpy (as a stirred crust does); the volume stays. Returns whether it fell.
     */
    private boolean skylight(Cell cell) {
        if (cell.roof <= 0 || roofStands(cell)) return false;
        double melt = cell.h - cell.crust;
        double liquidus = LavaRheology.liquidusC(cell.silica), solidus = LavaRheology.solidusC(cell.silica);
        double enthalpy = (enthalpy(cell.t, liquidus, solidus) * melt + config.specificHeatJPerKgK * solidus * cell.crust)
                / (melt + cell.crust);
        cell.t = temperature(enthalpy, liquidus, solidus);
        cell.crust = 0;
        cell.roof = 0;
        return true;
    }

    /**
     * The lava's weight is more than the roof of a void under its column carried beyond its load when the lava came
     * (products P18e): the ledger checks it again, and where it falls in ({@link DepositLedger#roofUnderLava}) the lava's
     * floor drops by the void's height, its volume the same, so its surface drops and its neighbours flow in. That is
     * the room over the rubble in its own column only; lava pouring on into the voids under the columns around it is
     * products P19's. Where the ledger leaves the fall to the lava's rock, the roof is not asked again until that is
     * booked. Answers whether the floor dropped.
     */
    private boolean roofGives(Cell cell) {
        double load = cell.h * config.densityKgPerM3 * Magma.GRAVITY;
        double spare = lava.deposits.roofSparePa(cell.x, cell.z, cell.base);
        if (load <= spare) {
            cell.voidRoofPa = spare;
            return false;
        }
        cell.voidRoofPa = Double.POSITIVE_INFINITY;
        double share = lava.deposits.roofUnderLava(cell.x, cell.z, cell.base, load, (cell.veneer + block) / block);
        if (!(share > 0)) return false;
        cell.veneer -= share * block;
        for (Cell other : cell.neighbours) if (other != null && other.asleep) wake(other);
        if (!cell.region.dirty) lava.touch(cell.region);
        return true;
    }

    /**
     * A roof formed: the roofs in line with it along both axes now span farther, so the sleeping ones among them are
     * woken to check theirs at their next update.
     */
    private void wakeRoofs(Cell cell) {
        for (int k = 0; k < 4; k++) {
            int n = 0;
            for (Cell c = cell.neighbours[k]; c != null && c.roof > 0 && n < TubeRoof.MAX_SPAN_CELLS; c = c.neighbours[k], n++)
                if (c.asleep) wake(c);
        }
    }

    /** Heat leaving the top of a column (W/m²): what conduction through the crust delivers to its surface. */
    double surfaceLoss(double coreC, double crust, boolean wet, double airC) {
        double conductance = config.crustConductivityWPerMK / crust; // infinite without a crust
        // A crust stirred down to almost nothing (lava pouring over a cliff) conducts infinitely too, and
        // infinity times the zero temperature step across it is not a number: it counts as no crust.
        if (Double.isInfinite(conductance)) crust = 0;
        if (wet) {
            double h = config.waterHeatTransferWPerM2K;
            return (crust > 0 ? conductance * h / (conductance + h) : h) * (coreC - config.waterC);
        }
        double core = coreC + 273.15, air = airC + 273.15;
        double radiation = config.emissivity * STEFAN_BOLTZMANN, convection = config.convectionWPerM2K;
        double air4 = air * air * air * air;
        if (crust <= 0) return radiation * (core * core * core * core - air4) + convection * (core - air);
        // Surface temperature where conduction equals radiation plus convection.
        double surface = SurfaceBalance.surfaceK(conductance, core, air, radiation, convection);
        return conductance * (core - surface);
    }

    /** Heat content (J/kg, from 0 °C): sensible heat plus the latent heat of the share still molten. */
    private double enthalpy(double temperatureC, double liquidus, double solidus) {
        return config.specificHeatJPerKgK * temperatureC
                + config.latentHeatJPerKg * Math.clamp((temperatureC - solidus) / (liquidus - solidus), 0, 1);
    }

    private double temperature(double enthalpy, double liquidus, double solidus) {
        double c = config.specificHeatJPerKgK, latent = config.latentHeatJPerKg;
        if (enthalpy <= c * solidus) return enthalpy / c;
        if (enthalpy >= c * liquidus + latent) return (enthalpy - latent) / c;
        return solidus + (enthalpy - c * solidus) / (c + latent / (liquidus - solidus));
    }

    // --- cells ---

    /** The world's lava clock, carried on by what this field has simulated since its step began. */
    private double now() {
        return lava.clockS() + (seconds - stepStart);
    }

    /**
     * Ground that lava has heated takes as long to forget it: the time the next lava there counts as
     * having stood on it already, given how long the last had and when it froze.
     */
    private double remembered(double heatedS, double frozenAt) {
        return Math.max(0, heatedS - Math.max(0, now() - frozenAt - dt));
    }

    /**
     * Where a probe for a neighbour's floor starts: from the top where the world has one (the surface
     * the host's heightmap knows), around the cell's own floor where it has not.
     */
    private int hint(Cell cell) {
        return ceiling == Integer.MAX_VALUE ? cell.base : HostWorld.UNKNOWN;
    }

    /**
     * The ground of a column that holds no molten lava of this field, as this field may use it:
     * {@link #OPEN} with the {@code look…} fields set, {@link #WALL} (closed, unknown, taken by another
     * field, or stored data that cannot be used yet), or {@link #UNREAD} (asked for; known next sweep).
     */
    private int look(int x, int z, int hint) {
        Cell top = lava.columns.get(Keys.column(x, z));
        if (top != null) {
            if (top.field != this || top.rock < 0) return WALL;
            // our own frozen lava, not written yet: the ground it will be
            lookBase = top.base + top.rock;
            lookWater = Math.max(0, top.water - top.rock);
            lookVeneer = Math.max(0, top.residual); // a roof raised over a passage stands ahead of its rock
            lookGroundC = lava.temperatureC(top.frozenC, top.slabM, top.frozenAt, config, lava.ambientC(x, z));
            lookSlabM = top.slabM;
            lookAge = remembered(top.age, top.frozenAt);
            lookBelow = top;
            lookVoidPa = Double.POSITIVE_INFINITY;
        } else {
            if (!lava.reads.cached(x, z)) {
                lava.reads.request(x, z, hint);
                return UNREAD;
            }
            if (lava.reads.state(x, z) != HostWorld.STATE_OPEN) return WALL;
            lookBase = lava.reads.floorY(x, z, hint);
            lookWater = lava.reads.water(x, z);
            lookBelow = null;
            Column g = lava.groundAt(x, lookBase, z);
            if (g == LavaWorld.UNVERIFIED) return UNREAD;
            lookVoidPa = lava.deposits.roofSparePa(x, z, g);
            if (g == null) {
                lookVeneer = 0;
                lookGroundC = lava.ambientC(x, z);
                lookSlabM = 0;
                lookAge = 0;
            } else {
                // what stands on the floor is a share of a block, whatever length the depositing field gave a block
                // (a block shown ahead of a thin deposit: the lava stands on the block)
                lookVeneer = Math.max(0, g.blockM == (float) block ? g.residualM : g.residualM / g.blockM * block);
                lookGroundC = lava.temperatureC(g.frozenC, g.slabM, g.frozenAtS, config, lava.ambientC(x, z));
                lookSlabM = g.slabM;
                lookAge = remembered(g.heatedS, g.frozenAtS);
            }
        }
        double ambient = lava.ambientC(x, z);
        if (lookGroundC - ambient < config.coldRockK) {
            lookGroundC = ambient;
            lookSlabM = 0;
        }
        // rock that something else has warmed (the heat field's cell under the column) is as warm as that
        lookGroundC = lava.heatC(x, lookBase, z, lookGroundC);
        lookGroundM = lookBase * block + lookVeneer;
        return OPEN;
    }

    /** The molten cell of a column, made if its ground is read and open to this field; otherwise null. */
    private Cell cellAt(int x, int z, int hint) {
        Cell top = lava.columns.get(Keys.column(x, z));
        if (top != null && top.field == this && top.rock < 0) return top;
        if (look(x, z, hint) != OPEN) return null;
        Cell cell = new Cell(x, z, lookBase, lookWater, lookVeneer);
        cell.groundC = lookGroundC;
        cell.groundSlabM = lookSlabM;
        cell.age = lookAge;
        cell.below = lookBelow;
        cell.voidRoofPa = lookVoidPa;
        cell.cooledAt = seconds;
        link(cell);
        return cell;
    }

    /** Puts a molten cell into the field: the column table, its neighbours, the sweep, its region. */
    private void link(Cell cell) {
        cell.field = this;
        cell.asleep = false;
        cell.index = active.size();
        active.add(cell);
        liveCells++;
        lava.columns.put(Keys.column(cell.x, cell.z), cell);
        for (int k = 0; k < 8; k++) {
            Cell other = lava.columns.get(Keys.column(cell.x + DX[k], cell.z + DZ[k]));
            if (other == null || other.field != this || other.rock >= 0) continue;
            cell.neighbours[k] = other;
            other.neighbours[k ^ 1] = cell;
        }
        LavaCells.Region region = lava.cellRegion(cell.x, cell.base, cell.z);
        region.add(cell);
        lava.touch(region);
    }

    private void removeActive(Cell cell) {
        int hole = cell.index;
        if (inSweep && hole < cursor) { // keep the cells this sweep has already updated in front of the cursor
            moveActive(--cursor, hole);
            hole = cursor;
        }
        moveActive(active.size() - 1, hole);
        active.removeLast();
    }

    private void moveActive(int from, int to) {
        Cell cell = active.get(from);
        active.set(to, cell);
        cell.index = to;
    }

    private void removeSleeping(Cell cell) {
        int i = cell.index;
        Cell last = heap[--heapSize];
        heap[heapSize] = null;
        cell.asleep = false;
        if (last == cell) return;
        heap[i] = last;
        last.index = i;
        siftDown(i);
        siftUp(last.index);
    }

    /** Its first turn comes within {@value #MIN_REST_STEPS} steps, spread so that cells that settle together do not all come due together. */
    private void sleep(Cell cell) {
        removeActive(cell);
        cell.asleep = true;
        cell.due = steps + 1 + (sleepCount++ & MIN_REST_STEPS - 1);
        if (heapSize == heap.length) heap = Arrays.copyOf(heap, heapSize * 2);
        heap[heapSize] = cell;
        cell.index = heapSize++;
        siftUp(cell.index);
    }

    private void siftUp(int i) {
        Cell cell = heap[i];
        while (i > 0) {
            int parent = (i - 1) >>> 1;
            Cell p = heap[parent];
            if (p.due <= cell.due) break;
            heap[i] = p;
            p.index = i;
            i = parent;
        }
        heap[i] = cell;
        cell.index = i;
    }

    private void siftDown(int i) {
        Cell cell = heap[i];
        for (int child; (child = 2 * i + 1) < heapSize; i = child) {
            if (child + 1 < heapSize && heap[child + 1].due < heap[child].due) child++;
            Cell c = heap[child];
            if (cell.due <= c.due) break;
            heap[i] = c;
            c.index = i;
        }
        heap[i] = cell;
        cell.index = i;
    }

    /** Puts a sleeping cell back into the sweep; it is cooled over the time it slept at its next update. */
    void wake(Cell cell) {
        if (!cell.asleep) return;
        removeSleeping(cell);
        cell.index = active.size();
        active.add(cell);
    }

    // --- the world ---

    /**
     * Thickness the world shows for {@code h} metres of molten lava (m of block space): thin lava is
     * exaggerated by block / {@code scale.lavaDisplayThickness} until it shows as one block, stays one
     * block until it really is that thick, and is true to scale from there. Never thinner than real.
     */
    public double displayedM(double h) {
        return Math.max(h, Math.min(h * block / displayM, block));
    }

    private int shownBlocks(Cell cell) {
        // a tube cut into its floor block stands that much lower: its top is where it was
        double blocks = (displayedM(cell.topM()) + Math.min(0, cell.veneer)) / block;
        if (blocks < config.displayThresholdBlocks || cell.base >= ceiling) return 0;
        return (int) Math.clamp(Math.round(blocks), 1, Math.min(Integer.MAX_VALUE, (long) ceiling - cell.base));
    }

    /** Under water, or with a crust that hides the glow, the lava shows as crust; a vanilla lava block would also run off. */
    private BlockKind shownKind(Cell cell) {
        return underWater(cell) || cell.crust >= config.opaqueCrustM ? BlockKind.MOLTEN_CRUST : BlockKind.LAVA;
    }

    private void queue(Cell cell) {
        if (cell.queued) return;
        cell.queued = true;
        dirty.add(cell);
    }

    /**
     * Writes queued cells to the world, oldest first, until the next would take it past {@code budget}
     * blocks; the rest is not looked at. A column is never split, so one taller than the whole budget
     * is still written, alone. A cell whose column is closed is set aside with its chunk
     * ({@link #parked}) and asked again when that chunk loads, or after a while; later cells of its
     * column wait behind it, so a column's cells are always written oldest first.
     */
    private void sync(HostWorld world, int budget) {
        written = 0;
        syncAlters = 0;
        BlockWriter writer = world == null ? lava.writer : null;
        // the rock picks (reward.rockPicks): read once a pass; off, no pick is asked for
        boolean picks = !dirty.isEmpty() && settings.enabled(Settings.REWARD_ROCK_PICKS);
        while (!dirty.isEmpty()) {
            Cell cell = dirty.peek();
            long column = Keys.column(cell.x, cell.z);
            // an older cell of its column waits already: it waits behind it, and the host is not asked
            if (!parkedColumns.isEmpty() && parkedColumns.contains(column)) {
                dirty.poll();
                parked.get(Keys.column(cell.x >> 4, cell.z >> 4)).add(cell);
                continue;
            }
            boolean solid = cell.rock >= 0;
            int blocks = solid ? cell.rock : shownBlocks(cell);
            BlockKind kind = shownKind(cell);
            // frozen lava thinner than a block makes no block: the floor itself becomes lava rock, unless
            // lava that froze there before already made it so
            BlockKind floor = solid && blocks == 0 ? rock(cell, 0) : null;
            boolean convert = floor != null && cell.veneer <= 0;
            // a drained tube's passage in the floor block
            boolean carve = solid && cell.voidLo == 0;
            // a tube that cut through its floor block: the block goes and the cell moves down onto the one under it
            boolean lower = !solid && sinks(cell);
            int cost = (solid || kind != cell.shownKind ? Math.max(blocks, cell.shown) : Math.abs(blocks - cell.shown))
                    + (convert || carve || lower ? 1 : 0);
            if (written > 0 && written + syncAlters + cost > budget) break; // the rest keeps its place for the next step
            // through the world's writer a column taller than the allowance waits for a tick that has room for it,
            // unless no tick ever has (it is taller than the whole budget)
            if (writer != null && cost > budget && cost <= writer.limit()) break;
            dirty.poll();
            // asked at the highest block it writes: its floor where it shows nothing (a film, or the top of the world)
            int tall = Math.max(blocks, cell.shown);
            boolean open, cached = true;
            if (world != null) {
                open = world.open(cell.x, tall == 0 ? cell.base : Math.min(cell.base + 1, ceiling), cell.z);
            } else {
                // the column as the cached reads know it: closed where its chunk is not loaded or the block is protected
                cached = lava.reads.cached(cell.x, cell.z);
                if (!cached) lava.reads.request(cell.x, cell.z, hint(cell));
                open = cached && lava.reads.state(cell.x, cell.z) == HostWorld.STATE_OPEN;
            }
            if (!open) {
                long chunk = Keys.column(cell.x >> 4, cell.z >> 4);
                ArrayList<Cell> waiting = parked.get(chunk);
                if (waiting == null) parked.put(chunk, waiting = new ArrayList<>());
                waiting.add(cell);
                parkedColumns.add(column);
                if (!cached) recheck.add(chunk); // read by the time of the next step
                continue;
            }
            cell.queued = false;
            if (lower && carvable(world, cell)) {
                lower(cell, kind);
                blocks = shownBlocks(cell);
            }
            BlockKind top = floor, shown = floor;
            if (convert) put(cell, 0, floor, HostWorld.MODE_CONVERT, HostWorld.AXIS_Y);
            if (carve) {
                // never a player's block (G6); where the floor may not be carved the roof's block stands on it, no passage drawn
                if (!carvable(world, cell)) cell.voidLo = cell.voidHi = -1;
                else put(cell, 0, cell.water > 0 ? BlockKind.WATER : BlockKind.AIR, HostWorld.MODE_CONVERT, HostWorld.AXIS_Y);
            }
            for (int i = 1; i <= Math.max(blocks, cell.shown); i++) {
                if (i > blocks || solid && i >= cell.voidLo && i <= cell.voidHi) {
                    put(cell, i, i <= cell.water ? BlockKind.WATER : BlockKind.AIR, HostWorld.MODE_PLACE, HostWorld.AXIS_Y);
                } else if (solid) {
                    top = shown = rock(cell, i);
                    if (picks) shown = RockPicks.pick(top, cell.silica, DepositGround.Source.LAVA, cell.x, cell.base + i, cell.z, RockPicks.SEED);
                    put(cell, i, shown, HostWorld.MODE_PLACE, axis(cell, i));
                } else if (i > cell.shown || kind != cell.shownKind) {
                    put(cell, i, kind, HostWorld.MODE_PLACE, HostWorld.AXIS_Y);
                    if (writer != null && i > cell.shown) contact(writer, cell, cell.base + i, i == 1);
                }
            }
            lava.held(cell, cell.shown, solid ? 0 : blocks);
            cell.shown = solid ? 0 : blocks; // rock is the world's from here on
            cell.shownKind = kind;
            if (solid) {
                waitingBlocks -= rockBlocks(cell);
                waitingCells--;
                lava.written(cell, top, shown);
            } else if (!cell.region.dirty) {
                lava.touch(cell.region);
            }
        }
        if (written == 0) return;
        if (world != null) {
            world.place(written, wx, wy, wz, wk, wm, wa);
        } else {
            for (int i = 0; i < written; i++) writer.place(BlockWriter.LAVA, wx[i], wy[i], wz[i], wk[i], wm[i], wa[i]);
        }
    }

    /**
     * Whether a molten cell's tube has cut through its whole floor block ({@link TubeRoof#cutM}) and may move down onto the
     * block under it: within the world, and not onto lava of its own column that is not written yet.
     */
    private boolean sinks(Cell cell) {
        return cell.veneer <= -block * (1 - 1e-9) && cell.below == null && (long) cell.base - 1 >= bottom;
    }

    /**
     * Moves a cell whose tube cut through its floor block down onto the block under it (owner question 4 of P18, pending
     * review). The floor block is converted to the lava shown ({@code kind}): only natural ground, as {@link #carvable}
     * checked; never a player's block. The column's lava keeps its place in the world: its blocks are one more over the
     * new floor, and what was cut beyond the old block stays with the cell as its veneer.
     */
    private void lower(Cell cell, BlockKind kind) {
        put(cell, 0, kind, HostWorld.MODE_CONVERT, HostWorld.AXIS_Y);
        lava.held(cell, cell.shown, 0);
        cell.base--;
        cell.veneer += block;
        if (cell.water > 0) cell.water++;
        cell.shown++;
        lava.held(cell, 0, cell.shown);
        LavaCells.Region region = lava.cellRegion(cell.x, cell.base, cell.z);
        if (region != cell.region) {
            LavaCells.Region old = cell.region;
            old.remove(cell);
            lava.touch(old);
            region.add(cell);
        }
        lava.touch(cell.region);
        // the column's floor is lower: it is read again before anything asks for it
        lava.reads.invalidate(cell.x, cell.z);
    }

    /** Alterations queued by the pass of {@link #sync} that is running: they share the tick's blocks with its lava. */
    private int syncAlters;

    /**
     * What new lava touches burns or bakes: the contact alteration of the blocks beside it (and under
     * the first block of a column), queued in the alteration class while that has room. The lava does
     * not wait for it. Its grade ({@code AlterationTable.contact}) is that of a sheet as thick as the lava
     * in the column now, at the lava's temperature, in ground at the column's: a thin flow heats no block
     * through, so the ground under it stays what it is. The column may thicken later; the grade is not
     * raised then (flag).
     */
    private void contact(BlockWriter writer, Cell cell, int y, boolean floor) {
        int x = cell.x, z = cell.z;
        // the lava of this pass is queued after it: its blocks count against the same tick
        if (writer.allowance(BlockWriter.ALTER) - written < 5) {
            writer.unmet(BlockWriter.ALTER, 5);
            return;
        }
        syncAlters += floor ? 5 : 4;
        int op = me.alex4386.typhon.core.express.AlterationTable.contact(cell.t, cell.groundC, cell.h / 2, block).ordinal();
        writer.alter(BlockWriter.ALTER, x + 1, y, z, op);
        writer.alter(BlockWriter.ALTER, x - 1, y, z, op);
        writer.alter(BlockWriter.ALTER, x, y, z + 1, op);
        writer.alter(BlockWriter.ALTER, x, y, z - 1, op);
        if (floor) writer.alter(BlockWriter.ALTER, x, y - 1, z, op);
    }

    /** A queued write of this field's molten lava was refused: the cell is drawn again once its chunk can be written. */
    void refused(Cell cell) {
        lava.held(cell, cell.shown, 0);
        cell.shown = 0;
        if (cell.queued) return;
        cell.queued = true;
        long chunk = Keys.column(cell.x >> 4, cell.z >> 4);
        ArrayList<Cell> waiting = parked.get(chunk);
        if (waiting == null) parked.put(chunk, waiting = new ArrayList<>());
        waiting.add(cell);
        parkedColumns.add(Keys.column(cell.x, cell.z));
    }

    /**
     * The rock of the block {@code above} the cell's floor (0: the floor itself), by composition, water
     * depth and how fast the block cooled. This lava lies from the veneer up; block i spans
     * ((i − 1) block, i block) over the floor. A floor block is mostly the ground under the lava, so it is
     * never glass through.
     */
    private BlockKind rock(Cell cell, int above) {
        double depth = (cell.water - above + 0.5) * block;
        double rate = 0;
        if (above > 0) {
            if (cell.airC != cell.airC) cell.airC = lava.ambientC(cell.x, cell.z);
            double topC = underWater(cell) ? config.waterC : cell.airC;
            double diffusivity = config.crustConductivityWPerMK / (config.densityKgPerM3 * config.specificHeatJPerKgK);
            rate = LavaRheology.blockCoolingRateKPerS(cell.silica, cell.veneer, cell.extent(), (above - 1) * block, above * block,
                    topC, cell.groundC, diffusivity);
        }
        return LavaRheology.rock(cell.silica, above <= cell.water && cell.water > 0,
                Math.exp(-depth / config.quenchFragmentationDepthM), rate);
    }

    /** The chunk loaded: the cells that waited for it are next in the queue, in their order. */
    void unpark(int cx, int cz) {
        if (parked.isEmpty()) return;
        ArrayList<Cell> waiting = parked.remove(Keys.column(cx, cz));
        if (waiting != null) requeue(waiting);
    }

    /** Chunks of parked cells to put back in the queue, taken every {@value #UNPARK_CALLS} calls and worked off within the budget; null when none are. */
    private long[] unparkKeys;
    private int unparkAt;
    /** Cells to look at again after a change of the display thickness, worked off within the budget; null when none are. */
    private Cell[] reshow;
    private int reshowAt;

    private void unparkSome() {
        while (unparkAt < unparkKeys.length && !spent()) {
            ArrayList<Cell> waiting = parked.remove(unparkKeys[unparkAt++]);
            if (waiting == null) continue;
            requeue(waiting);
            if (stepBudget != null) stepBudget.work(1 + waiting.size() / 4);
        }
        if (unparkAt >= unparkKeys.length) unparkKeys = null;
    }

    private void reshowSome() {
        while (reshowAt < reshow.length && !spent()) {
            Cell cell = reshow[reshowAt];
            reshow[reshowAt++] = null;
            // a cell that froze or left since is shown by what froze it
            if (cell.rock < 0 && cell.field == this) show(cell);
            if (stepBudget != null) stepBudget.work(1);
        }
        if (reshowAt >= reshow.length) reshow = null;
    }

    private void unparkAll() {
        unparkKeys = null;
        if (parked.isEmpty()) return;
        for (ArrayList<Cell> waiting : parked.values()) requeue(waiting);
        parked.clear();
    }

    /** To the front, so that they stay ahead of the younger cells of their columns that were queued since. */
    private void requeue(ArrayList<Cell> waiting) {
        for (int i = waiting.size() - 1; i >= 0; i--) {
            Cell cell = waiting.get(i);
            parkedColumns.remove(Keys.column(cell.x, cell.z));
            dirty.addFirst(cell);
        }
    }

    private void put(Cell cell, int above, BlockKind kind, byte mode, byte axis) {
        if (written == wx.length) {
            int size = written * 2;
            wx = Arrays.copyOf(wx, size);
            wy = Arrays.copyOf(wy, size);
            wz = Arrays.copyOf(wz, size);
            wk = Arrays.copyOf(wk, size);
            wm = Arrays.copyOf(wm, size);
            wa = Arrays.copyOf(wa, size);
        }
        wx[written] = cell.x;
        wy[written] = cell.base + above;
        wz[written] = cell.z;
        wk[written] = kind;
        wm[written] = mode;
        wa[written++] = axis;
    }

    /** Answers of {@link #side}. */
    private static final int BODY = 0, FACE = 1, UNTOLD = 2;

    /**
     * The axis of block {@code above} of a frozen cell: the normal of its nearest cooling surface.
     * Columnar joints grow inward from the surfaces a body cools through, at right angles to them
     * (Spry 1962, J. Geol. Soc. Aust. 8:191; DeGraff and Aydin 1987, GSA Bull. 99:600, verify).
     *
     * <p>The surfaces are those the glass rule cools a block from: the top and the base of the lava
     * ({@link #rock}), and its sides, the first column along x or z that holds none of the lava at the
     * block's height: air or water there, or a wall of ground. Lava of a field, rock that waits to be
     * written, and lava rock the ground table still lists (warm, {@code deposit.ground}) are the body. As in
     * the glass rule, the nearest face rules: the isotherms run parallel to it. A side only counts where
     * it is nearer than the top and the base, and where the columns between are known (cached); a
     * side that is not known leaves the block upright. A tie goes to Y, then to X before Z (flag: in a
     * corner the columns fan out, which a block cannot show).
     */
    private byte axis(Cell cell, int above) {
        if (above <= 0) return HostWorld.AXIS_Y;
        double centre = (above - 0.5) * block;
        double nearest = Math.min(cell.extent() - centre, centre - cell.veneer);
        byte axis = HostWorld.AXIS_Y;
        int y = cell.base + above;
        for (int d = 0; d < 4; d++) {
            for (int k = 1; (k - 0.5) * block < nearest; k++) {
                int side = side(cell.x + k * DX[d], y, cell.z + k * DZ[d]);
                if (side == BODY) continue;
                if (side == FACE) {
                    nearest = (k - 0.5) * block;
                    axis = DX[d] != 0 ? HostWorld.AXIS_X : HostWorld.AXIS_Z;
                }
                break;
            }
        }
        return axis;
    }

    /** Whether the block at x, y, z is of the lava's body, a cooling face, or not known without asking the host. */
    private int side(int x, int y, int z) {
        Cell top = lava.columns.get(Keys.column(x, z));
        for (Cell c = top; c != null; c = c.below) {
            if (y <= c.base) continue;
            boolean covers = c.rock >= 0 ? y <= c.base + c.rock : c.extent() > (y - c.base - 0.5) * (c.field != null ? c.field.block : block);
            if (covers) return BODY;
        }
        // open over the lava of that column
        if (top != null && y > top.base) return FACE;
        if (!lava.reads.cached(x, z) || lava.reads.state(x, z) != HostWorld.STATE_OPEN) return UNTOLD;
        int floor = lava.reads.floorY(x, z, HostWorld.UNKNOWN);
        if (floor < y) return FACE; // air or water
        Column g = lava.groundAt(x, floor, z);
        if (g == LavaWorld.UNVERIFIED) return UNTOLD;
        return g != null && y > g.baseY ? BODY : FACE; // lava rock, or a wall of ground
    }

    /**
     * Freezes every cell where it stands and ends the supply: an admin's quick cool, or a change of the
     * volcano's geometry. Lava still waiting at a vent never erupts. The rock is written within the
     * block budget of the following steps and serves, not here ({@link Stats#waitingBlocks} counts it
     * meanwhile, with rock for closed columns); keep the field until none waits.
     *
     * @param world the world, if the caller's thread owns all of it; null in a runtime whose chunks
     *              belong to several threads: the rock is then written as each chunk is served
     */
    public void freezeAll(HostWorld world) {
        int top = (world != null ? world : lava.reads.world()).maxY();
        ceiling = top == HostWorld.UNKNOWN ? Integer.MAX_VALUE : top - 1;
        stepStart = seconds;
        inSweep = false;
        while (!active.isEmpty()) freeze(active.getLast());
        while (heapSize > 0) freeze(heap[heapSize - 1]);
        for (Source source : sources) eruptedM3 -= source.pendingM3;
        sources.clear();
        sourceIndex.clear();
        debt = 0;
        unparkAll();
        // in a runtime the rock is written as any other is, within the block budget of the next steps
        // and serves: a command never writes a whole flow in one tick. A field on its own (tests, tools)
        // has no later serve, so its caller's world takes it all now
        if (lava.writer == null && world != null) sync(world, Integer.MAX_VALUE);
    }

    // --- what others read ---

    /** Heat this field's lava has lost to the ground under it since the field was made (J). */
    public double groundLossJ() {
        return groundLossJ;
    }

    /** Heat this field's lava has lost from the tops of its columns since the field was made or read (J): what the surfaces gave off. */
    double surfaceLossJ() {
        return surfaceLossJ;
    }

    public Stats stats() {
        double pending = 0;
        for (Source source : sources) pending += source.pendingM3;
        int cells = liveCells + expectedCells;
        return new Stats(eruptedM3, pending, (standingM + expectedM) * area, solidifiedM3, residualM3, droppedM3,
                placedBlocks, waitingBlocks + expectedBlocks, waitingCells + expectedFrozen, cells, active.size(),
                liveCells - active.size(), lengthM,
                cells * block * block, seconds, debt, steamKgPerS, updates, written, skippedS, drainedM3, removedM3, erodedM3);
    }

    /**
     * Whether the block (x, y, z) is one this field put in the world as lava (LAVA or MOLTEN_CRUST) and
     * has not written as rock yet. A host that only wants to keep vanilla's fluid rules off the lava
     * asks {@link LavaWorld#holds} once for all fields.
     */
    public boolean holds(int x, int y, int z) {
        Cell top = lava.columns.get(Keys.column(x, z));
        return top != null && top.field == this && lava.holds(x, y, z);
    }

    /** The molten cell of a column as it is now: a sleeping one is cooled over the time since its last turn first. */
    private Cell molten(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        if (cell == null || cell.field != this || cell.rock >= 0) return null;
        if (cell.asleep && !inSweep) coolTo(cell, seconds);
        return cell;
    }

    /** Lava standing in a column, crust included (m), 0 where there is none. */
    public double thicknessM(int x, int z) {
        Cell cell = molten(x, z);
        return cell == null ? 0 : cell.h;
    }

    /**
     * Lava standing in a column, crust included (m), 0 where there is none: as {@link #thicknessM}, but a sleeping
     * column is not cooled up to now by the read, so reading it changes nothing.
     */
    public double standingM(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        return cell == null || cell.field != this || cell.rock >= 0 ? 0 : cell.h;
    }

    /**
     * Melt standing in a column under its crust (m), 0 where there is none: as {@link #standingM}, reading changes nothing.
     */
    public double meltM(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        return cell == null || cell.field != this || cell.rock >= 0 ? 0 : Math.max(0, cell.h - cell.crust);
    }

    /** Crystals the lava of a molten column brought from its vent (volume fraction), NaN where none stands; reading changes nothing. */
    double carriedCrystals(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        return cell == null || cell.field != this || cell.rock >= 0 ? Double.NaN : cell.crystals;
    }

    /**
     * The bulk density of the lava standing in a molten column (kg/m³): the field's lava density with the column's vesicles taken
     * out, NaN where none stands; reading changes nothing. What its weight on a vent under it is reckoned with (products P16d).
     */
    public double standingDensityKgPerM3(int x, int z) {
        double p = porosity(x, z);
        return p == p ? config.densityKgPerM3 * (1 - Math.clamp(p, 0, 1)) : Double.NaN;
    }

    /** Vesicles in the lava of a molten column (volume fraction), NaN where none stands; reading changes nothing. */
    double porosity(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        return cell == null || cell.field != this || cell.rock >= 0 ? Double.NaN : cell.porosity;
    }

    /**
     * Takes the melt under the crust of a column back into the vent under it (m³ taken): a pond draining back into its
     * vent. A crust that spans the pond as a tube roof does ({@link TubeRoof}) stays where it was, over the void the melt
     * leaves; a weaker one sinks and freezes there as rock (Swanson et al. 1979: "leaving a glaze on the ramparts"). The
     * neighbours standing higher flow into the hole. What is taken leaves the books as if it had never erupted.
     */
    public double drain(int x, int z) {
        Cell cell = molten(x, z);
        if (cell == null) return 0;
        double melt = cell.h - cell.crust;
        if (!(melt > 0)) return 0;
        if (cell.roof == 0 && cell.crust > 0 && roofStands(cell)) {
            cell.roof = melt; // its underside stays where the melt's surface was
            wakeRoofs(cell);
        }
        cell.h -= melt;
        standingM -= melt;
        double m3 = melt * area;
        eruptedM3 -= m3;
        drainedM3 += m3;
        edits++;
        if (cell.asleep) wake(cell);
        double head = cell.base * block + cell.surface();
        for (int k = 0; k < 8; k++) {
            Cell other = cell.neighbours[k];
            if (other != null && other.asleep && other.base * block + other.surface() > head) wake(other);
        }
        if (!cell.region.dirty) lava.touch(cell.region);
        show(cell);
        return m3;
    }

    /**
     * Takes up to {@code m3} of molten lava off the top of a column, crust first, as another product (a dome's
     * collapse, products P17); returns what it took (m³). The neighbours standing higher wake and flow into the hole.
     * The lava erupted, so it stays in the books as {@link Stats#removedM3}. Only molten lava: frozen dome rock is ground,
     * which the terrain writer removes.
     */
    public double remove(int x, int z, double m3) {
        Cell cell = molten(x, z);
        if (cell == null || !(m3 > 0) || !(cell.h > 0)) return 0;
        double take = Math.min(cell.h, m3 / area);
        cell.crust = Math.max(0, cell.crust - take);
        if (cell.crust <= 0) cell.roof = 0;
        cell.h -= take;
        standingM -= take;
        double taken = take * area;
        removedM3 += taken;
        edits++;
        if (cell.asleep) wake(cell);
        double head = cell.base * block + cell.surface();
        for (int k = 0; k < 8; k++) {
            Cell other = cell.neighbours[k];
            if (other != null && other.asleep && other.base * block + other.surface() > head) wake(other);
        }
        if (!cell.region.dirty) lava.touch(cell.region);
        show(cell);
        return taken;
    }

    /**
     * The pile of molten lava over the column (x, z) ({@link Pile}); {@link Pile#NONE} where none stands. Reading changes
     * nothing. A walk over the pile's columns; the answer is kept until the field steps or is changed, so a report or the
     * inspect tool asking again within a step costs nothing.
     */
    public Pile pile(int x, int z) {
        long key = Keys.column(x, z);
        if (key == pileKey && steps == pileSteps && edits == pileEdits) return pile;
        pileKey = key;
        pileSteps = steps;
        pileEdits = edits;
        Cell start = lava.columns.get(key);
        if (start == null || start.field != this || start.rock >= 0 || !(start.h > 0)) return pile = Pile.NONE;
        double radius = 0, volume = 0;
        if (start.h >= block) {
            int mark = ++walks;
            start.walked = mark;
            walk.add(start);
            while (!walk.isEmpty()) {
                Cell c = walk.poll();
                volume += c.h * area;
                radius = Math.max(radius, Math.hypot(c.x - x, c.z - z) * block);
                for (Cell n : c.neighbours) {
                    if (n == null || n.walked == mark || n.rock >= 0 || n.h < block) continue;
                    n.walked = mark;
                    walk.add(n);
                }
            }
        }
        return pile = new Pile(start.h, radius, volume);
    }

    /**
     * Height of a standing tube roof's underside over the ground the lava stands on (m): 0 where the crust rides on
     * the melt or no lava stands. Over headspace, the melt's surface is {@link #meltM} up. Reading changes nothing.
     */
    public double roofM(int x, int z) {
        Cell cell = lava.columns.get(Keys.column(x, z));
        return cell == null || cell.field != this || cell.rock >= 0 ? 0 : cell.roof;
    }

    /** The field's block length (m): a column's side. */
    public double blockM() {
        return block;
    }

    /** Crust over the lava in a column (m). */
    public double crustM(int x, int z) {
        Cell cell = molten(x, z);
        return cell == null ? 0 : cell.crust;
    }

    /** Core temperature of the lava in a column (°C); NaN where there is none. */
    public double temperatureC(int x, int z) {
        Cell cell = molten(x, z);
        return cell == null ? Double.NaN : cell.t;
    }

    /**
     * The raw field for a client that draws it itself: at most {@code max} cells, those nearest to
     * (focusX, focusZ) first, positioned relative to {@code origin}; the thickness is the displayed one.
     * Cells too far from the origin for the wire are left out.
     */
    public List<VentVisual.LavaCell> visual(BlockPos origin, double focusX, double focusZ, int max) {
        Comparator<Cell> nearest = Comparator.comparingDouble(c -> Math.hypot(c.x - focusX, c.z - focusZ));
        PriorityQueue<Cell> kept = new PriorityQueue<>(nearest.reversed());
        for (int i = 0; i < liveCells; i++) {
            Cell cell = molten(i);
            int dx = cell.x - origin.x(), dy = cell.base + 1 - origin.y(), dz = cell.z - origin.z();
            if ((short) dx != dx || (short) dy != dy || (short) dz != dz) continue;
            kept.add(cell);
            if (kept.size() > max) kept.poll();
        }
        ArrayList<Cell> sorted = new ArrayList<>(kept);
        sorted.sort(nearest);
        ArrayList<VentVisual.LavaCell> result = new ArrayList<>(sorted.size());
        for (Cell cell : sorted) {
            result.add(new VentVisual.LavaCell(cell.x - origin.x(), cell.base + 1 - origin.y(), cell.z - origin.z(),
                    (float) (displayedM(cell.topM()) / block), (float) cell.t, (float) (cell.crust / config.opaqueCrustM)));
        }
        return result;
    }

    /** Where lava is boiling water off, for steam: the water surface over at most {@code max} submerged molten cells. */
    public List<BlockPos> steam(int max) {
        ArrayList<BlockPos> result = new ArrayList<>();
        for (int i = 0; i < liveCells && result.size() < max; i++) {
            Cell cell = molten(i);
            if (underWater(cell) && !solid(cell)) result.add(new BlockPos(cell.x, cell.base + cell.water + 1, cell.z));
        }
        return result;
    }

    /** The i-th molten cell: the active ones, then the sleeping ones. */
    private Cell molten(int i) {
        return i < active.size() ? active.get(i) : heap[i - active.size()];
    }

    // --- read-only access (radiant heat, P29) ---

    /** A molten column as {@link #readMolten} found it: never cooled by the read. */
    public static final class MoltenRead {
        public int x, z;
        /** The floor block the lava stands on, and the Y of the top face of its highest shown block. */
        public int base, topY;
        /** Lava in the column, crust included (m); core (°C); crust (m); air over it (°C). */
        public double h, coreC, crustM, airC;
        /** The column stands under water. */
        public boolean wet;
        /** The lava's silica (wt%) and vesicles (volume fraction): products P17c. */
        public double silicaWt, porosity;
    }

    /**
     * The column keys of this field's molten cells now: a copy, for a cursor that goes on over several
     * ticks. Cells gone by the time a key is read are skipped by {@link #readMolten}.
     */
    public long[] moltenKeys() {
        long[] keys = new long[liveCells];
        for (int i = 0; i < liveCells; i++) {
            Cell cell = molten(i);
            keys[i] = Keys.column(cell.x, cell.z);
        }
        return keys;
    }

    /** {@link #moltenKeys()} into a list of the caller's, emptied first: for a cursor that copies them pass after pass. */
    public void moltenKeys(it.unimi.dsi.fastutil.longs.LongArrayList into) {
        into.clear();
        for (int i = 0; i < liveCells; i++) {
            Cell cell = molten(i);
            into.add(Keys.column(cell.x, cell.z));
        }
    }

    /**
     * The molten cell of a column as it stands, without cooling a sleeping one (unlike {@link #thicknessM}
     * and the other readers): reading changes nothing, so a run that reads is bit-identical to one that
     * does not. A sleeping cell reads as of its last turn. False if the column holds no molten lava of
     * this field.
     */
    public boolean readMolten(long columnKey, MoltenRead out) {
        Cell cell = lava.columns.get(columnKey);
        if (cell == null || cell.field != this || cell.rock >= 0) return false;
        out.x = cell.x;
        out.z = cell.z;
        out.base = cell.base;
        out.topY = cell.base + 1 + cell.shown;
        out.h = cell.h;
        out.coreC = cell.t;
        out.crustM = cell.crust;
        out.airC = cell.airC == cell.airC ? cell.airC : lava.ambientC(cell.x, cell.z);
        out.wet = underWater(cell);
        out.silicaWt = cell.silica;
        out.porosity = cell.porosity;
        return true;
    }

    /**
     * A hash of the field's simulated state: its clock and totals and every molten cell's lava, heat,
     * crust, crystals, vesicles and cooling schedule. Two runs that did the same give the same hash; for tests that a reader
     * changed nothing.
     */
    public long stateHash() {
        long hash = 0x9E3779B97F4A7C15L;
        hash = mix(hash, seconds, debt, eruptedM3, solidifiedM3, residualM3, groundLossJ, standingM, removedM3, erodedM3);
        hash = mix(hash, coolCalls, placedBlocks, liveCells, active.size());
        for (int i = 0; i < liveCells; i++) {
            Cell c = molten(i);
            hash = mix(hash, c.x, c.z, c.base, c.asleep ? 1 : 0, c.due);
            hash = mix(hash, c.h, c.t, c.crust, c.roof, c.veneer, c.age, c.cooledAt, c.growth, c.cooling, c.airC, c.groundJ,
                    c.crystals, c.porosity);
        }
        return hash;
    }

    private static long mix(long hash, double... values) {
        for (double v : values) hash = (hash ^ Double.doubleToLongBits(v)) * 0x100000001B3L + 0x632BE59BD9B4E019L;
        return hash;
    }

    private static long mix(long hash, long... values) {
        for (long v : values) hash = (hash ^ v) * 0x100000001B3L + 0x632BE59BD9B4E019L;
        return hash;
    }

    // --- persistence ---

    /** The field's clock less the time a molten cell has been cooled up to: what a sleeping cell still owes (s). */
    double uncooled(Cell cell) {
        return Math.max(0, seconds - cell.cooledAt);
    }

    /** A stored cell of this field waits for its section ({@code sign} 1), or no longer does (-1). */
    void expect(Cell cell, int sign) {
        if (cell.rock >= 0) {
            expectedBlocks += sign * cell.rock;
            expectedFrozen += sign;
        } else {
            expectedCells += sign;
            expectedM = expectedCells == 0 ? 0 : expectedM + sign * cell.h;
        }
    }

    /** A stored cell is gone: the blocks no longer showed it. Its volume leaves the field's books as dropped. */
    void lost(Cell cell) {
        droppedM3 += cell.h * area;
        if (cell.rock < 0) return;
        solidifiedM3 -= cell.h * area;
        residualM3 -= (cell.h - cell.rock * block) * area;
        placedBlocks -= cell.rock;
    }

    /**
     * Takes up a cell read from disk. False if its column is no longer free for it: another cell is
     * there, or the frozen lava it stood on is gone.
     */
    boolean adopt(Cell cell, boolean stacked) {
        long key = Keys.column(cell.x, cell.z);
        Cell top = lava.columns.get(key);
        if (stacked ? top == null || top.field != this || top.rock < 0 || top.base + top.rock != cell.base : top != null)
            return false;
        cell.below = top;
        if (cell.rock >= 0) {
            cell.field = this;
            lava.columns.put(key, cell);
            LavaCells.Region region = lava.cellRegion(cell.x, cell.base, cell.z);
            region.add(cell);
            lava.touch(region);
            waitingBlocks += cell.rock;
            waitingCells++;
        } else {
            cell.cooledAt = seconds - cell.uncooled; // a cell that slept when it was saved still owes that cooling
            standingM += cell.h;
            link(cell);
        }
        lava.held(cell, 0, cell.shown);
        queue(cell); // whatever was waiting to be written is found again
        return true;
    }

    /** The field is forgotten by its world: its cells leave the shared tables as they are. */
    void abandon() {
        ArrayList<Cell> all = new ArrayList<>(active);
        for (int i = 0; i < heapSize; i++) all.add(heap[i]);
        unparkAll();
        for (Cell cell : dirty) if (cell.rock >= 0) all.add(cell);
        for (Cell cell : all) lava.release(cell);
        active.clear();
        Arrays.fill(heap, 0, heapSize, null);
        heapSize = 0;
        dirty.clear();
        liveCells = waitingCells = 0;
        waitingBlocks = 0;
    }

    /**
     * What {@code volcano.json} keeps of the field: its clock, totals and sources. The cells are in the
     * region layer {@code lava.cells}, the ground in {@code deposit.ground}.
     */
    public JsonObject save() {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("id", id);
        JsonObject origin = new JsonObject();
        origin.addProperty("x", originX);
        origin.addProperty("z", originZ);
        o.add("origin", origin);
        o.addProperty("clockS", seconds);
        o.addProperty("debtS", debt);
        JsonObject totals = new JsonObject();
        totals.addProperty("eruptedM3", eruptedM3);
        totals.addProperty("solidifiedM3", solidifiedM3);
        totals.addProperty("residualM3", residualM3);
        totals.addProperty("droppedM3", droppedM3);
        totals.addProperty("drainedM3", drainedM3);
        totals.addProperty("removedM3", removedM3);
        totals.addProperty("erodedM3", erodedM3);
        totals.addProperty("lengthM", lengthM);
        totals.addProperty("placedBlocks", placedBlocks);
        o.add("totals", totals);
        JsonArray list = new JsonArray();
        for (Source source : sources) {
            JsonObject s = new JsonObject();
            s.addProperty("x", source.x);
            s.addProperty("z", source.z);
            s.addProperty("m3PerS", source.m3PerS);
            s.addProperty("temperatureC", source.temperatureC);
            s.addProperty("silicaWt", source.silica);
            s.addProperty("crystals", source.crystals);
            s.addProperty("porosity", source.porosity);
            s.addProperty("pendingM3", source.pendingM3);
            s.addProperty("owedS", source.owedS);
            s.addProperty("vent", source.vent);
            list.add(s);
        }
        o.add("sources", list);
        return o;
    }

    /** The id in a saved field, to find the field to {@link #restore} it into. */
    public static String savedId(JsonObject saved) throws IOException {
        return Json.string(saved, "id");
    }

    /**
     * Sets the field to what {@link #save} wrote. Strict: any missing or unknown key, another format, id
     * or origin fails and changes nothing. Only for a field that has done nothing yet; its cells follow
     * from the world's store as their sections load.
     */
    public void restore(JsonObject o) throws IOException {
        if (eruptedM3 != 0 || liveCells != 0 || !sources.isEmpty() || !dirty.isEmpty())
            throw new IllegalStateException("the field is in use");
        if (!o.has("format") || Json.int32(o, "format") != FORMAT) throw new IOException("lava field: format is not " + FORMAT);
        Json.keys(o, "lava field", "format", "id", "origin", "clockS", "debtS", "totals", "sources");
        if (!id.equals(Json.string(o, "id"))) throw new IOException("lava field: saved as \"" + Json.string(o, "id") + "\"");
        JsonObject origin = Json.object(o, "origin");
        Json.keys(origin, "origin", "x", "z");
        if (Json.int32(origin, "x") != originX || Json.int32(origin, "z") != originZ)
            throw new IOException("lava field: saved with another origin");
        JsonObject totals = Json.object(o, "totals");
        Json.keys(totals, "totals", "eruptedM3", "solidifiedM3", "residualM3", "droppedM3", "drainedM3", "removedM3", "erodedM3",
                "lengthM", "placedBlocks");
        ArrayList<Source> read = new ArrayList<>();
        for (JsonElement e : Json.array(o, "sources")) {
            if (!e.isJsonObject()) throw new IOException("lava field: a source is not an object");
            JsonObject s = e.getAsJsonObject();
            Json.keys(s, "source", "x", "z", "m3PerS", "temperatureC", "silicaWt", "crystals", "porosity", "pendingM3",
                    "owedS", "vent");
            Source source = new Source();
            source.x = Json.int32(s, "x");
            source.z = Json.int32(s, "z");
            source.m3PerS = Json.number(s, "m3PerS");
            source.temperatureC = Json.number(s, "temperatureC");
            source.silica = Json.number(s, "silicaWt");
            source.crystals = Json.number(s, "crystals");
            source.porosity = Json.number(s, "porosity");
            if (!(source.crystals >= 0 && source.crystals < 1 && source.porosity >= 0 && source.porosity < 1))
                throw new IOException("lava field: a source's crystals or porosity is not a fraction");
            source.pendingM3 = Json.number(s, "pendingM3");
            source.owedS = Json.number(s, "owedS");
            source.vent = Json.bool(s, "vent");
            read.add(source);
        }
        double clock = Json.number(o, "clockS"), owed = Json.number(o, "debtS");
        double erupted = Json.number(totals, "eruptedM3"), solidified = Json.number(totals, "solidifiedM3");
        double residual = Json.number(totals, "residualM3"), dropped = Json.number(totals, "droppedM3");
        double length = Json.number(totals, "lengthM"), drained = Json.number(totals, "drainedM3"), removed = Json.number(totals, "removedM3");
        double eroded = Json.number(totals, "erodedM3");
        long placed = Json.integer(totals, "placedBlocks");
        seconds = clock;
        debt = owed;
        eruptedM3 = erupted;
        // cells dropped before the field was restored are already in the books
        solidifiedM3 += solidified;
        residualM3 += residual;
        droppedM3 += dropped;
        drainedM3 = drained;
        removedM3 = removed;
        erodedM3 = eroded;
        placedBlocks += placed;
        lengthM = length;
        sources.addAll(read);
        // the first source of a column is the one found, as before the index
        for (Source source : read) sourceIndex.putIfAbsent(Keys.column(source.x, source.z), source);
    }
}
