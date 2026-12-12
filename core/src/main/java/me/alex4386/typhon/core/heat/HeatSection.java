package me.alex4386.typhon.core.heat;

import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.platform.Keys;

/**
 * The heat field's state of one 16³ section, in the cells of its {@link ScaleDomain}. Exists only
 * where something departs from the background, or a source touches.
 */
public final class HeatSection {
    public final long key;
    public final ScaleDomain domain;
    final int sx, sy, sz;
    /** Volumetric enthalpy of each cell above that of its background temperature (J/m³); 0 in void cells. */
    final float[] h;
    /** {@code BlockKind} ordinal of the majority of each cell's blocks: assumed until a bulk read verified it. */
    final byte[] mat;
    /** Background temperature of each cell (°C). */
    final float[] bg;
    /** Y of the top solid block per column of cells, from the surface model. */
    final short[] top;
    /** Highest temperature each cell reached (°C); null until a cell passed the aureole grade. */
    float[] peakC;
    /** Air temperature at the datum over this section (°C), as the background was computed with. */
    double surfC;

    /** The clock up to which the section is stepped, and the time its next step is due. */
    double lastStepS, dueS;
    /** Step class: the section steps every 2^rate seconds. */
    byte rate;
    int heapSlot = -1;
    /** The sprint paces of the domain, and the epoch of the one this section's current step runs at (see {@link Paces}). */
    Paces paces;
    long epoch;
    /** The geotherm its background was computed with ({@code HeatField.geotherm}). */
    int geotherm;
    /** The clock up to which each face (−x, +x, −y, +y, −z, +z) was exchanged; equal on both sides of a face. */
    final double[] faceS = new double[6];
    final HeatSection[] link = new HeatSection[6];
    /** One bit per face behind which no section can be (outside the world, or nothing but void). */
    byte closed;
    boolean materialVerified, touched, reshape, published;
    HeatLayer.Region region;

    // derived from the domain, the materials and the tops (HeatField.shape)
    /** Height (m) and volume (m³) of the cells of each of the 16 block layers. */
    final double[] dy = new double[16], vol = new double[16];
    /** Cells with a face to the air or to standing water, and which of them are under water. */
    int[] exposed = NONE;
    boolean[] exposedWet;
    /** Cells that are rock. */
    int solid;
    /** The largest stable step at conduction speed 1 (s). */
    double stableS = Double.POSITIVE_INFINITY;
    /** Fastest temperature change a face exchange caused since the last own step (K/s). */
    double faceRate;
    /** Largest departure from the background among the cells, at the last step (K). */
    float maxAbsTheta;

    private static final int[] NONE = new int[0];

    HeatSection(long key, ScaleDomain domain) {
        this.key = key;
        this.domain = domain;
        this.sx = Keys.sectionX(key);
        this.sy = Keys.sectionY(key);
        this.sz = Keys.sectionZ(key);
        int cells = domain.grid.cellsPerSection();
        h = new float[cells];
        mat = new byte[cells];
        bg = new float[cells];
        top = new short[domain.grid.layer];
        for (int j = 0; j < 16; j++) {
            int y = (sy << 4) + j;
            dy[j] = domain.grid.dyM(y);
            vol[j] = domain.grid.volumeM3(y);
        }
    }

    public int cells() {
        return h.length;
    }

    /** The section's step length (s). */
    public double stepS() {
        return Math.scalb(1.0, rate);
    }

    public boolean materialVerified() {
        return materialVerified;
    }
}
