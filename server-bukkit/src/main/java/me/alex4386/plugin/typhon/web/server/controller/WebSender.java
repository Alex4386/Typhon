package me.alex4386.plugin.typhon.web.server.controller;

import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.web.server.TyphonAPIRequest;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;

import java.util.Set;
import java.util.UUID;

/**
 * A web request as the core's {@link Sender}: no player, no position (commands that act at a
 * position need {@code at <x> <y> <z> <world>}), and the permissions of its token: all of
 * {@code typhon.*} unless the web config gives the token a list.
 *
 * @param permissions the nodes the token holds, or null for all
 */
public record WebSender(Set<String> permissions) implements Sender {
    static WebSender of(TyphonAPIRequest request) {
        return new WebSender(TyphonPlugin.apiServer == null ? null : TyphonPlugin.apiServer.getAuth().permissions(request));
    }

    @Override
    public String name() {
        return "web";
    }

    @Override
    public boolean has(Permission permission) {
        if (permissions == null) return true;
        for (String node : permission.grantedBy()) if (permissions.contains(node)) return true;
        return false;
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
