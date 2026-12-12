package me.alex4386.typhon.core.water;

import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.Keys;

import java.util.Arrays;

/**
 * The groundwater of one 256 × 256 block square (a region column): one head per column of cells of
 * the square's {@link ScaleDomain}, the same 2^s × 2^s block footprint the heat cells have. Exists
 * only where something needs it (heat in the ground, a withdrawal, a claim); everywhere else the
 * groundwater reads as its initial estimate.
 */
public final class WaterPatch {
    /** Cell flags. The first two hold the head at a level; the third only from below; the fourth holds it at its initial estimate. */
    public static final byte FIXED_SURFACE = 1, FIXED_AQUIFER = 2, AQUIFER_FLOOR = 4, ASSUMED = 8;
    static final byte AQUIFER_EXACT = 16;
    static final int NO_AQUIFER = Integer.MIN_VALUE;
    static final byte UNKNOWN_KIND = -1;

    public final long key;
    final int px, pz;
    /** Null while the patch is not allocated: the region object of a square the groundwater holds nothing in. */
    ScaleDomain domain;
    int shift, n, cells;
    /** Plan area of a column of cells (m², with the volume scale) and its edge (m). */
    double areaM2, dxM;

    // state, saved
    /** Head (m above the datum). */
    double[] head;
    byte[] flags;
    /** Kind of the surface block, or {@link #UNKNOWN_KIND}. */
    byte[] topKind;
    /** Specific yield the cell's storage is counted with. */
    float[] yield;
    /** Elevation of the surface of the water standing on the column (m); NaN if none was seen. */
    float[] lakeM;
    /** Y of the highest water block seen under the floor of the column, or {@link #NO_AQUIFER}. */
    int[] aquiferY;
    /** Shallow temperature (°C, NaN where nothing warms the column) and steam leaving the ground (kg/m²/s). */
    float[] shallowC, steamFlux;
    /**
     * The permeability structure ({@link me.alex4386.typhon.core.field.GroundStructure}), NaN where a
     * range is absent. Fractures: the elevations they span, and the conductivity they add along x, z
     * and up (m/s), projected from {@code stress.cells}. Lava rock of the last flow, and conduit
     * breccia: the elevations they span.
     */
    float[] fracTop, fracBottom, fracX, fracZ, fracUp, lavaTop, lavaBase, brecciaTop, brecciaBottom;
    /** Share of the pore space minerals closed (0..1), and how far acid turned the rock to clay (0..1). */
    float[] seal, alteration;
    /**
     * The minerals' ledger: silica the water dropped in the ground of the column (kg), the mean elevation
     * it was dropped at (m; NaN: none) and the variance of that elevation (m²), and the pore volume of
     * its span ({@link #sealTop} to {@link #sealBottom}; m³, NaN until the hydrothermal operator measured
     * it). Sulfur is the gas field's; the seal counts both.
     */
    float[] silicaKg, sealMean, sealVar, poreM3;
    /** Pore volume of the fractures (m³, over their span), and the elevation acid reached down to (NaN: none). */
    float[] fracPore, alterBottom;
    /** Frozen dikes across the faces towards +x and +z: summed thickness over conductivity (s), and the highest tip (m; NaN: none). */
    float[] damX, damZ, damTopX, damTopZ;
    final WaterBudget budget = new WaterBudget();
    double lastStepS;
    byte rate;

    // derived
    /** Elevation of the ground surface (m), conductivity of the weathered zone (m/s), transmissivity below it (m²/s), recharge (m/s): none scaled by a speed. */
    float[] surfM, kTop, tDeep, recharge;
    /** Transmissivity of the saturated column along x and along z (m²/s), and the head they were computed at. */
    float[] trans, transZ, transHead;
    /** Whether the cell's lava rock is at the edge of its flow: its front's rubble runs through it. */
    boolean[] lavaEdge;
    /** Transmissivity of the faces towards +x and +z (m²/s; 0 where nothing can cross), and 1 / (yield × cell area). */
    float[] gx, gz;
    double[] inv;
    /** Whether a transmissivity changed since the faces and the stable step were worked out. */
    boolean transDirty = true;
    /** 0 free, 1 held at a water level, 2 held at the initial estimate. */
    byte[] fix;
    /** Height of saturated rock at or above its boiling point (m), from the last hydrothermal pass. */
    float[] boilingM;
    /** Water that ran off where the head reached the ground (kg/m²/s), over the last step. */
    float[] spring;
    /** The initial heads of the cells beyond each edge that has no neighbour (−x, +x, −z, +z), n each. */
    float[] far;
    double dueS;
    int heapSlot = -1;
    final double[] faceS = new double[4];
    final WaterPatch[] link = new WaterPatch[4];
    /** The largest stable step at hydrothermal speed 1 (s). */
    double stableS = Double.POSITIVE_INFINITY;
    /** Whether the surface, the materials or the settings changed (derive again), and whether heat lies under the patch. */
    boolean stale = true, heated, dirty;
    /** How far a derive of the patch has come (Groundwater.derive): the phase and the cell or edge it goes on at. Not saved. */
    int derivePhase, deriveAt;
    /** Its step's hydrothermal pass is under way (Groundwater.sweep): kept in memory until it ends. */
    boolean sweeping;
    /** Chunks (16 × 16 of them) whose columns the hydrothermal operator reported in the last pass. */
    final long[] hot = new long[4];
    /** Largest change of a head in the last step (m). */
    double moved;

