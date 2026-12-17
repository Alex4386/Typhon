package me.alex4386.typhon.core.heat;

import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.GroundStructure;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.WaterSaturation;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.Arrays;

/**
 * What groundwater does to the heat in the ground: the column operator of the water engine. It runs
 * on the columns of cells of one chunk at the step of the groundwater patch over them, reads the heat
 * cells as they are and moves energy between them, so a column may cross heat sections that step at
 * different rates without touching their own exchange.
 *
 * <ul>
 * <li>Lateral advection: Darcy flow between two columns from their heads, below both water tables
 * and outside melt, carries the upwind cell's departure from its background.
 * <li>Vertical routing: the water a column gains from its neighbours rises through its saturated
 * part (and what it loses sinks), carrying heat the same way.
 * <li>Convection: over a contiguous saturated span that is hotter below, the porous Rayleigh number
 * gives a Nusselt factor on the vertical conduction of the span.
 * <li>Boiling: a saturated cell above the boiling point of its depth makes steam, as much as its
 * heat, its pore water, the Darcy resupply and the mobility of vapour allow.
 * <li>Steam heat pipe: the steam rises and condenses in the first cells below their boiling point,
 * never heating one past it; what reaches the surface leaves, and its latent heat with it.
 * </ul>
 *
 * Every exchange is between two cells and bounded, so the operator is stable at any step; the time it
 * returns is what following it accurately needs. Hydraulic conductivity and vapour mobility carry
 * {@code speed.hydrothermal} once, here where they are read. A cell's conductivity is its kind's, capped
 * by the crust's depth curve, unless the column has a structure ({@link GroundStructure}): lava rock
 * and breccia replace it, fractures add to it past the cap and along their planes, minerals seal it,
 * and a frozen dike across a face holds the flow back. Used under the world lock.
 */
public final class Hydrothermal {
    /** The heads of the groundwater, as the operator reads them. */
    public interface Water {
        /** Head of the column of cells at a block column (m above the datum); NaN where the groundwater holds nothing. */
        double headM(int x, int z);

        /** Fills the permeability structure of the column of cells at a block column; false where it has none. */
        default boolean structure(int x, int z, GroundStructure out) {
            return false;
        }
    }

    /** Told what the operator found and did in each column of cells of a chunk it ran on. */
    public interface Columns {
        /** One column of cells; the report is reused for the next column, so nothing of it is to be kept. */
        void column(Report r);
    }

    /** What the operator found and did in one column of cells in one pass. */
    public static final class Report {
        /** A block column in the middle of the column of cells. */
        public int x, z;
        /** Steam that left through the surface in this pass (kg): to be taken from the groundwater. */
        public double steamKg;
        /** Steam that condensed in the top cell in this pass (kg). */
        public double condensedTopKg;
        /** Steam made in the column, and steam condensed anywhere in it, in this pass (kg): the ledgers of the boiling and cooling fluid. */
        public double boiledKg, condensedKg;
        /** Height of saturated rock at or above its boiling point (m). */
        public double boilingM;
        /** Temperature of the top rock cell (°C); NaN if the field holds no section there. */
        public double topC;
        /** Conductance from the middle of that cell to its top (W/m²/K), with the domain's conduction speed. */
        public double topWPerM2K;
        /** Plan area of the column of cells (m²). */
        public double areaM2;
        /**
         * Silica the water dropped in the column in this pass (kg), the mean elevation it dropped at (m; NaN:
         * none) and the variance of that elevation (m², each drop spread evenly over its cell).
         */
        public double silicaKg, silicaMeanM, silicaVarM2;
        /**
         * Pore volume (m³) of the span the column's minerals lie in, as its structure gives it (else the
         * span of this pass's drops): the rock's pores and its fractures'. NaN where neither exists.
         */
        public double poreM3;
        /**
         * A sealed cap over boiling water ({@link #blast}): the largest margin by which the fluid pressure
         * under it exceeds the cap's load and strength (Pa; NaN where no cap is sealed), the elevation of
         * the top of that cell (the focus, m), and the fluid's pressure over hydrostatic there (Pa).
         */
        public double blastMarginPa, blastFocusM, blastOverPa;

        void clear(int x, int z) {
            this.x = x;
            this.z = z;
            steamKg = condensedTopKg = boiledKg = condensedKg = boilingM = topWPerM2K = areaM2 = silicaKg = silicaVarM2 = 0;
            topC = silicaMeanM = poreM3 = blastMarginPa = blastFocusM = blastOverPa = Double.NaN;
        }
    }

    public static final double WATER_DENSITY = 1000, WATER_SPECIFIC_HEAT = 4186, GRAVITY = 9.81;
    /** Latent heat of vaporisation of water (J/kg), at one atmosphere. */
    public static final double LATENT_J_PER_KG = 2.26e6;
    /** Thermal expansivity of water near 100 °C (1/K). */
    public static final double EXPANSIVITY = 7e-4;
    /** The Rayleigh number at which a saturated layer heated from below starts to convect (Lapwood: 4π²), and the most the Nusselt factor may be. */
    public static final double CRITICAL_RAYLEIGH = 40, MAX_NUSSELT = 200;
    /** Viscosity of steam (Pa·s) and the gas constant of water vapour (J/kg/K). */
    public static final double STEAM_VISCOSITY = 1.3e-5, STEAM_GAS_CONSTANT = 461.5;
    /** Share of the smaller cell's heat capacity that flowing water may carry across a face in one pass. */
    static final double ADVECTION_SHARE = 0.2;
    /** A chunk whose sections are all within this (K) of their background, and that nothing fed, is left alone. */
    static final double QUIET_K = 0.05;

    private final HeatField field;
    private final SettingsLayer settings;
    private static final int KINDS = BlockKind.values().length;
    private static final BlockKind[] KIND = BlockKind.values();
    private final double[] kTable = new double[KINDS], porosity = new double[KINDS], conductivity = new double[KINDS];

