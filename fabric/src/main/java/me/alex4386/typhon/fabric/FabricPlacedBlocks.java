package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.PlacedBlocks;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.Arrays;

/**
 * The record of blocks players placed ({@link PlacedBlocks}), kept with each chunk as a persistent
 * Fabric API data attachment and read through {@code HostWorld.built}. Every block a player's
 * placement sets is marked (both halves of a door, a bed); a block that turns into another block
 * by anything else is cleared (a break, fire, an explosion, a piston, Typhon's own writes). Server
 * thread only.
 *
 * <p>The top marked block of each column goes to the dimension's bomb targets (products plan P5), and its marked glass,
 * doors and masonry to its windows (products plan P13).
 */
public final class FabricPlacedBlocks {
    private FabricPlacedBlocks() {}

    static final Codec<PlacedBlocks> CODEC = Codec.LONG_STREAM.xmap(s -> PlacedBlocks.decode(s.toArray()), r -> Arrays.stream(r.encode()));

    public static final AttachmentType<PlacedBlocks> TYPE = AttachmentRegistry.create(
            Identifier.fromNamespaceAndPath("typhon", "placed_blocks"), builder -> builder.persistent(CODEC));

    /** Whether a player's placement is running now (BlockItemMixin): the blocks it sets are marked. */
    private static int placing;

    /** Registers the attachment: called once, before any world loads. */
    static void register() {
        // the static field above does it; this loads the class in time
    }

    public static void placeBegins() {
        placing++;
    }

    public static void placeEnds() {
        if (placing > 0) placing--;
    }

    /** Whether a column move is setting blocks now ({@link FabricColumnMoves}): its marks are moved by {@link #shift}, not cleared. */
    private static boolean moving;

    static void moveBegins() {
        moving = true;
    }

    static void moveEnds() {
        moving = false;
    }

    /**
     * A column moved ({@link FabricColumnMoves}) from {@code fromY} by {@code dy}, {@code top} its top before: the marks
     * move with their blocks, as {@code HostWorld.shiftColumn} moves the blocks, and the column's roof and glass are told
     * again.
     */
    static void shift(LevelChunk chunk, int x, int z, int fromY, int top, int dy) {
        PlacedBlocks record = chunk.getAttached(TYPE);
        if (record == null || record.topY(x, z) == Integer.MIN_VALUE) return; // nothing marked in the column
        boolean changed = false;
        if (dy > 0) {
            for (int y = top; y >= fromY; y--) changed |= record.set(x, y + dy, z, record.get(x, y, z));
            boolean base = record.get(x, fromY, z);
            for (int y = fromY + 1; y < fromY + dy; y++) changed |= record.set(x, y, z, base);
        } else if (dy < 0) {
            int d = -dy;
            for (int y = fromY - d + 1; y <= top - d; y++) changed |= record.set(x, y, z, record.get(x, y + d, z));
            for (int y = top - d + 1; y <= top; y++) changed |= record.set(x, y, z, false);
        }
        if (!changed) return;
        if (record.isEmpty()) chunk.removeAttached(TYPE);
        else chunk.markUnsaved();
        roof(chunk, record, x, z, false);
        if (chunk.getLevel() instanceof net.minecraft.server.level.ServerLevel level)
            REFRESH.computeIfAbsent(level, k -> new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet()).add(me.alex4386.typhon.core.platform.Keys.column(x, z));
    }

    /**
     * Columns beside a marked block that changed, whose glass is told again once the game has updated its neighbours'
     * shapes (a pane joins or leaves them after the change this hears of): by level, as {@code Keys.column}.
     */
    private static final java.util.Map<net.minecraft.server.level.ServerLevel, it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet> REFRESH =
            new java.util.IdentityHashMap<>();

    /**
     * A placement that never returned (it threw) does not mark what comes after it: once per tick. The columns waiting
     * for their glass to be told again are told, those of loaded chunks.
     */
    static void tickEnds() {
        placing = 0;
        if (REFRESH.isEmpty()) return;
        for (var e : REFRESH.entrySet()) {
            net.minecraft.server.level.ServerLevel level = e.getKey();
            for (long key : e.getValue()) {
                int x = me.alex4386.typhon.core.platform.Keys.columnX(key), z = me.alex4386.typhon.core.platform.Keys.columnZ(key);
                LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                PlacedBlocks record = chunk != null ? chunk.getAttached(TYPE) : null;
                if (record != null) glass(chunk, record, x, z);
            }
        }
        REFRESH.clear();
    }

    public static boolean get(LevelChunk chunk, int x, int y, int z) {
        PlacedBlocks record = chunk.getAttached(TYPE);
        return record != null && record.get(x, y, z);
    }

    public static boolean read(LevelChunk chunk, int sectionY, long[] mask) {
        PlacedBlocks record = chunk.getAttached(TYPE);
        return record != null && record.read(sectionY, mask);
    }

