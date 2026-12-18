package me.alex4386.typhon.core.terrain;

import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * What the terrain model says over a set of tiles. {@link Terrain#snapshot} gives one over the tiles
 * of a moment: the tiles are never written once published, so a solver on another thread may read
 * it without a lock while the model goes on.
 *
 * <p>Heights are in blocks (the top of the ground, the floor block's Y + 1); slopes are rise per run
 * in blocks, which is rise per run in metres wherever the ground is above the scale's datum.
 */
public class TerrainView {
    /** No column (a spill point that does not exist). */
    public static final long NONE = Long.MIN_VALUE;

    /** Unboxed: a solver looks a tile up per column (performance, not physics). */
    final Long2ObjectOpenHashMap<TerrainTile> tiles;

    TerrainView(Long2ObjectOpenHashMap<TerrainTile> tiles) {
        this.tiles = tiles;
    }

    TerrainTile tile(int x, int z) {
        return tiles.get(TerrainTile.key(x >> TerrainTile.SHIFT, z >> TerrainTile.SHIFT));
    }

    /** Whether the model holds the column. */
    public boolean holds(int x, int z) {
        return tile(x, z) != null;
    }

    /** Tiles held. */
    public int tileCount() {
        return tiles.size();
    }

    /** Top of the ground as held, NaN where not held. */
    public double heldY(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? Double.NaN : t.y[TerrainTile.index(x, z)];
    }

    /** The ground with its depressions filled to their spill level; NaN where not held. */
    public double filledY(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? Double.NaN : t.filled[TerrainTile.index(x, z)];
    }

    /** Where the column's height came from ({@link TerrainTile#EXACT} ..), or -1 where not held. */
    public int source(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? -1 : t.source[TerrainTile.index(x, z)];
    }

    /** Rise per run (Horn 1981) at block spacing; NaN where not held. */
    public double slope(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? Double.NaN : t.slope[TerrainTile.index(x, z)];
    }

    /** The direction the ground faces downhill (radians from +x towards +z); NaN where flat or not held. */
    public double aspect(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? Double.NaN : t.aspect[TerrainTile.index(x, z)];
    }

    /** D8 receiver direction 0..7 ({@link TerrainMath#DX}), {@link TerrainTile#OUTLET}, or -2 where not held. */
    public int d8(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? -2 : t.d8[TerrainTile.index(x, z)];
    }

    /** D-infinity flow angle (radians from +x towards +z); NaN at an outlet or where not held. */
    public double dinf(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? Double.NaN : t.dinf[TerrainTile.index(x, z)];
    }

    /** Columns that drain through this one by D8, itself included (multiply by a column's area for m²); 0 where not held. */
    public int area(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? 0 : t.area[TerrainTile.index(x, z)];
    }

    /** The outlet the column drains to (its watershed), as a column key; {@link #NONE} where not held. */
    public long basin(int x, int z) {
        TerrainTile t = tile(x, z);
        return t == null ? NONE : t.basin[TerrainTile.index(x, z)];
    }

    /** Whether the column lies in a depression: below the level it would hold water to. */
    public boolean depression(int x, int z) {
        TerrainTile t = tile(x, z);
        if (t == null) return false;
        int i = TerrainTile.index(x, z);
        return t.filled[i] > t.y[i];
    }

    /**
     * The column over which the depression holding (x, z) spills: down the D8 receivers of the filled
     * ground, the first column that is not under the spill level. {@link #NONE} where the column is
     * in no depression.
     */
    public long spill(int x, int z) {
        if (!depression(x, z)) return NONE;
        int cx = x, cz = z;
        for (long steps = 0, max = (long) tiles.size() * TerrainTile.CELLS; steps <= max; steps++) {
            TerrainTile t = tile(cx, cz);
            if (t == null) return NONE;
            int i = TerrainTile.index(cx, cz);
            if (!(t.filled[i] > t.y[i])) return Keys.column(cx, cz);
            int d = t.d8[i];
            if (d < 0) return NONE;
            cx += TerrainMath.DX[d];
            cz += TerrainMath.DZ[d];
        }
        return NONE;
    }

    /** The D8 receiver of a column as a column key, {@link #NONE} at an outlet or where not held. */
    public long receiver(int x, int z) {
        int d = d8(x, z);
        return d < 0 ? NONE : Keys.column(x + TerrainMath.DX[d], z + TerrainMath.DZ[d]);
    }
}