    // scratch
    private HeatSection[] stack = new HeatSection[32], east = new HeatSection[32], south = new HeatSection[32], west = new HeatSection[32],
            north = new HeatSection[32];
    private double[] elev = new double[512], dyL = new double[512], capK = new double[512], sideA = new double[512], volL = new double[512];
    private double[] head = new double[18 * 18];
    /** Silica dropped by the lateral flow of this pass into each column of the ring (kg), and its first and second moments of elevation (kg·m, kg·m²). */
    private double[] lateralKg = new double[18 * 18], lateralE1 = new double[18 * 18], lateralE2 = new double[18 * 18];
    private final Report report = new Report();
    /** The structures of the chunk's columns and of the ring around them, where {@link #hasGround} says they have one. */
    private GroundStructure[] ground = new GroundStructure[0];
    private boolean[] hasGround = new boolean[0];
    /** The ring index of the column being worked on, and the width of a cell (m). */
    private int ringAt, ring;
    private double dxM;
    private double limit;

    /** Since construction: passes over a chunk that did something, steam that left the ground (kg), steam condensed on the way (kg), silica dropped (kg). */
    public long passes;
    public double steamKg, condensedKg, silicaKg;
    /** Heat cells looked at by those passes. */
    public long cells;
    /** The lowest boiling point anywhere in the chunk being worked on (°C): at the air pressure of its highest ground. */
    private double minBoilC;

    /** @param settings the world layer: {@code water.weatheredDepth} is read from it */
    public Hydrothermal(HeatField field, SettingsLayer settings) {
        this.field = field;
        this.settings = settings;
        for (int k = 0; k < KINDS; k++) {
            kTable[k] = RockTable.hydraulicConductivity(k);
            porosity[k] = RockTable.porosity(k);
            conductivity[k] = RockTable.conductivity(k);
        }
        // the silica table takes milliseconds to make: here, as the world opens, not in the first tick that moves water
        QuartzSolubility.load();
    }

    /** Density of saturated steam (kg/m³) at a pressure (Pa) and its boiling point (°C): the ideal gas. */
    static double steamDensity(double pressurePa, double boilingC) {
        return pressurePa / (STEAM_GAS_CONSTANT * (boilingC + 273.15));
    }

    /**
     * Most steam (kg/s per m² of plan area) that rises through rock of a hydraulic conductivity under
     * its own buoyancy: k ρ_s (ρ_w − ρ_s) g / μ_s.
     */
    public static double vapourMobility(double hydraulicConductivity, double steamDensity) {
        double permeability = hydraulicConductivity / RockTable.CONDUCTIVITY_PER_PERMEABILITY;
        return permeability * steamDensity * (WATER_DENSITY - steamDensity) * GRAVITY / STEAM_VISCOSITY;
    }

    /**
     * Runs the operator over the columns of cells of one chunk for {@code dtS} seconds.
     *
     * @return the step (s) that follows what happened here accurately, +∞ if nothing moved; NaN if the
     *     chunk holds no heat worth a pass (no column was reported)
     */
    public double chunk(int sx, int sz, double dtS, Water water, Columns out) {
        chunk(sx, sz, dtS, water, out, me.alex4386.typhon.core.job.StepBudget.unlimited());
        return lastLimit;
    }

    /** What the last pass of a chunk that was completed returned (see {@link #chunk(int, int, double, Water, Columns)}). */
    public double lastLimit() {
        return lastLimit;
    }

    private double lastLimit = Double.NaN;
    /** A pass of a chunk with columns left (its set-up and lateral flow done), or false. */
    private boolean pending;
    private int pendingSx, pendingSz, pendingCount, pendingColumn, pendingRing;
    private boolean pendingWestQuiet, pendingNorthQuiet;
    private double pendingDt, pendingSigmaK, pendingSigmaH, pendingAreaTop, pendingDx;
    private HeatSection pendingFirst;

