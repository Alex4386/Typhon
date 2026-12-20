package me.alex4386.typhon.core.testing;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

import java.util.function.IntBinaryOperator;

/**
 * Terrain given by a function, for lava tests and benchmarks: rock up to {@code floor(x, z)}, water up
 * to {@link #seaY} where that is higher, and whatever was placed since. Cheap to probe, so a benchmark
 * measures the engine and not the world.
 */
public class TerrainWorld implements HostWorld {
    /** Whether a column is closed (not loaded, or protected). */
    public interface Closed {
        boolean test(int x, int z);
    }

    private final IntBinaryOperator floor;
    public int minY = -64, maxY = 320, seaY = Integer.MIN_VALUE;
    public Closed closed = (x, z) -> false;
    private final Long2ObjectOpenHashMap<Int2ObjectOpenHashMap<BlockKind>> placed = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap top = new Long2IntOpenHashMap();
    /** Blocks written; of those, into closed columns; probe calls; rock placed as new blocks; floors turned to rock. */
    public int placeCalls, closedWrites, probeCalls, rockPlaced, converted;
    /** The axis each block was last placed with by the bulk place, where it was not {@link #AXIS_Y}. */
    public final java.util.Map<me.alex4386.typhon.core.platform.BlockPos, Byte> axes = new java.util.HashMap<>();

    public byte axis(int x, int y, int z) {
        return axes.getOrDefault(new me.alex4386.typhon.core.platform.BlockPos(x, y, z), AXIS_Y);
    }
    /** {@link #open} calls. */
    public int openCalls;

    public TerrainWorld(IntBinaryOperator floor) {
        this.floor = floor;
        top.defaultReturnValue(Integer.MIN_VALUE);
    }

    @Override public int minY() { return minY; }
    @Override public int maxY() { return maxY; }
    @Override public int seaLevel() { return 63; }
    @Override public java.nio.file.Path saveDirectory() { return null; }

    @Override
    public boolean loaded(int sx, int sy, int sz) {
        return sy << 4 < maxY && (sy << 4) + 15 >= minY;
    }

    @Override
    public boolean readSection(int sx, int sy, int sz, byte[] kinds) {
        if (!loaded(sx, sy, sz)) return false;
        for (int i = 0; i < 4096; i++)
            kinds[i] = (byte) kind((sx << 4) + Keys.localX(i), (sy << 4) + Keys.localY(i), (sz << 4) + Keys.localZ(i)).ordinal();
        return true;
    }

    /** Air temperature at the datum (°C) and downfall that {@link #climate} answers. */
    public float climateC = 15, downfall = 0.5f;

    @Override
    public boolean climate(int x, int z, float[] out) {
        out[0] = climateC;
        out[1] = downfall;
        return true;
    }

    @Override
    public boolean open(int x, int y, int z) {
        openCalls++;
        return y >= minY && y < maxY && !closed.test(x, z);
    }

    @Override
    public BlockKind kind(int x, int y, int z) {
        Int2ObjectOpenHashMap<BlockKind> column = placed.get(Keys.column(x, z));
        BlockKind kind = column == null ? null : column.get(y);
        if (kind != null) return kind;
        return y <= floor.applyAsInt(x, z) ? BlockKind.ROCK : y <= seaY ? BlockKind.WATER : BlockKind.AIR;
    }

