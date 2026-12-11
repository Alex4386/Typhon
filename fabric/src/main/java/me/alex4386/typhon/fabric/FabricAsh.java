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

    /** A block began to fall from {@code pos} ({@code state}: what it was): its entry goes onto the falling block. */
    public static void fell(ServerLevel level, BlockPos pos, BlockState state, FallingBlockEntity falling) {
        WorldRuntime runtime = runtime(level);
        if (runtime == null || falling == null || runtime.cells.expectedId(pos.getX(), pos.getY(), pos.getZ()) < 0) return;
        synchronized (runtime) {
            PaletteCells.Cell cell = runtime.cells.take(pos.getX(), pos.getY(), pos.getZ());
            runtime.cells.publish();
            if (cell != null && cell.idNumber == FabricWorld.paletteId(state)) falling.setAttached(ENTRY, cell.name());
        }
    }

    /**
     * A falling block with an entry lands at {@code pos} as {@code state}: the entry is booked there
     * first, so the hardening check of the landing finds it. Answers what the set answered; a set that
     * failed (the block drops as an item) takes the booking back.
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
        if (!placed) {
            synchronized (runtime) {
                runtime.cells.drop(pos.getX(), pos.getY(), pos.getZ());
                runtime.cells.publish();
            }
        }
        return placed;
    }
}
