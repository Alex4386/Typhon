package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import me.alex4386.typhon.core.physics.TephraFall;

/**
 * A sparse, adaptive raster of fallen tephra in block coordinates: tiles of {@value #TILE} × {@value #TILE}
 * block columns, each split into {@value #SIDE} × {@value #SIDE} cells of {@value #CELL} × {@value #CELL}
 * (160 m and 640 m at 10 m a block). A tile keeps a coarse value per channel, spread evenly over its
 * cells, and fine values per cell only where something fine landed: a Gaussian as wide as a tile or
 * wider is integrated per tile, a narrower one per cell (products plan P6: fine near the vent, coarse
 * far out, refined where the gradient is large; a Gaussian's gradient goes as 1/σ).
 *
 * <p>Channels hold amounts that add (kg, kg·wt%, m³). Gaussians are integrated over each tile or cell
 * exactly (products of error-function differences), so a raster holds exactly the mass it was given
 * inside its domain, to rounding.
 *
 * <p>Not thread-safe: one thread at a time.
 */
public final class AshRaster {
    /** Blocks per cell and per tile, as shifts and lengths; cells per tile side and per tile. */
    public static final int CELL_SHIFT = 4, CELL = 1 << CELL_SHIFT, TILE_SHIFT = 6, TILE = 1 << TILE_SHIFT, SIDE = TILE / CELL,
            CELLS = SIDE * SIDE;
    /**
     * Standard deviations a Gaussian is followed to on each side before its tails fold into the last
     * tile or cell (a numerical bound: beyond 6σ is 1e-9 of the mass, and it stays in the raster).
     */
    static final double REACH_SIGMAS = 6;

    /** One tile: a coarse value per channel, and fine values per channel and cell (cell = z·SIDE + x), or null. */
    public static final class Tile {
        public final double[] coarse;
        public double[] cells;

        Tile(int channels) {
            coarse = new double[channels];
        }

        Tile(double[] coarse, double[] cells) {
            this.coarse = coarse;
            this.cells = cells;
        }

        /** Amount of a channel in a cell (0 to {@link #CELLS} − 1). */
        public double cell(int channel, int cell) {
            double v = coarse[channel] / CELLS;
            return cells == null ? v : v + cells[channel * CELLS + cell];
        }

        /** Amount of a channel in the whole tile. */
        public double total(int channel) {
            double v = coarse[channel];
            if (cells != null) for (int c = 0; c < CELLS; c++) v += cells[channel * CELLS + c];
            return v;
        }

        double[] cells(int channels) {
            if (cells == null) cells = new double[channels * CELLS];
            return cells;
        }

        Tile copy() {
            return new Tile(coarse.clone(), cells == null ? null : cells.clone());
        }
    }

    public final int channels;
    /** Tiles by key, in the order they were made: iteration is the same on every run. */
    final Long2ObjectLinkedOpenHashMap<Tile> tiles = new Long2ObjectLinkedOpenHashMap<>();

    public AshRaster(int channels) {
        this.channels = channels;
    }

    public static long key(int tx, int tz) {
        return (long) tx << 32 | tz & 0xFFFFFFFFL;
    }

    public static int tileX(long key) {
        return (int) (key >> 32);
    }

    public static int tileZ(long key) {
        return (int) key;
    }

    public Tile tile(long key) {
        return tiles.get(key);
    }

    Tile tile(long key, boolean create) {
        Tile t = tiles.get(key);
        if (t == null && create) tiles.put(key, t = new Tile(channels));
        return t;
    }

    public int size() {
        return tiles.size();
    }

    public long[] keys() {
        return tiles.keySet().toLongArray();
    }

    /** Amount of a channel in the cell holding block column x, z. */
    public double cell(int channel, int x, int z) {
        Tile t = tiles.get(key(x >> TILE_SHIFT, z >> TILE_SHIFT));
        return t == null ? 0 : t.cell(channel, (z >> CELL_SHIFT & SIDE - 1) * SIDE + (x >> CELL_SHIFT & SIDE - 1));
    }

    /** Amount of a channel in the whole raster. */
    public double total(int channel) {
        double sum = 0;
        for (Tile t : tiles.values()) sum += t.total(channel);
        return sum;
    }

    /** Bytes held, about: for the benchmark. */
    public long bytes() {
        long b = 0;
        for (Tile t : tiles.values()) b += 48 + 8L * t.coarse.length + (t.cells == null ? 0 : 16 + 8L * t.cells.length);
        return b;
    }

    /** Takes a tile out of the raster: null if there is none. */
    public Tile remove(long key) {
        return tiles.remove(key);
    }

    /** Adds a tile (same channels; null adds nothing) at a key. */
    public void add(long key, Tile from) {
        if (from == null) return;
        Tile to = tiles.get(key);
        if (to == null) {
            tiles.put(key, from);
            return;
        }
        for (int c = 0; c < channels; c++) to.coarse[c] += from.coarse[c];
        if (from.cells != null) {
            double[] cells = to.cells(channels);
            for (int i = 0; i < cells.length; i++) cells[i] += from.cells[i];
        }
    }