    public void place(int x, int y, int z, BlockKind kind) {
        placeCalls++;
        if (closed.test(x, z)) closedWrites++;
        long key = Keys.column(x, z);
        placed.computeIfAbsent(key, k -> new Int2ObjectOpenHashMap<>()).put(y, kind);
        if (y > top.get(key)) top.put(key, y);
    }

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
        for (int i = 0; i < n; i++) {
            if (modes[i] == MODE_CONVERT) {
                if (!solid(kind(xs[i], ys[i], zs[i]))) {
                    placeCalls++;
                    continue;
                }
                converted++;
            } else if (solid(kinds[i]) && kinds[i] != BlockKind.MOLTEN_CRUST) {
                rockPlaced++;
            }
            place(xs[i], ys[i], zs[i], kinds[i]);
            var at = new me.alex4386.typhon.core.platform.BlockPos(xs[i], ys[i], zs[i]);
            byte axis = axes == null ? AXIS_Y : axes[i];
            if (axis == AXIS_Y) this.axes.remove(at);
            else this.axes.put(at, axis);
        }
    }

    /** Moves a column as a host does, through placed blocks; closed columns refuse. */
    @Override
    public int shiftColumn(int x, int z, int fromY, int dy) {
        if (closed.test(x, z)) return UNKNOWN;
        int high = Math.max(Math.max(floor.applyAsInt(x, z), seaY), top.get(Keys.column(x, z)));
        int t = high;
        while (t >= fromY && (kind(x, t, z) == BlockKind.AIR || kind(x, t, z) == BlockKind.WATER)) t--;
        if (t < fromY || fromY + Math.min(0, dy + 1) < minY || t + Math.max(0, dy) >= maxY) return UNKNOWN;
        long key = Keys.column(x, z);
        Int2ObjectOpenHashMap<BlockKind> column = placed.computeIfAbsent(key, k -> new Int2ObjectOpenHashMap<>());
        if (dy > 0) {
            for (int y = t; y >= fromY; y--) column.put(y + dy, kind(x, y, z));
            for (int y = fromY + 1; y < fromY + dy; y++) column.put(y, kind(x, fromY, z));
        } else if (dy < 0) {
            int d = -dy;
            BlockKind over = kind(x, t + 1, z) == BlockKind.WATER ? BlockKind.WATER : BlockKind.AIR;
            for (int y = fromY - d + 1; y <= t - d; y++) column.put(y, kind(x, y + d, z));
            for (int y = t - d + 1; y <= t; y++) column.put(y, over);
        }
        if (t + Math.max(0, dy) > top.get(key)) top.put(key, t + Math.max(0, dy));
        return t;
    }

    public int surfaceY(int x, int z) {
        int y = Math.max(floor.applyAsInt(x, z), seaY);
        for (int up = top.get(Keys.column(x, z)); up > y; up--) if (kind(x, up, z) != BlockKind.AIR) return up;
        return y;
    }

    private static boolean solid(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, VEGETATION, OTHER -> false;
            default -> true;
        };
    }

    @Override
    public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        probeCalls++;
        for (int i = 0; i < n; i++) {
            int x = xs[i], z = zs[i];
            if (closed.test(x, z)) {
                state[i] = STATE_CLOSED;
                continue;
            }
            int y = floor.applyAsInt(x, z);
            if (placed.containsKey(Keys.column(x, z))) {
                y = surfaceY(x, z);
                while (y >= minY && !HostWorld.ground(kind(x, y, z))) y--;
            }
            if (y < minY) {
                state[i] = STATE_UNKNOWN;
                continue;
            }
            int w = 0;
            while (kind(x, y + 1 + w, z) == BlockKind.WATER) w++;
            floorY[i] = y;
            water[i] = w;
            state[i] = STATE_OPEN;
        }
    }

    /** Blocks of a kind among those placed. */
    public long count(BlockKind kind) {
        long count = 0;
        for (Int2ObjectOpenHashMap<BlockKind> column : placed.values()) for (BlockKind k : column.values()) if (k == kind) count++;
        return count;
    }

    /** Height of the highest solid block of a column. */
    public int floorY(int x, int z) {
        int[] f = new int[1], w = new int[1];
        byte[] s = new byte[1];
        int calls = probeCalls;
        probe(1, new int[] {x}, new int[] {z}, null, 0, f, w, s);
        probeCalls = calls;
        return s[0] == STATE_OPEN ? f[0] : UNKNOWN;
    }
}
