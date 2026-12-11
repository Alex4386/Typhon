package net.minecraft.commands;

import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * A stand-in for Minecraft's {@code Commands}, as far as {@code PaperRemote.ownersLevel} asks it by
 * reflection: a command source here is anything that says its permission level.
 */
public final class Commands {
    public static final Integer LEVEL_OWNERS = 4;

    private Commands() {}

    public static Predicate<Object> hasPermission(Integer level) {
        return source -> source instanceof IntSupplier s && s.getAsInt() >= level;
    }
}