    /**
     * {@link #chunk(int, int, double, Water, Columns)} within a budget: the set-up at once, then the
     * lateral flow a level of cells at a time, then the columns one at a time, while the budget lasts
     * (one piece at least). The lateral flow of the whole chunk ends before its first column. A pass that did
     * not end goes on with its next column when called again for the same chunk; the sections are
     * looked up again then, so a section the field made or dropped meanwhile is the one written.
     *
     * @return whether the pass ended; then {@link #lastLimit} is its result
     */
    public boolean chunk(int sx, int sz, double dtS, Water water, Columns out, me.alex4386.typhon.core.job.StepBudget budget) {
        if (pending && (pendingSx != sx || pendingSz != sz || pendingDt != dtS)) pending = false; // left unfinished: not resumed
        if (pending) {
            CellGrid grid = pendingFirst.domain.grid;
            for (int n = 0; n < pendingCount; n++) {
                int sy = pendingFirst.sy + n;
                HeatSection sec = field.held(sx, sy, sz);
                stack[n] = sec != null && sec.domain.grid == grid ? sec : null;
                sec = field.held(sx + 1, sy, sz);
                east[n] = sec != null && sec.domain.grid == grid ? sec : null;
                sec = field.held(sx, sy, sz + 1);
                south[n] = sec != null && sec.domain.grid == grid ? sec : null;
                sec = pendingWestQuiet ? field.held(sx - 1, sy, sz) : null;
                west[n] = sec != null && sec.domain.grid == grid ? sec : null;
                sec = pendingNorthQuiet ? field.held(sx, sy, sz - 1) : null;
                north[n] = sec != null && sec.domain.grid == grid ? sec : null;
            }
            return resume(budget);
        }
        lastLimit = Double.NaN;
        int lo = field.minSectionY(), hi = field.maxSectionY();
        if (lo > hi || !(dtS > 0) || !field.holdsColumn(sx, sz)) return true;
        // the sections of the chunk, lowest first; those of another geometry than the lowest are left out
        HeatSection first = null, last = null;
        for (int sy = lo; sy <= hi; sy++) {
            HeatSection sec = field.held(sx, sy, sz);
            if (sec == null) continue;
            if (first == null) first = sec;
            if (sec.domain.grid != first.domain.grid) continue;
            last = sec;
        }
        if (first == null || !active(sx, sz, lo, hi)) return true;
        ScaleDomain domain = first.domain;
        CellGrid grid = domain.grid;
        GeoScale scale = domain.scale;
        int side = grid.side, layer = grid.layer, shift = grid.shift, half = (1 << shift) >> 1;
        int topMax = Integer.MIN_VALUE, topSum = 0;
        for (int c = 0; c < layer; c++) {
            topMax = Math.max(topMax, first.top[c]);
            topSum += first.top[c];
        }
        int loSy = first.sy, hiSy = Math.max(last.sy, topMax >> 4), count = hiSy - loSy + 1, levels = count << 4;
        if (count > 4096) return true; // a surface estimate far above the heat: nothing sensible to walk
        if (stack.length < count) {
            stack = new HeatSection[count];
            east = new HeatSection[count];
            south = new HeatSection[count];
            west = new HeatSection[count];
            north = new HeatSection[count];
        }
        if (elev.length < levels) {
            elev = new double[levels];
            dyL = new double[levels];
            capK = new double[levels];
            sideA = new double[levels];
            volL = new double[levels];
        }
        for (int n = 0; n < count; n++) {
            HeatSection sec = field.held(sx, loSy + n, sz);
            stack[n] = sec != null && sec.domain.grid == grid ? sec : null;
            sec = field.held(sx + 1, loSy + n, sz);
            east[n] = sec != null && sec.domain.grid == grid ? sec : null;
            sec = field.held(sx, loSy + n, sz + 1);
            south[n] = sec != null && sec.domain.grid == grid ? sec : null;
        }
        // a neighbour to -x or -z that is quiet makes no pass of its own: the faces towards it are this chunk's
        boolean westQuiet = !active(sx - 1, sz, lo, hi), northQuiet = !active(sx, sz - 1, lo, hi);
        for (int n = 0; n < count; n++) {
            HeatSection sec = westQuiet ? field.held(sx - 1, loSy + n, sz) : null;
            west[n] = sec != null && sec.domain.grid == grid ? sec : null;
            sec = northQuiet ? field.held(sx, loSy + n, sz - 1) : null;
            north[n] = sec != null && sec.domain.grid == grid ? sec : null;
        }
        double sigmaK = domain.conductionSpeed(), sigmaH = domain.hydrothermalSpeed();
        double weathered = settings.get(Settings.WATER_WEATHERED_DEPTH), dx = grid.dxM(), areaTop = grid.areaTopM2();
        // the crust's permeability curve by depth under the mean surface of the chunk: one power per layer, not per cell
        double meanSurfaceM = scale.elevationM(Math.floorDiv(topSum, layer) + 1);
        for (int l = 0; l < levels; l++) {
            int y = (loSy << 4) + l;
            elev[l] = scale.elevationM(y + 0.5);
            dyL[l] = grid.dyM(y);
            sideA[l] = grid.areaSideM2(y);
            volL[l] = grid.volumeM3(y);
            double depth = meanSurfaceM - elev[l];
            capK[l] = depth > weathered ? RockTable.conductivityAtDepth(depth) : Double.POSITIVE_INFINITY;
        }
        // heads of the chunk's columns and of the ring around them
        int ring = side + 2;
        if (head.length < ring * ring) {
            head = new double[ring * ring];
            lateralKg = new double[ring * ring];
            lateralE1 = new double[ring * ring];
            lateralE2 = new double[ring * ring];
        }
        Arrays.fill(lateralKg, 0, ring * ring, 0);
        Arrays.fill(lateralE1, 0, ring * ring, 0);
        Arrays.fill(lateralE2, 0, ring * ring, 0);
        int x0 = sx << 4, z0 = sz << 4;
        if (ground.length < ring * ring) {
            int old = ground.length;
            ground = Arrays.copyOf(ground, ring * ring);
            for (int i = old; i < ground.length; i++) ground[i] = new GroundStructure();
            hasGround = new boolean[ring * ring];
        }
        dxM = dx;
        boolean anyWater = false;
        for (int zc = -1; zc <= side; zc++) {
            for (int xc = -1; xc <= side; xc++) {
                int bx = x0 + (xc << shift) + half, bz = z0 + (zc << shift) + half, r = (zc + 1) * ring + xc + 1;
                double h = sigmaH > 0 ? water.headM(bx, bz) : Double.NaN;
                head[r] = h;
                anyWater |= h == h;
                hasGround[r] = water.structure(bx, bz, ground[r]);
            }
        }
        limit = Double.POSITIVE_INFINITY;
        minBoilC = WaterSaturation.saturationTemperatureC(WaterSaturation.atmosphericPressurePa(scale.elevationM(topMax + 1)));
        cells += (long) levels * layer;
        this.ring = ring;
        pending = true;
        pendingLevel = anyWater ? 0 : count << 4;
        pendingSx = sx;
        pendingSz = sz;
        pendingDt = dtS;
        pendingCount = count;
        pendingColumn = 0;
        pendingRing = ring;
        pendingWestQuiet = westQuiet;
        pendingNorthQuiet = northQuiet;
        pendingSigmaK = sigmaK;
        pendingSigmaH = sigmaH;
        pendingAreaTop = areaTop;
        pendingDx = dx;
        pendingFirst = first;
        pendingOut = out;
        return resume(budget);
    }

