package me.alex4386.typhon.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.alex4386.typhon.fabric.FabricAsh;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A block of {@code palette.cells} that falls (ash) takes its entry along and books it where it
 * lands; on its way it is not stopped by water as concrete powder is, so it sinks like sand. See
 * {@link FabricAsh}.
 */
@Mixin(FallingBlockEntity.class)
abstract class FallingBlockEntityMixin {
    @Inject(method = "fall", at = @At("HEAD"))
    private static void typhon$falls(Level level, BlockPos pos, BlockState state, CallbackInfoReturnable<FallingBlockEntity> cir) {
        if (level instanceof ServerLevel server) FabricAsh.falls(server, pos, state);
    }

    @Inject(method = "fall", at = @At("RETURN"))
    private static void typhon$fell(Level level, BlockPos pos, BlockState state, CallbackInfoReturnable<FallingBlockEntity> cir) {
        if (level instanceof ServerLevel) FabricAsh.fell(cir.getReturnValue());
    }

    @WrapOperation(method = "tick", constant = @Constant(classValue = ConcretePowderBlock.class))
    private boolean typhon$ashSinks(Object block, Operation<Boolean> original) {
        return original.call(block) && !FabricAsh.carriesEntry((FallingBlockEntity) (Object) this);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/Level;setBlockAndUpdate(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean typhon$land(Level level, BlockPos pos, BlockState state, Operation<Boolean> original) {
        FallingBlockEntity self = (FallingBlockEntity) (Object) this;
        if (!(level instanceof ServerLevel server) || !FabricAsh.carriesEntry(self)) return original.call(level, pos, state);
        return FabricAsh.land(server, pos, state, self, () -> original.call(level, pos, state));
    }
}
