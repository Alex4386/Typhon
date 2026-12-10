package me.alex4386.plugin.typhon.command;

import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * A Bukkit sender as the core's {@link Sender}. Its permissions are Bukkit's: {@code plugin.yml}
 * declares every node of the tree with its default and its children, so a parent node grants them.
 *
 * @param location where the command runs (a player's position, a command block's), or null for the console
 * @param executor the entity the command runs as, or null
 */
public record PaperSender(CommandSender sender, Location location, Entity executor) implements Sender {
    public PaperSender(CommandSender sender) {
        this(sender, sender instanceof Entity e ? e.getLocation() : null, sender instanceof Entity e ? e : null);
    }

    @Override
    public String name() {
        return sender.getName();
    }

    @Override
    public boolean has(Permission permission) {
        return sender.hasPermission(permission.node());
    }

    @Override
    public UUID player() {
        return executor instanceof Player p ? p.getUniqueId() : sender instanceof Player p ? p.getUniqueId() : null;
    }

    private Location here() {
        return executor != null ? executor.getLocation() : location;
    }

    @Override
    public String world() {
        Location l = here();
        return l == null || l.getWorld() == null ? null : l.getWorld().getName();
    }

    @Override
    public double x() {
        Location l = here();
        return l == null ? Double.NaN : l.getX();
    }

    @Override
    public double y() {
        Location l = here();
        return l == null ? Double.NaN : l.getY();
    }

    @Override
    public double z() {
        Location l = here();
        return l == null ? Double.NaN : l.getZ();
    }

    @Override
    public float yaw() {
        Location l = here();
        return l == null ? 0 : l.getYaw();
    }

    @Override
    public int[] lookTarget(int reach) {
        Player p = executor instanceof Player e ? e : sender instanceof Player s ? s : null;
        if (p == null) return null;
        Block b = p.getTargetBlockExact(reach, FluidCollisionMode.ALWAYS);
        return b == null ? null : new int[] {b.getX(), b.getY(), b.getZ()};
    }

    /** The player behind the command, or null. */
    public Player bukkitPlayer() {
        return executor instanceof Player e ? e : sender instanceof Player s ? s : null;
    }
}
