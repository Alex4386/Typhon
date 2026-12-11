package me.alex4386.typhon.fabric.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Who started a command: a player, the server console, RCON or a command block. {@code execute as}
 * changes the entity of a source stack but not this, so /typhon web asks it who may get a link.
 */
@Mixin(CommandSourceStack.class)
public interface CommandSourceStackAccessor {
    @Accessor("source")
    CommandSource typhon$source();
}
