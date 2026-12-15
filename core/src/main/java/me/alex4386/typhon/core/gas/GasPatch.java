package me.alex4386.typhon.core.gas;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.Keys;

import java.util.Arrays;

/**
 * The gas of one 256 × 256 block square (a region column), per column of cells of the square's
 * {@link ScaleDomain}: the ground-hugging layer of air, the gas on its way up through the ground,
 * and what the gas left behind (sulfur, an acid dose). Arrays exist only for what the square holds.
 */
public final class GasPatch {
    /** The species of the surface layer and of the gas in transit, in this order. */
    static final GasSpecies[] SPECIES = {GasSpecies.CO2, GasSpecies.SO2, GasSpecies.H2S};
    static final int CO2 = 0, SO2 = 1, H2S = 2, N = 3;

    public final long key;
    final int px, pz;
    /** Null while the patch is not allocated. */
    ScaleDomain domain;
    int shift, n, cells;
    double areaM2, dxM;

    // saved
    /** Concentration in the surface layer (kg/m³) per species; null while the layer is empty. */
    double[][] layer;
    /** Gas rising through the ground (kg) per species; null while there is none. With the depth it was put in at (m) and whose it is. */
    double[][] transit;
    float[] transitDepth;
    long[] transitUid;
    /** Sulfur left in the ground (kg of S per m²) and acid gas the ground has taken (ppm·s); null while zero everywhere. */
    float[] sulfur, acid;

    // derived
    /** Gas leaving the ground (kg/m²/s) per species at the last pass; null while none. */
    float[][] flux;
    /** Columns with gas in transit. */
    final IntArrayList rising = new IntArrayList();
    /** Cells that may hold gas in the layer: inclusive; empty when minX > maxX. */
    int minX = Integer.MAX_VALUE, maxX = -1, minZ = Integer.MAX_VALUE, maxZ = -1;
    /**
     * Ground elevation per column (m); NaN where the floor was never observed, -infinity where not worked out yet (read on first
     * use). Null until the layer is first stepped.
     */
    float[] elev;
    /** Where a refresh of {@link #elev} after the ground changed has got to. */
    int elevAt;
    /** Whether the ground changed since {@link #elev} was worked out; whether it changed again during the refresh under way. */
    boolean elevStale = true, elevAgain;
    boolean fed, dirty, active;
    /** What is published of each column: the hazard level, the dose, and the CO2, SO2 and H2S ppm (three per column). */
    byte[] level;
    float[] acidPublished, ppmPublished;
    final GasPatch[] link = new GasPatch[4];
    double transitS;
    /** How long the gas in transit may wait for its next look (s): a small share of the time its fastest column takes to empty. */
    double riseStepS;
    /** The largest excess density over air (kg/m³) a cell of the layer held when the patch was last looked at. */
    double densest;

    GasPatch(long key) {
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
        layer = transit = null;
        transitDepth = sulfur = acid = elev = acidPublished = ppmPublished = null;
        transitUid = null;
        flux = null;
        level = null;
        rising.clear();
        elevStale = elevAgain = false;
        elevAt = 0;
        densest = 0;
        clearLayer();
    }

    public boolean allocated() {
        return domain != null;
    }

    int cell(int x, int z) {
        return ((z & 255) >> shift) * n + ((x & 255) >> shift);
    }

    int x(int cell) {
        return (px << 8) + ((cell % n) << shift) + ((1 << shift) >> 1);
    }

    int z(int cell) {
        return (pz << 8) + ((cell / n) << shift) + ((1 << shift) >> 1);
    }

    double[][] layer() {
        if (layer == null) layer = new double[N][cells];
        return layer;
    }

    double[][] transit() {
        if (transit == null) {
            transit = new double[N][cells];
            transitDepth = new float[cells];
            transitUid = new long[cells];
        }
        return transit;
    }

    float[] sulfur() {
        if (sulfur == null) sulfur = new float[cells];
        return sulfur;
    }

    float[] acid() {
        if (acid == null) acid = new float[cells];
        return acid;
    }

    float[][] flux() {
        if (flux == null) flux = new float[N][cells];
        return flux;
    }

    void include(int ix, int iz) {
        if (ix < minX) minX = ix;
        if (ix > maxX) maxX = ix;
        if (iz < minZ) minZ = iz;
        if (iz > maxZ) maxZ = iz;
    }

    boolean layerEmpty() {
        return minX > maxX;
    }

    void clearLayer() {
        if (layer != null) for (double[] values : layer) Arrays.fill(values, 0);
        minX = minZ = Integer.MAX_VALUE;
        maxX = maxZ = -1;
    }

    /** Whether the patch holds nothing at all: no gas, no deposit, no dose. */
    boolean holdsNothing() {
        if (!layerEmpty() || !rising.isEmpty()) return false;
        if (sulfur != null) for (float v : sulfur) if (v != 0) return false;
        if (acid != null) for (float v : acid) if (v != 0) return false;
        return true;
    }

    public int cells() {
        return cells;
    }
}