    /** The pending pass from where it stopped: its lateral flow a level at a time, then its columns; true when it ended. */
    private boolean resume(me.alex4386.typhon.core.job.StepBudget budget) {
        int levels = pendingCount << 4;
        boolean begun = false;
        if (pendingLevel < levels) {
            if (!lateral(pendingCount, pendingFirst.domain.grid, pendingDt, pendingSigmaH, pendingRing, budget)) return false;
            begun = true;
        }
        if (begun && (budget.spent() || budget.remainingNanos() == 0)) return false;
        return columns(budget);
    }

    private int pendingLevel;

    private Columns pendingOut;

    /** Whether a pass of that chunk stopped with columns left. */
    public boolean resuming(int sx, int sz) {
        return pending && pendingSx == sx && pendingSz == sz;
    }

    /** The columns of the pending pass from where it stopped, while the budget lasts (one at least); true when the pass ended. */
    private boolean columns(me.alex4386.typhon.core.job.StepBudget budget) {
        HeatSection first = pendingFirst;
        CellGrid grid = first.domain.grid;
        int side = grid.side, shift = grid.shift, half = (1 << shift) >> 1, count = pendingCount;
        int x0 = pendingSx << 4, z0 = pendingSz << 4, columns = side * side;
        int start = pendingColumn;
        while (pendingColumn < columns) {
            // the clock is read at every column: a column's cost is that of its whole height
            if (pendingColumn > start && (budget.spent() || budget.remainingNanos() == 0)) return false;
            int zc = pendingColumn / side, xc = pendingColumn % side;
            column(first, count, xc, zc, x0 + (xc << shift) + half, z0 + (zc << shift) + half, pendingDt, pendingSigmaK, pendingSigmaH, pendingRing,
                    pendingAreaTop, pendingDx, pendingOut);
            pendingColumn++;
        }
        pending = false;
        pendingFirst = null;
        pendingOut = null;
        passes++;
        Arrays.fill(stack, 0, count, null);
        Arrays.fill(east, 0, count, null);
        Arrays.fill(south, 0, count, null);
        Arrays.fill(west, 0, count, null);
        Arrays.fill(north, 0, count, null);
        lastLimit = limit;
        return true;
    }

    /** Whether a chunk holds heat worth a pass of its own: a section of it is warm or was touched. */
    private boolean active(int sx, int sz, int lo, int hi) {
        if (!field.holdsColumn(sx, sz)) return false;
        HeatSection first = null;
        for (int sy = lo; sy <= hi; sy++) {
            HeatSection sec = field.held(sx, sy, sz);
            if (sec == null) continue;
            if (first == null) first = sec;
            if (sec.domain.grid != first.domain.grid) continue;
            if (sec.maxAbsTheta >= QUIET_K || sec.touched) return true;
        }
        return false;
    }

    /** Hydraulic conductivity of a cell of the column being worked on, straight up (m/s): see {@link #rawK}, times the hydrothermal speed. */
    private double conductivityOf(int kind, int level, double sigmaH) {
        return rawK(kind, level, ringAt, GroundStructure.UP) * sigmaH;
    }

    /** Hydraulic conductivity (m/s, unscaled) of a cell of the column at ring index r in a direction: its kind near the surface, the crust's curve below, and the column's structure. */
    private double rawK(int kind, int level, int r, int dir) {
        double rock = Math.min(kTable[kind], capK[level]);
        return hasGround[r] ? ground[r].k(elev[level], dir, rock) : rock;
    }

    /** Whether a cell can carry flowing water: rock below its solidus. */
    private boolean flows(HeatSection sec, int i) {
        int kind = sec.mat[i];
        if (field.isVoid(kind)) return false;
        return sec.bg[i] + field.thetaOf(sec, i) < field.solidusC(kind);
    }

    /** Darcy flow across the faces towards +x and +z of every cell, below both water tables: the levels from where it stopped; true when all are done. */
    private boolean lateral(int count, CellGrid grid, double dt, double sigmaH, int ring, me.alex4386.typhon.core.job.StepBudget budget) {
        int side = grid.side, layer = grid.layer;
        double dx = grid.dxM();
        int start = pendingLevel;
        for (; pendingLevel < count << 4; pendingLevel++) {
            // the clock is read at every level of cells
            if (pendingLevel > start && (budget.spent() || budget.remainingNanos() == 0)) return false;
            int n = pendingLevel >> 4, j = pendingLevel & 15;
            HeatSection sec = stack[n];
            if (sec == null) continue;
            {
                int level = pendingLevel;
                double e = elev[level], flowArea = sideA[level] / dx * sigmaH * dt;
                for (int zc = 0; zc < side; zc++) {
                    for (int xc = 0; xc < side; xc++) {
                        double ha = head[(zc + 1) * ring + xc + 1];
                        if (!(e < ha)) continue;
                        int i = (j * side + zc) * side + xc;
                        if (field.isVoid(sec.mat[i])) continue;
                        double hb = head[(zc + 1) * ring + xc + 2];
                        int r = (zc + 1) * ring + xc + 1;
                        if (e < hb && ha != hb) {
                            if (xc + 1 < side) face(sec, i, sec, i + 1, level, (ha - hb) * flowArea, dt, r, r + 1, GroundStructure.X);
                            else if (east[n] != null) face(sec, i, east[n], (j * side + zc) * side, level, (ha - hb) * flowArea, dt, r, r + 1, GroundStructure.X);
                        }
                        hb = head[(zc + 2) * ring + xc + 1];
                        if (e < hb && ha != hb) {
                            if (zc + 1 < side) face(sec, i, sec, i + side, level, (ha - hb) * flowArea, dt, r, r + ring, GroundStructure.Z);
                            else if (south[n] != null) face(sec, i, south[n], j * layer + xc, level, (ha - hb) * flowArea, dt, r, r + ring, GroundStructure.Z);
                        }
                        // the faces towards a quiet neighbour to -x and -z, which makes no pass to run them
                        if (xc == 0 && west[n] != null) {
                            double hw = head[(zc + 1) * ring];
                            int iw = (j * side + zc) * side + side - 1;
                            if (e < hw && ha != hw && !field.isVoid(west[n].mat[iw])) face(west[n], iw, sec, i, level, (hw - ha) * flowArea, dt, r - 1, r, GroundStructure.X);
                        }
                        if (zc == 0 && north[n] != null) {
                            double hn = head[xc + 1];
                            int in = (j * side + side - 1) * side + xc;
                            if (e < hn && ha != hn && !field.isVoid(north[n].mat[in])) face(north[n], in, sec, i, level, (hn - ha) * flowArea, dt, r - ring, r, GroundStructure.Z);
                        }
                    }
                }
            }
        }
        return true;
    }

