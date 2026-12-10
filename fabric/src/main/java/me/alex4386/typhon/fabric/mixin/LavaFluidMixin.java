package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.TyphonMod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Water does not flow into the place of lava of a volcano's lava field. Vanilla lets it, and only never
 * gets there because the lava turns to stone first, which {@link LiquidBlockMixin} takes away.
 * shortcut: water poured on the field stands beside it and does not quench it; the field knows only the
 * water that stood in a column when lava reached it.
 */
@Mixin(LavaFluid.class)
abstract class LavaFluidMixin {
    @Inject(method = "canBeReplacedWith", at = @At("HEAD"), cancellable = true)
    private void typhon$holdFieldLava(FluidState state, BlockGetter level, BlockPos pos, Fluid fluid, Direction direction,
            CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && TyphonMod.holdsLava(server, pos)) cir.setReturnValue(false);
    }
}
