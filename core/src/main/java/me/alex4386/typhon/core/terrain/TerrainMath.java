package me.alex4386.typhon.core.terrain;

/**
 * The local rules of the terrain model, on a 3 × 3 window of columns one block apart. Directions are
 * numbered 0..7 from +x turning towards +z: E, SE, S, SW, W, NW, N, NE (Minecraft's +z is south).
 * Angles are radians from +x towards +z.
 */
public final class TerrainMath {
    private TerrainMath() {}

    public static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    public static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};
    /** Run to each neighbour (blocks). */
    public static final double[] LENGTH = {1, Math.sqrt(2), 1, Math.sqrt(2), 1, Math.sqrt(2), 1, Math.sqrt(2)};
    public static final double QUARTER = Math.PI / 4;

    /** The direction of a neighbour offset, or -1. */
    public static int direction(int dx, int dz) {
        for (int d = 0; d < 8; d++) if (DX[d] == dx && DZ[d] == dz) return d;
        return -1;
    }

    /** The direction opposite {@code d}. */
    public static int opposite(int d) {
        return d + 4 & 7;
    }

    /**
     * Horn's (1981) third-order finite differences: the gradient of the ground from the eight
     * neighbours of a column, the four next to it counted twice. {@code w} holds the window by
     * {@code (dz + 1) * 3 + (dx + 1)}, at a spacing of {@code run} blocks; a missing neighbour is given
     * the centre's value by the caller. Writes ∂y/∂x and ∂y/∂z into {@code out}.
     */
    public static void horn(double[] w, double run, double[] out) {
        out[0] = (w[2] + 2 * w[5] + w[8] - w[0] - 2 * w[3] - w[6]) / (8 * run);
        out[1] = (w[6] + 2 * w[7] + w[8] - w[0] - 2 * w[1] - w[2]) / (8 * run);
    }

    /** Rise per run from a gradient. */
    public static double slope(double gx, double gz) {
        return Math.sqrt(gx * gx + gz * gz);
    }

    /** The direction the ground faces downhill from a gradient, NaN where it is flat. */
    public static double aspect(double gx, double gz) {
        if (gx == 0 && gz == 0) return Double.NaN;
        return Math.atan2(-gz, -gx);
    }

    /**
     * The D8 receiver (O'Callaghan &amp; Mark 1984) on the filled ground: the neighbour of the steepest
     * drop, the lowest direction number on a tie. On a flat (no neighbour lower) the neighbour of the
     * same height one step nearer the flat's way out ({@code flat}), so every column drains.
     *
     * @param f filled height of the column and {@code fn} of its neighbours by direction
     * @param held which neighbours are in the model
     * @return the direction, or {@link TerrainTile#OUTLET} where nothing is lower or nearer the way out
     */
    public static byte d8(float f, int flat, float[] fn, int[] flatN, boolean[] held) {
        int best = -1;
        double drop = 0;
        for (int d = 0; d < 8; d++) {
            if (!held[d] || !(fn[d] < f)) continue;
            double s = (f - fn[d]) / LENGTH[d];
            if (s > drop) {
                drop = s;
                best = d;
            }
        }
        if (best >= 0) return (byte) best;
        if (flat == 0) return TerrainTile.OUTLET;
        for (int d = 0; d < 8; d++) if (held[d] && fn[d] == f && flatN[d] == flat - 1) return (byte) d;
        return TerrainTile.OUTLET; // not reached on a consistent model
    }

    /** The angle of a D8 direction. */
    public static double angle(int d) {
        return d * QUARTER;
    }

    /**
     * The D-infinity flow angle (Tarboton 1997) on the filled ground: over the eight triangular facets
     * between a cardinal and a diagonal neighbour, the steepest downhill direction, kept inside its
     * facet. Where no facet falls (a flat of the filled ground) the D8 direction's angle stands in
     * (flagged: Tarboton resolves flats by Garbrecht &amp; Martz 1997), NaN at an outlet. A missing
     * neighbour closes its facets.
     */
    public static double dinf(float f, float[] fn, boolean[] held, int d8) {
        double best = 0, angle = Double.NaN;
        for (int k = 0; k < 8; k++) {
            // facet k: between the neighbours in directions k and k + 1, one cardinal and one diagonal
            int a = k, b = k + 1 & 7;
            int cardinal = (a & 1) == 0 ? a : b, diagonal = (a & 1) == 0 ? b : a;
            if (!held[cardinal] || !held[diagonal]) continue;
            double s1 = f - fn[cardinal], s2 = fn[cardinal] - fn[diagonal];
            double r = Math.atan2(s2, s1), s;
            if (r < 0) {
                r = 0;
                s = s1;
            } else if (r > QUARTER) {
                r = QUARTER;
                s = (f - fn[diagonal]) / Math.sqrt(2);
            } else {
                s = Math.sqrt(s1 * s1 + s2 * s2);
            }
            if (s > best) {
                best = s;
                // r turns from the cardinal neighbour towards the diagonal one
                angle = wrap(a == cardinal ? angle(a) + r : angle(a) + QUARTER - r);
            }
        }
        if (angle == angle) return angle;
        return d8 < 0 ? Double.NaN : angle(d8);
    }

    /** An angle in [0, 2π). */
    public static double wrap(double a) {
        double t = a % (2 * Math.PI);
        return t < 0 ? t + 2 * Math.PI : t;
    }

    /**
     * How D-infinity shares a column's flow between the two neighbours its angle lies between
     * (Tarboton 1997): writes the lower direction, the upper direction and the lower one's share.
     */
    public static void dinfShare(double angle, int[] dirs, double[] lowerShare) {
        double a = wrap(angle);
        int lower = (int) Math.floor(a / QUARTER) & 7;
        double r = a - lower * QUARTER;
        dirs[0] = lower;
        dirs[1] = lower + 1 & 7;
        lowerShare[0] = 1 - r / QUARTER;
    }
}
