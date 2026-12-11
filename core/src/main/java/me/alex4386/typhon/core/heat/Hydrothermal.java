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
        /**
         * @param x,z a block column in the middle of the column of cells
         * @param steamKg steam that left through the surface in this pass (kg): to be taken from the groundwater
         * @param condensedTopKg steam that condensed in the top cell in this pass (kg)
         * @param boilingM height of saturated rock at or above its boiling point (m)
         * @param topC temperature of the top rock cell (°C); NaN if the field holds no section there
         * @param topWPerM2K conductance from the middle of that cell to its top (W/m²/K), with the domain's conduction speed
         * @param areaM2 plan area of the column of cells (m²)
         */
        void column(int x, int z, double steamKg, double condensedTopKg, double boilingM, double topC, double topWPerM2K,
                    double areaM2);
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
    private final double[] kTable = new double[KINDS], porosity = new double[KINDS], conductivity = new double[KINDS];

    // scratch
    private HeatSection[] stack = new HeatSection[32], east = new HeatSection[32], south = new HeatSection[32], west = new HeatSection[32],
            north = new HeatSection[32];
    private double[] elev = new double[512], dyL = new double[512], capK = new double[512], sideA = new double[512], volL = new double[512];
    private double[] head = new double[18 * 18];
    /** The structures of the chunk's columns and of the ring around them, where {@link #hasGround} says they have one. */
    private GroundStructure[] ground = new GroundStructure[0];
    private boolean[] hasGround = new boolean[0];
    /** The ring index of the column being worked on, and the width of a cell (m). */
    private int ringAt;
    private double dxM;
    private double limit;

    /** Since construction: passes over a chunk that did something, steam that left the ground (kg), steam condensed on the way (kg). */
    public long passes;
    public double steamKg, condensedKg;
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
        int lo = field.minSectionY(), hi = field.maxSectionY();
        if (lo > hi || !(dtS > 0) || !field.holdsColumn(sx, sz)) return Double.NaN;
        // the sections of the chunk, lowest first; those of another geometry than the lowest are left out
        HeatSection first = null, last = null;
        for (int sy = lo; sy <= hi; sy++) {
            HeatSection sec = field.held(sx, sy, sz);
            if (sec == null) continue;
            if (first == null) first = sec;
            if (sec.domain.grid != first.domain.grid) continue;
            last = sec;
        }
        if (first == null || !active(sx, sz, lo, hi)) return Double.NaN;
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
        if (count > 4096) return Double.NaN; // a surface estimate far above the heat: nothing sensible to walk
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
        if (head.length < ring * ring) head = new double[ring * ring];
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
        if (anyWater) lateral(count, grid, dtS, sigmaH, ring);
        for (int zc = 0; zc < side; zc++)
            for (int xc = 0; xc < side; xc++)
                column(first, count, xc, zc, x0 + (xc << shift) + half, z0 + (zc << shift) + half, dtS, sigmaK, sigmaH, ring, areaTop, dx, out);
        passes++;
        Arrays.fill(stack, 0, count, null);
        Arrays.fill(east, 0, count, null);
        Arrays.fill(south, 0, count, null);
        Arrays.fill(west, 0, count, null);
        Arrays.fill(north, 0, count, null);
        return limit;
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

    /** Darcy flow across the faces towards +x and +z of every cell, below both water tables. */
    private void lateral(int count, CellGrid grid, double dt, double sigmaH, int ring) {
        int side = grid.side, layer = grid.layer;
        double dx = grid.dxM();
        for (int n = 0; n < count; n++) {
            HeatSection sec = stack[n];
            if (sec == null) continue;
            for (int j = 0; j < 16; j++) {
                int level = (n << 4) + j;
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
        field.move(up, iu, -joules);
        field.move(up == a ? b : a, up == a ? ib : ia, joules);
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
                    field.move(up == sec ? above : sec, up == sec ? ia : i, carried * theta);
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
                    // what cannot get through gives its heat back to where it came from
                    double blocked = steam - through;
                    if (below != null) field.move(below, iBelow, blocked * LATENT_J_PER_KG);
                    else field.move(sec, i, blocked * LATENT_J_PER_KG);
                    condensedKg += blocked;
                    steam = through;
                }
                if (tC < boilC && steam > 0) {
                    double room = (field.enthalpy(kind, boilC) - field.enthalpy(kind, tC)) * vol / LATENT_J_PER_KG;
                    double condensed = Math.min(steam, room);
                    field.move(sec, i, condensed * LATENT_J_PER_KG);
                    steam -= condensed;
                    condensedKg += condensed;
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
        out.column(x, z, steam, condensedTop, boilingM, topC, topG, areaTop);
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