    /** Adds every tile of {@code other} (same channels) times {@code factor} into this raster. */
    public void add(AshRaster other, double factor) {
        for (var e : other.tiles.long2ObjectEntrySet()) {
            Tile from = e.getValue(), to = tile(e.getLongKey(), true);
            for (int c = 0; c < channels; c++) to.coarse[c] += from.coarse[c] * factor;
            if (from.cells != null) {
                double[] cells = to.cells(channels);
                for (int i = 0; i < cells.length; i++) cells[i] += from.cells[i] * factor;
            }
        }
    }

    // ---- Gaussians ----

    /** Scratch for {@link #gaussian}: one per thread. */
    public static final class Scratch {
        double[] fx = new double[64], fz = new double[64];
        int x0, z0, nx, nz;

        double[] grow(double[] a, int n) {
            return a.length >= n ? a : new double[Math.max(n, 2 * a.length)];
        }
    }

    /**
     * Adds a 2-D Gaussian of mass {@code massKg} to a channel: centred on (cx, cz) in block coordinates
     * (block x spans [x, x + 1)), σ blocks wide per axis, integrated over the tiles from {@code tx0, tz0}
     * to {@code tx1, tz1} (the domain, inclusive). The tails past {@link #REACH_SIGMAS} fold into the last
     * tile or cell inside the domain; what lies outside the domain is not added.
     *
     * @return the mass added (the rest lies outside the domain)
     */
    public double gaussian(int channel, double massKg, double cx, double cz, double sigma, int tx0, int tz0, int tx1, int tz1, Scratch s) {
        return gaussian(channel, massKg, cx, cz, sigma, tx0, tz0, tx1, tz1, s, 0);
    }

    /** {@link #gaussian}, leaving out every tile or cell that would get less than {@code minKg}: no tile is made for a trace. */
    public double gaussian(int channel, double massKg, double cx, double cz, double sigma, int tx0, int tz0, int tx1, int tz1, Scratch s,
                           double minKg) {
        if (!(massKg > 0)) return 0;
        sigma = Math.max(sigma, 1e-6);
        boolean coarse = sigma >= TILE;
        int size = coarse ? TILE : CELL;
        int lo0 = coarse ? tx0 : tx0 * SIDE, hi0 = coarse ? tx1 : tx1 * SIDE + SIDE - 1;
        int lo1 = coarse ? tz0 : tz0 * SIDE, hi1 = coarse ? tz1 : tz1 * SIDE + SIDE - 1;
        if (!axis(cx, sigma, lo0, hi0, size, s, true) || !axis(cz, sigma, lo1, hi1, size, s, false)) return 0;
        double added = 0;
        for (int j = 0; j < s.nz; j++) {
            double mz = massKg * s.fz[j];
            if (mz == 0) continue;
            int uz = s.z0 + j;
            for (int i = 0; i < s.nx; i++) {
                double m = mz * s.fx[i];
                if (m == 0 || m < minKg) continue;
                int ux = s.x0 + i;
                if (coarse) {
                    tile(key(ux, uz), true).coarse[channel] += m;
                } else {
                    Tile t = tile(key(ux >> 2, uz >> 2), true);
                    t.cells(channels)[channel * CELLS + (uz & SIDE - 1) * SIDE + (ux & SIDE - 1)] += m;
                }
                added += m;
            }
        }
        return added;
    }

    /**
     * One axis's shares: units {@code lo..hi} of {@code size} blocks, clipped to the Gaussian's reach.
     * A clipped side folds its tail into the last unit; a side at the domain's edge leaves it out.
     */
    private static boolean axis(double c, double sigma, int lo, int hi, int size, Scratch s, boolean x) {
        int u0 = (int) Math.max(lo, Math.floor((c - REACH_SIGMAS * sigma) / size));
        int u1 = (int) Math.min(hi, Math.floor((c + REACH_SIGMAS * sigma) / size));
        if (u0 > u1) return false;
        int n = u1 - u0 + 1;
        double[] f = x ? (s.fx = s.grow(s.fx, n)) : (s.fz = s.grow(s.fz, n));
        double prev = u0 > lo ? 0 : TephraFall.normalCdf(((double) u0 * size - c) / sigma);
        for (int i = 0; i < n; i++) {
            int u = u0 + i;
            double next = u == u1 && u1 < hi ? 1 : TephraFall.normalCdf(((double) (u + 1) * size - c) / sigma);
            f[i] = Math.max(0, next - prev);
            prev = Math.max(prev, next);
        }
        if (x) {
            s.x0 = u0;
            s.nx = n;
        } else {
            s.z0 = u0;
            s.nz = n;
        }
        return true;
    }
}
