package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.visual.PaletteOverlay;
import me.alex4386.typhon.core.visual.PaletteSection;
import me.alex4386.typhon.fabric.TyphonBlocks;
import me.alex4386.typhon.fabric.TyphonMod;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Shows the mod's blocks where a server in vanilla-compatibility mode (or a Paper server) holds a
 * vanilla stand-in: the client's own level gets the mod block in place of the stand-in, so the
 * renderer, whichever it is (vanilla or Sodium), just draws what the level holds. Nothing is
 * mixed into meshing. Swapped when a section's {@code PALETTE} arrives, when a chunk arrives, and
 * on each block the server sends ({@code ClientLevelMixin}). Mining, drops and collision stay with
 * the server; each mod block that is swapped in has the properties of its stand-in, so the client
 * predicts the same. Client thread only.
 */
public final class ClientPalette {
    private ClientPalette() {}

    /**
     * What the server sent, by section; ids resolve to this client's blocks (none for a block it
     * lacks, or a mod block that does not mine as its stand-in: {@link TyphonBlocks#minesAsStandIn}).
     */
    static final PaletteOverlay<Block> overlay = new PaletteOverlay<>(id -> id.startsWith(TyphonMod.MOD_ID + ":") && !TyphonBlocks.minesAsStandIn(id)
            ? null : BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id)).orElse(null));
    /** Blocks set by a swap since the client started, for the debug overlay. */
    static long swaps;
    /**
     * The level the overlay is for. Sections are at that level's coordinates: a new level (another
     * dimension, a respawn) clears it before its first chunk is swapped, even where that chunk is
     * handled before the client's next tick.
     */
    private static ClientLevel overlayLevel;

    /** Clears the overlay where it was for another level than {@code level}. */
    private static void keepFor(ClientLevel level) {
        if (level == overlayLevel) return;
        overlay.clear();
        overlayLevel = level;
    }

    /** A section's stand-ins arrived: its loaded blocks are swapped now, the rest when their chunk arrives. */
    static void received(ClientLevel level, PaletteSection section) {
        if (level == null) return; // between levels: the server sends the sections again for the new one
        keepFor(level);
        PaletteSection before = overlay.put(section);
        int sx = Keys.sectionX(section.sectionKey()), sy = Keys.sectionY(section.sectionKey()), sz = Keys.sectionZ(section.sectionKey());
        if (!(level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) return;
        apply(level, chunk, sy, before, section.entries().isEmpty() ? null : section);
    }

    /** A chunk arrived from the server (first time, or sent again): its stand-ins are swapped before it is drawn. */
    static void chunkLoaded(ClientLevel level, LevelChunk chunk) {
        keepFor(level);
        if (overlay.size() == 0) return;
        int cx = chunk.getPos().x(), cz = chunk.getPos().z();
        for (int i = 0; i < chunk.getSectionsCount(); i++) {
            int sy = chunk.getSectionYFromSectionIndex(i);
            PaletteSection section = overlay.section(Keys.section(cx, sy, cz));
            if (section != null) apply(level, chunk, sy, null, section);
        }
    }

    /** Forgets every section: the client left the server or the dimension. */
    static void clear() {
        overlay.clear();
        overlayLevel = null;
    }

    /** What the client shows for a block the server sent to {@code level}: the mod block where an entry says so. */
    public static BlockState shown(ClientLevel level, BlockPos pos, BlockState state) {
        keepFor(level);
        if (overlay.size() == 0) return state;
        Block shown = overlay.shown(pos.getX(), pos.getY(), pos.getZ(), state.getBlock());
        return shown == state.getBlock() ? state : convert(state, shown);
    }

    private static void apply(ClientLevel level, LevelChunk chunk, int sy, PaletteSection before, PaletteSection after) {
        int index = chunk.getSectionIndexFromSectionY(sy);
        if (index < 0 || index >= chunk.getSectionsCount()) return;
        LevelChunkSection section = chunk.getSection(index);
        if (section.hasOnlyAir()) return;
        int x0 = chunk.getPos().x() << 4, y0 = sy << 4, z0 = chunk.getPos().z() << 4;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int changed = 0;
        for (int local = 0; local < 4096; local++) {
            if ((before == null || before.index(local) == 0) && (after == null || after.index(local) == 0)) continue;
            BlockState state = section.getBlockState(Keys.localX(local), Keys.localY(local), Keys.localZ(local));
            Block to = overlay.swap(state.getBlock(), before, after, local);
            if (to == null) continue;
            // through the chunk: light and heightmaps follow; no neighbour updates, the server sends those
            chunk.setBlockState(pos.set(x0 + Keys.localX(local), y0 + Keys.localY(local), z0 + Keys.localZ(local)), convert(state, to), 0);
            changed++;
        }
        if (changed == 0) return;
        swaps += changed;
        // the section is drawn again: the public hook the vanilla renderer and Sodium both follow
        level.setSectionRangeDirty(chunk.getPos().x(), sy, chunk.getPos().z(), chunk.getPos().x(), sy, chunk.getPos().z());
    }

    /** The default state of {@code to} with every property it shares with {@code from} (a pillar's axis). */
    static BlockState convert(BlockState from, Block to) {
        BlockState out = to.defaultBlockState();
        for (Property<?> property : from.getProperties()) out = copy(from, out, property);
        return out;
    }

    private static <T extends Comparable<T>> BlockState copy(BlockState from, BlockState to, Property<T> property) {
        return to.hasProperty(property) ? to.setValue(property, from.getValue(property)) : to;
    }
}