    WaterPatch(long key) {
        this.key = key;
        this.px = Keys.regionX(key);
        this.pz = Keys.regionZ(key);
    }

    void allocate(ScaleDomain domain) {
        this.domain = domain;
        shift = domain.shift;
        n = 256 >> shift;
        cells = n * n;
        dxM = domain.grid.dxM();
        areaM2 = domain.grid.areaTopM2();
        head = new double[cells];
        flags = new byte[cells];
        topKind = new byte[cells];
        Arrays.fill(topKind, UNKNOWN_KIND);
        yield = new float[cells];
        lakeM = new float[cells];
        Arrays.fill(lakeM, Float.NaN);
        aquiferY = new int[cells];
        Arrays.fill(aquiferY, NO_AQUIFER);
        shallowC = new float[cells];
        Arrays.fill(shallowC, Float.NaN);
        steamFlux = new float[cells];
        surfM = new float[cells];
        kTop = new float[cells];
        tDeep = new float[cells];
        recharge = new float[cells];
        trans = new float[cells];
        transZ = new float[cells];
        transHead = new float[cells];
        lavaEdge = new boolean[cells];
        fracTop = nan(cells);
        fracBottom = nan(cells);
        fracX = new float[cells];
        fracZ = new float[cells];
        fracUp = new float[cells];
        lavaTop = nan(cells);
        lavaBase = nan(cells);
        brecciaTop = nan(cells);
        brecciaBottom = nan(cells);
        seal = new float[cells];
        alteration = new float[cells];
        silicaKg = new float[cells];
        sealMean = nan(cells);
        sealVar = new float[cells];
        poreM3 = nan(cells);
        fracPore = new float[cells];
        alterBottom = nan(cells);
        damX = new float[cells];
        damZ = new float[cells];
        damTopX = nan(cells);
        damTopZ = nan(cells);
        Arrays.fill(transHead, Float.NaN);
        gx = new float[cells];
        gz = new float[cells];
        inv = new double[cells];
        fix = new byte[cells];
        boilingM = new float[cells];
        spring = new float[cells];
        far = new float[4 * n];
    }

    private static float[] nan(int n) {
        float[] a = new float[n];
        Arrays.fill(a, Float.NaN);
        return a;
    }

    /** Whether anything changes the conductivity of the cell's own column (dams act on its faces). */
    boolean structured(int c) {
        return fracTop[c] == fracTop[c] || lavaTop[c] == lavaTop[c] || brecciaTop[c] == brecciaTop[c] || seal[c] > 0 || alteration[c] > 0
                || sealMean[c] == sealMean[c];
    }

    /** Fills a structure with the cell's, the surface at {@code surfaceM}. */
    me.alex4386.typhon.core.field.GroundStructure structure(int c, me.alex4386.typhon.core.field.GroundStructure out) {
        out.surfaceM = surfM[c];
        out.lavaTopM = lavaTop[c];
        out.lavaBaseM = lavaBase[c];
        out.lavaEdge = lavaEdge[c];
        out.brecciaTopM = brecciaTop[c];
        out.brecciaBottomM = brecciaBottom[c];
        out.fractureTopM = fracTop[c];
        out.fractureBottomM = fracBottom[c];
        out.fractureK[0] = fracX[c];
        out.fractureK[1] = fracZ[c];
        out.fractureK[2] = fracUp[c];
        out.seal = seal[c];
        out.sealTopM = sealTop(c);
        out.sealBottomM = sealBottom(c);
        out.fracturePoreM3 = fracPore[c];
        out.alteration = alteration[c];
        out.alterBottomM = alterBottom[c];
        out.damS[0] = damX[c];
        out.damS[1] = damZ[c];
        out.damTopM[0] = damTopX[c];
        out.damTopM[1] = damTopZ[c];
        return out;
    }

    /**
     * The span the minerals lie in: the layer of even thickness with the same mean and variance of
     * elevation as the dropped mass, mean ± √3 σ (flag: one layer, however the drops spread). So a little
     * silica dropped far off moves it little. NaN where nothing was dropped.
     */
    double sealTop(int c) {
        return sealMean[c] + Math.sqrt(3 * Math.max(0, sealVar[c]));
    }

    double sealBottom(int c) {
        return sealMean[c] - Math.sqrt(3 * Math.max(0, sealVar[c]));
    }

    public boolean allocated() {
        return domain != null;
    }

    int cell(int x, int z) {
        return ((z & 255) >> shift) * n + ((x & 255) >> shift);
    }

    /** A block column in the middle of a cell. */
    int x(int cell) {
        return (px << 8) + ((cell % n) << shift) + ((1 << shift) >> 1);
    }

    int z(int cell) {
        return (pz << 8) + ((cell / n) << shift) + ((1 << shift) >> 1);
    }

    /** The patch's step length (s). */
    public double stepS() {
        return Math.scalb(1.0, rate);
    }

    public WaterBudget budget() {
        return budget;
    }

    public int cells() {
        return cells;
    }
}
