package me.alex4386.typhon.core.testing;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

/**
 * A world in memory that implements the new {@link HostWorld} methods itself: sections can be
 * unloaded one by one, columns protected, and the vertical range may be unknown.
 */
public class TestWorld implements HostWorld {
    private static final BlockKind[] KINDS = BlockKind.values();

    public int minY = -64, maxY = 320, seaLevel = 63;
    /** What a probe without a hint starts from when there is no maxY. */
    public int knownTop = 320;
    private final Long2ObjectOpenHashMap<byte[]> sections = new Long2ObjectOpenHashMap<>();
    public final LongOpenHashSet unloaded = new LongOpenHashSet();
    /** Protected columns (Keys.column). */
    public final LongOpenHashSet closed = new LongOpenHashSet();
    public int probeCalls, probedColumns, kindCalls, loadedCalls;
    /** What {@link #weather} answers, and how often it was asked. */
    public me.alex4386.typhon.core.platform.Weather weather = me.alex4386.typhon.core.platform.Weather.CLEAR;
    public int weatherCalls;

    @Override
    public me.alex4386.typhon.core.platform.Weather weather() {
        weatherCalls++;
        return weather;
    }

    @Override
    public int minY() {
        return minY;
    }

    @Override
    public int maxY() {
        return maxY;
    }

    @Override
    public int seaLevel() {
        return seaLevel;
    }

    @Override
    public BlockKind kind(int x, int y, int z) {
        kindCalls++;
        byte[] section = sections.get(Keys.sectionOf(x, y, z));
        return section == null ? BlockKind.AIR : KINDS[section[Keys.local(x, y, z)]];
    }

    public void set(int x, int y, int z, BlockKind kind) {
        long key = Keys.sectionOf(x, y, z);
        byte[] section = sections.get(key);
        if (section == null) {
            if (kind == BlockKind.AIR) return;
            sections.put(key, section = new byte[4096]);
        }
        section[Keys.local(x, y, z)] = (byte) kind.ordinal();
    }

    /** Fills [y0, y1] of a column. */
    public void fill(int x, int z, int y0, int y1, BlockKind kind) {
        for (int y = y0; y <= y1; y++) set(x, y, z, kind);
    }

