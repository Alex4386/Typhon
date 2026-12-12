package me.alex4386.typhon.core.command;

import java.util.UUID;

/**
 * Who runs a command: a player, the console or a remote client (the web app). Hosts wrap their own sources in it.
 * Only a player has a position and a look target; commands that act at a position take
 * {@code at <x> <y> <z> [world]} from everyone else.
 */
public interface Sender {
    String name();

    boolean has(Permission permission);

    /** The player's uuid, or null for the console and remote clients. */
    UUID player();

    /** The world the sender is in, or null. */
    String world();

    double x();

    double y();

    double z();

    /** Yaw in degrees as Minecraft has it (0 = south, 90 = west). */
    float yaw();

    /** The block the player looks at within {@code reach} blocks ({x, y, z}), or null. */
    int[] lookTarget(int reach);

    /** Whether the sender has a position in a world (a player). */
    default boolean placed() {
        return player() != null && world() != null;
    }

    /**
     * Tells the sender a line later, when work a command started has ended (a report written, a
     * site found). Any thread may call it. Default: nothing (the sender is gone or cannot be told).
     */
    default void tell(String line) {}
}