    /**
     * Water flowing from cell a to cell b: {@code drive} is head difference × face area ÷ distance × time, which times a conductivity is m³.
     * a is on the negative side along {@code dir}; ra and rb are the ring indices of their columns.
     */
    private void face(HeatSection a, int ia, HeatSection b, int ib, int level, double drive, double dt, int ra, int rb, int dir) {
        int ka = a.mat[ia], kb = b.mat[ib];
        if (field.isVoid(kb)) return;
        HeatSection up = drive > 0 ? a : b;
        int iu = drive > 0 ? ia : ib;
        double theta = field.thetaOf(up, iu);
        if (theta == 0) return;
        double condA = rawK(ka, level, ra, dir), condB = rawK(kb, level, rb, dir);
        if (!(condA > 0 && condB > 0) || !flows(a, ia) || !flows(b, ib)) return;
        double cond = 2 * condA * condB / (condA + condB);
        // a frozen dike across the face, below its tip: in series with the ground
        if (hasGround[ra]) {
            GroundStructure g = ground[ra];
            if (g.damS[dir] > 0 && !(elev[level] > g.damTopM[dir])) cond *= GroundStructure.damFactor(g.damS[dir], cond, dxM);
        }
        double volume = Math.abs(drive) * cond; // m³ of water in this pass
        double carried = WATER_DENSITY * WATER_SPECIFIC_HEAT * volume, vol = volL[level];
        double most = ADVECTION_SHARE * Math.min(field.rhoC(ka), field.rhoC(kb)) * vol;
        if (carried > most) {
            limit = Math.min(limit, dt * most / carried);
            carried = most;
        }
        double joules = carried * theta;
        // the water that crossed, cooled to the cell it entered, drops what it holds over that cell's solubility
        HeatSection down = up == a ? b : a;
        int id = up == a ? ib : ia, rd = up == a ? rb : ra, ru = up == a ? ra : rb;
        double fromC = up.bg[iu] + theta, toC = down.bg[id] + field.thetaOf(down, id);
        double silica = carried / WATER_SPECIFIC_HEAT * QuartzSolubility.dropped(fromC, toC);
        field.move(up, iu, -joules);
        field.move(down, id, joules);
        if (silica > 0) {
            // a face to the next chunk books on this chunk's side (flag)
            int at = inside(rd) ? rd : ru;
            double e = elev[level], half = dyL[level] / 2;
            lateralKg[at] += silica;
            lateralE1[at] += silica * e;
            lateralE2[at] += silica * (e * e + half * half / 3);
        }
    }

    /** Whether a ring index is a column of the chunk itself. */
    private boolean inside(int r) {
        int xc = r % ring - 1, zc = r / ring - 1, side = ring - 2;
        return xc >= 0 && xc < side && zc >= 0 && zc < side;
    }

