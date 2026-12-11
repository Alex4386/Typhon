package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.command.PaperCommands;
import me.alex4386.plugin.typhon.command.PaperSender;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.remote.Invoker;
import me.alex4386.typhon.remote.Remote;
import me.alex4386.typhon.remote.RemoteConfig;
import me.alex4386.typhon.remote.RemoteHost;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.Predicate;

/**
 * The Paper plugin's part of remote access (the remote module): the main thread, Bukkit's
 * permissions, and the plugin's log. Off unless config.yml says {@code web.enabled: true}; then the
 * WebRTC library is fetched into plugins/Typhon/natives at start.
 */
public final class PaperRemote implements RemoteHost {
    public static Remote remote;

    private PaperRemote() {}

    public static void start(FileConfiguration config) {
        stop();
        int port = config.getInt("web.udpPort", 0);
        if (port < 0 || port > 65535) {
            TyphonPlugin.logger.warn(VolcanoLogClass.WEB, "web.udpPort " + port + " is not a port; any port is used");
            port = 0;
        }
        RemoteConfig rc = new RemoteConfig(config.getBoolean("web.enabled", false), config.getString("web.app"),
                config.isList("web.iceServers") ? config.getStringList("web.iceServers") : null, port, null);
        remote = new Remote(new PaperRemote(), rc);
        // off the server thread: the first /typhon web need not wait for the download
        if (rc.enabled()) remote.prepare();
    }

    public static void stop() {
        if (remote != null) remote.close();
        remote = null;
    }

    /**
     * The real source of {@code /typhon web} as an invoker: a player, or the console (also over RCON).
     * Null for anything else, which gets no session: a command block, also one that runs the command
     * "as" a player ({@code execute as}), since the executor is not who asked; and a datapack function,
     * which Paper also gives the console as its sender, but below the owners' level (as on Fabric).
     */
    public static Invoker invoker(Sender sender) {
        if (!(sender instanceof PaperSender ps)) return null;
        CommandSender source = ps.sender();
        if (source instanceof ConsoleCommandSender || source instanceof RemoteConsoleCommandSender)
            return ps.stack() != null && ownersLevel(ps.stack()) ? Invoker.console(source.getName()) : null;
        if (source instanceof Player p) return Invoker.player(p.getName(), p.getUniqueId());
        return null;
    }

    /**
     * Whether a command source holds the owners' level (4), as the console and RCON do and functions
     * (function-permission-level, 2 by default) do not. Paper's API has no such check, so this asks
     * Minecraft's own {@code Commands.hasPermission(Commands.LEVEL_OWNERS)} by reflection; the server
     * runs unobfuscated, so the names hold. False when that cannot be asked: no session then.
     */
    static boolean ownersLevel(Object stack) {
        try {
            Class<?> commands = Class.forName("net.minecraft.commands.Commands", false, stack.getClass().getClassLoader());
            Object level = commands.getField("LEVEL_OWNERS").get(null);
            for (Method m : commands.getMethods()) {
                if (!m.getName().equals("hasPermission") || !Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1
                        || !m.getParameterTypes()[0].isInstance(level)) continue;
                if (m.invoke(null, level) instanceof Predicate<?> check) {
                    @SuppressWarnings("unchecked")
                    Predicate<Object> test = (Predicate<Object>) check;
                    return test.test(stack);
                }
            }
            TyphonPlugin.logger.warn(VolcanoLogClass.WEB, "this server has no Commands.hasPermission(LEVEL_OWNERS): /typhon web refuses the console");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            TyphonPlugin.logger.warn(VolcanoLogClass.WEB, "the console's permission level cannot be read (" + e + "): /typhon web refuses the console");
        }
        return false;
    }

    /** A player left: their sessions end. */
    public static void left(Player player) {
        if (remote != null) remote.left(player.getUniqueId());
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
        return p != null && p.hasPermission(permission.node());
    }

    @Override
    public boolean online(Invoker invoker) {
        return invoker.console() || Bukkit.getPlayer(invoker.player()) != null;
    }

    @Override
    public void tell(Invoker invoker, Reply reply) {
        // the console's, also RCON's (whose reply has gone by now), go to the server console
        CommandSender to = invoker.console() ? Bukkit.getConsoleSender() : Bukkit.getPlayer(invoker.player());
        if (to != null) PaperCommands.show(to, reply);
    }

    @Override
    public Path nativesDir() {
        return TyphonPlugin.dataDir.toPath().resolve("natives");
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
