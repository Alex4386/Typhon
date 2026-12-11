package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.command.PaperCommands;
import me.alex4386.plugin.typhon.command.PaperSender;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.remote.Invoker;
import me.alex4386.typhon.remote.Remote;
import me.alex4386.typhon.remote.RemoteConfig;
import me.alex4386.typhon.remote.RemoteHost;
import org.bukkit.Bukkit;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.concurrent.Executor;

/**
 * The Paper plugin's part of remote access (the remote module): the main thread, Bukkit's
 * permissions, and the plugin's log. Nothing to configure; config.yml may name another web app,
 * mailbox or ICE servers under {@code web}.
 */
public final class PaperRemote implements RemoteHost {
    public static Remote remote;

    private PaperRemote() {}

    public static void start(FileConfiguration config) {
        stop();
        RemoteConfig rc = new RemoteConfig(config.getString("web.app"), config.getString("web.signal"),
                config.isList("web.iceServers") ? config.getStringList("web.iceServers") : null, null, null);
        remote = new Remote(new PaperRemote(), rc);
    }

    public static void stop() {
        if (remote != null) remote.close();
        remote = null;
    }

    /**
     * The sender of {@code /typhon web} as an invoker: a player with the nodes they hold now, or the
     * console (also over RCON); null for anything else (a command block), which gets no link.
     */
    public static Invoker invoker(Sender sender) {
        if (sender instanceof PaperSender ps && (ps.sender() instanceof ConsoleCommandSender || ps.sender() instanceof RemoteConsoleCommandSender))
            return Invoker.console(sender.name());
        return sender.player() == null ? null : Invoker.player(sender, PaperCommands.tree);
    }

    @Override
    public CommandTree commands() {
        return PaperCommands.tree;
    }

    @Override
    public Executor simThread() {
        return task -> TyphonScheduler.run(null, task);
    }

    @Override
    public boolean has(Invoker invoker, Permission permission) {
        if (invoker.console()) return true;
        Player p = Bukkit.getPlayer(invoker.player());
        return p != null ? p.hasPermission(permission.node()) : invoker.snapshotHas(permission);
    }

    @Override
    public void log(System.Logger.Level level, String message, Throwable error) {
        switch (level) {
            case ERROR -> TyphonPlugin.logger.error(VolcanoLogClass.WEB, message);
            case WARNING -> TyphonPlugin.logger.warn(VolcanoLogClass.WEB, message);
            case INFO -> TyphonPlugin.logger.log(VolcanoLogClass.WEB, message);
            default -> TyphonPlugin.logger.debug(VolcanoLogClass.WEB, message);
        }
        if (error != null) TyphonPlugin.logger.debug(VolcanoLogClass.WEB, error.toString());
    }
}
