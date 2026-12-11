package me.alex4386.typhon.remote;

import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;

import java.util.concurrent.Executor;

/**
 * What a host (the Paper plugin, the Fabric mod, a standalone runner) gives the remote layer.
 * Everything else, the link, the peer connection and the RPC methods, is the same on every host.
 */
public interface RemoteHost {
    /** The host's command tree: {@code command.run} dispatches into it, {@code typhon.list} guards {@code volcano.list}. */
    CommandTree commands();

    /** Runs a task on the thread that owns the simulation (the server's main thread on Paper and Fabric). */
    Executor simThread();

    /**
     * Whether the invoker of a session holds a permission now. Called on the simulation thread.
     * A host checks an online player live and falls back to {@link Invoker#snapshotHas} otherwise.
     */
    boolean has(Invoker invoker, Permission permission);

    /** Writes a line to the host's log. */
    void log(System.Logger.Level level, String message, Throwable error);
}
