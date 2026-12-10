package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.TyphonMod;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Water beside lava of a volcano's lava field does not turn it to obsidian or cobblestone, and does not
 * schedule its fluid tick: the field quenches its lava itself.
 */
@Mixin(LiquidBlock.class)
abstract class LiquidBlockMixin {
    @Inject(method = "shouldSpreadLiquid", at = @At("HEAD"), cancellable = true)
    private void typhon$holdFieldLava(Level level, BlockPos pos, BlockState state, CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && state.getFluidState().is(FluidTags.LAVA)
                && TyphonMod.holdsLava(server, pos)) {
            cir.setReturnValue(false);
        }
    }
}