    public static void set(LevelChunk chunk, int x, int y, int z, boolean placed) {
        PlacedBlocks record = placed ? chunk.getAttachedOrCreate(TYPE, PlacedBlocks::new) : chunk.getAttached(TYPE);
        if (record == null || !record.set(x, y, z, placed)) return;
        if (record.isEmpty()) chunk.removeAttached(TYPE);
        else chunk.markUnsaved();
        roof(chunk, record, x, z, false);
        // a pane joins or leaves its neighbours: its faces and theirs change, once the game has updated their shapes (after this)
        if (chunk.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            var refresh = REFRESH.computeIfAbsent(level, k -> new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet());
            refresh.add(me.alex4386.typhon.core.platform.Keys.column(x, z));
            refresh.add(me.alex4386.typhon.core.platform.Keys.column(x + 1, z));
            refresh.add(me.alex4386.typhon.core.platform.Keys.column(x - 1, z));
            refresh.add(me.alex4386.typhon.core.platform.Keys.column(x, z + 1));
            refresh.add(me.alex4386.typhon.core.platform.Keys.column(x, z - 1));
        }
    }

    /**
     * Tells the dimension's windows (products plan P13) the marked glass, doors and masonry of a column
     * ({@code Walls.kind}): each block's y, class and the faces it shows to a flow ({@code Windows.paneFaces} by a pane's
     * connections, {@code Walls.doorFaces} by a door's facing and whether it is open).
     */
    private static void glass(LevelChunk chunk, PlacedBlocks record, int x, int z) {
        if (!(chunk.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        TyphonMod.Dimension in = TyphonMod.opened(level);
        if (in == null) return;
        int[] ys = record.marksIn(x, z);
        int[] entries = new int[ys.length];
        int n = 0;
        for (int y : ys) {
            BlockState state = chunk.getBlockState(new net.minecraft.core.BlockPos(x, y, z));
            String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
            int kind = me.alex4386.typhon.core.products.pdc.Walls.kind(id);
            if (kind < 0) continue;
            int faces = me.alex4386.typhon.core.products.pdc.Windows.ALL;
            if (kind == me.alex4386.typhon.core.products.pdc.Walls.PANE && state.hasProperty(BlockStateProperties.EAST))
                faces = me.alex4386.typhon.core.products.pdc.Windows.paneFaces(state.getValue(BlockStateProperties.EAST),
                        state.getValue(BlockStateProperties.WEST), state.getValue(BlockStateProperties.SOUTH), state.getValue(BlockStateProperties.NORTH));
            else if (kind == me.alex4386.typhon.core.products.pdc.Walls.DOOR && state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && state.hasProperty(BlockStateProperties.OPEN))
                faces = me.alex4386.typhon.core.products.pdc.Walls.doorFaces(state.getValue(BlockStateProperties.HORIZONTAL_FACING).getStepX() != 0,
                        state.getValue(BlockStateProperties.OPEN));
            entries[n++] = me.alex4386.typhon.core.products.pdc.Windows.entry(y, faces, kind);
        }
        in.runtime().windows.column(x, z, Arrays.copyOf(entries, n));
    }

    /**
     * Tells the dimension's bomb targets (products plan P5) the top marked block of a column, or that it
     * has none: its cladding by its id, and whether lava would light it.
     */
    private static void roof(LevelChunk chunk, PlacedBlocks record, int x, int z, boolean glassNow) {
        if (!(chunk.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        TyphonMod.Dimension in = TyphonMod.opened(level);
        if (in == null) return;
        int top = record.topY(x, z);
        if (top == Integer.MIN_VALUE) {
            in.runtime().bombTargets.clearRoof(x, z);
            in.runtime().windows.column(x, z, null);
            return;
        }
        if (glassNow) glass(chunk, record, x, z);
        BlockState state = chunk.getBlockState(new net.minecraft.core.BlockPos(x, top, z));
        String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        // a roof that spans: what is under it is no ground (products plan P7, the load it carries)
        boolean spans = !me.alex4386.typhon.core.platform.HostWorld.ground(FabricWorld.kind(chunk.getBlockState(new net.minecraft.core.BlockPos(x, top - 1, z))));
        in.runtime().bombTargets.roof(x, z, top, me.alex4386.typhon.core.products.BombImpact.cladding(id), state.ignitedByLava(),
                me.alex4386.typhon.core.products.BombImpact.pitched(id), spans);
    }

    /** Tells the bomb targets every marked column of a chunk that loaded. */
    static void roofs(LevelChunk chunk) {
        PlacedBlocks record = chunk.getAttached(TYPE);
        if (record == null) return;
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        record.forEachColumn((lx, lz) -> roof(chunk, record, x0 + lx, z0 + lz, true));
    }

    /**
     * A block of a loaded chunk changed (LevelChunkMixin). A new block set during a player's placement
     * is the player's; a block that became another block otherwise is not. A change of state alone (a
     * door opens, a fence joins its neighbour) keeps the mark.
     */
    public static void changed(LevelChunk chunk, int x, int y, int z, BlockState before, BlockState after) {
        if (before.getBlock() == after.getBlock() || moving) return;
        if (placing > 0 && !after.isAir()) set(chunk, x, y, z, true);
        else if (chunk.hasAttached(TYPE)) set(chunk, x, y, z, false);
    }
}