    private void column(HeatSection first, int count, int xc, int zc, int x, int z, double dt, double sigmaK, double sigmaH, int ring,
                        double areaTop, double dx, Columns out) {
        CellGrid grid = first.domain.grid;
        GeoScale scale = first.domain.scale;
        int side = grid.side, layer = grid.layer, c = zc * side + xc, loY = first.sy << 4;
        ringAt = (zc + 1) * ring + xc + 1;
        int topLevel = Math.min(first.top[c] - loY, (count << 4) - 1);
        if (topLevel < 0) return;
        double headM = head[(zc + 1) * ring + xc + 1], surfaceM = scale.elevationM(first.top[c] + 1);
        boolean wet = headM == headM;
        double tableM = wet ? Math.min(headM, surfaceM) : Double.NEGATIVE_INFINITY;
        Report rep = report;
        rep.clear(x, z);
        silicaAt = lateralKg[ringAt];
        silicaE1 = lateralE1[ringAt];
        silicaE2 = lateralE2[ringAt];
        // a sealed cap over boiling water, as the pass finds the column
        if (wet && hasGround[ringAt]) blast(ground[ringAt], count, c, layer, topLevel, tableM, surfaceM, rep);

        // water gained from the neighbours rises through the saturated part, water lost to them sinks
        if (wet) {
            double pull = 0;
            for (int d = 0; d < 4; d++) {
                double h = head[(zc + 1 + (d == 2 ? -1 : d == 3 ? 1 : 0)) * ring + xc + 1 + (d == 0 ? -1 : d == 1 ? 1 : 0)];
                if (h == h) pull += h - headM;
            }
            if (pull != 0) {
                double rising = 0; // m³ through the top of the cell in this pass, upward positive
                for (int level = 0; level < topLevel; level++) {
                    if (!(elev[level] < tableM)) break;
                    HeatSection sec = stack[level >> 4];
                    int i = (level & 15) * layer + c;
                    if (sec == null || field.isVoid(sec.mat[i])) continue;
                    // what the neighbours give flows in sideways: the mean of the two horizontal directions
                    double sideways = (rawK(sec.mat[i], level, ringAt, GroundStructure.X) + rawK(sec.mat[i], level, ringAt, GroundStructure.Z)) / 2;
                    rising += sideways * sigmaH * sideA[level] / dx * pull * dt;
                    HeatSection above = stack[(level + 1) >> 4];
                    int ia = ((level + 1) & 15) * layer + c;
                    if (rising == 0 || above == null || field.isVoid(above.mat[ia]) || !(elev[level + 1] < tableM)) continue;
                    HeatSection up = rising > 0 ? sec : above;
                    int iu = rising > 0 ? i : ia;
                    double theta = field.thetaOf(up, iu);
                    if (theta == 0 || !flows(sec, i) || !flows(above, ia)) continue;
                    double carried = WATER_DENSITY * WATER_SPECIFIC_HEAT * Math.abs(rising);
                    double most = ADVECTION_SHARE * Math.min(field.rhoC(sec.mat[i]) * volL[level], field.rhoC(above.mat[ia]) * volL[level + 1]);
                    if (carried > most) {
                        limit = Math.min(limit, dt * most / carried);
                        carried = most;
                    }
                    field.move(up, iu, -carried * theta);
                    HeatSection to = up == sec ? above : sec;
                    int it = up == sec ? ia : i, lt = up == sec ? level + 1 : level;
                    field.move(to, it, carried * theta);
                    // the water cooled to the cell it rose or sank into drops what it holds over that cell's solubility
                    drop(carried / WATER_SPECIFIC_HEAT * QuartzSolubility.dropped(up.bg[iu] + theta, to.bg[it] + field.thetaOf(to, it)), lt);
                }
            }
            convect(count, c, layer, topLevel, tableM, dt, sigmaK, sigmaH, areaTop);
        }

        // boiling, and the steam on its way up
        double steam = 0, condensedTop = 0, boilingM = 0;
        double tableAir = WaterSaturation.atmosphericPressurePa(wet ? tableM : surfaceM);
        HeatSection below = null;
        int iBelow = 0;
        for (int level = 0; level <= topLevel; level++) {
            HeatSection sec = stack[level >> 4];
            if (sec == null) {
                if (steam == 0) {
                    level |= 15; // nothing rises into a section the field does not hold
                    continue;
                }
                sec = stack[level >> 4] = field.claimNow(first.sx, first.sy + (level >> 4), first.sz, first.domain);
                if (sec == null || sec.domain.grid != grid) {
                    stack[level >> 4] = null;
                    level |= 15;
                    continue;
                }
            }
            int i = (level & 15) * layer + c, kind = sec.mat[i];
            if (field.isVoid(kind)) continue; // a cave: steam passes
            if (steam == 0 && sec.bg[i] + field.thetaOf(sec, i) < minBoilC) {
                // cooler than water boils anywhere here, and no steam to take in: nothing to work out
                below = sec;
                iBelow = i;
                continue;
            }
            double depth = tableM - elev[level];
            boolean saturated = depth > 0;
            double pressure = saturated ? tableAir + WATER_DENSITY * GRAVITY * depth : WaterSaturation.atmosphericPressurePa(elev[level]);
            double boilC = WaterSaturation.saturationTemperatureC(pressure);
            double cond = conductivityOf(kind, level, sigmaH), vol = volL[level];
            double through = vapourMobility(cond, steamDensity(pressure, boilC)) * areaTop * dt; // kg that can rise through this cell
            double tC = sec.bg[i] + field.thetaOf(sec, i);
            if (steam > 0) {
                if (steam > through) {
                    // what cannot get through gives its heat back to where it came from; what the minerals
                    // that sealed this cell hold back (the cell lets through 1 − seal of what it would open)
                    // goes sideways under the seal to the neighbour that lets it up best
                    double blocked = steam - through, sealed = 0;
                    double seal = hasGround[ringAt] ? ground[ringAt].sealAt(elev[level]) : 0;
                    if (seal > 0) {
                        int aside = aside(sec, c, xc, zc, side, layer, level, rawK(kind, level, ringAt, GroundStructure.UP));
                        if (aside >= 0) {
                            sealed = seal >= 1 ? blocked : Math.min(blocked, through * seal / (1 - seal));
                            field.move(sec, aside, sealed * LATENT_J_PER_KG);
                        }
                    }
                    if (below != null) field.move(below, iBelow, (blocked - sealed) * LATENT_J_PER_KG);
                    else field.move(sec, i, (blocked - sealed) * LATENT_J_PER_KG);
                    condensedKg += blocked;
                    rep.condensedKg += blocked;
                    steam = through;
                }
                if (tC < boilC && steam > 0) {
                    double room = (field.enthalpy(kind, boilC) - field.enthalpy(kind, tC)) * vol / LATENT_J_PER_KG;
                    double condensed = Math.min(steam, room);
                    field.move(sec, i, condensed * LATENT_J_PER_KG);
                    steam -= condensed;
                    condensedKg += condensed;
                    rep.condensedKg += condensed;
                    if (level == topLevel) condensedTop += condensed;
                    tC = sec.bg[i] + field.thetaOf(sec, i);
                }
            }
            if (saturated && tC > boilC && pressure < WaterSaturation.CRITICAL_PRESSURE_PA && tC < field.solidusC(kind) && cond > 0) {
                boilingM += dyL[level];
                double byHeat = (field.enthalpy(kind, tC) - field.enthalpy(kind, boilC)) * vol / LATENT_J_PER_KG;
                double byPores = porosity[kind] * vol * WATER_DENSITY, byResupply = WATER_DENSITY * cond * areaTop * dt;
                double made = Math.min(Math.min(byHeat, byPores), Math.min(byResupply, through));
                if (made > 0) {
                    field.move(sec, i, -made * LATENT_J_PER_KG);
                    steam += made;
                    rep.boiledKg += made;
                    // the steam carries no silica: what the water that boiled away held stays in the cell
                    drop(made * QuartzSolubility.kgPerKg(tC), level);
                    // the time in which the resupply refills the pores: what a step should resolve
                    limit = Math.min(limit, porosity[kind] * dyL[level] / cond);
                }
            }
            below = sec;
            iBelow = i;
        }
        if (steam > 0) {
            field.budget.steamJ += steam * LATENT_J_PER_KG;
            steamKg += steam;
        }
        HeatSection top = stack[topLevel >> 4];
        int it = (topLevel & 15) * layer + c;
        double topC = Double.NaN, topG = 0;
        if (top != null && !field.isVoid(top.mat[it])) {
            topC = top.bg[it] + field.thetaOf(top, it);
            topG = sigmaK * conductivity[top.mat[it]] / (dyL[topLevel] / 2);
        }
        rep.steamKg = steam;
        rep.condensedTopKg = condensedTop;
        rep.boilingM = boilingM;
        rep.topC = topC;
        rep.topWPerM2K = topG;
        rep.areaM2 = areaTop;
        rep.silicaKg = silicaAt;
        if (silicaAt > 0) {
            rep.silicaMeanM = silicaE1 / silicaAt;
            rep.silicaVarM2 = Math.max(0, silicaE2 / silicaAt - rep.silicaMeanM * rep.silicaMeanM);
        }
        silicaKg += silicaAt;
        rep.poreM3 = pores(count, c, layer, topLevel);
        out.column(rep);
    }

