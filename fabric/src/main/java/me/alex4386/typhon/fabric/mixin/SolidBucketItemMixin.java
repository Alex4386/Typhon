package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricEffects;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Powder snow poured onto ground hotter than boiling melts and boils away. */
@Mixin(SolidBucketItem.class)
abstract class SolidBucketItemMixin {
    @Inject(method = "emptyContents", at = @At("HEAD"), cancellable = true)
    private void typhon$boilAway(LivingEntity user, Level level, BlockPos pos, BlockHitResult hit, CallbackInfoReturnable<Boolean> cir) {
        if (level instanceof ServerLevel server && ((SolidBucketItem) (Object) this).getBlock() == Blocks.POWDER_SNOW
                && FabricEffects.boilsAway(server, pos)) cir.setReturnValue(true);
    }
}
