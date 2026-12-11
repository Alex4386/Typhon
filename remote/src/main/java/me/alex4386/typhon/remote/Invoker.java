package me.alex4386.typhon.remote;

import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Who ran {@code /typhon web}. A session opened with the link has this invoker's permissions.
 *
 * @param name    shown in {@code /typhon web list}
 * @param player  the player's uuid, or null for the console (and a standalone runner)
 * @param granted the permission nodes the player held when the link was made, for when they are offline;
 *                null for the console, which holds every node
 */
public record Invoker(String name, UUID player, Set<String> granted) {
    public Invoker {
        granted = granted == null ? null : Set.copyOf(granted);
    }

    public static Invoker console(String name) {
        return new Invoker(name, null, null);
    }

    public static Invoker player(String name, UUID player, Set<String> granted) {
        return new Invoker(name, player, granted == null ? Set.of() : granted);
    }

    /** A player who runs a command, with a snapshot of the nodes of the tree they hold now. */
    public static Invoker player(Sender sender, CommandTree tree) {
        Set<String> granted = new HashSet<>();
        for (Permission p : tree.permissions().values()) if (sender.has(p)) granted.add(p.node());
        return player(sender.name(), sender.player(), granted);
    }

    public boolean console() {
        return player == null;
    }

    /** Whether the snapshot taken with the link grants a node; the console holds all. */
    public boolean snapshotHas(Permission permission) {
        return granted == null || granted.contains(permission.node());
    }

    /** Whether {@code other} may see and revoke this invoker's links and sessions: the same player, or the console. */
    public boolean ownedBy(Invoker other) {
        return other.console() || (player != null && player.equals(other.player));
    }
}
