package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricEffects;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.NaturalSpawner;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Mobs do not spawn naturally on hot ground or in gas that sickens. */
@Mixin(NaturalSpawner.class)
abstract class NaturalSpawnerMixin {
    @Inject(method = "isValidPositionForMob", at = @At("HEAD"), cancellable = true)
    private static void typhon$keepAway(ServerLevel level, Mob mob, double distanceSqr, CallbackInfoReturnable<Boolean> cir) {
        if (!FabricEffects.spawnAllowed(level, mob)) cir.setReturnValue(false);
    }
}
