package me.alex4386.typhon.remote;

import java.util.UUID;

/**
 * Who ran {@code /typhon web}: a player or the console (also over RCON). A session opened with the
 * link acts for this invoker. A player's session checks the player's permissions live and acts only
 * while they are online; it ends when they leave ({@link Remote#left}). Nothing is snapshotted.
 *
 * @param name   shown in {@code /typhon web list}
 * @param player the player's uuid, or null for the console (and a standalone runner)
 */
public record Invoker(String name, UUID player) {
    public static Invoker console(String name) {
        return new Invoker(name, null);
    }

    public static Invoker player(String name, UUID player) {
        if (player == null) throw new IllegalArgumentException("a player invoker needs a uuid");
        return new Invoker(name, player);
    }

    public boolean console() {
        return player == null;
    }

    /** Whether {@code other} may see and revoke this invoker's links and sessions: the same player, or the console. */
    public boolean ownedBy(Invoker other) {
        return other.console() || (player != null && player.equals(other.player));
    }
}
