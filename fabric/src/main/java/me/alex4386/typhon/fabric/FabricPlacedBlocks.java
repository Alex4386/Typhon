package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.PlacedBlocks;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.Arrays;

/**
 * The record of blocks players placed ({@link PlacedBlocks}), kept with each chunk as a persistent
 * Fabric API data attachment and read through {@code HostWorld.built}. Every block a player's
 * placement sets is marked (both halves of a door, a bed); a block that turns into another block
 * by anything else is cleared (a break, fire, an explosion, a piston, Typhon's own writes). Server
 * thread only.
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

    /** A placement that never returned (it threw) does not mark what comes after it: once per tick. */
    static void tickEnds() {
        placing = 0;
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
    }

    /**
     * A block of a loaded chunk changed (LevelChunkMixin). A new block set during a player's placement
     * is the player's; a block that became another block otherwise is not. A change of state alone (a
     * door opens, a fence joins its neighbour) keeps the mark.
     */
    public static void changed(LevelChunk chunk, int x, int y, int z, BlockState before, BlockState after) {
        if (before.getBlock() == after.getBlock()) return;
        if (placing > 0 && !after.isAir()) set(chunk, x, y, z, true);
        else if (chunk.hasAttached(TYPE)) set(chunk, x, y, z, false);
    }
}
