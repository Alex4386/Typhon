package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricEffects;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** No snow and no ice form on ground above freezing. */
@Mixin(Biome.class)
abstract class BiomeMixin {
    @Inject(method = "shouldSnow", at = @At("HEAD"), cancellable = true)
    private void typhon$noSnow(LevelReader level, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && !FabricEffects.freezes(server, pos)) cir.setReturnValue(false);
    }

    @Inject(method = "shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Z", at = @At("HEAD"), cancellable = true)
    private void typhon$noIce(LevelReader level, BlockPos pos, boolean checkNeighbors, CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && !FabricEffects.freezes(server, pos)) cir.setReturnValue(false);
    }
}
