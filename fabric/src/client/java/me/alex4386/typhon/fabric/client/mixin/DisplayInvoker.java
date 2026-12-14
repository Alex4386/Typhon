package me.alex4386.typhon.fabric.client.mixin;

import com.mojang.math.Transformation;

import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The private setters of a display entity, for the client's own bomb displays ({@code ClientBombs}). */
@Mixin(Display.class)
public interface DisplayInvoker {
    @Invoker("setTransformation")
    void typhon$setTransformation(Transformation transformation);

    @Invoker("setBrightnessOverride")
    void typhon$setBrightnessOverride(Brightness brightness);

    @Invoker("setViewRange")
    void typhon$setViewRange(float range);
}
