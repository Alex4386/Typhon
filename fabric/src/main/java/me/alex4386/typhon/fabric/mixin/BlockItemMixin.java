package me.alex4386.typhon.fabric.mixin;

import me.alex4386.typhon.fabric.FabricPlacedBlocks;

import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A player's placement on the server: the blocks it sets are recorded as placed (FabricPlacedBlocks). */
@Mixin(BlockItem.class)
abstract class BlockItemMixin {
    @Inject(method = "place", at = @At("HEAD"))
    private void typhon$placeBegins(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getPlayer() != null && !context.getLevel().isClientSide()) FabricPlacedBlocks.placeBegins();
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void typhon$placeEnds(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getPlayer() != null && !context.getLevel().isClientSide()) FabricPlacedBlocks.placeEnds();
    }
}
