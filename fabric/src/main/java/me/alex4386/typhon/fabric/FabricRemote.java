package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.remote.Invoker;
import me.alex4386.typhon.remote.Remote;
import me.alex4386.typhon.remote.RemoteConfig;
import me.alex4386.typhon.remote.RemoteHost;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.Executor;

/**
 * The Fabric mod's part of remote access (the remote module): the server thread, operator levels
 * as permissions (as in {@link FabricCommands.FabricSender}), and the mod's log. No setup.
 */
final class FabricRemote implements RemoteHost {
    static Remote remote;

    private FabricRemote() {}

    static void start() {
        stop();
        remote = new Remote(new FabricRemote(), RemoteConfig.defaults());
    }

    static void stop() {
        if (remote != null) remote.close();
        remote = null;
    }

    /** The sender of {@code /typhon web} as an invoker: a player, or the console (and RCON); null for a command block. */
    static Invoker invoker(Sender sender) {
        if (!(sender instanceof FabricCommands.FabricSender fs)) return null;
        if (fs.source().getPlayer() != null) return Invoker.player(sender, FabricCommands.tree);
        if (fs.source().getEntity() == null && Commands.hasPermission(Commands.LEVEL_OWNERS).test(fs.source())) return Invoker.console(sender.name());
        return null;
    }

    @Override
    public CommandTree commands() {
        return FabricCommands.tree;
    }

    @Override
    public Executor simThread() {
        return task -> TyphonMod.server.execute(task);
    }

    @Override
    public boolean has(Invoker invoker, Permission permission) {
        if (invoker.console()) return true;
        ServerPlayer p = TyphonMod.server == null ? null : TyphonMod.server.getPlayerList().getPlayer(invoker.player());
        return p != null ? new FabricCommands.FabricSender(p.createCommandSourceStack()).has(permission) : invoker.snapshotHas(permission);
    }

    @Override
    public void log(System.Logger.Level level, String message, Throwable error) {
        switch (level) {
            case ERROR -> TyphonMod.LOGGER.error(message, error);
            case WARNING -> TyphonMod.LOGGER.warn(message, error);
            case INFO -> TyphonMod.LOGGER.info(message, error);
            default -> TyphonMod.LOGGER.debug(message, error);
        }
    }
}