    /**
     * The cell beside a sealed one, at its level in the same chunk, that lets steam up best, if better
     * than the sealed cell: where steam held under a seal goes (it condenses there, and that cell boils).
     * The four sides in the order −x, +x, −z, +z; the first of equals. A side in the next chunk is not
     * looked at (flag). −1 where no side is more open.
     */
    private int aside(HeatSection sec, int c, int xc, int zc, int side, int layer, int level, double ownK) {
        int best = -1;
        double most = ownK;
        for (int d = 0; d < 4; d++) {
            int nx = xc + (d == 0 ? -1 : d == 1 ? 1 : 0), nz = zc + (d == 2 ? -1 : d == 3 ? 1 : 0);
            if (nx < 0 || nz < 0 || nx >= side || nz >= side) continue;
            int i = (level & 15) * layer + nz * side + nx, kind = sec.mat[i];
            if (field.isVoid(kind) || !flows(sec, i)) continue;
            double k = rawK(kind, level, (nz + 1) * ring + nx + 1, GroundStructure.UP);
            if (k > most) {
                most = k;
                best = i;
            }
        }
        return best;
    }

    // ---- what the fluid leaves and what it lifts ----

    /** Silica dropped in the column being worked on in this pass (kg), and its first and second moments of elevation. */
    private double silicaAt, silicaE1, silicaE2;

    /** Books silica dropped in a cell of the column being worked on, spread evenly over the cell's height. */
    private void drop(double kg, int level) {
        if (!(kg > 0)) return;
        double e = elev[level], half = dyL[level] / 2;
        silicaAt += kg;
        silicaE1 += kg * e;
        silicaE2 += kg * (e * e + half * half / 3);
    }

    /**
     * Pore volume (m³) of the span the column's minerals lie in, as its structure gives it, else that of
     * this pass's drops (mean ± √3 σ): each rock cell adds its kind's porosity over the part of its
     * height inside the span, and the fractures their pore volume spread over their span. NaN where
     * there is no span.
     */
    private double pores(int count, int c, int layer, int topLevel) {
        GroundStructure g = hasGround[ringAt] ? ground[ringAt] : null;
        double top, bottom;
        if (g != null && g.sealTopM == g.sealTopM) {
            top = g.sealTopM;
            bottom = g.sealBottomM;
        } else if (silicaAt > 0) {
            double mean = silicaE1 / silicaAt, spread = Math.sqrt(3 * Math.max(0, silicaE2 / silicaAt - mean * mean));
            top = mean + spread;
            bottom = mean - spread;
        } else {
            return Double.NaN;
        }
        if (!(top >= bottom)) return Double.NaN;
        double fracture = g != null && g.fracturePoreM3 > 0 && g.fractureTopM > g.fractureBottomM ? g.fracturePoreM3 / (g.fractureTopM - g.fractureBottomM) : 0;
        double sum = 0;
        for (int level = 0; level <= topLevel; level++) {
            double lo = elev[level] - dyL[level] / 2, hi = elev[level] + dyL[level] / 2;
            if (lo >= top) break;
            double overlap = Math.min(hi, top) - Math.max(lo, bottom);
            if (!(overlap > 0)) continue;
            HeatSection sec = stack[level >> 4];
            if (sec == null) continue;
            int kind = sec.mat[(level & 15) * layer + c];
            if (field.isVoid(kind)) continue;
            sum += porosity[kind] * volL[level] / dyL[level] * overlap;
            if (fracture > 0) sum += fracture * Math.max(0, Math.min(Math.min(hi, top), g.fractureTopM) - Math.max(Math.max(lo, bottom), g.fractureBottomM));
        }
        return sum;
    }

