package me.alex4386.typhon.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.Reply;
import me.alex4386.typhon.core.command.Reports;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The JSON-RPC methods of one session. The web app's twin is src/transport/rpc-types.ts.
 * A method reads the core on the simulation thread and answers from there; every change to the
 * simulation goes through {@code command.run}, so the command tree keeps the permissions.
 */
public final class RpcMethods {
    /** JSON-RPC error codes of our own (the range -32000 to -32099 is for servers). */
    public static final int NOT_HELLO = -32001, FORBIDDEN = -32003, TIMEOUT = -32004;

    /** Params of {@code session.hello}: {@code proof = mac(secret, "hello", id, "")}. */
    public record HelloParams(String proof) {}

    /** Result of {@code session.hello} and {@code session.info}. */
    public record SessionInfo(String session, String invoker, boolean console, String host, String version, long expiresAt) {}

    /** Params of {@code command.run}: a line as typed, with or without the slash. */
    public record CommandParams(String line) {}

    /** Result of {@code command.run}: the core's {@link Reply}. */
    public record CommandResult(boolean ok, List<String> lines, JsonObject data) {}

    /** Result of {@code volcano.list}: the same objects as {@code /typhon list} has in its data. */
    public record VolcanoList(JsonArray volcanoes) {}

    private static final Permission LIST = Permission.everyone("typhon.list");

    private final RemoteSession session;
    private volatile boolean hello;

    RpcMethods(RemoteSession session) {
        this.session = session;
    }

    boolean helloDone() {
        return hello;
    }

    @JsonRequest("session.hello")
    public CompletableFuture<SessionInfo> hello(HelloParams params) {
        if (params == null || !session.proofOk(params.proof())) {
            session.closeSoon();
            return CompletableFuture.failedFuture(error(FORBIDDEN, "the link's proof does not match"));
        }
        hello = true;
        return CompletableFuture.completedFuture(session.info());
    }

    @JsonRequest("session.info")
    public CompletableFuture<SessionInfo> info() {
        return guarded(null, session::info);
    }

    @JsonRequest("volcano.list")
    public CompletableFuture<VolcanoList> volcanoes() {
        return guarded(LIST, () -> {
            JsonArray list = new JsonArray();
            for (WorldVolcano v : session.host().commands().host().volcanoes()) {
                synchronized (v.world) {
                    list.add(Reports.volcanoJson(v));
                }
            }
            return new VolcanoList(list);
        });
    }

    @JsonRequest("command.run")
    public CompletableFuture<CommandResult> run(CommandParams params) {
        String line = params == null || params.line() == null ? "" : params.line().strip();
        if (line.startsWith("/")) line = line.substring(1);
        String[] tokens = CommandTree.tokens(line, false);
        return guarded(null, () -> {
            // the tree checks the permission of the command itself
            Reply reply = tokens.length == 0 ? Reply.error("empty command")
                    : session.host().commands().dispatch(session.sender(), tokens[0], Arrays.copyOfRange(tokens, 1, tokens.length));
            return new CommandResult(reply.ok(), reply.lines(), reply.data());
        });
    }

    /**
     * Runs {@code work} on the simulation thread once the session said hello and holds {@code permission}.
     * Only {@code work} runs there: the result is completed, encoded and sent on another thread.
     */
    private <T> CompletableFuture<T> guarded(Permission permission, Supplier<T> work) {
        if (!hello) return CompletableFuture.failedFuture(error(NOT_HELLO, "call session.hello first"));
        CompletableFuture<T> future = new CompletableFuture<>();
        Executor io = session.io();
        session.host().simThread().execute(() -> {
            Runnable complete;
            try {
                if (permission != null && !session.sender().has(permission)) {
                    ResponseErrorException refused = error(FORBIDDEN, "you may not (" + permission.node() + ")");
                    complete = () -> future.completeExceptionally(refused);
                } else {
                    T result = work.get();
                    complete = () -> future.complete(result);
                }
            } catch (Throwable e) {
                complete = () -> future.completeExceptionally(e);
            }
            try {
                io.execute(complete);
            } catch (RejectedExecutionException e) {
                // remote access is shutting down; the session goes with it
            }
        });
        return future.orTimeout(10, TimeUnit.SECONDS).exceptionallyCompose(e -> {
            Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
            return CompletableFuture.failedFuture(cause instanceof java.util.concurrent.TimeoutException
                    ? error(TIMEOUT, "the server did not answer in 10 s") : cause);
        });
    }

    static ResponseErrorException error(int code, String message) {
        return new ResponseErrorException(new ResponseError(code, message, null));
    }
}
