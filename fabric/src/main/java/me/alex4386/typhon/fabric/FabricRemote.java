package me.alex4386.typhon.fabric;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Sender;
import me.alex4386.typhon.fabric.mixin.CommandSourceStackAccessor;
import me.alex4386.typhon.remote.Invoker;
import me.alex4386.typhon.remote.Remote;
import me.alex4386.typhon.remote.RemoteConfig;
import me.alex4386.typhon.remote.RemoteHost;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The Fabric mod's part of remote access (the remote module): the server thread, operator levels
 * as permissions (as in {@link FabricCommands.FabricSender}), and the mod's log. Nothing to configure;
 * config/typhon-web.json may name another web app, mailbox or ICE servers, with the keys of the
 * {@code web} section of the Paper plugin's config.yml.
 */
final class FabricRemote implements RemoteHost {
    static Remote remote;

    private FabricRemote() {}

    static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("typhon-web.json");
    }

    static void start() {
        stop();
        remote = new Remote(new FabricRemote(), config(configFile()));
    }

    static void stop() {
        if (remote != null) remote.close();
        remote = null;
    }

    /** {@code {"app": "...", "signal": "...", "iceServers": ["stun:...", "turn:..."]}}; every key optional, no file for the defaults. */
    static RemoteConfig config(Path file) {
        if (!Files.exists(file)) return RemoteConfig.defaults();
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> ice = null;
            if (o.has("iceServers")) {
                JsonArray a = o.getAsJsonArray("iceServers");
                ice = new ArrayList<>();
                for (JsonElement e : a) ice.add(e.getAsString());
            }
            return new RemoteConfig(string(o, "app"), string(o, "signal"), ice, null, null);
        } catch (IOException | RuntimeException e) {
            TyphonMod.LOGGER.warn("{} cannot be read, the web links use the defaults: {}", file, e.toString());
            return RemoteConfig.defaults();
        }
    }

    private static String string(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    /**
     * The real source of {@code /typhon web} as an invoker: a player, or the console (and RCON). Null
     * for anything else, which gets no link: a command block or a function, also one that runs the
     * command "as" a player ({@code execute as}), since the executor is not who asked.
     */
    static Invoker invoker(Sender sender) {
        if (!(sender instanceof FabricCommands.FabricSender fs)) return null;
        CommandSource origin = ((CommandSourceStackAccessor) fs.source()).typhon$source();
        // a player's commands come from the player's own command source, which stays when execute as changes the entity
        for (ServerPlayer p : fs.source().getServer().getPlayerList().getPlayers())
            if (p.commandSource() == origin || p == origin) return Invoker.player(p.getName().getString(), p.getUUID());
        // functions run as the server too, but below the owners' level
        if ((origin instanceof MinecraftServer || origin instanceof RconConsoleSource)
                && Commands.hasPermission(Commands.LEVEL_OWNERS).test(fs.source()))
            return Invoker.console(origin instanceof RconConsoleSource ? "Rcon" : "Server");
        return null;
    }

    /** Whether the server console itself asks: its replies go to the server log. */
    static boolean console(Sender sender) {
        return sender instanceof FabricCommands.FabricSender fs
                && ((CommandSourceStackAccessor) fs.source()).typhon$source() instanceof MinecraftServer;
    }

    /** A player left: their links and sessions end. */
    static void left(UUID player) {
        if (remote != null) remote.left(player);
    }

    @Override
    public CommandTree commands() {
        return FabricCommands.tree;
    }

    @Override
    public Executor simThread() {
        return task -> TyphonMod.server.execute(task);
    }

    private static ServerPlayer player(Invoker invoker) {
        return invoker.console() || TyphonMod.server == null ? null : TyphonMod.server.getPlayerList().getPlayer(invoker.player());
    }

    @Override
    public boolean has(Invoker invoker, Permission permission) {
        if (invoker.console()) return true;
        ServerPlayer p = player(invoker);
        return p != null && new FabricCommands.FabricSender(p.createCommandSourceStack()).has(permission);
    }

    @Override
    public boolean online(Invoker invoker) {
        return invoker.console() || player(invoker) != null;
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