    /**
     * A sealed cap over boiling water: a hydrothermal explosion's test (Browne &amp; Lawless 2001). Where
     * minerals filled every pore of a span ({@code seal} 1), the steam of the water under it cannot
     * leave, and the fluid there stands at the saturation pressure of its temperature, not at
     * hydrostatic. The cap holds while that pressure is below its load, the weight of the rock and
     * pore water over the cell's top and the air on it, plus its tensile strength: the strength of
     * the rock at the base of the cap, less what acid turned to clay (clay has none). Over that the cap
     * goes. So {@code P_sat(T) − P_h} against {@code (σ_v − P_h) + T_s}: the fluid's pressure over
     * hydrostatic against the cap's weight less the water's and its strength.
     *
     * <p>Only a cap the minerals closed whole holds pressure here: a partly sealed one leaks, and its
     * pressure between the two is not followed (flag). Temperatures are as the pass finds them.
     */
    private void blast(GroundStructure g, int count, int c, int layer, int topLevel, double tableM, double surfaceM, Report rep) {
        if (!(g.seal >= 1) || !(g.sealBottomM == g.sealBottomM)) return;
        double air = WaterSaturation.atmosphericPressurePa(surfaceM), load = air, best = Double.NEGATIVE_INFINITY;
        int capKind = -1;
        for (int level = topLevel; level >= 0; level--) {
            HeatSection sec = stack[level >> 4];
            if (sec == null) {
                level &= ~15; // nothing held: no rock to weigh or to break
                continue;
            }
            int i = (level & 15) * layer + c, kind = sec.mat[i];
            double e = elev[level], topE = e + dyL[level] / 2;
            if (field.isVoid(kind)) continue;
            // a cell whose middle lies under the sealed span: its fluid pushes on the cap over it
            if (e < g.sealBottomM && capKind >= 0 && e < tableM) {
                double tC = sec.bg[i] + field.thetaOf(sec, i);
                if (tC < field.solidusC(kind)) {
                    double hydro = WaterSaturation.atmosphericPressurePa(tableM) + WATER_DENSITY * GRAVITY * (tableM - topE);
                    double fluid = Math.max(hydro, WaterSaturation.saturationPressurePa(Math.min(tC, WaterSaturation.CRITICAL_TEMPERATURE_C)));
                    double strength = RockTable.tensileStrengthPa(KIND[capKind]) * (1 - g.alteredAt(topE + 1e-3));
                    double margin = fluid - load - strength;
                    if (margin > best) {
                        best = margin;
                        rep.blastMarginPa = margin;
                        rep.blastFocusM = topE;
                        rep.blastOverPa = fluid - hydro;
                    }
                }
            }
            // this cell is part of the load on every cell under it
            double wetShare = e < tableM ? porosity[kind] * WATER_DENSITY : 0;
            load += (RockTable.density(KIND[kind]) + wetShare) * GRAVITY * dyL[level];
            capKind = kind;
        }
    }

    /** Hydrothermal convection: the Nusselt factor of each contiguous saturated span, applied to its vertical conduction. */
    private void convect(int count, int c, int layer, int topLevel, double tableM, double dt, double sigmaK, double sigmaH, double areaTop) {
        int from = -1;
        for (int level = 0; level <= topLevel + 1; level++) {
            HeatSection sec = level <= topLevel ? stack[level >> 4] : null;
            int i = (level & 15) * layer + c;
            boolean in = sec != null && elev[level] < tableM && !field.isVoid(sec.mat[i]) && flows(sec, i)
                    && conductivityOf(sec.mat[i], level, sigmaH) > 0;
            if (in) {
                if (from < 0) from = level;
                continue;
            }
            if (from >= 0 && level - 1 > from) span(c, layer, from, level - 1, dt, sigmaK, sigmaH, areaTop);
            from = -1;
            if (sec == null && level <= topLevel) level |= 15;
        }
    }

    private void span(int c, int layer, int from, int to, double dt, double sigmaK, double sigmaH, double areaTop) {
        HeatSection bottom = stack[from >> 4], top = stack[to >> 4];
        int ib = (from & 15) * layer + c, it = (to & 15) * layer + c;
        double deltaT = bottom.bg[ib] + field.thetaOf(bottom, ib) - top.bg[it] - field.thetaOf(top, it);
        if (!(deltaT > 0)) return;
        // water crosses the layers in series; heat conducts through the same layers
        double height = 0, resistance = 0, thermal = 0;
        for (int level = from; level <= to; level++) {
            int kind = stack[level >> 4].mat[(level & 15) * layer + c];
            height += dyL[level];
            resistance += dyL[level] / conductivityOf(kind, level, sigmaH);
            thermal += dyL[level] / conductivity[kind];
        }
        // the Rayleigh number is the ground's own, whatever the speeds are: they scale how fast heat moves, not whether the water turns over
        double rayleigh = WATER_DENSITY * WATER_SPECIFIC_HEAT * EXPANSIVITY * (height / resistance / sigmaH) * deltaT * height / (height / thermal);
        double nusselt = Math.clamp(rayleigh / CRITICAL_RAYLEIGH, 1, MAX_NUSSELT);
        if (nusselt <= 1) return;
        for (int level = from; level < to; level++) {
            HeatSection a = stack[level >> 4], b = stack[(level + 1) >> 4];
            int ia = (level & 15) * layer + c, i2 = ((level + 1) & 15) * layer + c, ka = a.mat[ia], kb = b.mat[i2];
            double difference = field.thetaOf(a, ia) - field.thetaOf(b, i2);
            if (difference == 0) continue;
            // what the turning water carries beyond conduction: (Nu − 1) times the conductance, at the hydrothermal speed
            double g = areaTop / (dyL[level] * field.halfR(ka) + dyL[level + 1] * field.halfR(kb));
            double q = (nusselt - 1) * sigmaH * g * difference * dt;
            double capA = field.rhoC(ka) * volL[level], capB = field.rhoC(kb) * volL[level + 1];
            // never past half way to equal temperatures, whatever the step
            double most = 0.5 * Math.abs(difference) * capA * capB / (capA + capB);
            limit = Math.min(limit, HeatField.STABILITY * Math.min(capA, capB) / ((sigmaK + (nusselt - 1) * sigmaH) * g));
            if (q > most) q = most;
            else if (q < -most) q = -most;
            field.move(a, ia, -q);
            field.move(b, i2, q);
        }
    }
}
