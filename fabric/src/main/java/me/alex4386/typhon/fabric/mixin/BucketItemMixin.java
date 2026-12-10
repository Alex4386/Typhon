package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricEffects;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.BlockHitResult;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Water poured onto ground hotter than its boiling point boils away, as it does in the Nether. */
@Mixin(BucketItem.class)
abstract class BucketItemMixin {
    @Shadow @Final protected Fluid content;

    @Inject(method = "emptyContents", at = @At("HEAD"), cancellable = true)
    private void typhon$boilAway(LivingEntity user, Level level, BlockPos pos, BlockHitResult hit, CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && content.is(FluidTags.WATER) && FabricEffects.boilsAway(server, pos)) cir.setReturnValue(true);
    }
}
