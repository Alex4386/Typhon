package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricPlacedBlocks;
import me.alex4386.typhon.fabric.TyphonMod;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every block change of a loaded chunk reaches the world's cached reads, whoever made it: a player,
 * a piston, fire, another mod. This is the one place all of them pass through. The record of
 * placed blocks hears of them here too.
 */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void typhon$blockChanged(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
        // null: the block already was that state
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (cir.getReturnValue() != null && chunk.getLevel() instanceof ServerLevel level) {
            FabricPlacedBlocks.changed(chunk, pos.getX(), pos.getY(), pos.getZ(), cir.getReturnValue(), state);
            TyphonMod.blockChanged(level, pos.getX(), pos.getY(), pos.getZ());
        }
    }
}
