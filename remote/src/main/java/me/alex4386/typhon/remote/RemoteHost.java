package me.alex4386.typhon.remote;

import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;

import java.nio.file.Path;
import java.util.concurrent.Executor;

/**
 * What a host (the Paper plugin, the Fabric mod, a standalone runner) gives the remote layer.
 * Everything else, the handshake, the peer connection and the services, is the same on every host.
 *
 * <p>A host also calls {@link Remote#left} when a player leaves, which ends that player's sessions.
 */
public interface RemoteHost {
    /** The host's command tree: {@code CommandService/Run} dispatches into it. */
    CommandTree commands();

    /** Runs a task on the thread that owns the simulation (the server's main thread on Paper and Fabric). */
    Executor simThread();

    /**
     * Whether the invoker of a session holds a permission now. Called on the simulation thread.
     * The console holds every permission. A player is checked live, and holds nothing while offline.
     */
    boolean has(Invoker invoker, Permission permission);

    /**
     * Whether a player invoker is online; the console always is. Every call of a session checks it
     * first. Called on the simulation thread.
     */
    boolean online(Invoker invoker);

    /**
     * Shows a reply to the invoker later, as a command's reply is shown: the answer of
     * {@code /typhon web <offer>}, which takes a few seconds. The console's (also RCON's) goes to the
     * server console. Called on the simulation thread.
     */
    void tell(Invoker invoker, Reply reply);

    /** The folder the WebRTC library is fetched into. */
    Path nativesDir();

    /** Writes a line to the host's log. */
    void log(System.Logger.Level level, String message, Throwable error);
}
