package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.TyphonMod;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lava of a volcano's lava field moves only where the field moves it: its vanilla fluid tick does nothing. */
@Mixin(FlowingFluid.class)
abstract class FlowingFluidMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void typhon$holdFieldLava(ServerLevel level, BlockPos pos, BlockState blockState, FluidState fluidState,
            CallbackInfo ci) {
        if (fluidState.is(FluidTags.LAVA) && TyphonMod.holdsLava(level, pos)) ci.cancel();
    }
}
