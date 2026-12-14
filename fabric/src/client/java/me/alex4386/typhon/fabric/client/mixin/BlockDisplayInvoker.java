package me.alex4386.typhon.fabric.client.mixin;

import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The block of a block display, for the client's own bomb displays ({@code ClientBombs}). */
@Mixin(Display.BlockDisplay.class)
public interface BlockDisplayInvoker {
    @Invoker("setBlockState")
    void typhon$setBlockState(BlockState state);
}
