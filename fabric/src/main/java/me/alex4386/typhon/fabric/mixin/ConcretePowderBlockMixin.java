package me.alex4386.typhon.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.alex4386.typhon.fabric.FabricAsh;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Ash Typhon placed as concrete powder does not set to concrete in water: on landing, and when water
 * comes next to it. The water checks still run first, so a dry block costs nothing more. Placing
 * powder by hand is a new block with no entry and is left alone. See {@link FabricAsh}.
 */
@Mixin(ConcretePowderBlock.class)
abstract class ConcretePowderBlockMixin {
    @WrapOperation(method = "onLand", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/ConcretePowderBlock;shouldSolidify(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean typhon$ashStaysOnLanding(BlockGetter level, BlockPos pos, BlockState replaced, Operation<Boolean> original) {
        return original.call(level, pos, replaced) && !FabricAsh.placedHere(level, pos);
    }

    @WrapOperation(method = "updateShape", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/ConcretePowderBlock;touchesLiquid(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean typhon$ashStaysByWater(BlockGetter level, BlockPos pos, Operation<Boolean> original) {
        return original.call(level, pos) && !FabricAsh.placedHere(level, pos);
    }
}
