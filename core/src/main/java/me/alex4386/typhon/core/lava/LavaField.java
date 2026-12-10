package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VolcanoScale;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.visual.VentVisual;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The lava of one vent (or fissure): a sparse field of columns, one per block column, each holding a
 * lava thickness, a core temperature, a crust and a composition. Everything is SI; blocks appear only
 * where the terrain is read and the result is written, through {@link VolcanoScale}.
 *
 * <ul>
 *   <li><b>Flow</b>: Bingham cellular automaton after MAGFLOW (Del Negro et al. 2008). Melt moves to a
 *       lower neighbour (by surface height, terrain plus lava) only where the driving stress
 *       ρ g h Δz/L exceeds the yield strength, at the Bingham sheet flux
 *       ρ g Δz h³/(3 η L) · (1 − 1.5/a + 0.5/a³), a = stress / yield strength. Viscosity and yield
 *       strength follow the cell's temperature and composition ({@link LavaRheology}). Under water
 *       gravity is reduced by buoyancy.
 *   <li><b>Cooling</b>: the surface loses heat by radiation and convection (boiling under water), the
 *       base by conduction into ground that warms as √t. The surface loss freezes melt onto a crust
 *       (Stefan problem, so a still pond's crust grows as √t, Hon et al. 1994) and is throttled by
 *       conduction through that crust. Moving melt stirs a crust back in at its shear rate u/h, which
 *       cools the core, unless the crust is strong enough to stand against the flow's drag; then melt
 *       runs insulated beneath a roof and arrives hot (tube-like transport, not scripted).
 *   <li><b>Stopping</b>: a cell is rock once its core is at the solidus or its crust has reached the
 *       floor. Nothing else stops lava: no timers, no dice.
 * </ul>
 *
 * A host calls {@link #source} when the supply changes and {@link #step} every tick (or every few).
 * The physics runs in fixed internal steps of one cell length at {@link LavaConfig#courantSpeedMPerS},
 * so the result does not depend on how often {@link #step} is called.
 *
 * Simplifications: four neighbours (spreading on a plane is diamond-shaped); cells are updated in
 * place, in order, so volume can cross more than one cell in an internal step along that order; the
 * terrain under a cell is read once, when lava first reaches it; a crust never leaves its cell, and a
 * drained roof freezes in place (no hollow tubes); the whole core of a column has one temperature, so
 * the ground chills it as a whole instead of freezing a basal layer, and ground that was heated forgets
 * it in the time the heating took; heat mixes by temperature, not enthalpy, when lava
 * moves; the block world shows frozen lava to the nearest block, the error spread over neighbouring
 * columns (a sheet thinner than a block becomes scattered blocks of the same volume), while the field
 * itself keeps flowing over the real, unrounded ground.
 *
 * <p>Lengths are {@link VolcanoScale#metresPerBlock} in every direction, so the flow sees the slopes the
 * blocks show. {@link VolcanoScale#cubicMetresPerBlock} only says how much erupted volume a block of lava
 * stands for: exaggerating it makes the same eruption a smaller flow, it does not tilt the ground.
 *
 * <p>Several fields may share a world ({@link #step(HostWorld, long, Iterable)}): a column holds the lava
 * of one field at a time. shortcut: lava of two fields does not merge, the second ponds against the first
 * until that has frozen; give the vents one field if merging flows matter.
 */
public final class LavaField {
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};
    private static final double STEFAN_BOLTZMANN = 5.670374e-8, WATER_DENSITY = 1000;
    /** Heat that turns a kilogram of sea water into steam, apart from warming it to the boil (J/kg). */
    private static final double WATER_HEAT_CAPACITY = 4186, VAPORISATION_J_PER_KG = 2.26e6;
    private static final int SAVE_VERSION = 2; // 1 is still read

    static final class Cell {
        final int x, z;
        /** Y of the floor block the lava stands on, and the blocks of water that stood on it. */
        final int base, water;
        /** How far the real ground is above (or below) the top of that block (m): see {@link Ground}. */
        final double veneer;
        /** Lava in the column, crust included (m); core temperature (°C); crust (m); SiO2 (wt%); seconds on this ground. */
        double h, t, crust, silica, age;
        /** Blocks the world shows for this cell now, and as what. */
        int shown;
        BlockKind shownKind = BlockKind.LAVA;
        /** Driving stress (Pa) and shear rate (1/s) of the last flow out of this cell. */
        double drive, shear;
        /** Blocks of rock this cell froze to; -1 while it is still part of the field. */
        int rock = -1;
        int index;
        /** Whether lava has come in since the cell was last updated; whether it is in the write queue. */
        boolean fed, queued;
        /** Whether lava from a vent ({@link #source}) has reached this cell, not only a splash ({@link #add}). */
        boolean vent;
        /** The frozen cell this one froze on top of, if that was not written yet. */
        Cell below;
        final Cell[] neighbours = new Cell[4];

        Cell(int x, int z, int base, int water, double veneer) {
            this.x = x;
            this.z = z;
            this.base = base;
            this.water = water;
            this.veneer = veneer;
        }

        /** Lava and the frozen lava under it, above the floor block (m): what the world rounds to blocks. */
        double above() {
            return veneer + h;
        }
    }

    /** A column as the world has it. */
    private record Column(int base, int water, boolean open) {}

    /**
     * What a column keeps of the lava that froze on it.
     *
     * @param veneer frozen lava the block world cannot show: the rock really there minus the blocks placed
     *     for it (m, within a block either way). The physics flows over the real ground; the world gets
     *     whole blocks, with the error spread over the neighbourhood so the placed volume follows the
     *     frozen volume
     * @param age how long lava had been heating the ground when it froze (s), and when that was
     */
    private record Ground(double veneer, double age, double frozenAt) {}

    private static final class Source {
        int x, z;
        double m3PerS, temperatureC, silica, pendingM3;
        /** Time over which the pending volume was supplied (s): it is let out at that rate, however long it waited. */
        double owedS;
        /** Set by {@link #source}: a vent, whose lava counts for the flow length. */
        boolean vent;
    }

    /**
     * Where the volume is and how far the lava got.
     *
     * @param eruptedM3 everything handed to the field so far
     * @param pendingM3 of that, not yet let out of the vents (the field lags, or a vent column is closed);
     *     it comes out at the rate it was supplied, not at once
     * @param fieldM3 standing in the field, molten or waiting to be written as rock
     * @param solidifiedM3 turned to rock; {@code placedBlocks} blocks stand for it, give or take one
     * @param waitingBlocks of those blocks, not yet written to the world (block budget, or their column is closed)
     * @param lengthM farthest lava of a vent has reached from the field's origin; splashes do not count
     * @param areaM2 ground under lava now
     * @param lagSeconds physical time the field still has to catch up (grows while the work budget binds)
     * @param steamKgPerS water boiled off by lava in water over the last internal step
     */
    public record Stats(double eruptedM3, double pendingM3, double fieldM3, double solidifiedM3, long placedBlocks,
            long waitingBlocks, int cells, double lengthM, double areaM2, double seconds, double lagSeconds, double steamKgPerS,
            int cellUpdatesLastStep, int blocksLastStep) {}

    public final LavaConfig config;
    public final VolcanoScale scale;
    private final int originX, originZ;
    /**
     * Edge of a block, which is also the distance between columns (m); erupted volume a metre of lava in
     * a column stands for (m³ per m: the column's real area unless volumes are exaggerated); the internal step (s).
     */
    private final double block, area, spacing, dt;

    private final ArrayList<Cell> cells = new ArrayList<>();
    /** Concurrent, as {@link #unwritten}: another field's thread may ask whether a column is taken. */
    private final ConcurrentHashMap<Long, Cell> byColumn = new ConcurrentHashMap<>();
    private final HashMap<Long, Column> terrain = new HashMap<>();
    private final LinkedHashSet<Long> wanted = new LinkedHashSet<>();
    /** The topmost frozen cell of each column whose rock is not in the world yet: what the terrain there will be. */
    private final ConcurrentHashMap<Long, Cell> unwritten = new ConcurrentHashMap<>();
    /** Every column lava has frozen on. shortcut: never pruned, 40 bytes a column; drop entries with no veneer and a forgotten age if fields get huge. */
    private final HashMap<Long, Ground> ground = new HashMap<>();
    private final ArrayDeque<Cell> dirty = new ArrayDeque<>();
    private final ArrayList<Source> sources = new ArrayList<>();

    private double seconds, debt, carryM, eruptedM3, solidifiedM3, lengthM, steamJ, steamKgPerS;
    private long placedBlocks, waitingBlocks, steps;
    private int cursor, ceiling = Integer.MAX_VALUE, updates, written;
    private boolean inSweep;
    /** The other fields of this world, for the step that is running. */
    private Iterable<LavaField> others = List.of();

    private final double[] out = new double[4];
    private int[] wx = new int[256], wy = new int[256], wz = new int[256];
    private BlockKind[] wk = new BlockKind[256];

    /** @param originX,originZ the vent: what {@link Stats#lengthM} is measured from */
    public LavaField(LavaConfig config, VolcanoScale scale, int originX, int originZ) {
        this.config = config;
        this.scale = scale;
        this.originX = originX;
        this.originZ = originZ;
        block = scale.metresPerBlock();
        area = scale.cubicMetresPerBlock() / block;
        spacing = block;
        dt = spacing / config.courantSpeedMPerS;
    }

    // --- supply ---

    /** Sets what erupts from the column (x, z) from now on; 0 m³/s ends it. One call per vent block. */
    public void source(int x, int z, double m3PerS, Magma magma) {
        Source source = sourceAt(x, z);
        source.m3PerS = Math.max(0, m3PerS);
        source.temperatureC = magma.temperatureC();
        source.silica = magma.silicaWt();
        source.vent = true;
    }

    /** Ends every supply; volume still waiting at a vent comes out yet. For a host that lost track of its sources (a restart). */
    public void endSupply() {
        for (Source source : sources) source.m3PerS = 0;
    }

    /** Drops a volume of lava on the column (x, z) at once: a bomb's splash, a poured bucket. */
    public void add(int x, int z, double volumeM3, Magma magma) {
        Source source = sourceAt(x, z);
        if (source.m3PerS == 0) {
            source.temperatureC = magma.temperatureC();
            source.silica = magma.silicaWt();
        }
        source.pendingM3 += volumeM3;
        eruptedM3 += volumeM3;
    }

    private Source sourceAt(int x, int z) {
        for (Source source : sources) if (source.x == x && source.z == z) return source;
        Source source = new Source();
        source.x = x;
        source.z = z;
        sources.add(source);
        return source;
    }

    // --- stepping ---

    /**
     * Advances the field by {@code ticks} server ticks and writes what changed to the world, within the
     * budgets of {@link LavaConfig}. Work that does not fit stays owed: see {@link Stats#lagSeconds}.
     */
    public void step(HostWorld world, long ticks) {
        step(world, ticks, List.of());
    }

    /**
     * @param others the other fields in this world (this one may be among them): columns they hold lava
     *     on, molten or not yet written as rock, are closed to this field. Asking is safe from another thread.
     */
    public void step(HostWorld world, long ticks, Iterable<LavaField> others) {
        this.others = others;
        ceiling = world.maxY() - 1;
        double elapsed = scale.ticksToSeconds(ticks);
        for (Source source : sources) {
            if (source.m3PerS <= 0) continue;
            source.pendingM3 += source.m3PerS * elapsed;
            source.owedS += elapsed;
            eruptedM3 += source.m3PerS * elapsed;
        }
        debt += elapsed;
        updates = 0;
        while (true) {
            if (!inSweep) {
                sources.removeIf(source -> source.m3PerS == 0 && source.pendingM3 <= 0);
                if (cells.isEmpty() && sources.isEmpty()) {
                    debt = 0; // nothing to simulate: no time is owed
                    break;
                }
                if (debt < dt * (1 - 1e-9)) break;
                beginSweep(world);
                inSweep = true;
                cursor = 0;
            }
            while (cursor < cells.size() && updates < config.maxCellUpdatesPerStep) {
                update(cells.get(cursor++));
                updates++;
            }
            if (cursor < cells.size()) break; // out of budget: the sweep goes on next step, where it stopped
            inSweep = false;
            debt -= dt;
            seconds += dt;
            steps++;
            steamKgPerS = steamJ / dt
                    / (WATER_HEAT_CAPACITY * Math.max(0, 100 - config.waterC) + VAPORISATION_J_PER_KG);
            steamJ = 0;
        }
        sync(world, config.maxBlocksPerStep);
        this.others = List.of();
    }

    private boolean taken(long key) {
        for (LavaField other : others) {
            if (other != this && (other.byColumn.containsKey(key) || other.unwritten.containsKey(key))) return true;
        }
        return false;
    }

    /** Reads the columns the last sweep ran into, in one call, and lets the vents' lava out. */
    private void beginSweep(HostWorld world) {
        if (steps % config.terrainRefreshSteps == 0) terrain.clear(); // closed columns and changed ground are asked again
        if (!wanted.isEmpty()) {
            int n = wanted.size(), i = 0;
            int[] xs = new int[n], zs = new int[n], floor = new int[n], water = new int[n];
            boolean[] open = new boolean[n];
            for (long key : wanted) {
                xs[i] = (int) (key >> 32);
                zs[i++] = (int) key;
            }
            world.columns(n, xs, zs, floor, water, open);
            for (i = 0; i < n; i++) {
                long key = key(xs[i], zs[i]);
                Cell frozen = unwritten.get(key);
                terrain.put(key, frozen != null ? above(frozen) : new Column(floor[i], water[i], open[i]));
            }
            wanted.clear();
        }
        for (Source source : sources) {
            if (source.pendingM3 <= 0) continue;
            Cell cell = cellAt(source.x, source.z);
            if (cell == null) continue; // not read yet, or closed: the volume waits at the vent
            // at the rate it was supplied: a backlog (the field lagged, the column was closed) is not dumped at once
            double volume = source.pendingM3 * Math.min(1, dt / source.owedS);
            receive(cell, volume / area, source.temperatureC, source.silica, source.vent);
            source.pendingM3 -= volume;
            source.owedS = Math.max(0, source.owedS - dt);
        }
    }

    private void update(Cell cell) {
        cell.age += dt;
        cell.drive = cell.shear = 0;
        if (!solid(cell)) {
            flow(cell);
            cool(cell);
        }
        if (solid(cell)) freeze(cell);
        cell.fed = false;
        if (cell.rock >= 0) return;
        if (shownBlocks(cell) != cell.shown || shownKind(cell) != cell.shownKind) queue(cell);
    }

    /**
     * Takes a solid cell out of the field as rock. The column gets the whole blocks its frozen lava makes,
     * and one more where that brings the blocks placed so far nearest to the volume frozen so far; the
     * difference stays with the column ({@link Ground}).
     */
    private void freeze(Cell cell) {
        long whole = (long) Math.floor(cell.above() / block);
        long blocks = Math.clamp((long) Math.floor((carryM + cell.h) / block + 0.5), whole, whole + 1);
        cell.rock = (int) Math.clamp(blocks, 0, Math.max(0, ceiling - cell.base));
        carryM += cell.h - cell.rock * block;
        solidifiedM3 += cell.h * area;
        placedBlocks += cell.rock;
        waitingBlocks += cell.rock;
        long key = key(cell.x, cell.z);
        cell.below = unwritten.put(key, cell); // before it leaves byColumn: the column stays taken throughout
        remove(cell);
        ground.put(key, new Ground(cell.above() - cell.rock * block, cell.age, seconds));
        terrain.put(key, above(cell));
        queue(cell);
    }

    private static Column above(Cell frozen) {
        return new Column(frozen.base + frozen.rock, Math.max(0, frozen.water - frozen.rock), true);
    }

    /**
     * Rock all the way down: the crust has reached the floor, or the core is at the solidus. A film left
     * behind that nothing feeds any more counts as frozen too.
     */
    private boolean solid(Cell cell) {
        return cell.h - cell.crust <= (cell.fed ? 0 : config.minFilmM) || cell.t <= LavaRheology.solidusC(cell.silica);
    }

    private boolean underWater(Cell cell) {
        return cell.water > 0 && cell.above() < cell.water * block;
    }

    private void flow(Cell cell) {
        double melt = cell.h - cell.crust;
        double density = config.densityKgPerM3;
        double gravity = Magma.GRAVITY * (underWater(cell) ? 1 - WATER_DENSITY / density : 1);
        double viscosity = LavaRheology.viscosityPaS(cell.t, cell.silica);
        double yield = LavaRheology.yieldStrengthPa(cell.t, cell.silica);
        double head = cell.base * block + cell.above();
        double sum = 0;
        for (int k = 0; k < 4; k++) {
            out[k] = 0;
            Cell to = cell.neighbours[k];
            double toHead;
            if (to != null) {
                toHead = to.base * block + to.above();
            } else {
                long key = key(cell.x + DX[k], cell.z + DZ[k]);
                Column column = terrain.get(key);
                if (column == null) {
                    wanted.add(key);
                    continue;
                }
                if (!column.open || taken(key)) continue; // a wall: the lava ponds against it or goes round
                Ground under = ground.get(key);
                toHead = column.base * block + (under == null ? 0 : under.veneer);
            }
            double drop = head - toHead;
            if (drop <= 0) continue;
            double stress = density * gravity * melt * drop / spacing;
            if (stress <= yield) continue;
            double a = stress / yield; // infinite without yield strength: the Newtonian sheet
            double flux = density * gravity * drop * melt * melt * melt / (3 * viscosity * spacing)
                    * (1 - 1.5 / a + 0.5 / (a * a * a));
            out[k] = Math.min(flux * dt / spacing, config.relaxation * drop);
            sum += out[k];
            cell.drive = Math.max(cell.drive, stress);
        }
        if (sum <= 0) return;
        double share = Math.min(1, melt / sum), moved = 0;
        for (int k = 0; k < 4; k++) {
            if (out[k] <= 0) continue;
            Cell to = cell.neighbours[k];
            if (to == null) to = cellAt(cell.x + DX[k], cell.z + DZ[k]);
            if (to == null) continue; // another field took the column this instant
            receive(to, out[k] * share, cell.t, cell.silica, cell.vent);
            moved += out[k] * share;
        }
        cell.h -= moved;
        cell.shear = moved * spacing / dt / (melt * melt); // mean speed over depth
    }

    private void receive(Cell cell, double thickness, double temperatureC, double silica, boolean vent) {
        if (vent && !cell.vent) {
            cell.vent = true;
            lengthM = Math.max(lengthM, Math.hypot(cell.x - originX, cell.z - originZ) * block);
        }
        double melt = Math.max(0, cell.h - cell.crust);
        cell.t = (cell.t * melt + temperatureC * thickness) / (melt + thickness);
        cell.silica = (cell.silica * cell.h + silica * thickness) / (cell.h + thickness);
        cell.h += thickness;
        cell.fed = true;
    }

    private void cool(Cell cell) {
        double melt = cell.h - cell.crust;
        if (melt <= 0) return;
        double density = config.densityKgPerM3, heatCapacity = config.specificHeatJPerKgK;
        double liquidus = LavaRheology.liquidusC(cell.silica), solidus = LavaRheology.solidusC(cell.silica);
        boolean wet = underWater(cell);

        // What the surface loses freezes melt onto the crust; the core under it keeps its heat.
        double loss = surfaceLoss(cell.t, cell.crust, wet);
        if (wet) steamJ += loss * dt * spacing * spacing;
        double enthalpy = enthalpy(cell.t, liquidus, solidus);
        double grown = Math.min(melt, loss * dt / (density * (enthalpy - heatCapacity * solidus)));
        cell.crust += grown;
        melt -= grown;
        if (melt <= 0) return;

        // A crust too weak to stand against the drag of the melt is carried along and stirred back in.
        double strength = config.crustTensileStrengthPa;
        if (cell.shear > 0 && cell.crust > 0 && cell.crust * strength < cell.drive * spacing) {
            double stirred = cell.crust * -Math.expm1(-cell.shear * dt);
            enthalpy = (enthalpy * melt + heatCapacity * solidus * stirred) / (melt + stirred);
            melt += stirred;
            cell.crust -= stirred;
        }

        // Conduction into ground that has been warming for as long as lava has stood on it: the half-space
        // flux k ΔT / √(π κ t), integrated over this step.
        double diffusivity = config.groundConductivityWPerMK / config.groundHeatCapacityJPerM3K;
        double toGround = config.groundConductivityWPerMK * (cell.t - config.ambientC) * 2
                * (Math.sqrt(cell.age) - Math.sqrt(Math.max(0, cell.age - dt))) / Math.sqrt(Math.PI * diffusivity);
        enthalpy -= toGround / (density * melt);
        cell.t = Math.max(wet ? config.waterC : config.ambientC, temperature(enthalpy, liquidus, solidus));
    }

    /** Heat leaving the top of a column (W/m²): what conduction through the crust delivers to its surface. */
    private double surfaceLoss(double coreC, double crust, boolean wet) {
        double conductance = config.crustConductivityWPerMK / crust; // infinite without a crust
        // A crust stirred down to almost nothing (lava pouring over a cliff) conducts infinitely too, and
        // infinity times the zero temperature step across it is not a number: it counts as no crust.
        if (Double.isInfinite(conductance)) crust = 0;
        if (wet) {
            double h = config.waterHeatTransferWPerM2K;
            return (crust > 0 ? conductance * h / (conductance + h) : h) * (coreC - config.waterC);
        }
        double core = coreC + 273.15, air = config.ambientC + 273.15;
        double radiation = config.emissivity * STEFAN_BOLTZMANN, convection = config.convectionWPerM2K;
        double air4 = air * air * air * air;
        if (crust <= 0) return radiation * (core * core * core * core - air4) + convection * (core - air);
        // Surface temperature where conduction equals radiation plus convection; Newton from the core
        // side converges from above, the balance being concave.
        double surface = core;
        for (int i = 0; i < 6; i++) {
            double cubed = surface * surface * surface;
            double balance = conductance * (core - surface) - radiation * (cubed * surface - air4)
                    - convection * (surface - air);
            surface += balance / (conductance + 4 * radiation * cubed + convection);
        }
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

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    /** The cell of a column, made if its ground has been read and is open; otherwise null (and the read is asked for). */
    private Cell cellAt(int x, int z) {
        long key = key(x, z);
        Cell cell = byColumn.get(key);
        if (cell != null) return cell;
        Column column = terrain.get(key);
        if (column == null) wanted.add(key);
        if (column == null || !column.open || taken(key)) return null;
        Ground under = ground.get(key);
        cell = link(new Cell(x, z, column.base, column.water, under == null ? 0 : under.veneer));
        // ground that lava has heated before takes as long to forget it
        if (under != null) cell.age = Math.max(0, under.age - Math.max(0, seconds - under.frozenAt - dt));
        return cell;
    }

    private Cell link(Cell cell) {
        cell.index = cells.size();
        cells.add(cell);
        byColumn.put(key(cell.x, cell.z), cell);
        for (int k = 0; k < 4; k++) {
            Cell other = byColumn.get(key(cell.x + DX[k], cell.z + DZ[k]));
            cell.neighbours[k] = other;
            if (other != null) other.neighbours[k ^ 1] = cell;
        }
        return cell;
    }

    private void remove(Cell cell) {
        byColumn.remove(key(cell.x, cell.z));
        for (int k = 0; k < 4; k++) if (cell.neighbours[k] != null) cell.neighbours[k].neighbours[k ^ 1] = null;
        int hole = cell.index;
        if (inSweep && hole < cursor) { // keep the cells this sweep has already updated in front of the cursor
            move(--cursor, hole);
            hole = cursor;
        }
        move(cells.size() - 1, hole);
        cells.removeLast();
    }

    private void move(int from, int to) {
        Cell cell = cells.get(from);
        cells.set(to, cell);
        cell.index = to;
    }

    // --- the world ---

    private int shownBlocks(Cell cell) {
        double blocks = cell.above() / block;
        if (blocks < config.displayThresholdBlocks || cell.base >= ceiling) return 0;
        return (int) Math.clamp(Math.round(blocks), 1, ceiling - cell.base);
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
     * blocks. A column is never split, so one taller than the whole budget is still written, alone.
     * Closed columns wait. Whatever waits keeps its place in the order: a column's cells are written oldest first.
     */
    private void sync(HostWorld world, int budget) {
        written = 0;
        boolean full = false;
        for (int left = dirty.size(); left > 0; left--) {
            Cell cell = dirty.poll();
            if (full) {
                dirty.add(cell);
                continue;
            }
            boolean solid = cell.rock >= 0;
            int blocks = solid ? cell.rock : shownBlocks(cell);
            BlockKind kind = shownKind(cell);
            int cost = solid || kind != cell.shownKind ? Math.max(blocks, cell.shown) : Math.abs(blocks - cell.shown);
            if (!world.open(cell.x, cell.z)) {
                dirty.add(cell);
                continue;
            }
            if (written > 0 && written + cost > budget) {
                dirty.add(cell);
                full = true;
                continue;
            }
            cell.queued = false;
            for (int i = 1; i <= Math.max(blocks, cell.shown); i++) {
                boolean wet = i <= cell.water;
                if (i > blocks) {
                    put(cell, i, wet ? BlockKind.WATER : BlockKind.AIR);
                } else if (solid) {
                    double depth = (cell.water - i + 0.5) * block;
                    put(cell, i, LavaRheology.rock(cell.silica, wet, Math.exp(-depth / config.quenchFragmentationDepthM)));
                } else if (i > cell.shown || kind != cell.shownKind) {
                    put(cell, i, kind);
                }
            }
            cell.shown = solid ? 0 : blocks; // rock is the world's from here on
            cell.shownKind = kind;
            if (solid) {
                waitingBlocks -= blocks;
                unwritten.remove(key(cell.x, cell.z), cell);
            }
        }
        if (written > 0) world.place(written, wx, wy, wz, wk);
    }

    private void put(Cell cell, int above, BlockKind kind) {
        if (written == wx.length) {
            int size = written * 2;
            wx = java.util.Arrays.copyOf(wx, size);
            wy = java.util.Arrays.copyOf(wy, size);
            wz = java.util.Arrays.copyOf(wz, size);
            wk = java.util.Arrays.copyOf(wk, size);
        }
        wx[written] = cell.x;
        wy[written] = cell.base + above;
        wz[written] = cell.z;
        wk[written++] = kind;
    }

    /**
     * Freezes every cell where it stands, ends the supply and writes everything that is waiting, whatever
     * the block budget: an admin's quick cool, or a host shutting down without saving. Lava still waiting
     * at a vent never erupts. Rock for closed columns keeps waiting ({@link Stats#waitingBlocks}); call
     * again, or {@link #step}, once they are open, and keep the field until then.
     */
    public void freezeAll(HostWorld world) {
        ceiling = world.maxY() - 1;
        inSweep = false;
        while (!cells.isEmpty()) freeze(cells.getLast());
        for (Source source : sources) eruptedM3 -= source.pendingM3;
        sources.clear();
        debt = 0;
        sync(world, Integer.MAX_VALUE);
    }

    // --- what others read ---

    public Stats stats() {
        double pending = 0, standing = 0;
        for (Source source : sources) pending += source.pendingM3;
        for (Cell cell : cells) standing += cell.h * area;
        return new Stats(eruptedM3, pending, standing, solidifiedM3, placedBlocks, waitingBlocks, cells.size(), lengthM,
                cells.size() * spacing * spacing, seconds, debt, steamKgPerS, updates, written);
    }

    /**
     * Whether the block (x, y, z) is one this field put in the world as lava (LAVA or MOLTEN_CRUST) and
     * has not written as rock yet: the host keeps vanilla's fluid rules off exactly these.
     */
    public boolean holds(int x, int y, int z) {
        long key = key(x, z);
        Cell live = byColumn.get(key);
        if (live != null && y > live.base && y <= live.base + live.shown) return true;
        for (Cell frozen = unwritten.get(key); frozen != null; frozen = frozen.below) {
            if (y > frozen.base && y <= frozen.base + frozen.shown) return true;
        }
        return false;
    }

    /** Frozen thickness not standing as blocks, summed over all columns (m of one column); about a block at most. */
    public double carriedM() {
        return carryM;
    }

    /** Lava standing in a column, crust included (m), 0 where there is none. */
    public double thicknessM(int x, int z) {
        Cell cell = byColumn.get(key(x, z));
        return cell == null ? 0 : cell.h;
    }

    /** Crust over the lava in a column (m). */
    public double crustM(int x, int z) {
        Cell cell = byColumn.get(key(x, z));
        return cell == null ? 0 : cell.crust;
    }

    /**
     * The raw field for a client that draws it itself: at most {@code max} cells, those nearest to
     * (focusX, focusZ) first, positioned relative to {@code origin}. Cells too far from the origin for
     * the wire are left out.
     */
    public List<VentVisual.LavaCell> visual(BlockPos origin, double focusX, double focusZ, int max) {
        Comparator<Cell> nearest = Comparator.comparingDouble(c -> Math.hypot(c.x - focusX, c.z - focusZ));
        PriorityQueue<Cell> kept = new PriorityQueue<>(nearest.reversed());
        for (Cell cell : cells) {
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
                    (float) (cell.h / block), (float) cell.t, (float) (cell.crust / config.opaqueCrustM)));
        }
        return result;
    }

    /** Where lava is boiling water off, for steam: the water surface over at most {@code max} submerged molten cells. */
    public List<BlockPos> steam(int max) {
        ArrayList<BlockPos> result = new ArrayList<>();
        for (Cell cell : cells) {
            if (result.size() >= max) break;
            if (underWater(cell) && !solid(cell)) result.add(new BlockPos(cell.x, cell.base + cell.water + 1, cell.z));
        }
        return result;
    }

    // --- persistence ---

    /** Writes the whole state, so lava in flight goes on after a restart. The stream is not closed. */
    public void save(OutputStream stream) throws IOException {
        DataOutputStream data = new DataOutputStream(stream);
        data.writeInt(SAVE_VERSION);
        data.writeInt(originX);
        data.writeInt(originZ);
        for (double value : new double[] {seconds, debt, carryM, eruptedM3, solidifiedM3, lengthM}) data.writeDouble(value);
        data.writeLong(placedBlocks);
        data.writeLong(steps);
        data.writeInt(cursor);
        data.writeBoolean(inSweep);
        data.writeInt(ground.size());
        for (var entry : ground.entrySet()) {
            data.writeLong(entry.getKey());
            data.writeDouble(entry.getValue().veneer);
            data.writeDouble(entry.getValue().age);
            data.writeDouble(entry.getValue().frozenAt);
        }
        data.writeInt(sources.size());
        for (Source source : sources) {
            data.writeInt(source.x);
            data.writeInt(source.z);
            data.writeDouble(source.m3PerS);
            data.writeDouble(source.temperatureC);
            data.writeDouble(source.silica);
            data.writeDouble(source.pendingM3);
            data.writeDouble(source.owedS);
            data.writeBoolean(source.vent);
        }
        ArrayList<Cell> all = new ArrayList<>();
        for (Cell cell : dirty) if (cell.rock >= 0) all.add(cell); // frozen, waiting to be written: first, in that order
        all.addAll(cells);
        data.writeInt(all.size());
        for (Cell cell : all) {
            data.writeInt(cell.x);
            data.writeInt(cell.z);
            data.writeInt(cell.base);
            data.writeInt(cell.water);
            data.writeDouble(cell.veneer);
            data.writeInt(cell.shown);
            data.writeInt(cell.rock);
            data.writeBoolean(cell.shownKind == BlockKind.MOLTEN_CRUST);
            data.writeDouble(cell.h);
            data.writeDouble(cell.t);
            data.writeDouble(cell.crust);
            data.writeDouble(cell.silica);
            data.writeDouble(cell.age);
            data.writeBoolean(cell.vent);
        }
        data.flush();
    }

    /** Reads what {@link #save} wrote. The scale must be the one the field was saved with. */
    public static LavaField load(InputStream stream, LavaConfig config, VolcanoScale scale) throws IOException {
        DataInputStream data = new DataInputStream(stream);
        int version = data.readInt();
        if (version < 1 || version > SAVE_VERSION) throw new IOException("unknown lava save version " + version);
        LavaField field = new LavaField(config, scale, data.readInt(), data.readInt());
        field.seconds = data.readDouble();
        field.debt = data.readDouble();
        field.carryM = data.readDouble();
        field.eruptedM3 = data.readDouble();
        field.solidifiedM3 = data.readDouble();
        double length = data.readDouble();
        field.placedBlocks = data.readLong();
        field.steps = data.readLong();
        field.cursor = data.readInt();
        field.inSweep = data.readBoolean();
        for (int n = data.readInt(); n > 0; n--) {
            field.ground.put(data.readLong(), new Ground(data.readDouble(), data.readDouble(), data.readDouble()));
        }
        for (int n = data.readInt(); n > 0; n--) {
            Source source = new Source();
            source.x = data.readInt();
            source.z = data.readInt();
            source.m3PerS = data.readDouble();
            source.temperatureC = data.readDouble();
            source.silica = data.readDouble();
            source.pendingM3 = data.readDouble();
            source.owedS = version >= 2 ? data.readDouble() : field.debt;
            source.vent = version < 2 || data.readBoolean();
            field.sources.add(source);
        }
        for (int n = data.readInt(); n > 0; n--) {
            Cell cell = new Cell(data.readInt(), data.readInt(), data.readInt(), data.readInt(), data.readDouble());
            cell.shown = data.readInt();
            cell.rock = data.readInt();
            if (cell.rock < 0) {
                field.link(cell);
            } else {
                field.waitingBlocks += cell.rock;
                cell.below = field.unwritten.put(key(cell.x, cell.z), cell);
            }
            cell.shownKind = data.readBoolean() ? BlockKind.MOLTEN_CRUST : BlockKind.LAVA;
            cell.h = data.readDouble();
            cell.t = data.readDouble();
            cell.crust = data.readDouble();
            cell.silica = data.readDouble();
            cell.age = data.readDouble();
            cell.vent = version < 2 || data.readBoolean();
            field.queue(cell); // whatever was waiting to be written is found again
        }
        field.lengthM = length;
        return field;
    }
}