    /** Rock from {@code bottom} up to {@code top} on every column of [x0, x1] × [z0, z1]. */
    public void ground(int x0, int z0, int x1, int z1, int bottom, int top) {
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) fill(x, z, bottom, top, BlockKind.ROCK);
    }

    public void unload(int sx, int sy, int sz) {
        unloaded.add(Keys.section(sx, sy, sz));
    }

    public void load(int sx, int sy, int sz) {
        unloaded.remove(Keys.section(sx, sy, sz));
    }

    /** Where the store goes; null keeps the world in memory. */
    public java.nio.file.Path saveDirectory;

    @Override
    public java.nio.file.Path saveDirectory() {
        return saveDirectory;
    }

    public void place(int x, int y, int z, BlockKind kind) {
        set(x, y, z, kind);
    }

    // ---- the record of placed blocks, as a host keeps it with each chunk ----

    /** Each loaded chunk's record (Keys.column of the chunk), and the saved form of unloaded ones. */
    /** Blocks of thin cover a deposit buries (grass, flowers, a snow layer), whatever kind they read as. */
    public final java.util.Set<me.alex4386.typhon.core.platform.BlockPos> thin = new java.util.HashSet<>();

    @Override
    public boolean buriable(int x, int y, int z) {
        BlockKind kind = kind(x, y, z);
        return kind == BlockKind.AIR || kind == BlockKind.WATER
                || thin.contains(new me.alex4386.typhon.core.platform.BlockPos(x, y, z)) && !built(x, y, z);
    }

    public final Long2ObjectOpenHashMap<me.alex4386.typhon.core.platform.PlacedBlocks> builds = new Long2ObjectOpenHashMap<>();
    public final Long2ObjectOpenHashMap<long[]> savedBuilds = new Long2ObjectOpenHashMap<>();
    public int builtReads;

    /** A player places a block: it is set and marked. */
    public void build(int x, int y, int z, BlockKind kind) {
        set(x, y, z, kind);
        builds.computeIfAbsent(Keys.column(x >> 4, z >> 4), k -> new me.alex4386.typhon.core.platform.PlacedBlocks()).set(x, y, z, true);
    }

    /** A player breaks a block: air, and its mark cleared. */
    public void breakBlock(int x, int y, int z) {
        set(x, y, z, BlockKind.AIR);
        unmark(x, y, z);
    }

    private void unmark(int x, int y, int z) {
        var record = builds.get(Keys.column(x >> 4, z >> 4));
        if (record != null) record.set(x, y, z, false);
    }

    /** The chunk unloads: its sections, and its record goes to the chunk's saved data. */
    public void unloadChunk(int cx, int cz) {
        for (int sy = (minY == UNKNOWN ? -4 : minY >> 4); sy < (maxY == UNKNOWN ? 20 : maxY >> 4); sy++) unload(cx, sy, cz);
        var record = builds.remove(Keys.column(cx, cz));
        if (record != null) savedBuilds.put(Keys.column(cx, cz), record.encode());
    }

    /** The chunk loads again, its record read back from its saved data. */
    public void loadChunk(int cx, int cz) {
        for (int sy = (minY == UNKNOWN ? -4 : minY >> 4); sy < (maxY == UNKNOWN ? 20 : maxY >> 4); sy++) load(cx, sy, cz);
        long[] saved = savedBuilds.remove(Keys.column(cx, cz));
        if (saved != null) builds.put(Keys.column(cx, cz), me.alex4386.typhon.core.platform.PlacedBlocks.decode(saved));
    }

    @Override
    public boolean built(int x, int y, int z) {
        if (!loaded(x >> 4, y >> 4, z >> 4)) return false;
        var record = builds.get(Keys.column(x >> 4, z >> 4));
        return record != null && record.get(x, y, z);
    }

    @Override
    public boolean readBuilt(int sx, int sy, int sz, long[] mask) {
        if (!loaded(sx, sy, sz)) return false;
        builtReads++;
        var record = builds.get(Keys.column(sx, sz));
        return record != null && record.read(sy, mask);
    }

    /** The axis each block was last placed with, where it was not {@link #AXIS_Y}. */
    public final java.util.Map<me.alex4386.typhon.core.platform.BlockPos, Byte> axes = new java.util.HashMap<>();

    /** The silica class each block was last placed with, where it was not {@code NONE}. */
    public final java.util.Map<me.alex4386.typhon.core.platform.BlockPos, me.alex4386.typhon.core.platform.Palette.SilicaClass> silica =
            new java.util.HashMap<>();

    @Override
    public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
        placeCalls++;
        placedBlocks += n;
        for (int i = 0; i < n; i++) {
            if (modes[i] == MODE_CONVERT && !HostWorld.ground(kind(xs[i], ys[i], zs[i]))) continue;
            set(xs[i], ys[i], zs[i], kinds[i]);
            unmark(xs[i], ys[i], zs[i]); // what core writes is no player's block
            axis(xs[i], ys[i], zs[i], axes == null ? AXIS_Y : axes[i]);
            var cls = me.alex4386.typhon.core.platform.Palette.silicaClass(silica, i);
            var at = new me.alex4386.typhon.core.platform.BlockPos(xs[i], ys[i], zs[i]);
            if (cls == me.alex4386.typhon.core.platform.Palette.SilicaClass.NONE) this.silica.remove(at);
            else this.silica.put(at, cls);
        }
    }

    protected void axis(int x, int y, int z, byte axis) {
        var at = new me.alex4386.typhon.core.platform.BlockPos(x, y, z);
        if (axis == AXIS_Y) axes.remove(at);
        else axes.put(at, axis);
    }

    /** The axis a block was placed with. */
    public byte axis(int x, int y, int z) {
        return axes.getOrDefault(new me.alex4386.typhon.core.platform.BlockPos(x, y, z), AXIS_Y);
    }

    /** Palette id numbers of single blocks, as a host that holds ids answers them; -1 (none) elsewhere. */
    public final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap paletteIds = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    {
        paletteIds.defaultReturnValue(-1);
    }

    /** Says the block holds a palette id: a stand-in the store's checks keep. */
    public void setPaletteId(int x, int y, int z, String id) {
        paletteIds.put(blockKey(x, y, z), me.alex4386.typhon.core.platform.Palette.idNumber(id));
    }

    private static long blockKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
    }

    @Override
    public int paletteId(int x, int y, int z) {
        return paletteIds.isEmpty() ? -1 : paletteIds.get(blockKey(x, y, z));
    }

    /** Alterations applied, by block ({@code Keys.section}-style packing is not needed: x, y, z as given), newest last. */
    public final java.util.ArrayList<int[]> alterations = new java.util.ArrayList<>();
    public int placeCalls, placedBlocks;

    @Override
    public void alter(int n, int[] xs, int[] ys, int[] zs, byte[] ops) {
        for (int i = 0; i < n; i++) alterations.add(new int[] {xs[i], ys[i], zs[i], ops[i]});
    }

    /** Biomes set, as {x, y, z}, and the id of the last one. */
    public final java.util.ArrayList<int[]> biomes = new java.util.ArrayList<>();
    public String biome;

    @Override
    public void setBiome(int x, int y, int z, String biomeId) {
        biomes.add(new int[] {x, y, z});
        biome = biomeId;
    }

    /** How many blocks were altered with that operation (ordinal of {@code Alteration}). */
    public int altered(int op) {
        int count = 0;
        for (int[] a : alterations) if (a[3] == op) count++;
        return count;
    }

    @Override
    public boolean loaded(int sx, int sy, int sz) {
        loadedCalls++;
        int y = sy << 4;
        if (minY != UNKNOWN && y + 15 < minY) return false;
        if (maxY != UNKNOWN && y >= maxY) return false;
        return !unloaded.contains(Keys.section(sx, sy, sz));
    }

    /** Bulk reads served, and what {@link #climate} answers (null: not known). */
    public int sectionReads;
    public float[] climate = {15f, 0.5f};

    @Override
    public boolean readSection(int sx, int sy, int sz, byte[] kinds) {
        if (!loaded(sx, sy, sz)) return false;
        sectionReads++;
        byte[] section = sections.get(Keys.section(sx, sy, sz));
        if (section == null) java.util.Arrays.fill(kinds, (byte) BlockKind.AIR.ordinal());
        else System.arraycopy(section, 0, kinds, 0, 4096);
        return true;
    }

    /** Column moves made, and refused. */
    public int shifts, shiftsRefused;

    /** Moves a column as a host does: kinds, built marks, axes, silica classes and palette ids go with their blocks. */
    @Override
    public int shiftColumn(int x, int z, int fromY, int dy) {
        int top = (maxY == UNKNOWN ? knownTop : maxY) - 1;
        while (top >= fromY && (kind(x, top, z) == BlockKind.AIR || kind(x, top, z) == BlockKind.WATER)) top--;
        int high = top + Math.max(0, dy), low = fromY + Math.min(0, dy + 1);
        if (closed.contains(Keys.column(x, z)) || top < fromY || minY != UNKNOWN && low < minY || maxY != UNKNOWN && high >= maxY) {
            shiftsRefused++;
            return UNKNOWN;
        }
        for (int sy = low >> 4; sy <= high >> 4; sy++) {
            if (!loaded(x >> 4, sy, z >> 4)) {
                shiftsRefused++;
                return UNKNOWN;
            }
        }
        if (dy > 0) {
            for (int y = top; y >= fromY; y--) copy(x, z, y, y + dy);
            for (int y = fromY + 1; y < fromY + dy; y++) copy(x, z, fromY, y);
        } else if (dy < 0) {
            int d = -dy;
            BlockKind over = kind(x, top + 1, z) == BlockKind.WATER ? BlockKind.WATER : BlockKind.AIR;
            for (int y = fromY - d + 1; y <= top - d; y++) copy(x, z, y + d, y);
            for (int y = top - d + 1; y <= top; y++) {
                set(x, y, z, over);
                unmark(x, y, z);
                axes.remove(new me.alex4386.typhon.core.platform.BlockPos(x, y, z));
                silica.remove(new me.alex4386.typhon.core.platform.BlockPos(x, y, z));
                paletteIds.remove(blockKey(x, y, z));
                thin.remove(new me.alex4386.typhon.core.platform.BlockPos(x, y, z));
            }
        }
        shifts++;
        return top;
    }

    private void copy(int x, int z, int fromY, int toY) {
        set(x, toY, z, kind(x, fromY, z));
        boolean mark = built(x, fromY, z);
        if (mark) builds.computeIfAbsent(Keys.column(x >> 4, z >> 4), k -> new me.alex4386.typhon.core.platform.PlacedBlocks()).set(x, toY, z, true);
        else unmark(x, toY, z);
        var from = new me.alex4386.typhon.core.platform.BlockPos(x, fromY, z);
        var to = new me.alex4386.typhon.core.platform.BlockPos(x, toY, z);
        Byte axis = axes.get(from);
        if (axis == null) axes.remove(to);
        else axes.put(to, axis);
        var cls = silica.get(from);
        if (cls == null) silica.remove(to);
        else silica.put(to, cls);
        int id = paletteIds.get(blockKey(x, fromY, z));
        if (id < 0) paletteIds.remove(blockKey(x, toY, z));
        else paletteIds.put(blockKey(x, toY, z), id);
        var thin = this.thin.contains(from);
        if (thin) this.thin.add(to);
        else this.thin.remove(to);
    }

    @Override
    public boolean climate(int x, int z, float[] out) {
        if (climate == null || !loaded(x >> 4, seaLevel == UNKNOWN ? 0 : seaLevel >> 4, z >> 4)) return false;
        out[0] = climate[0];
        out[1] = climate[1];
        return true;
    }

    @Override
    public boolean open(int x, int y, int z) {
        return loaded(x >> 4, y >> 4, z >> 4) && !closed.contains(Keys.column(x, z));
    }

    public int surfaceY(int x, int z) {
        for (int y = (maxY == UNKNOWN ? knownTop : maxY) - 1; y >= (minY == UNKNOWN ? -4096 : minY); y--)
            if (kind(x, y, z) != BlockKind.AIR) return y;
        return (minY == UNKNOWN ? -4096 : minY) - 1;
    }

    private static boolean solid(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, VEGETATION, OTHER, SULFUR_SPIKE -> false;
            default -> true;
        };
    }

    @Override
    public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
        probeCalls++;
        probedColumns += n;
        for (int i = 0; i < n; i++) {
            int x = xs[i], z = zs[i];
            int hint = hintY == null ? UNKNOWN : hintY[i];
            int top = hint == UNKNOWN ? (maxY == UNKNOWN ? knownTop : maxY) - 1 : hint + reach;
            int bottom = hint == UNKNOWN ? (minY == UNKNOWN ? top - 1024 : minY) : hint - reach;
            if (maxY != UNKNOWN) top = Math.min(top, maxY - 1);
            if (minY != UNKNOWN) bottom = Math.max(bottom, minY);
            state[i] = STATE_CLOSED;
            if (closed.contains(Keys.column(x, z))) continue;
            boolean gap = false; // an unloaded section above: what is over a floor found below it cannot be told
            for (int y = top; y >= bottom; y--) {
                if (!loaded(x >> 4, y >> 4, z >> 4)) {
                    gap = true;
                    y = (y >> 4 << 4); // the loop steps to the section below
                    continue;
                }
                state[i] = STATE_UNKNOWN;
                if (!solid(kind(x, y, z))) continue;
                if (gap || y == top && hint != UNKNOWN) break; // under something unknown, or the search started inside rock
                int w = 0;
                while (kind(x, y + 1 + w, z) == BlockKind.WATER) w++;
                floorY[i] = y;
                water[i] = w;
                state[i] = STATE_OPEN;
                break;
            }
        }
    }
}
