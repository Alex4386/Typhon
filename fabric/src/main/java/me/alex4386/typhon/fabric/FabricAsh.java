package me.alex4386.typhon.fabric;

import com.mojang.serialization.Codec;
import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.world.WorldRuntime;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Ash Typhon placed as concrete powder (vanilla-compatibility mode) stays powder in water (owner
 * decision 7), as on Paper: the hardening checks of {@code ConcretePowderBlock} and the water stop of
 * a falling block are skipped where {@code palette.cells} has an entry with the block's id. A block
 * that falls takes its entry along on the falling entity (a persistent Fabric data attachment) and
 * books it where it lands, before the block is set there. A fall that never lands takes the entry
 * with it. Outside the mode the mod's own {@code typhon:ash} never hardens and has no entry.
 * Server thread only.
 */
public final class FabricAsh {
    private FabricAsh() {}

    /** The store entry a falling block carries: {@link PaletteCells.Cell#name}. */
    public static final AttachmentType<String> ENTRY = AttachmentRegistry.create(
            Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, "palette_entry"), builder -> builder.persistent(Codec.STRING));

    /** Loads the class: the attachment is registered at init. */
    static void register() {}

    private static WorldRuntime runtime(Object level) {
        if (!(level instanceof ServerLevel server)) return null;
        TyphonMod.Dimension in = TyphonMod.opened(server);
        return in == null ? null : in.runtime();
    }

    /**
     * Whether the block here is one core placed and booked with this very id, so it is not to harden.
     * The published view: no lock, one probe; {@code updateShape} asks on every neighbour update.
     */
    public static boolean placedHere(BlockGetter level, BlockPos pos) {
        WorldRuntime runtime = runtime(level);
        if (runtime == null) return false;
        int expected = runtime.cells.expectedId(pos.getX(), pos.getY(), pos.getZ());
        return expected >= 0 && expected == FabricWorld.paletteId(level.getBlockState(pos));
    }

    /** Whether a falling block carries an entry: it is our ash and sinks through water like sand. */
    public static boolean carriesEntry(FallingBlockEntity falling) {
        return falling.hasAttached(ENTRY);
    }

    /** The entry taken off a block that is about to fall, until the falling block exists. Server thread only. */
    private static PaletteCells.Cell taken;

    /**
     * A block is about to fall from {@code pos} ({@code state}: what it is): its entry is taken off
     * before the block leaves, as a change of the block that core did not make drops its entry.
     */
    public static void falls(ServerLevel level, BlockPos pos, BlockState state) {
        taken = null;
        WorldRuntime runtime = runtime(level);
        if (runtime == null || runtime.cells.expectedId(pos.getX(), pos.getY(), pos.getZ()) < 0) return;
        synchronized (runtime) {
            PaletteCells.Cell cell = runtime.cells.take(pos.getX(), pos.getY(), pos.getZ());
            runtime.cells.publish();
            if (cell != null && cell.idNumber == FabricWorld.paletteId(state)) taken = cell;
        }
    }

    /** The block of {@link #falls} fell as {@code entity}: the entry goes onto it. A fall that made no entity takes the entry with it. */
    public static void fell(FallingBlockEntity entity) {
        PaletteCells.Cell cell = taken;
        taken = null;
        if (cell != null && entity != null) entity.setAttached(ENTRY, cell.name());
    }

    /**
     * A falling block with an entry lands at {@code pos} as {@code state}: the entry is booked there
     * first, so the hardening check of the landing finds it, and again after the set, which as a change
     * core did not make drops it. Answers what the set answered; a set that failed (the block drops as
     * an item) takes the booking back.
     */
    public static boolean land(ServerLevel level, BlockPos pos, BlockState state, FallingBlockEntity falling, java.util.function.BooleanSupplier set) {
        String name = falling.getAttached(ENTRY);
        WorldRuntime runtime = name == null ? null : runtime(level);
        if (runtime == null) return set.getAsBoolean();
        PaletteCells.Cell cell = PaletteCells.Cell.named(name, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        if (cell == null) return set.getAsBoolean();
        synchronized (runtime) {
            runtime.cells.book(pos.getX(), pos.getY(), pos.getZ(), cell.kind, cell.silica, cell.vanillaId);
            runtime.cells.publish();
        }
        boolean placed = set.getAsBoolean();
        falling.removeAttached(ENTRY);
        synchronized (runtime) {
            // the set is a change core did not make, which dropped the entry (unpublished): booked again
            if (placed) runtime.cells.book(pos.getX(), pos.getY(), pos.getZ(), cell.kind, cell.silica, cell.vanillaId);
            else runtime.cells.drop(pos.getX(), pos.getY(), pos.getZ());
            runtime.cells.publish();
        }
        return placed;
    }
}
