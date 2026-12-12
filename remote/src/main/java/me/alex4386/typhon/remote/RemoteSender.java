package me.alex4386.typhon.remote;

import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;

import java.util.UUID;

/**
 * A remote session as the core's {@link Sender}: the permissions of whoever ran {@code /typhon web},
 * checked live by the host at each command (a player's only while they are online), and no position (commands that act at a position take
 * {@code at <x> <y> <z> <world>}).
 */
public record RemoteSender(Invoker invoker, RemoteHost host) implements Sender {
    @Override
    public String name() {
        return invoker.name() + " (web)";
    }

    @Override
    public void tell(String line) {
        host.simThread().execute(() -> host.tell(invoker, me.alex4386.typhon.core.command.Reply.of().line(line).build()));
    }

    @Override
    public boolean has(Permission permission) {
        return host.has(invoker, permission);
    }

    @Override
    public UUID player() {
        return null;
    }

    @Override
    public String world() {
        return null;
    }

    @Override
    public double x() {
        return Double.NaN;
    }

    @Override
    public double y() {
        return Double.NaN;
    }

    @Override
    public double z() {
        return Double.NaN;
    }

    @Override
    public float yaw() {
        return 0;
    }

    @Override
    public int[] lookTarget(int reach) {
        return null;
    }
}
