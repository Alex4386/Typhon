package me.alex4386.typhon.core.terrain;

import java.util.Arrays;

/**
 * One tile of the terrain model: {@value #SIZE} × {@value #SIZE} block columns and what is derived
 * from their ground. A published tile is never written again: an update works on a {@link #copy}
 * and swaps it in, so a reader on another thread that holds a tile sees one consistent state.
 *
 * <p>Index of a column: {@code (z & 63) << 6 | (x & 63)}.
 */
public final class TerrainTile {
    public static final int SHIFT = 6, SIZE = 1 << SHIFT, CELLS = SIZE * SIZE;

    /** Where a column's elevation came from, best first. */
    public static final byte EXACT = 0, OBSERVED = 1, GENERATOR = 2, ESTIMATE = 3;
    /** No D8 receiver: the column is an outlet at the edge of the model. */
    public static final byte OUTLET = -1;

    public final int tx, tz;
    /** Top of the ground (block units: the floor block's Y + 1, fractional where interpolated). */
    final float[] y = new float[CELLS];
    /** {@link #EXACT} .. {@link #ESTIMATE}. */
    final byte[] source = new byte[CELLS];
    /** The ground with its depressions filled to their spill level (minimax to an outlet). */
    final float[] filled = new float[CELLS];
    /** Steps across a flat of the filled ground to where it drains: 0 where a lower neighbour or the model's edge is next. */
    final int[] flat = new int[CELLS];
    /** D8 receiver as a direction 0..7 ({@link TerrainMath#DX}), or {@link #OUTLET}. */
    final byte[] d8 = new byte[CELLS];
    /** D-infinity flow angle (radians from +x towards +z), NaN at an outlet. */
    final float[] dinf = new float[CELLS];
    /** Rise per run of the ground (Horn 1981), and the direction it faces downhill (radians from +x towards +z, NaN where flat). */
    final float[] slope = new float[CELLS], aspect = new float[CELLS];
    /** Columns that drain through this one by D8, itself included. */
    final int[] area = new int[CELLS];
    /** The outlet the column drains to by D8, as a column key ({@code Keys.column}): its watershed. */
    final long[] basin = new long[CELLS];
    /** False while a copy is being worked on; true once it is in the model. */
    boolean published;

    TerrainTile(int tx, int tz) {
        this.tx = tx;
        this.tz = tz;
        Arrays.fill(filled, Float.POSITIVE_INFINITY);
        Arrays.fill(d8, OUTLET);
        Arrays.fill(dinf, Float.NaN);
        Arrays.fill(aspect, Float.NaN);
    }

    private TerrainTile(TerrainTile t) {
        tx = t.tx;
        tz = t.tz;
        System.arraycopy(t.y, 0, y, 0, CELLS);
        System.arraycopy(t.source, 0, source, 0, CELLS);
        System.arraycopy(t.filled, 0, filled, 0, CELLS);
        System.arraycopy(t.flat, 0, flat, 0, CELLS);
        System.arraycopy(t.d8, 0, d8, 0, CELLS);
        System.arraycopy(t.dinf, 0, dinf, 0, CELLS);
        System.arraycopy(t.slope, 0, slope, 0, CELLS);
        System.arraycopy(t.aspect, 0, aspect, 0, CELLS);
        System.arraycopy(t.area, 0, area, 0, CELLS);
        System.arraycopy(t.basin, 0, basin, 0, CELLS);
    }

    /** A copy to work on, not published. */
    TerrainTile copy() {
        return new TerrainTile(this);
    }

    public static int index(int x, int z) {
        return (z & SIZE - 1) << SHIFT | (x & SIZE - 1);
    }

    public static long key(int tx, int tz) {
        return (long) tx << 32 | (tz & 0xFFFFFFFFL);
    }

    public float y(int i) {
        return y[i];
    }

    public byte source(int i) {
        return source[i];
    }

    public float filled(int i) {
        return filled[i];
    }

    public int flat(int i) {
        return flat[i];
    }

    public byte d8(int i) {
        return d8[i];
    }

    public float dinf(int i) {
        return dinf[i];
    }

    public float slope(int i) {
        return slope[i];
    }

    public float aspect(int i) {
        return aspect[i];
    }

    public int area(int i) {
        return area[i];
    }

    public long basin(int i) {
        return basin[i];
    }
}
